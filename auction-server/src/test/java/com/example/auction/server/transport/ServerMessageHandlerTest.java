package com.example.auction.server.transport;

import com.example.auction.protocol.sbe.BidAcceptedDecoder;
import com.example.auction.protocol.sbe.BidRejectedDecoder;
import com.example.auction.protocol.sbe.BooleanType;
import com.example.auction.protocol.sbe.ConnectRequestEncoder;
import com.example.auction.protocol.sbe.CreateLotRequestEncoder;
import com.example.auction.protocol.sbe.LotCreatedDecoder;
import com.example.auction.protocol.sbe.LotOpenedDecoder;
import com.example.auction.protocol.sbe.LotRejectReason;
import com.example.auction.protocol.sbe.LotRejectedDecoder;
import com.example.auction.protocol.sbe.LotClosedDecoder;
import com.example.auction.protocol.sbe.LotSnapshotDecoder;
import com.example.auction.protocol.sbe.LotStatus;
import com.example.auction.protocol.sbe.LotUpdatedDecoder;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import com.example.auction.protocol.sbe.MessageHeaderEncoder;
import com.example.auction.protocol.sbe.PlaceBidRequestEncoder;
import com.example.auction.protocol.sbe.RejectReason;
import com.example.auction.protocol.sbe.SnapshotRequestEncoder;
import com.example.auction.server.domain.AuctionBook;
import com.example.auction.server.domain.LotSpec;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.concurrent.CachedEpochClock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ServerMessageHandlerTest
{
    private static final long START = 1_000_000L;
    private static final long INCREMENT = 50_000L;

    private final CachedEpochClock clock = new CachedEpochClock();
    private final AuctionBook book = new AuctionBook(
        List.of(new LotSpec(1, "Đồng hồ cổ", START, INCREMENT, 300_000L),
            new LotSpec(2, "Tranh", 500_000L, 10_000L, 600_000L)),
        0L, 10_000L);
    private final List<String> connects = new ArrayList<>();
    private final ServerMessageHandler handler =
        new ServerMessageHandler(book, clock, (uri, stream) -> connects.add(uri + "#" + stream));
    private final CapturingSink sink = new CapturingSink();

    private final ExpandableArrayBuffer in = new ExpandableArrayBuffer(512);
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();

    @Test
    void connectRequestOpensReturnChannelWithGivenUriAndStream()
    {
        final ConnectRequestEncoder encoder = new ConnectRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder)
            .returnConnectStream(1001).returnConnectUri("aeron:udp?endpoint=localhost:2001");

        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());

        assertThat(connects).containsExactly("aeron:udp?endpoint=localhost:2001#1001");
    }

    @Test
    void responseCarriesRequestCorrelation()
    {
        handler.sink(sink);
        clock.update(1_000L);

        placeBid(777L, 1, START, "bid-A", "An");

        final BidAcceptedDecoder accepted = new BidAcceptedDecoder().wrapAndApplyHeader(
            sink.messages.getFirst(), 0, headerDecoder);
        assertThat(accepted.correlationId()).isEqualTo(777L);
    }

    @Test
    void acceptedBidSendsBidAcceptedThenLotUpdated()
    {
        handler.sink(sink);
        clock.update(1_000L);

        placeBid(1L, 1, START, "bid-A", "An");

        assertThat(sink.templateIds()).containsExactly(BidAcceptedDecoder.TEMPLATE_ID, LotUpdatedDecoder.TEMPLATE_ID);
        final BidAcceptedDecoder accepted = new BidAcceptedDecoder().wrapAndApplyHeader(
            sink.messages.getFirst(), 0, headerDecoder);
        assertThat(accepted.lotId()).isEqualTo(1);
        assertThat(accepted.amount()).isEqualTo(START);
        assertThat(accepted.endsAtMs()).isEqualTo(300_000L);
        final LotUpdatedDecoder updated = new LotUpdatedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(updated.lotId()).isEqualTo(1);
        assertThat(updated.currentPrice()).isEqualTo(START);
        assertThat(updated.minNextBid()).isEqualTo(START + INCREMENT);
        assertThat(updated.endsAtMs()).isEqualTo(300_000L);
        assertThat(updated.bidCount()).isEqualTo(1);
        assertThat(updated.extended()).isEqualTo(BooleanType.F);
        assertThat(updated.leaderId()).isEqualTo("bid-A");
        assertThat(updated.leaderName()).isEqualTo("An");
    }

    @Test
    void rejectedBidSendsOnlyBidRejected()
    {
        handler.sink(sink);
        clock.update(1_000L);

        placeBid(3L, 1, START - 1, "bid-A", "An");

        assertThat(sink.templateIds()).containsExactly(BidRejectedDecoder.TEMPLATE_ID);
        final BidRejectedDecoder rejected = new BidRejectedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(rejected.correlationId()).isEqualTo(3L);
        assertThat(rejected.lotId()).isEqualTo(1);
        assertThat(rejected.reason()).isEqualTo(RejectReason.BID_TOO_LOW);
        assertThat(rejected.minNextBid()).isEqualTo(START);
    }

    @Test
    void timerSendsLotClosedOnceWhenLotExpires()
    {
        handler.sink(sink);
        clock.update(1_000L);
        placeBid(1L, 1, START, "bid-A", "An");
        sink.messages.clear();

        clock.update(300_000L);
        handler.onTimer();
        handler.onTimer();

        assertThat(sink.templateIds()).containsExactly(LotClosedDecoder.TEMPLATE_ID);
        final LotClosedDecoder closed = new LotClosedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(closed.lotId()).isEqualTo(1);
        assertThat(closed.winningAmount()).isEqualTo(START);
        assertThat(closed.winnerId()).isEqualTo("bid-A");
        assertThat(closed.winnerName()).isEqualTo("An");
    }

    @Test
    void snapshotRequestRepliesWithAllLots()
    {
        handler.sink(sink);
        clock.update(4_242L);
        final SnapshotRequestEncoder encoder =
            new SnapshotRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder).correlationId(5L);

        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());

        final LotSnapshotDecoder snapshot = new LotSnapshotDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(snapshot.correlationId()).isEqualTo(5L);
        assertThat(snapshot.serverTimeMs()).isEqualTo(4_242L);
        final List<String> lots = new ArrayList<>();
        for (final LotSnapshotDecoder.LotsDecoder lot : snapshot.lots())
        {
            lots.add(lot.lotId() + "|" + lot.currentPrice() + "|" + lot.status() + "|" + lot.name() + "|" +
                lot.leaderId() + "|" + lot.leaderName() + "|" + lot.sellerId() + "|" + lot.sellerName());
        }
        assertThat(lots).containsExactly("1|1000000|OPEN|Đồng hồ cổ||||", "2|500000|OPEN|Tranh||||");
    }

    @Test
    void usesInjectedClockForBidTime()
    {
        handler.sink(sink);
        clock.update(295_000L);

        placeBid(1L, 1, START, "bid-A", "An");

        final LotUpdatedDecoder updated = new LotUpdatedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(updated.endsAtMs()).isEqualTo(305_000L);
        assertThat(updated.extended()).isEqualTo(BooleanType.T);
    }

    @Test
    void dropsResponsesWhenNoReturnChannel()
    {
        clock.update(1_000L);

        placeBid(1L, 1, START, "bid-A", "An");

        assertThat(book.snapshot().getFirst().leaderId()).isEqualTo("bid-A");
        assertThat(sink.messages).isEmpty();
    }

    @Test
    void ignoresUnknownTemplateAndHandlesNextMessage()
    {
        handler.sink(sink);
        headerEncoder.wrap(in, 0).blockLength(8).templateId(99).schemaId(MessageHeaderEncoder.SCHEMA_ID).version(0);
        in.putLong(MessageHeaderEncoder.ENCODED_LENGTH, 123L);
        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + 8);

        final SnapshotRequestEncoder encoder =
            new SnapshotRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder).correlationId(6L);
        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());

        assertThat(sink.templateIds()).containsExactly(LotSnapshotDecoder.TEMPLATE_ID);
    }

    @Test
    void ignoresMessageFromForeignSchema()
    {
        handler.sink(sink);
        clock.update(1_000L);
        final PlaceBidRequestEncoder encoder = new PlaceBidRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder)
            .correlationId(1L).lotId(1).amount(START).bidderId("bid-A").bidderName("An");
        headerEncoder.wrap(in, 0).schemaId(42);

        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());

        assertThat(sink.messages).isEmpty();
        assertThat(book.snapshot().getFirst().bidCount()).isZero();
    }

    @Test
    void createLotSendsLotCreatedThenLotOpened()
    {
        handler.sink(sink);
        clock.update(7_000L);

        createLot(55L, "Bình gốm Chu Đậu", 200_000L, 20_000L, 60_000L, "s1", "Ánh");

        assertThat(sink.templateIds()).containsExactly(LotCreatedDecoder.TEMPLATE_ID, LotOpenedDecoder.TEMPLATE_ID);
        final LotCreatedDecoder created = new LotCreatedDecoder().wrapAndApplyHeader(
            sink.messages.getFirst(), 0, headerDecoder);
        assertThat(created.correlationId()).isEqualTo(55L);
        assertThat(created.lotId()).isEqualTo(3);
        assertThat(created.endsAtMs()).isEqualTo(67_000L);
        final LotOpenedDecoder opened = new LotOpenedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(opened.lotId()).isEqualTo(3);
        assertThat(opened.startingPrice()).isEqualTo(200_000L);
        assertThat(opened.minIncrement()).isEqualTo(20_000L);
        assertThat(opened.endsAtMs()).isEqualTo(67_000L);
        assertThat(opened.name()).isEqualTo("Bình gốm Chu Đậu");
        assertThat(opened.sellerId()).isEqualTo("s1");
        assertThat(opened.sellerName()).isEqualTo("Ánh");
    }

    @Test
    void rejectedCreateSendsOnlyLotRejected()
    {
        handler.sink(sink);
        clock.update(7_000L);

        createLot(56L, "Bình", 0L, 20_000L, 60_000L, "s1", "Ánh");

        assertThat(sink.templateIds()).containsExactly(LotRejectedDecoder.TEMPLATE_ID);
        final LotRejectedDecoder rejected = new LotRejectedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(rejected.correlationId()).isEqualTo(56L);
        assertThat(rejected.reason()).isEqualTo(LotRejectReason.INVALID_LOT);
        assertThat(book.snapshot()).hasSize(2);
    }

    @Test
    void snapshotIncludesCreatedLotWithSeller()
    {
        handler.sink(sink);
        clock.update(7_000L);
        createLot(57L, "Bình", 200_000L, 20_000L, 60_000L, "s1", "Ánh");
        final SnapshotRequestEncoder encoder =
            new SnapshotRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder).correlationId(58L);

        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());

        final LotSnapshotDecoder snapshot = new LotSnapshotDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        final List<String> lots = new ArrayList<>();
        for (final LotSnapshotDecoder.LotsDecoder lot : snapshot.lots())
        {
            lots.add(lot.lotId() + "|" + lot.name() + "|" + lot.endsAtMs() + "|" + lot.leaderId() + "|" +
                lot.leaderName() + "|" + lot.sellerId() + "|" + lot.sellerName());
        }
        assertThat(lots).containsExactly(
            "1|Đồng hồ cổ|300000||||", "2|Tranh|600000||||", "3|Bình|67000|||s1|Ánh");
    }

    @Test
    void ownLotBidIsRejectedWithOwnLotReason()
    {
        handler.sink(sink);
        clock.update(7_000L);
        createLot(59L, "Bình", 200_000L, 20_000L, 60_000L, "s1", "Ánh");
        sink.messages.clear();

        placeBid(60L, 3, 200_000L, "s1", "Ánh");

        assertThat(sink.templateIds()).containsExactly(BidRejectedDecoder.TEMPLATE_ID);
        final BidRejectedDecoder rejected = new BidRejectedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(rejected.correlationId()).isEqualTo(60L);
        assertThat(rejected.reason()).isEqualTo(RejectReason.OWN_LOT);
        assertThat(rejected.minNextBid()).isEqualTo(200_000L);
    }

    @Test
    void createdLotClosesOnceViaTimer()
    {
        handler.sink(sink);
        clock.update(7_000L);
        createLot(61L, "Bình", 200_000L, 20_000L, 10_000L, "s1", "Ánh");
        sink.messages.clear();

        clock.update(17_000L);
        handler.onTimer();
        handler.onTimer();

        assertThat(sink.templateIds()).containsExactly(LotClosedDecoder.TEMPLATE_ID);
        final LotClosedDecoder closed = new LotClosedDecoder().wrapAndApplyHeader(sink.last(), 0, headerDecoder);
        assertThat(closed.lotId()).isEqualTo(3);
        assertThat(closed.winnerId()).isEmpty();
    }

    private void createLot(
        final long correlation, final String name, final long startingPrice, final long minIncrement,
        final long durationMs, final String sellerId, final String sellerName)
    {
        final CreateLotRequestEncoder encoder = new CreateLotRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder)
            .correlationId(correlation).startingPrice(startingPrice).minIncrement(minIncrement).durationMs(durationMs)
            .sellerId(sellerId).sellerName(sellerName).name(name);
        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());
    }

    private void placeBid(final long correlation, final int lotId, final long amount, final String id, final String name)
    {
        final PlaceBidRequestEncoder encoder = new PlaceBidRequestEncoder().wrapAndApplyHeader(in, 0, headerEncoder)
            .correlationId(correlation).lotId(lotId).amount(amount).bidderId(id).bidderName(name);
        handler.onMessage(in, 0, MessageHeaderEncoder.ENCODED_LENGTH + encoder.encodedLength());
    }
}
