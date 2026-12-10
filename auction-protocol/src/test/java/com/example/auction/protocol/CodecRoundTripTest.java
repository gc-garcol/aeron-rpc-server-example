package com.example.auction.protocol;

import com.example.auction.protocol.sbe.BidAcceptedDecoder;
import com.example.auction.protocol.sbe.BidAcceptedEncoder;
import com.example.auction.protocol.sbe.BidRejectedDecoder;
import com.example.auction.protocol.sbe.BidRejectedEncoder;
import com.example.auction.protocol.sbe.BooleanType;
import com.example.auction.protocol.sbe.ConnectRequestDecoder;
import com.example.auction.protocol.sbe.ConnectRequestEncoder;
import com.example.auction.protocol.sbe.CreateLotRequestDecoder;
import com.example.auction.protocol.sbe.CreateLotRequestEncoder;
import com.example.auction.protocol.sbe.LotCreatedDecoder;
import com.example.auction.protocol.sbe.LotCreatedEncoder;
import com.example.auction.protocol.sbe.LotOpenedDecoder;
import com.example.auction.protocol.sbe.LotOpenedEncoder;
import com.example.auction.protocol.sbe.LotRejectReason;
import com.example.auction.protocol.sbe.LotRejectedDecoder;
import com.example.auction.protocol.sbe.LotRejectedEncoder;
import com.example.auction.protocol.sbe.LotClosedDecoder;
import com.example.auction.protocol.sbe.LotClosedEncoder;
import com.example.auction.protocol.sbe.LotSnapshotDecoder;
import com.example.auction.protocol.sbe.LotSnapshotEncoder;
import com.example.auction.protocol.sbe.LotStatus;
import com.example.auction.protocol.sbe.LotUpdatedDecoder;
import com.example.auction.protocol.sbe.LotUpdatedEncoder;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import com.example.auction.protocol.sbe.MessageHeaderEncoder;
import com.example.auction.protocol.sbe.PlaceBidRequestDecoder;
import com.example.auction.protocol.sbe.PlaceBidRequestEncoder;
import com.example.auction.protocol.sbe.RejectReason;
import com.example.auction.protocol.sbe.SnapshotRequestDecoder;
import com.example.auction.protocol.sbe.SnapshotRequestEncoder;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

class CodecRoundTripTest
{
    private final MutableDirectBuffer buffer = new ExpandableArrayBuffer(1024);
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();

    @Test
    void roundTripsConnectRequest()
    {
        new ConnectRequestEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .returnConnectStream(1001)
            .returnConnectUri("aeron:udp?endpoint=localhost:2001");

        final ConnectRequestDecoder decoder = new ConnectRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);

