package com.example.auction.server.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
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
    private static final String[] SELLERS = {"s1", "s2", "s3"};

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

    @ParameterizedTest
    @MethodSource("createSeeds")
    void createdLotIdsAreUniqueIncreasingAndAboveConfigured(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        final List<Integer> createdIds = new ArrayList<>();
        long now = 0;

        for (int i = 0; i < 300; i++)
        {
            now += random.nextInt(2_000);
            switch (random.nextInt(3))
            {
                case 0 ->
                {
                    if (randomCreate(random, book, now) instanceof CreateOutcome.Created created)
                    {
                        createdIds.add(created.lot().lotId());
                    }
                }
                case 1 -> randomBid(random, book, now);
                default -> book.closeExpired(now);
            }
        }

        assertThat(createdIds).isNotEmpty().allSatisfy(id -> assertThat(id).isGreaterThan(3));
        assertThat(createdIds).isSortedAccordingTo(Integer::compare).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @MethodSource("createSeeds")
    void rejectedCreatesNeverChangeState(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW, 1 + random.nextInt(6));
        int rejected = 0;
        long now = 0;

        for (int i = 0; i < 300; i++)
        {
            now += random.nextInt(2_000);
            final List<LotView> before = book.snapshot();
            if (randomCreate(random, book, now) instanceof CreateOutcome.Rejected)
            {
                rejected++;
                assertThat(book.snapshot()).isEqualTo(before);
            }
            randomBid(random, book, now);
            book.closeExpired(now);
        }

        assertThat(rejected).isPositive();
    }

    @ParameterizedTest
    @MethodSource("createSeeds")
    void openLotsNeverExceedLimitAfterCreate(final long seed)
    {
        final Random random = new Random(seed);
        final int maxOpenLots = 1 + random.nextInt(6);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW, maxOpenLots);
        long now = 0;

        for (int i = 0; i < 300; i++)
        {
            now += random.nextInt(3_000);
            if (randomCreate(random, book, now) instanceof CreateOutcome.Created)
            {
                final long nowMs = now;
                final long open = book.snapshot().stream()
                    .filter(lot -> lot.status() == LotStatus.OPEN && nowMs < lot.endsAtMs())
                    .count();
                assertThat(open).isLessThanOrEqualTo(maxOpenLots);
            }
            randomBid(random, book, now);
            if (random.nextBoolean())
            {
                book.closeExpired(now);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("createSeeds")
    void sellerNeverLeadsOwnLot(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        long now = 0;

        for (int i = 0; i < 300; i++)
        {
            now += random.nextInt(1_000);
            if (random.nextInt(4) == 0)
            {
                randomCreate(random, book, now);
            }
            randomBid(random, book, now);
            if (random.nextInt(4) == 0)
            {
                book.closeExpired(now);
            }
            for (final LotView lot : book.snapshot())
            {
                if (lot.hasSeller() && lot.hasLeader())
                {
                    assertThat(lot.leaderId()).isNotEqualTo(lot.sellerId());
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("createSeeds")
    void everyLotIncludingCreatedClosesExactlyOnce(final long seed)
    {
        final Random random = new Random(seed);
        final AuctionBook book = new AuctionBook(SPECS, 0L, WINDOW);
        final Map<Integer, Integer> closeCount = new HashMap<>();
        long now = 0;

        while (now < 200_000L)
        {
            now += random.nextInt(2_000);
            if (random.nextInt(5) == 0)
            {
                randomCreate(random, book, now);
            }
            randomBid(random, book, now);
            closeAndCount(book, now, closeCount);
        }
        final long end = book.snapshot().stream().mapToLong(LotView::endsAtMs).max().orElseThrow();
        closeAndCount(book, end, closeCount);
        closeAndCount(book, end + 1, closeCount);

        assertThat(closeCount).hasSize(book.snapshot().size()).hasSizeGreaterThan(SPECS.size());
        assertThat(closeCount.values()).containsOnly(1);
    }

    private static void closeAndCount(final AuctionBook book, final long now, final Map<Integer, Integer> closeCount)
    {
        for (final LotView closed : book.closeExpired(now))
        {
            assertThat(now).isGreaterThanOrEqualTo(closed.endsAtMs());
            closeCount.merge(closed.lotId(), 1, Integer::sum);
        }
    }

    static LongStream createSeeds()
    {
        return LongStream.range(0, 20);
    }

    /**
     * A create request that is valid most of the time and otherwise breaks one rule.
     */
    private static CreateOutcome randomCreate(final Random random, final AuctionBook book, final long now)
    {
        final String seller = SELLERS[random.nextInt(SELLERS.length)];
        String name = "Lô mới " + random.nextInt(1000);
        long startingPrice = 1_000L + random.nextInt(1_000_000);
        long minIncrement = 100L + random.nextInt(10_000);
        long durationMs = 1_000L * (10 + random.nextInt(120));
        switch (random.nextInt(8))
        {
            case 0 -> name = random.nextBoolean() ? " " : "x".repeat(65);
            case 1 -> startingPrice = -random.nextInt(2);
            case 2 -> minIncrement = 0L;
            case 3 -> durationMs = random.nextBoolean() ? 9_999L : 10_500L;
            default ->
            {
            }
        }
        return book.createLot(name, startingPrice, minIncrement, durationMs, seller, "Seller " + seller, now);
    }

    /**
     * A bid at the minimum on a random known lot, from a bidder that may be one of the sellers.
     */
    private static BidOutcome randomBid(final Random random, final AuctionBook book, final long now)
    {
        final List<LotView> lots = book.snapshot();
        final LotView lot = lots.get(random.nextInt(lots.size()));
        final String bidder = SELLERS[random.nextInt(SELLERS.length)];
        return book.placeBid(lot.lotId(), bidder, "n", lot.minNextBid(), now);
    }

    private static LotView view(final AuctionBook book, final int lotId)
    {
        return book.snapshot().stream().filter(l -> l.lotId() == lotId).findFirst().orElseThrow();
    }
}
