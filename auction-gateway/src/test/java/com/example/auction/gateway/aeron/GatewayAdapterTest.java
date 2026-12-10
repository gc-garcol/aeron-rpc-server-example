package com.example.auction.gateway.aeron;

import com.example.auction.gateway.core.LotState;
import com.example.auction.gateway.core.LotUpdate;
import com.example.auction.gateway.core.ServerMessageListener;
import com.example.auction.protocol.sbe.BidAcceptedEncoder;
import com.example.auction.protocol.sbe.BidRejectedEncoder;
import com.example.auction.protocol.sbe.BooleanType;
import com.example.auction.protocol.sbe.LotClosedEncoder;
import com.example.auction.protocol.sbe.LotSnapshotEncoder;
import com.example.auction.protocol.sbe.LotStatus;
import com.example.auction.protocol.sbe.LotUpdatedEncoder;
import com.example.auction.protocol.sbe.MessageHeaderEncoder;
import com.example.auction.protocol.sbe.RejectReason;
import org.agrona.ExpandableArrayBuffer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayAdapterTest
{
    private final List<Object> calls = new ArrayList<>();
    private final GatewayAdapter adapter = new GatewayAdapter(new RecordingListener());
    private final ExpandableArrayBuffer buffer = new ExpandableArrayBuffer(1024);
    private final MessageHeaderEncoder header = new MessageHeaderEncoder();

    @Test
    void decodesEveryServerMessageToListener()
    {
        deliver(new BidAcceptedEncoder().wrapAndApplyHeader(buffer, 0, header)
            .correlationId(1L).lotId(2).amount(300L).endsAtMs(400L).encodedLength());
        deliver(new BidRejectedEncoder().wrapAndApplyHeader(buffer, 0, header)
            .correlationId(5L).lotId(2).reason(RejectReason.ALREADY_LEADING).minNextBid(350L).encodedLength());
        final LotSnapshotEncoder snapshot = new LotSnapshotEncoder().wrapAndApplyHeader(buffer, 0, header)
            .correlationId(6L).serverTimeMs(999L);
        snapshot.lotsCount(2)
            .next().lotId(1).startingPrice(100L).currentPrice(100L).minIncrement(10L).endsAtMs(1000L)
            .status(LotStatus.OPEN).bidCount(0).name("Lô 1").leaderId("").leaderName("")
            .sellerId("").sellerName("")
            .next().lotId(2).startingPrice(200L).currentPrice(300L).minIncrement(50L).endsAtMs(2000L)
            .status(LotStatus.CLOSED).bidCount(2).name("Lô 2").leaderId("bid-A").leaderName("An")
            .sellerId("").sellerName("");
        deliver(snapshot.encodedLength());
        deliver(new LotUpdatedEncoder().wrapAndApplyHeader(buffer, 0, header)
            .lotId(2).currentPrice(300L).minNextBid(350L).endsAtMs(410L).bidCount(2).extended(BooleanType.T)
            .leaderId("bid-A").leaderName("An").encodedLength());
        deliver(new LotClosedEncoder().wrapAndApplyHeader(buffer, 0, header)
            .lotId(2).winningAmount(300L).winnerId("bid-A").winnerName("An").encodedLength());

        assertThat(calls).containsExactly(
            "accepted 1 2 300 400",
            "rejected 5 2 ALREADY_LEADING 350",
            List.of(6L, 999L, List.of(
                new LotState(1, "Lô 1", 100L, 100L, 10L, 100L, 1000L, "OPEN", 0, "", ""),
                new LotState(2, "Lô 2", 200L, 300L, 50L, 350L, 2000L, "CLOSED", 2, "bid-A", "An"))),
            new LotUpdate(2, 300L, 350L, 410L, 2, true, "bid-A", "An"),
            "closed 2 300 bid-A An");
    }

    @Test
    void ignoresUnknownTemplateAndDeliversNextMessage()
    {
        header.wrap(buffer, 0).blockLength(8).templateId(99).schemaId(MessageHeaderEncoder.SCHEMA_ID).version(0);
        adapter.onFragment(buffer, 0, MessageHeaderEncoder.ENCODED_LENGTH + 8, null);

        deliver(new BidAcceptedEncoder().wrapAndApplyHeader(buffer, 0, header)
            .correlationId(1L).lotId(2).amount(300L).endsAtMs(400L).encodedLength());

        assertThat(calls).containsExactly("accepted 1 2 300 400");
    }

    private void deliver(final int bodyLength)
    {
        adapter.onFragment(buffer, 0, MessageHeaderEncoder.ENCODED_LENGTH + bodyLength, null);
    }

    private final class RecordingListener implements ServerMessageListener
    {
        @Override
        public void onBidAccepted(final long correlationId, final int lotId, final long amount, final long endsAtMs)
        {
            calls.add("accepted " + correlationId + " " + lotId + " " + amount + " " + endsAtMs);
        }

        @Override
        public void onBidRejected(final long correlationId, final int lotId, final String reason, final long minNextBid)
        {
            calls.add("rejected " + correlationId + " " + lotId + " " + reason + " " + minNextBid);
        }

        @Override
        public void onSnapshot(final long correlationId, final long serverTimeMs, final List<LotState> lots)
        {
            calls.add(List.of(correlationId, serverTimeMs, lots));
        }

        @Override
        public void onLotUpdated(final LotUpdate update)
        {
            calls.add(update);
        }

        @Override
        public void onLotClosed(final int lotId, final long winningAmount, final String winnerId,
            final String winnerName)
        {
            calls.add("closed " + lotId + " " + winningAmount + " " + winnerId + " " + winnerName);
        }
    }
}
