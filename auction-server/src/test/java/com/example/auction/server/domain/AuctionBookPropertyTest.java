package com.example.auction.server.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Seeded random sequences of bids and timer ticks. Seeds are fixed so failures reproduce.
 */
class AuctionBookPropertyTest
{
    private static final List<LotSpec> SPECS = List.of(
        new LotSpec(1, "Lô 1", 1_000_000L, 50_000L, 60_000L),
        new LotSpec(2, "Lô 2", 200_000L, 10_000L, 90_000L),
        new LotSpec(3, "Lô 3", 5_000L, 1_000L, 30_000L));
    private static final long WINDOW = 10_000L;

    static LongStream seeds()
    {
        return LongStream.range(0, 50);
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void acceptedPricesStrictlyIncreaseAndRespectMinimum(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        final Map<Integer, Long> lastPrice = new HashMap<>();
        long now = 0;

        for (int i = 0; i < 200; i++)
        {
            now += random.nextInt(500);
            final int lotId = 1 + random.nextInt(3);
            final LotView before = view(book, lotId);
            final long amount = before.minNextBid() + (random.nextInt(5) - 2) * before.minIncrement();

            final BidOutcome outcome = book.placeBid(lotId, "b" + random.nextInt(5), "n", amount, now);

            if (outcome instanceof BidOutcome.Accepted accepted)
            {
                assertThat(amount).isGreaterThanOrEqualTo(before.minNextBid());
                assertThat(accepted.lot().currentPrice()).isGreaterThanOrEqualTo(before.startingPrice());
                final Long previous = lastPrice.put(lotId, accepted.lot().currentPrice());
                if (previous != null)
                {
                    assertThat(accepted.lot().currentPrice()).isGreaterThan(previous);
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void rejectedBidsNeverChangeState(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        long now = 0;

        for (int i = 0; i < 200; i++)
        {
            now += random.nextInt(800);
            final int lotId = random.nextInt(10) == 0 ? 99 : 1 + random.nextInt(3);
            final long amount = switch (random.nextInt(6))
            {
                case 0 -> -random.nextInt(1000);
                case 1 -> 0L;
                default -> 1_000L + random.nextInt(1_500_000);
            };
            final List<LotView> before = book.snapshot();

            final BidOutcome outcome = book.placeBid(lotId, "b" + random.nextInt(3), "n", amount, now);

            if (outcome instanceof BidOutcome.Rejected)
            {
                assertThat(book.snapshot()).isEqualTo(before);
            }
            if (random.nextInt(4) == 0)
            {
                book.closeExpired(now);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void everyLotClosesExactlyOnce(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        final Map<Integer, Integer> closeCount = new HashMap<>();
        long now = 0;

        while (now < 400_000L)
        {
            now += random.nextInt(2_000);
            final int lotId = 1 + random.nextInt(3);
            final LotView before = view(book, lotId);
            final BidOutcome outcome = book.placeBid(lotId, "b" + random.nextInt(4), "n", before.minNextBid(), now);
            if (before.status() == LotStatus.CLOSED)
            {
                assertThat(((BidOutcome.Rejected)outcome).reason()).isEqualTo(RejectReason.LOT_CLOSED);
            }
            for (final LotView closed : book.closeExpired(now))
            {
                closeCount.merge(closed.lotId(), 1, Integer::sum);
            }
        }

        assertThat(closeCount).containsOnlyKeys(1, 2, 3);
        assertThat(closeCount.values()).containsOnly(1);
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void endTimeNeverDecreases(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        final Map<Integer, Long> lastEnd = new HashMap<>();
        long now = 0;

        for (int i = 0; i < 300; i++)
        {
            now += random.nextInt(1_000);
            final int lotId = 1 + random.nextInt(3);
            final LotView before = view(book, lotId);
            book.placeBid(lotId, "b" + random.nextInt(4), "n", before.minNextBid(), now);
            book.closeExpired(now);
            for (final LotView lot : book.snapshot())
            {
                final Long previous = lastEnd.put(lot.lotId(), lot.endsAtMs());
                if (previous != null)
                {
                    assertThat(lot.endsAtMs()).isGreaterThanOrEqualTo(previous);
                }
            }
        }
    }

    private static LotView view(final AuctionBook book, final int lotId)
    {
        return book.snapshot().stream().filter(l -> l.lotId() == lotId).findFirst().orElseThrow();
    }
}
