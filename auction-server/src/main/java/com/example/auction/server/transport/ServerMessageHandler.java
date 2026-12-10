package com.example.auction.server.transport;

import com.example.auction.protocol.MessageSink;
import com.example.auction.protocol.sbe.BidAcceptedEncoder;
import com.example.auction.protocol.sbe.BidRejectedEncoder;
import com.example.auction.protocol.sbe.BooleanType;
import com.example.auction.protocol.sbe.ConnectRequestDecoder;
import com.example.auction.protocol.sbe.CreateLotRequestDecoder;
import com.example.auction.protocol.sbe.LotClosedEncoder;
import com.example.auction.protocol.sbe.LotCreatedEncoder;
import com.example.auction.protocol.sbe.LotOpenedEncoder;
import com.example.auction.protocol.sbe.LotRejectReason;
import com.example.auction.protocol.sbe.LotRejectedEncoder;
import com.example.auction.protocol.sbe.LotSnapshotEncoder;
import com.example.auction.protocol.sbe.LotStatus;
import com.example.auction.protocol.sbe.LotUpdatedEncoder;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import com.example.auction.protocol.sbe.MessageHeaderEncoder;
import com.example.auction.protocol.sbe.PlaceBidRequestDecoder;
import com.example.auction.protocol.sbe.RejectReason;
import com.example.auction.protocol.sbe.SnapshotRequestDecoder;
import com.example.auction.server.domain.AuctionBook;
import com.example.auction.server.domain.BidOutcome;
import com.example.auction.server.domain.CreateOutcome;
import com.example.auction.server.domain.LotView;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableDirectByteBuffer;
import org.agrona.concurrent.EpochClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Decodes SBE requests, applies them to the {@link AuctionBook} and encodes responses and events.
 * Runs on the server agent thread only; decoders, encoders and the buffer are reused.
 */
public final class ServerMessageHandler
{
    private static final Logger LOG = LoggerFactory.getLogger(ServerMessageHandler.class);

    @FunctionalInterface
    public interface ConnectionListener
    {
        void onConnectRequest(String returnUri, int returnStreamId);
    }

    private final AuctionBook book;
    private final EpochClock clock;
    private final ConnectionListener connectionListener;

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final ConnectRequestDecoder connectRequest = new ConnectRequestDecoder();
    private final PlaceBidRequestDecoder placeBid = new PlaceBidRequestDecoder();
    private final SnapshotRequestDecoder snapshotRequest = new SnapshotRequestDecoder();
    private final CreateLotRequestDecoder createLot = new CreateLotRequestDecoder();

    private final ExpandableDirectByteBuffer out = new ExpandableDirectByteBuffer(1024);
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final BidAcceptedEncoder bidAccepted = new BidAcceptedEncoder();
    private final BidRejectedEncoder bidRejected = new BidRejectedEncoder();
    private final LotUpdatedEncoder lotUpdated = new LotUpdatedEncoder();
    private final LotClosedEncoder lotClosed = new LotClosedEncoder();
    private final LotSnapshotEncoder lotSnapshot = new LotSnapshotEncoder();
    private final LotCreatedEncoder lotCreated = new LotCreatedEncoder();
    private final LotRejectedEncoder lotRejected = new LotRejectedEncoder();
    private final LotOpenedEncoder lotOpened = new LotOpenedEncoder();

    private MessageSink sink;

    public ServerMessageHandler(final AuctionBook book, final EpochClock clock, final ConnectionListener listener)
    {
        this.book = book;
        this.clock = clock;
        this.connectionListener = listener;
    }

    /**
     * Sets where responses and events go; null while no gateway is connected.
     */
    public void sink(final MessageSink sink)
    {
        this.sink = sink;
    }

    public void onMessage(final DirectBuffer buffer, final int offset, final int length)
    {
        if (length < MessageHeaderDecoder.ENCODED_LENGTH)
        {
            LOG.warn("message too short: {} bytes", length);
            return;
        }
        headerDecoder.wrap(buffer, offset);
        if (headerDecoder.schemaId() != MessageHeaderDecoder.SCHEMA_ID)
        {
            LOG.warn("ignoring message from schema {}", headerDecoder.schemaId());
            return;
        }

        switch (headerDecoder.templateId())
        {
            case ConnectRequestDecoder.TEMPLATE_ID -> onConnectRequest(buffer, offset);
            case PlaceBidRequestDecoder.TEMPLATE_ID -> onPlaceBid(buffer, offset);
            case SnapshotRequestDecoder.TEMPLATE_ID -> onSnapshotRequest(buffer, offset);
            case CreateLotRequestDecoder.TEMPLATE_ID -> onCreateLot(buffer, offset);
            default -> LOG.warn("ignoring unknown templateId {}", headerDecoder.templateId());
        }
    }

    /**
     * Closes expired lots and publishes {@code LotClosed} for each.
     *
     * @return number of lots closed.
     */
    public int onTimer()
    {
        final List<LotView> closed = book.closeExpired(clock.time());
        for (final LotView lot : closed)
        {
            lotClosed.wrapAndApplyHeader(out, 0, headerEncoder)
                .lotId(lot.lotId())
                .winningAmount(lot.hasLeader() ? lot.currentPrice() : 0L)
                .winnerId(lot.leaderId())
                .winnerName(lot.leaderName());
            send(lotClosed.encodedLength());
            LOG.info("lot {} closed, winner '{}' at {}", lot.lotId(), lot.leaderName(), lot.currentPrice());
        }
        return closed.size();
    }

