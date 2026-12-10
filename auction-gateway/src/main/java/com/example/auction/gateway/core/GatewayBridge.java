package com.example.auction.gateway.core;

import com.example.auction.gateway.aeron.RequestEncoder;
import com.example.auction.gateway.command.FeCommand;
import com.example.auction.gateway.command.FeCommandParser;
import com.example.auction.gateway.command.ValidationException;
import com.example.auction.gateway.json.ReplyJson;
import com.example.auction.gateway.mqtt.MqttPort;
import com.example.auction.protocol.MessageSink;
import org.agrona.concurrent.EpochClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;

/**
 * Routes FE commands to the server and server messages back to the FE. Runs on the gateway agent
 * thread only. Every command that reaches it gets exactly one reply on {@code auction/reply/{bidderId}}:
 * the server's answer, or an ERROR (INVALID_REQUEST, SERVER_UNAVAILABLE, TIMEOUT).
 */
public final class GatewayBridge implements ServerMessageListener
{
    public static final String EVENTS_TOPIC = "auction/events";
    public static final String COMMAND_TOPIC_FILTER = "auction/cmd/+";
    public static final String COMMAND_TOPIC_PREFIX = "auction/cmd/";
    public static final String REPLY_TOPIC_PREFIX = "auction/reply/";

    private static final Logger LOG = LoggerFactory.getLogger(GatewayBridge.class);

    private final MqttPort mqtt;
    private final PendingRequests pending;
    private final EpochClock clock;
    private final FeCommandParser parser = new FeCommandParser();
    private final RequestEncoder encoder = new RequestEncoder();

    public GatewayBridge(final MqttPort mqtt, final PendingRequests pending, final EpochClock clock)
    {
        this.mqtt = mqtt;
        this.pending = pending;
        this.clock = clock;
    }

    public static String replyTopic(final String bidderId)
    {
        return REPLY_TOPIC_PREFIX + bidderId;
    }

    public void onCommand(final InboundCommand command, final MessageSink serverSink, final boolean serverReady)
    {
        final FeCommand parsed;
        try
        {
            parsed = parser.parse(command.bidderId(), command.payload());
        }
        catch (final ValidationException ex)
        {
            if (!FeCommandParser.isValidBidderId(command.bidderId()))
            {
                LOG.warn("dropping command with invalid bidderId in topic: {}", ex.getMessage());
                return;
            }
            replyError(command.bidderId(), ex.requestId(), "INVALID_REQUEST", ex.getMessage());
            return;
        }

        if (!serverReady)
        {
            replyError(parsed.bidderId(), parsed.requestId(), "SERVER_UNAVAILABLE", "auction server not connected");
            return;
        }

        final long correlationId = pending.register(parsed.bidderId(), parsed.requestId(), clock.time());
        final int length = switch (parsed)
        {
            case FeCommand.PlaceBid bid ->
                encoder.placeBid(correlationId, bid.lotId(), bid.amount(), bid.bidderId(), bid.bidderName());
            case FeCommand.GetSnapshot ignored -> encoder.snapshotRequest(correlationId);
            case FeCommand.CreateLot lot -> encoder.createLot(correlationId, lot);
        };
        if (!serverSink.send(encoder.buffer(), 0, length))
        {
            pending.complete(correlationId);
            replyError(parsed.bidderId(), parsed.requestId(), "SERVER_UNAVAILABLE", "could not send to server");
        }
    }

    /**
     * Answers TIMEOUT for every request past its deadline.
     *
     * @return number of requests expired.
     */
    public int onTimer()
    {
        final List<PendingRequest> expired = pending.expire(clock.time());
        for (final PendingRequest request : expired)
        {
            replyError(request.bidderId(), request.requestId(), "TIMEOUT", "no answer from auction server");
        }
        return expired.size();
    }

    public void onServerDisconnected()
    {
        for (final PendingRequest request : pending.drainAll())
        {
            replyError(request.bidderId(), request.requestId(), "SERVER_UNAVAILABLE", "auction server disconnected");
        }
    }

    @Override
    public void onBidAccepted(final long correlationId, final int lotId, final long amount, final long endsAtMs)
    {
        complete(correlationId).ifPresent(request -> mqtt.publish(replyTopic(request.bidderId()),
            ReplyJson.bidAccepted(request.requestId(), lotId, amount, endsAtMs)));
    }

    @Override
    public void onBidRejected(final long correlationId, final int lotId, final String reason, final long minNextBid)
    {
        complete(correlationId).ifPresent(request -> mqtt.publish(replyTopic(request.bidderId()),
            ReplyJson.bidRejected(request.requestId(), lotId, reason, minNextBid)));
    }

    @Override
    public void onSnapshot(final long correlationId, final long serverTimeMs, final List<LotState> lots)
    {
        complete(correlationId).ifPresent(request -> mqtt.publish(replyTopic(request.bidderId()),
            ReplyJson.snapshot(request.requestId(), serverTimeMs, lots)));
    }

    @Override
    public void onLotUpdated(final LotUpdate update)
    {
        mqtt.publish(EVENTS_TOPIC, ReplyJson.lotUpdated(update));
    }

    @Override
    public void onLotClosed(final int lotId, final long winningAmount, final String winnerId, final String winnerName)
    {
        mqtt.publish(EVENTS_TOPIC, ReplyJson.lotClosed(lotId, winningAmount, winnerId, winnerName));
    }

    @Override
    public void onLotCreated(final long correlationId, final int lotId, final long endsAtMs)
    {
        complete(correlationId).ifPresent(request -> mqtt.publish(replyTopic(request.bidderId()),
            ReplyJson.lotCreated(request.requestId(), lotId, endsAtMs)));
    }

    @Override
    public void onLotRejected(final long correlationId, final String reason)
    {
        complete(correlationId).ifPresent(request -> mqtt.publish(replyTopic(request.bidderId()),
            ReplyJson.lotRejected(request.requestId(), reason)));
    }

    @Override
    public void onLotOpened(final LotState lot)
    {
        mqtt.publish(EVENTS_TOPIC, ReplyJson.lotOpened(lot));
    }

    private Optional<PendingRequest> complete(final long correlationId)
    {
        final Optional<PendingRequest> request = pending.complete(correlationId);
        if (request.isEmpty())
        {
            LOG.warn("response for unknown or expired correlation {} ignored", correlationId);
        }
        return request;
    }

    private void replyError(final String bidderId, final String requestId, final String code, final String message)
    {
        mqtt.publish(replyTopic(bidderId), ReplyJson.error(requestId, code, message));
    }
}