        assertThat(headerDecoder.templateId()).isEqualTo(ConnectRequestDecoder.TEMPLATE_ID);
        assertThat(decoder.returnConnectStream()).isEqualTo(1001);
        assertThat(decoder.returnConnectUri()).isEqualTo("aeron:udp?endpoint=localhost:2001");
    }

    @Test
    void roundTripsPlaceBidWithVietnameseName()
    {
        encodePlaceBid(42L, 7, 1_200_000L, "bidder-A", "Nguyễn Văn Ấn 🎯");

        final PlaceBidRequestDecoder decoder = new PlaceBidRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);

        assertThat(headerDecoder.templateId()).isEqualTo(PlaceBidRequestDecoder.TEMPLATE_ID);
        assertThat(decoder.correlationId()).isEqualTo(42L);
        assertThat(decoder.lotId()).isEqualTo(7);
        assertThat(decoder.amount()).isEqualTo(1_200_000L);
        assertThat(decoder.bidderId()).isEqualTo("bidder-A");
        assertThat(decoder.bidderName()).isEqualTo("Nguyễn Văn Ấn 🎯");
    }

    @Test
    void roundTripsBidResponses()
    {
        new BidAcceptedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(1L).lotId(2).amount(3_000_000L).endsAtMs(1_700_000_000_000L);
        final BidAcceptedDecoder accepted = new BidAcceptedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(BidAcceptedDecoder.TEMPLATE_ID);
        assertThat(accepted.correlationId()).isEqualTo(1L);
        assertThat(accepted.lotId()).isEqualTo(2);
        assertThat(accepted.amount()).isEqualTo(3_000_000L);
        assertThat(accepted.endsAtMs()).isEqualTo(1_700_000_000_000L);

        new BidRejectedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(9L).lotId(2).reason(RejectReason.BID_TOO_LOW).minNextBid(1_050_000L);
        final BidRejectedDecoder rejected = new BidRejectedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(BidRejectedDecoder.TEMPLATE_ID);
        assertThat(rejected.correlationId()).isEqualTo(9L);
        assertThat(rejected.lotId()).isEqualTo(2);
        assertThat(rejected.reason()).isEqualTo(RejectReason.BID_TOO_LOW);
        assertThat(rejected.minNextBid()).isEqualTo(1_050_000L);
    }

    @Test
    void roundTripsSnapshotWithLotGroup()
    {
        final LotSnapshotEncoder encoder = new LotSnapshotEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(5L).serverTimeMs(123L);
        final LotSnapshotEncoder.LotsEncoder lots = encoder.lotsCount(3);
        for (int i = 1; i <= 3; i++)
        {
            lots.next()
                .lotId(i).startingPrice(i * 100L).currentPrice(i * 200L).minIncrement(10L)
                .endsAtMs(1_000L * i).status(i == 3 ? LotStatus.CLOSED : LotStatus.OPEN).bidCount(i - 1)
                .name("Lô số " + i)
                .leaderId(i == 1 ? "" : "bidder-" + i)
                .leaderName(i == 1 ? "" : "Người " + i);
        }

        final LotSnapshotDecoder decoder = new LotSnapshotDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);

        assertThat(decoder.correlationId()).isEqualTo(5L);
        assertThat(decoder.serverTimeMs()).isEqualTo(123L);
        final List<String> decoded = new ArrayList<>();
        for (final LotSnapshotDecoder.LotsDecoder lot : decoder.lots())
        {
            decoded.add(lot.lotId() + "," + lot.startingPrice() + "," + lot.currentPrice() + "," + lot.minIncrement() +
                "," + lot.endsAtMs() + "," + lot.status() + "," + lot.bidCount() + "," + lot.name() + "," +
                lot.leaderId() + "," + lot.leaderName());
        }
        assertThat(decoded).containsExactly(
            "1,100,200,10,1000,OPEN,0,Lô số 1,,",
            "2,200,400,10,2000,OPEN,1,Lô số 2,bidder-2,Người 2",
            "3,300,600,10,3000,CLOSED,2,Lô số 3,bidder-3,Người 3");
    }

    @Test
    void roundTripsEventsAndSnapshotRequest()
    {
        new SnapshotRequestEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder).correlationId(77L);
        final SnapshotRequestDecoder snapshotRequest =
            new SnapshotRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(SnapshotRequestDecoder.TEMPLATE_ID);
        assertThat(snapshotRequest.correlationId()).isEqualTo(77L);

        new LotUpdatedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .lotId(1).currentPrice(1_050_000L).minNextBid(1_100_000L).endsAtMs(305_000L).bidCount(2)
            .extended(BooleanType.T).leaderId("bidder-B").leaderName("Bình");
        final LotUpdatedDecoder updated = new LotUpdatedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(LotUpdatedDecoder.TEMPLATE_ID);
        assertThat(updated.lotId()).isEqualTo(1);
        assertThat(updated.currentPrice()).isEqualTo(1_050_000L);
        assertThat(updated.minNextBid()).isEqualTo(1_100_000L);
        assertThat(updated.endsAtMs()).isEqualTo(305_000L);
        assertThat(updated.bidCount()).isEqualTo(2);
        assertThat(updated.extended()).isEqualTo(BooleanType.T);
        assertThat(updated.leaderId()).isEqualTo("bidder-B");
        assertThat(updated.leaderName()).isEqualTo("Bình");

        new LotClosedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .lotId(3).winningAmount(0L).winnerId("").winnerName("");
        final LotClosedDecoder closed = new LotClosedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(LotClosedDecoder.TEMPLATE_ID);
        assertThat(closed.lotId()).isEqualTo(3);
        assertThat(closed.winningAmount()).isZero();
        assertThat(closed.winnerId()).isEmpty();
        assertThat(closed.winnerName()).isEmpty();
    }

    @Test
    void roundTripsCreateLotMessagesWithVietnameseText()
    {
        new CreateLotRequestEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(11L).startingPrice(1_000_000L).minIncrement(50_000L).durationMs(300_000L)
            .sellerId("seller-1").sellerName("Trần Thị Ánh 🎨").name("Đồng hồ cổ ⏰");
        final CreateLotRequestDecoder request =
            new CreateLotRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(CreateLotRequestDecoder.TEMPLATE_ID);
        assertThat(request.correlationId()).isEqualTo(11L);
        assertThat(request.startingPrice()).isEqualTo(1_000_000L);
        assertThat(request.minIncrement()).isEqualTo(50_000L);
        assertThat(request.durationMs()).isEqualTo(300_000L);
        assertThat(request.sellerId()).isEqualTo("seller-1");
        assertThat(request.sellerName()).isEqualTo("Trần Thị Ánh 🎨");
        assertThat(request.name()).isEqualTo("Đồng hồ cổ ⏰");

        new LotCreatedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(11L).lotId(4).endsAtMs(1_700_000_300_000L);
        final LotCreatedDecoder created = new LotCreatedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(LotCreatedDecoder.TEMPLATE_ID);
        assertThat(created.correlationId()).isEqualTo(11L);
        assertThat(created.lotId()).isEqualTo(4);
        assertThat(created.endsAtMs()).isEqualTo(1_700_000_300_000L);

        new LotRejectedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(12L).reason(LotRejectReason.TOO_MANY_LOTS);
        final LotRejectedDecoder rejected = new LotRejectedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(LotRejectedDecoder.TEMPLATE_ID);
        assertThat(rejected.correlationId()).isEqualTo(12L);
        assertThat(rejected.reason()).isEqualTo(LotRejectReason.TOO_MANY_LOTS);

        new LotOpenedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .lotId(4).startingPrice(1_000_000L).minIncrement(50_000L).endsAtMs(1_700_000_300_000L)
            .name("Đồng hồ cổ ⏰").sellerId("seller-1").sellerName("Trần Thị Ánh 🎨");
        final LotOpenedDecoder opened = new LotOpenedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(headerDecoder.templateId()).isEqualTo(LotOpenedDecoder.TEMPLATE_ID);
        assertThat(opened.lotId()).isEqualTo(4);
        assertThat(opened.startingPrice()).isEqualTo(1_000_000L);
        assertThat(opened.minIncrement()).isEqualTo(50_000L);
        assertThat(opened.endsAtMs()).isEqualTo(1_700_000_300_000L);
        assertThat(opened.name()).isEqualTo("Đồng hồ cổ ⏰");
        assertThat(opened.sellerId()).isEqualTo("seller-1");
        assertThat(opened.sellerName()).isEqualTo("Trần Thị Ánh 🎨");
    }

    @Test
    void roundTripsOwnLotReasonAndSnapshotSeller()
    {
        new BidRejectedEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(3L).lotId(4).reason(RejectReason.OWN_LOT).minNextBid(1_000_000L);
        final BidRejectedDecoder rejected = new BidRejectedDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
        assertThat(rejected.reason()).isEqualTo(RejectReason.OWN_LOT);

        final LotSnapshotEncoder.LotsEncoder lots = new LotSnapshotEncoder()
            .wrapAndApplyHeader(buffer, 0, headerEncoder).correlationId(5L).serverTimeMs(1L).lotsCount(2);
        lots.next().lotId(1).startingPrice(100L).currentPrice(100L).minIncrement(10L).endsAtMs(1_000L)
            .status(LotStatus.OPEN).bidCount(0).name("Lô 1").leaderId("").leaderName("").sellerId("").sellerName("");
        lots.next().lotId(2).startingPrice(200L).currentPrice(200L).minIncrement(10L).endsAtMs(2_000L)
            .status(LotStatus.OPEN).bidCount(0).name("Lô 2").leaderId("").leaderName("")
            .sellerId("seller-1").sellerName("Ánh");

        final List<String> sellers = new ArrayList<>();
        for (final LotSnapshotDecoder.LotsDecoder lot :
            new LotSnapshotDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder).lots())
        {
            sellers.add(lot.lotId() + ":" + lot.name() + ":" + lot.leaderId() + ":" + lot.leaderName() + ":" +
                lot.sellerId() + ":" + lot.sellerName());
        }
        assertThat(sellers).containsExactly("1:Lô 1::::", "2:Lô 2:::seller-1:Ánh");
    }

    @Test
    void preservesInt64AmountsAtBoundaries()
    {
        for (final long amount : new long[] {1L, Long.MAX_VALUE})
        {
            encodePlaceBid(1L, 1, amount, "b", "n");
            final PlaceBidRequestDecoder decoder =
                new PlaceBidRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);
            assertThat(decoder.amount()).isEqualTo(amount);
        }
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void roundTripsRandomPlaceBids(final long seed)
    {
        final Random random = new Random(seed);
        final long correlation = random.nextLong();
        final int lotId = random.nextInt();
        final long amount = random.nextLong();
        final String bidderId = "id-" + Long.toHexString(random.nextLong());
        final String name = randomUnicode(random, 1 + random.nextInt(32));

        encodePlaceBid(correlation, lotId, amount, bidderId, name);
        final PlaceBidRequestDecoder decoder = new PlaceBidRequestDecoder().wrapAndApplyHeader(buffer, 0, headerDecoder);

        assertThat(decoder.correlationId()).isEqualTo(correlation);
        assertThat(decoder.lotId()).isEqualTo(lotId);
        assertThat(decoder.amount()).isEqualTo(amount);
        assertThat(decoder.bidderId()).isEqualTo(bidderId);
        assertThat(decoder.bidderName()).isEqualTo(name);
    }

    static LongStream seeds()
    {
        return LongStream.range(0, 50);
    }

    private void encodePlaceBid(
        final long correlation, final int lotId, final long amount, final String bidderId, final String name)
    {
        new PlaceBidRequestEncoder().wrapAndApplyHeader(buffer, 0, headerEncoder)
            .correlationId(correlation).lotId(lotId).amount(amount).bidderId(bidderId).bidderName(name);
    }

    private static String randomUnicode(final Random random, final int codePoints)
    {
        final int[] pool = "aăâbcdđeêghiklmnoôơpqrstuưvxyÀÁẢÃẠẰẮẲẴẶẦẤẨẪẬỀẾỂỄỆ 🎯😀🔥".codePoints().toArray();
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < codePoints; i++)
        {
            sb.appendCodePoint(pool[random.nextInt(pool.length)]);
        }
        return sb.toString();
    }
}
