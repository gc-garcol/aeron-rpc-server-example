package com.example.auction.server.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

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
}