    private void onConnectRequest(final DirectBuffer buffer, final int offset)
    {
        connectRequest.wrapAndApplyHeader(buffer, offset, headerDecoder);
        final int streamId = connectRequest.returnConnectStream();
        final String uri = connectRequest.returnConnectUri();
        LOG.info("connect request: return channel {} stream {}", uri, streamId);
        connectionListener.onConnectRequest(uri, streamId);
    }

    private void onPlaceBid(final DirectBuffer buffer, final int offset)
    {
        placeBid.wrapAndApplyHeader(buffer, offset, headerDecoder);
        final long correlationId = placeBid.correlationId();
        final int lotId = placeBid.lotId();
        final long amount = placeBid.amount();
        final String bidderId = placeBid.bidderId();
        final String bidderName = placeBid.bidderName();

        final BidOutcome outcome = book.placeBid(lotId, bidderId, bidderName, amount, clock.time());
        switch (outcome)
        {
            case BidOutcome.Accepted accepted -> sendAccepted(correlationId, amount, accepted);
            case BidOutcome.Rejected rejected -> sendRejected(correlationId, rejected);
        }
    }

    private void sendAccepted(final long correlationId, final long amount, final BidOutcome.Accepted accepted)
    {
        final LotView lot = accepted.lot();
        bidAccepted.wrapAndApplyHeader(out, 0, headerEncoder)
            .correlationId(correlationId)
            .lotId(lot.lotId())
            .amount(amount)
            .endsAtMs(lot.endsAtMs());
        send(bidAccepted.encodedLength());

        lotUpdated.wrapAndApplyHeader(out, 0, headerEncoder)
            .lotId(lot.lotId())
            .currentPrice(lot.currentPrice())
            .minNextBid(lot.minNextBid())
            .endsAtMs(lot.endsAtMs())
            .bidCount(lot.bidCount())
            .extended(accepted.extended() ? BooleanType.T : BooleanType.F)
            .leaderId(lot.leaderId())
            .leaderName(lot.leaderName());
        send(lotUpdated.encodedLength());
    }

    private void sendRejected(final long correlationId, final BidOutcome.Rejected rejected)
    {
        bidRejected.wrapAndApplyHeader(out, 0, headerEncoder)
            .correlationId(correlationId)
            .lotId(rejected.lotId())
            .reason(RejectReason.valueOf(rejected.reason().name()))
            .minNextBid(rejected.minNextBid());
        send(bidRejected.encodedLength());
    }

    private void onSnapshotRequest(final DirectBuffer buffer, final int offset)
    {
        snapshotRequest.wrapAndApplyHeader(buffer, offset, headerDecoder);
        final List<LotView> lots = book.snapshot();
        lotSnapshot.wrapAndApplyHeader(out, 0, headerEncoder)
            .correlationId(snapshotRequest.correlationId())
            .serverTimeMs(clock.time());
        final LotSnapshotEncoder.LotsEncoder group = lotSnapshot.lotsCount(lots.size());
        for (final LotView lot : lots)
        {
            group.next()
                .lotId(lot.lotId())
                .startingPrice(lot.startingPrice())
                .currentPrice(lot.currentPrice())
                .minIncrement(lot.minIncrement())
                .endsAtMs(lot.endsAtMs())
                .status(LotStatus.valueOf(lot.status().name()))
                .bidCount(lot.bidCount())
                .name(lot.name())
                .leaderId(lot.leaderId())
                .leaderName(lot.leaderName())
                .sellerId(lot.sellerId())
                .sellerName(lot.sellerName());
        }
        send(lotSnapshot.encodedLength());
    }

    private void onCreateLot(final DirectBuffer buffer, final int offset)
    {
        createLot.wrapAndApplyHeader(buffer, offset, headerDecoder);
        final long correlationId = createLot.correlationId();
        final long startingPrice = createLot.startingPrice();
        final long minIncrement = createLot.minIncrement();
        final long durationMs = createLot.durationMs();
        final String sellerId = createLot.sellerId();
        final String sellerName = createLot.sellerName();
        final String name = createLot.name();

        final CreateOutcome outcome = book.createLot(
            name, startingPrice, minIncrement, durationMs, sellerId, sellerName, clock.time());
        switch (outcome)
        {
            case CreateOutcome.Created created -> sendCreated(correlationId, created.lot());
            case CreateOutcome.Rejected rejected ->
            {
                lotRejected.wrapAndApplyHeader(out, 0, headerEncoder)
                    .correlationId(correlationId)
                    .reason(LotRejectReason.valueOf(rejected.reason().name()));
                send(lotRejected.encodedLength());
                LOG.info("lot from '{}' rejected: {}", sellerId, rejected.reason());
            }
        }
    }

    private void sendCreated(final long correlationId, final LotView lot)
    {
        lotCreated.wrapAndApplyHeader(out, 0, headerEncoder)
            .correlationId(correlationId)
            .lotId(lot.lotId())
            .endsAtMs(lot.endsAtMs());
        send(lotCreated.encodedLength());

        lotOpened.wrapAndApplyHeader(out, 0, headerEncoder)
            .lotId(lot.lotId())
            .startingPrice(lot.startingPrice())
            .minIncrement(lot.minIncrement())
            .endsAtMs(lot.endsAtMs())
            .name(lot.name())
            .sellerId(lot.sellerId())
            .sellerName(lot.sellerName());
        send(lotOpened.encodedLength());
        LOG.info("lot {} '{}' opened by '{}' until {}", lot.lotId(), lot.name(), lot.sellerId(), lot.endsAtMs());
    }

    private void send(final int bodyLength)
    {
        if (sink == null)
        {
            LOG.warn("no return channel yet, dropping message of {} bytes", bodyLength);
            return;
        }
        sink.send(out, 0, MessageHeaderEncoder.ENCODED_LENGTH + bodyLength);
    }
}
