package com.example.auction.server.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class AuctionBookTest
{
    private static final long START = 1_000_000L;
    private static final long INCREMENT = 50_000L;
    private static final long DURATION = 300_000L;
    private static final long WINDOW = 10_000L;

    private final AuctionBook book = new AuctionBook(
        List.of(new LotSpec(1, "Đồng hồ cổ", START, INCREMENT, DURATION),
            new LotSpec(2, "Tranh sơn dầu", 500_000L, 10_000L, 600_000L)),
        0L, WINDOW);

    @Test
    void startsAllLotsOpenAtStartingPriceWithoutLeader()
    {
        assertThat(book.snapshot()).containsExactly(
            new LotView(1, "Đồng hồ cổ", START, START, INCREMENT, DURATION, LotStatus.OPEN, 0, "", ""),
            new LotView(2, "Tranh sơn dầu", 500_000L, 500_000L, 10_000L, 600_000L, LotStatus.OPEN, 0, "", ""));
    }

    @Test
    void acceptsFirstBidEqualToStartingPrice()
    {
        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START, 1_000L);

        assertThat(outcome).isInstanceOf(BidOutcome.Accepted.class);
        final LotView lot = ((BidOutcome.Accepted)outcome).lot();
        assertThat(lot.currentPrice()).isEqualTo(START);
        assertThat(lot.leaderId()).isEqualTo("bid-A");
        assertThat(lot.leaderName()).isEqualTo("An");
        assertThat(lot.bidCount()).isEqualTo(1);
    }

    @Test
    void acceptsBidEqualToCurrentPlusIncrement()
    {
        book.placeBid(1, "bid-A", "An", START, 1_000L);

        final BidOutcome outcome = book.placeBid(1, "bid-B", "Bình", START + INCREMENT, 2_000L);

        assertThat(outcome).isInstanceOf(BidOutcome.Accepted.class);
        final LotView lot = ((BidOutcome.Accepted)outcome).lot();
        assertThat(lot.currentPrice()).isEqualTo(START + INCREMENT);
        assertThat(lot.leaderId()).isEqualTo("bid-B");
        assertThat(lot.bidCount()).isEqualTo(2);
    }

    @Test
    void rejectsFirstBidBelowStartingPrice()
    {
        final List<LotView> before = book.snapshot();

        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START - 1, 1_000L);

        assertThat(outcome).isEqualTo(new BidOutcome.Rejected(1, RejectReason.BID_TOO_LOW, START));
        assertThat(book.snapshot()).isEqualTo(before);
    }

    @Test
    void rejectsBidOneBelowMinimumIncrement()
    {
        book.placeBid(1, "bid-A", "An", START, 1_000L);

        final BidOutcome outcome = book.placeBid(1, "bid-B", "Bình", START + INCREMENT - 1, 2_000L);

        assertThat(outcome).isEqualTo(new BidOutcome.Rejected(1, RejectReason.BID_TOO_LOW, START + INCREMENT));
    }

    @Test
    void rejectsUnknownLot()
    {
        final BidOutcome outcome = book.placeBid(999, "bid-A", "An", START, 1_000L);

        assertThat(outcome).isEqualTo(new BidOutcome.Rejected(999, RejectReason.UNKNOWN_LOT, 0L));
    }

    @Test
    void rejectsBidOnClosedLot()
    {
        book.closeExpired(DURATION);

        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START, DURATION + 1);

        assertThat(outcome).isInstanceOf(BidOutcome.Rejected.class);
        assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.LOT_CLOSED);
    }

    @Test
    void rejectsBidAtEndTimeEvenBeforeTimerCloses()
    {
        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START, DURATION);

        assertThat(outcome).isInstanceOf(BidOutcome.Rejected.class);
        assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.LOT_CLOSED);
        assertThat(book.snapshot().getFirst().bidCount()).isZero();
    }

    @Test
    void rejectsBidFromCurrentLeader()
    {
        book.placeBid(1, "bid-A", "An", START, 1_000L);
        final List<LotView> before = book.snapshot();

        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START * 2, 2_000L);

        assertThat(outcome).isEqualTo(
            new BidOutcome.Rejected(1, RejectReason.ALREADY_LEADING, START + INCREMENT));
        assertThat(book.snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L, Long.MIN_VALUE})
    void rejectsNonPositiveAmount(final long amount)
    {
        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", amount, 1_000L);

        assertThat(outcome).isInstanceOf(BidOutcome.Rejected.class);
        assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.INVALID_AMOUNT);
    }

    @Test
    void invalidAmountTakesPrecedenceOverUnknownLot()
    {
        final BidOutcome outcome = book.placeBid(999, "bid-A", "An", 0L, 1_000L);

        assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.INVALID_AMOUNT);
    }

    @Test
    void firstOfTwoEqualBidsWins()
    {
        final BidOutcome first = book.placeBid(1, "bid-A", "An", START, 1_000L);
        final BidOutcome second = book.placeBid(1, "bid-B", "Bình", START, 1_000L);

        assertThat(first).isInstanceOf(BidOutcome.Accepted.class);
        assertThat(second).isEqualTo(new BidOutcome.Rejected(1, RejectReason.BID_TOO_LOW, START + INCREMENT));
        assertThat(book.snapshot().getFirst().leaderId()).isEqualTo("bid-A");
    }

    @Test
    void snapshotReflectsCurrentStateOfEveryLot()
    {
        book.placeBid(2, "bid-A", "An", 500_000L, 1_000L);
        book.closeExpired(DURATION);

        assertThat(book.snapshot()).containsExactly(
            new LotView(1, "Đồng hồ cổ", START, START, INCREMENT, DURATION, LotStatus.CLOSED, 0, "", ""),
            new LotView(2, "Tranh sơn dầu", 500_000L, 500_000L, 10_000L, 600_000L, LotStatus.OPEN, 1, "bid-A", "An"));
    }

    @Test
    void extendsEndWhenBidLandsInsideAntiSnipingWindow()
    {
        final BidOutcome outcome = book.placeBid(1, "bid-A", "An", START, 295_000L);

        final BidOutcome.Accepted accepted = (BidOutcome.Accepted)outcome;
        assertThat(accepted.extended()).isTrue();
        assertThat(accepted.lot().endsAtMs()).isEqualTo(305_000L);
        assertThat(book.snapshot().getFirst().endsAtMs()).isEqualTo(305_000L);
    }

    @Test
    void extendsAtExactWindowBoundary()
    {
        final BidOutcome.Accepted accepted = (BidOutcome.Accepted)book.placeBid(1, "bid-A", "An", START, 290_000L);

        assertThat(accepted.extended()).isTrue();
        assertThat(accepted.lot().endsAtMs()).isEqualTo(300_000L);
    }

    @Test
    void doesNotExtendOutsideWindow()
    {
        final BidOutcome.Accepted accepted = (BidOutcome.Accepted)book.placeBid(1, "bid-A", "An", START, 289_999L);

        assertThat(accepted.extended()).isFalse();
        assertThat(accepted.lot().endsAtMs()).isEqualTo(DURATION);
    }

    @Test
    void rejectedBidNeverExtends()
    {
        book.placeBid(1, "bid-A", "An", START - 1, 295_000L);

        assertThat(book.snapshot().getFirst().endsAtMs()).isEqualTo(DURATION);
    }

    @Test
    void closesExpiredLotWithWinner()
    {
        book.placeBid(1, "bid-A", "An", START, 1_000L);
        book.placeBid(1, "bid-B", "Bình", START + INCREMENT, 2_000L);

        final List<LotView> closed = book.closeExpired(DURATION);

        assertThat(closed).hasSize(1);
        assertThat(closed.getFirst().lotId()).isEqualTo(1);
        assertThat(closed.getFirst().status()).isEqualTo(LotStatus.CLOSED);
        assertThat(closed.getFirst().leaderId()).isEqualTo("bid-B");
        assertThat(closed.getFirst().leaderName()).isEqualTo("Bình");
        assertThat(closed.getFirst().currentPrice()).isEqualTo(START + INCREMENT);
    }

    @Test
    void closesLotWithoutBidsWithNoWinner()
    {
        final List<LotView> closed = book.closeExpired(DURATION);

        assertThat(closed).singleElement().satisfies(lot -> {
            assertThat(lot.status()).isEqualTo(LotStatus.CLOSED);
            assertThat(lot.hasLeader()).isFalse();
            assertThat(lot.leaderId()).isEmpty();
        });
    }

    @Test
    void doesNotCloseBeforeEndTime()
    {
        assertThat(book.closeExpired(DURATION - 1)).isEmpty();
        assertThat(book.snapshot().getFirst().status()).isEqualTo(LotStatus.OPEN);
    }

    @Test
    void closesEachLotOnlyOnce()
    {
        book.closeExpired(DURATION);

        assertThat(book.closeExpired(DURATION + 1)).isEmpty();
        assertThat(book.closeExpired(599_999L)).isEmpty();
    }

    @Test
    void createdLotIsOpenAtStartingPriceAndEndsAfterDuration()
    {
        final long now = 42_000L;

        final CreateOutcome outcome = book.createLot("Đồng hồ", 1_000_000L, 50_000L, 300_000L, "s1", "An", now);

        assertThat(outcome).isInstanceOf(CreateOutcome.Created.class);
        final LotView lot = ((CreateOutcome.Created)outcome).lot();
        assertThat(lot.name()).isEqualTo("Đồng hồ");
        assertThat(lot.status()).isEqualTo(LotStatus.OPEN);
        assertThat(lot.startingPrice()).isEqualTo(1_000_000L);
        assertThat(lot.currentPrice()).isEqualTo(1_000_000L);
        assertThat(lot.minIncrement()).isEqualTo(50_000L);
        assertThat(lot.minNextBid()).isEqualTo(1_000_000L);
        assertThat(lot.hasLeader()).isFalse();
        assertThat(lot.leaderId()).isEmpty();
        assertThat(lot.bidCount()).isZero();
        assertThat(lot.endsAtMs()).isEqualTo(now + 300_000L);
        assertThat(lot.sellerId()).isEqualTo("s1");
        assertThat(lot.sellerName()).isEqualTo("An");
        assertThat(book.snapshot()).contains(lot);
    }

    @Test
    void createdLotIdIsAboveEveryConfiguredId()
    {
        final AuctionBook configured = new AuctionBook(
            List.of(new LotSpec(7, "Bảy", START, INCREMENT, DURATION), new LotSpec(3, "Ba", START, INCREMENT, DURATION)),
            0L, WINDOW);

        final CreateOutcome first = configured.createLot("Mới 1", START, INCREMENT, DURATION, "s1", "An", 1_000L);
        final CreateOutcome second = configured.createLot("Mới 2", START, INCREMENT, DURATION, "s2", "Bình", 2_000L);

        assertThat(((CreateOutcome.Created)first).lot().lotId()).isEqualTo(8);
        assertThat(((CreateOutcome.Created)second).lot().lotId()).isEqualTo(9);
    }

    @Test
    void closedLotIdsAreNeverReused()
    {
        final AuctionBook configured = new AuctionBook(
            List.of(new LotSpec(7, "Bảy", START, INCREMENT, DURATION)), 0L, WINDOW);
        final CreateOutcome first = configured.createLot("Mới 1", START, INCREMENT, 10_000L, "s1", "An", 1_000L);
        assertThat(((CreateOutcome.Created)first).lot().lotId()).isEqualTo(8);
        assertThat(configured.closeExpired(11_000L)).extracting(LotView::lotId).containsExactly(8);

        final CreateOutcome second = configured.createLot("Mới 2", START, INCREMENT, DURATION, "s1", "An", 12_000L);

        assertThat(((CreateOutcome.Created)second).lot().lotId()).isEqualTo(9);
    }

    @Test
    void snapshotListsCreatedLotAfterConfiguredOnesWithSeller()
    {
        final AuctionBook configured = new AuctionBook(
            List.of(new LotSpec(1, "Một", START, INCREMENT, DURATION),
                new LotSpec(2, "Hai", START, INCREMENT, DURATION),
                new LotSpec(3, "Ba", START, INCREMENT, DURATION)),
            0L, WINDOW);

        configured.createLot("Bốn", 2_000L, 100L, 60_000L, "s1", "An", 5_000L);

        assertThat(configured.snapshot()).containsExactly(
            new LotView(1, "Một", START, START, INCREMENT, DURATION, LotStatus.OPEN, 0, "", "", "", ""),
            new LotView(2, "Hai", START, START, INCREMENT, DURATION, LotStatus.OPEN, 0, "", "", "", ""),
            new LotView(3, "Ba", START, START, INCREMENT, DURATION, LotStatus.OPEN, 0, "", "", "", ""),
            new LotView(4, "Bốn", 2_000L, 2_000L, 100L, 65_000L, LotStatus.OPEN, 0, "", "", "s1", "An"));
    }

    @Test
    void rejectsCreateWhenNoLotIdIsLeft()
    {
        final AuctionBook full = new AuctionBook(
            List.of(new LotSpec(Integer.MAX_VALUE, "Cuối", START, INCREMENT, DURATION)), 0L, WINDOW);
        final List<LotView> before = full.snapshot();

        final CreateOutcome outcome = full.createLot("Mới", START, INCREMENT, DURATION, "s1", "An", 1_000L);

        assertThat(outcome).isEqualTo(new CreateOutcome.Rejected(LotRejectReason.TOO_MANY_LOTS));
        assertThat(full.snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidLots()
    {
        return Stream.of(
            Arguments.of("", START, INCREMENT, DURATION),
            Arguments.of("   ", START, INCREMENT, DURATION),
            Arguments.of("Ấ".repeat(65), START, INCREMENT, DURATION),
            Arguments.of("Lô", 0L, INCREMENT, DURATION),
            Arguments.of("Lô", START, 0L, DURATION),
            Arguments.of("Lô", 1_000_000_000_000_001L, INCREMENT, DURATION),
            Arguments.of("Lô", START, 1_000_000_000_000_001L, DURATION),
            Arguments.of("Lô", START, INCREMENT, 9_999L),
            Arguments.of("Lô", START, INCREMENT, 86_400_001L),
            Arguments.of("Lô", START, INCREMENT, 10_500L));
    }

    @ParameterizedTest
    @MethodSource("invalidLots")
    void rejectsInvalidLotWithoutCreatingIt(
        final String name, final long startingPrice, final long minIncrement, final long durationMs)
    {
        final List<LotView> before = book.snapshot();

        final CreateOutcome outcome = book.createLot(name, startingPrice, minIncrement, durationMs, "s1", "An", 1_000L);

        assertThat(outcome).isEqualTo(new CreateOutcome.Rejected(LotRejectReason.INVALID_LOT));
        assertThat(book.snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(longs = {10_000L, 86_400_000L})
    void acceptsDurationBoundaries(final long durationMs)
    {
        final CreateOutcome outcome = book.createLot("Lô", START, INCREMENT, durationMs, "s1", "An", 1_000L);

        assertThat(outcome).isInstanceOf(CreateOutcome.Created.class);
        assertThat(((CreateOutcome.Created)outcome).lot().endsAtMs()).isEqualTo(1_000L + durationMs);
    }

    @Test
    void rejectsCreateWhenOpenLotLimitReached()
    {
        final AuctionBook limited = new AuctionBook(
            List.of(new LotSpec(1, "Một", START, INCREMENT, DURATION),
                new LotSpec(2, "Hai", START, INCREMENT, DURATION),
                new LotSpec(3, "Ba", START, INCREMENT, DURATION)),
            0L, WINDOW, 4);

        final CreateOutcome first = limited.createLot("Bốn", START, INCREMENT, DURATION, "s1", "An", 1_000L);
        final List<LotView> before = limited.snapshot();
        final CreateOutcome second = limited.createLot("Năm", START, INCREMENT, DURATION, "s1", "An", 2_000L);

        assertThat(first).isInstanceOf(CreateOutcome.Created.class);
        assertThat(second).isEqualTo(new CreateOutcome.Rejected(LotRejectReason.TOO_MANY_LOTS));
        assertThat(limited.snapshot()).isEqualTo(before);
    }

    @Test
    void expiredAndClosedLotsDoNotCountTowardsLimit()
    {
        final AuctionBook limited = new AuctionBook(
            List.of(new LotSpec(1, "Một", START, INCREMENT, 100_000L),
                new LotSpec(2, "Hai", START, INCREMENT, 200_000L)),
            0L, WINDOW, 2);
        assertThat(limited.createLot("Ba", START, INCREMENT, DURATION, "s1", "An", 1_000L))
            .isEqualTo(new CreateOutcome.Rejected(LotRejectReason.TOO_MANY_LOTS));

        final CreateOutcome afterExpiry =
            limited.createLot("Ba", START, INCREMENT, DURATION, "s1", "An", 100_000L);
        assertThat(afterExpiry).isInstanceOf(CreateOutcome.Created.class);

        limited.closeExpired(200_000L);
        final CreateOutcome afterClose =
            limited.createLot("Bốn", START, INCREMENT, DURATION, "s1", "An", 200_000L);
        assertThat(afterClose).isInstanceOf(CreateOutcome.Created.class);
    }

    @Test
    void createdLotFollowsBiddingRulesAndClosesOnce()
    {
        final long now = 1_000L;
        final int lotId = ((CreateOutcome.Created)book.createLot(
            "Bình gốm", 200_000L, 20_000L, 60_000L, "s1", "Ánh", now)).lot().lotId();

        final BidOutcome first = book.placeBid(lotId, "bid-A", "An", 200_000L, 2_000L);
        final BidOutcome low = book.placeBid(lotId, "bid-B", "Bình", 219_999L, 3_000L);
        final BidOutcome sniped = book.placeBid(lotId, "bid-B", "Bình", 220_000L, 55_000L);

        assertThat(first).isInstanceOf(BidOutcome.Accepted.class);
        assertThat(low).isEqualTo(new BidOutcome.Rejected(lotId, RejectReason.BID_TOO_LOW, 220_000L));
        final BidOutcome.Accepted extended = (BidOutcome.Accepted)sniped;
        assertThat(extended.extended()).isTrue();
        assertThat(extended.lot().endsAtMs()).isEqualTo(65_000L);

        assertThat(book.closeExpired(64_999L)).extracting(LotView::lotId).doesNotContain(lotId);
        assertThat(book.closeExpired(65_000L)).filteredOn(lot -> lot.lotId() == lotId).singleElement()
            .satisfies(lot -> {
                assertThat(lot.status()).isEqualTo(LotStatus.CLOSED);
                assertThat(lot.leaderId()).isEqualTo("bid-B");
                assertThat(lot.currentPrice()).isEqualTo(220_000L);
            });
        assertThat(book.closeExpired(DURATION)).extracting(LotView::lotId).doesNotContain(lotId);
    }

    @Test
    void sellerCannotBidOnOwnLot()
    {
        final int lotId = ((CreateOutcome.Created)book.createLot(
            "Bình gốm", 200_000L, 20_000L, 60_000L, "s1", "Ánh", 1_000L)).lot().lotId();
        final List<LotView> before = book.snapshot();

        final BidOutcome outcome = book.placeBid(lotId, "s1", "Ánh", 500_000L, 2_000L);

        assertThat(outcome).isEqualTo(new BidOutcome.Rejected(lotId, RejectReason.OWN_LOT, 200_000L));
        assertThat(book.snapshot()).isEqualTo(before);
    }

    @Test
    void sellerCanBidOnOtherLotsAndOthersOnSellersLot()
    {
        final int lotId = ((CreateOutcome.Created)book.createLot(
            "Bình gốm", 200_000L, 20_000L, 60_000L, "s1", "Ánh", 1_000L)).lot().lotId();

        final BidOutcome sellerOnConfigured = book.placeBid(1, "s1", "Ánh", START, 2_000L);
        final BidOutcome otherOnSellers = book.placeBid(lotId, "s2", "Bảo", 200_000L, 2_000L);

        assertThat(sellerOnConfigured).isInstanceOf(BidOutcome.Accepted.class);
        assertThat(otherOnSellers).isInstanceOf(BidOutcome.Accepted.class);
    }

    @Test
    void closedCheckComesBeforeOwnLot()
    {
        final int lotId = ((CreateOutcome.Created)book.createLot(
            "Bình gốm", 200_000L, 20_000L, 10_000L, "s1", "Ánh", 1_000L)).lot().lotId();
        book.closeExpired(11_000L);

        final BidOutcome outcome = book.placeBid(lotId, "s1", "Ánh", 200_000L, 12_000L);

        assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.LOT_CLOSED);
    }
}
