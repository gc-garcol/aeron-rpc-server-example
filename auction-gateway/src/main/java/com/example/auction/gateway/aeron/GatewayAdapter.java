package com.example.auction.gateway.aeron;

import com.example.auction.gateway.core.LotState;
import com.example.auction.gateway.core.LotUpdate;
import com.example.auction.gateway.core.ServerMessageListener;
import com.example.auction.protocol.sbe.BidAcceptedDecoder;
import com.example.auction.protocol.sbe.BidRejectedDecoder;
import com.example.auction.protocol.sbe.BooleanType;
import com.example.auction.protocol.sbe.LotClosedDecoder;
import com.example.auction.protocol.sbe.LotCreatedDecoder;
import com.example.auction.protocol.sbe.LotOpenedDecoder;
import com.example.auction.protocol.sbe.LotRejectReason;
import com.example.auction.protocol.sbe.LotRejectedDecoder;
import com.example.auction.protocol.sbe.LotSnapshotDecoder;
import com.example.auction.protocol.sbe.LotUpdatedDecoder;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Decodes SBE messages from the server and hands them to a {@link ServerMessageListener}.
 * Wrap in a {@code FragmentAssembler}: snapshots may span several fragments.
 */
public final class GatewayAdapter implements FragmentHandler
{
    private static final Logger LOG = LoggerFactory.getLogger(GatewayAdapter.class);

    private final ServerMessageListener listener;
    private final MessageHeaderDecoder header = new MessageHeaderDecoder();
    private final BidAcceptedDecoder bidAccepted = new BidAcceptedDecoder();
    private final BidRejectedDecoder bidRejected = new BidRejectedDecoder();
    private final LotSnapshotDecoder lotSnapshot = new LotSnapshotDecoder();
    private final LotUpdatedDecoder lotUpdated = new LotUpdatedDecoder();
    private final LotClosedDecoder lotClosed = new LotClosedDecoder();
    private final LotCreatedDecoder lotCreated = new LotCreatedDecoder();
    private final LotRejectedDecoder lotRejected = new LotRejectedDecoder();
    private final LotOpenedDecoder lotOpened = new LotOpenedDecoder();

    public GatewayAdapter(final ServerMessageListener listener)
    {
        this.listener = listener;
    }

    @Override
    public void onFragment(final DirectBuffer buffer, final int offset, final int length, final Header aeronHeader)
    {
        if (length < MessageHeaderDecoder.ENCODED_LENGTH)
        {
            LOG.warn("message too short: {} bytes", length);
            return;
        }
        header.wrap(buffer, offset);
        if (header.schemaId() != MessageHeaderDecoder.SCHEMA_ID)
        {
            LOG.warn("ignoring message from schema {}", header.schemaId());
            return;
        }
        switch (header.templateId())
        {
            case BidAcceptedDecoder.TEMPLATE_ID -> onBidAccepted(buffer, offset);
            case BidRejectedDecoder.TEMPLATE_ID -> onBidRejected(buffer, offset);
            case LotSnapshotDecoder.TEMPLATE_ID -> onSnapshot(buffer, offset);
            case LotUpdatedDecoder.TEMPLATE_ID -> onLotUpdated(buffer, offset);
            case LotClosedDecoder.TEMPLATE_ID -> onLotClosed(buffer, offset);
            case LotCreatedDecoder.TEMPLATE_ID -> onLotCreated(buffer, offset);
            case LotRejectedDecoder.TEMPLATE_ID -> onLotRejected(buffer, offset);
            case LotOpenedDecoder.TEMPLATE_ID -> onLotOpened(buffer, offset);
            default -> LOG.warn("ignoring unknown templateId {}", header.templateId());
        }
    }

    private void onBidAccepted(final DirectBuffer buffer, final int offset)
    {
        bidAccepted.wrapAndApplyHeader(buffer, offset, header);
        listener.onBidAccepted(
            bidAccepted.correlationId(), bidAccepted.lotId(), bidAccepted.amount(), bidAccepted.endsAtMs());
    }

