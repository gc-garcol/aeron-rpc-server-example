package com.example.auction.gateway.aeron;

import com.example.auction.gateway.core.GatewayBridge;
import com.example.auction.gateway.core.InboundCommand;
import com.example.auction.protocol.AeronSender;
import io.aeron.Aeron;
import io.aeron.ExclusivePublication;
import io.aeron.FragmentAssembler;
import io.aeron.Subscription;
import org.agrona.CloseHelper;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.EpochClock;
import org.agrona.concurrent.ManyToOneConcurrentArrayQueue;
import org.agrona.concurrent.YieldingIdleStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gateway duty cycle: the cookbook client's connect handshake turned into a non-blocking state machine
 * that also reconnects, plus draining FE commands from the MQTT thread and expiring timed-out requests.
 */
public final class GatewayAgent implements Agent
{
    private static final Logger LOG = LoggerFactory.getLogger(GatewayAgent.class);
    private static final int FRAGMENT_LIMIT = 10;
    private static final int COMMAND_LIMIT = 64;
    private static final long CONNECT_RESEND_MS = 2_000L;

    public enum State
    {
        AWAITING_OUTBOUND_CONNECT,
        SEND_CONNECT_REQUEST,
        AWAITING_INBOUND_CONNECT,
        READY
    }

    private final Aeron aeron;
    private final String serverUri;
    private final String gatewayUri;
    private final int streamId;
    private final GatewayBridge bridge;
    private final ManyToOneConcurrentArrayQueue<InboundCommand> commands;
    private final EpochClock clock;
    private final RequestEncoder encoder = new RequestEncoder();
    private final FragmentAssembler assembler;

    private volatile State state = State.AWAITING_OUTBOUND_CONNECT;
    private ExclusivePublication publication;
    private Subscription subscription;
    private AeronSender sender;
    private long connectRequestSentAtMs;

    public GatewayAgent(
        final Aeron aeron,
        final String serverUri,
        final String gatewayUri,
        final int streamId,
        final GatewayBridge bridge,
        final ManyToOneConcurrentArrayQueue<InboundCommand> commands,
        final EpochClock clock)
    {
        this.aeron = aeron;
        this.serverUri = serverUri;
        this.gatewayUri = gatewayUri;
        this.streamId = streamId;
        this.bridge = bridge;
        this.commands = commands;
        this.clock = clock;
        this.assembler = new FragmentAssembler(new GatewayAdapter(bridge));
    }

    @Override
    public void onStart()
    {
        publication = aeron.addExclusivePublication(serverUri, streamId);
        subscription = aeron.addSubscription(gatewayUri, streamId);
        sender = AeronSender.forPublication(publication, new YieldingIdleStrategy());
        LOG.info("gateway connecting to {} (return channel {}) stream {}", serverUri, gatewayUri, streamId);
    }

    @Override
    public int doWork()
    {
        int work = advanceConnection();
        if (state == State.READY)
        {
            work += subscription.poll(assembler, FRAGMENT_LIMIT);
        }
        work += commands.drain(command -> bridge.onCommand(command, sender, state == State.READY), COMMAND_LIMIT);
        work += bridge.onTimer();
        return work;
    }

    public State state()
    {
        return state;
    }

    private int advanceConnection()
    {
        switch (state)
        {
            case AWAITING_OUTBOUND_CONNECT ->
            {
                if (publication.isConnected())
                {
                    state = State.SEND_CONNECT_REQUEST;
                    return 1;
                }
            }
            case SEND_CONNECT_REQUEST ->
            {
                final int length = encoder.connectRequest(gatewayUri, streamId);
                if (sender.send(encoder.buffer(), 0, length))
                {
                    connectRequestSentAtMs = clock.time();
                    state = State.AWAITING_INBOUND_CONNECT;
                    LOG.info("connect request sent, awaiting return channel");
                    return 1;
                }
                if (!publication.isConnected())
                {
                    state = State.AWAITING_OUTBOUND_CONNECT;
                }
            }
            case AWAITING_INBOUND_CONNECT ->
            {
                if (subscription.isConnected())
                {
                    state = State.READY;
                    LOG.info("gateway READY");
                    return 1;
                }
                if (!publication.isConnected())
                {
                    state = State.AWAITING_OUTBOUND_CONNECT;
                }
                else if (clock.time() - connectRequestSentAtMs >= CONNECT_RESEND_MS)
                {
                    state = State.SEND_CONNECT_REQUEST;
                }
            }
            case READY ->
            {
                if (!publication.isConnected() || !subscription.isConnected())
                {
                    LOG.warn("lost connection to auction server, reconnecting");
                    state = State.AWAITING_OUTBOUND_CONNECT;
                    bridge.onServerDisconnected();
                    return 1;
                }
            }
        }
        return 0;
    }

    @Override
    public void onClose()
    {
        bridge.onServerDisconnected();
        CloseHelper.quietCloseAll(publication, subscription);
    }

    @Override
    public String roleName()
    {
        return "auction-gateway";
    }
}