    private void onBidRejected(final DirectBuffer buffer, final int offset)
    {
        bidRejected.wrapAndApplyHeader(buffer, offset, header);
        listener.onBidRejected(bidRejected.correlationId(), bidRejected.lotId(), bidRejected.reason().name(),
            bidRejected.minNextBid());
    }

    private void onSnapshot(final DirectBuffer buffer, final int offset)
    {
        lotSnapshot.wrapAndApplyHeader(buffer, offset, header);
        final long correlationId = lotSnapshot.correlationId();
        final long serverTimeMs = lotSnapshot.serverTimeMs();
        final List<LotState> lots = new ArrayList<>();
        for (final LotSnapshotDecoder.LotsDecoder lot : lotSnapshot.lots())
        {
            final int lotId = lot.lotId();
            final long startingPrice = lot.startingPrice();
            final long currentPrice = lot.currentPrice();
            final long minIncrement = lot.minIncrement();
            final long endsAtMs = lot.endsAtMs();
            final String status = lot.status().name();
            final int bidCount = lot.bidCount();
            final long minNextBid = bidCount == 0 ? startingPrice : currentPrice + minIncrement;
            // Var data must be read in full and in declaration order.
            final String name = lot.name();
            final String leaderId = lot.leaderId();
            final String leaderName = lot.leaderName();
            final String sellerId = lot.sellerId();
            final String sellerName = lot.sellerName();
            lots.add(new LotState(lotId, name, startingPrice, currentPrice, minIncrement, minNextBid, endsAtMs,
                status, bidCount, leaderId, leaderName, sellerId, sellerName));
        }
        listener.onSnapshot(correlationId, serverTimeMs, lots);
    }

    private void onLotUpdated(final DirectBuffer buffer, final int offset)
    {
        lotUpdated.wrapAndApplyHeader(buffer, offset, header);
        listener.onLotUpdated(new LotUpdate(
            lotUpdated.lotId(),
            lotUpdated.currentPrice(),
            lotUpdated.minNextBid(),
            lotUpdated.endsAtMs(),
            lotUpdated.bidCount(),
            lotUpdated.extended() == BooleanType.T,
            lotUpdated.leaderId(),
            lotUpdated.leaderName()));
    }

    private void onLotClosed(final DirectBuffer buffer, final int offset)
    {
        lotClosed.wrapAndApplyHeader(buffer, offset, header);
        final int lotId = lotClosed.lotId();
        final long winningAmount = lotClosed.winningAmount();
        listener.onLotClosed(lotId, winningAmount, lotClosed.winnerId(), lotClosed.winnerName());
    }

    private void onLotCreated(final DirectBuffer buffer, final int offset)
    {
        lotCreated.wrapAndApplyHeader(buffer, offset, header);
        listener.onLotCreated(lotCreated.correlationId(), lotCreated.lotId(), lotCreated.endsAtMs());
    }

    private void onLotRejected(final DirectBuffer buffer, final int offset)
    {
        lotRejected.wrapAndApplyHeader(buffer, offset, header);
        final LotRejectReason reason = lotRejected.reason();
        listener.onLotRejected(
            lotRejected.correlationId(), reason == LotRejectReason.NULL_VAL ? "UNKNOWN" : reason.name());
    }

    /**
     * A new lot has no bids: current price and next minimum are the starting price.
     */
    private void onLotOpened(final DirectBuffer buffer, final int offset)
    {
        lotOpened.wrapAndApplyHeader(buffer, offset, header);
        final int lotId = lotOpened.lotId();
        final long startingPrice = lotOpened.startingPrice();
        final long minIncrement = lotOpened.minIncrement();
        final long endsAtMs = lotOpened.endsAtMs();
        final String name = lotOpened.name();
        final String sellerId = lotOpened.sellerId();
        final String sellerName = lotOpened.sellerName();
        listener.onLotOpened(new LotState(lotId, name, startingPrice, startingPrice, minIncrement, startingPrice,
            endsAtMs, "OPEN", 0, "", "", sellerId, sellerName));
    }
}
