package com.example.auction.server.domain;

import com.example.auction.protocol.LotLimits;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The auction engine. Holds every lot and applies the bidding rules in arrival order.
 * Not thread safe by design: the server calls it from a single agent thread only.
 * Time is always passed in, so the rules are deterministic and testable.
 */
public final class AuctionBook
{
    private final Map<Integer, Lot> lots = new LinkedHashMap<>();
    private final long antiSnipingMs;
    private final int maxOpenLots;
    private long nextLotId = 1;

    public AuctionBook(final List<LotSpec> specs, final long startEpochMs, final long antiSnipingMs)
    {
        this(specs, startEpochMs, antiSnipingMs, Integer.MAX_VALUE);
    }

    public AuctionBook(
        final List<LotSpec> specs, final long startEpochMs, final long antiSnipingMs, final int maxOpenLots)
    {
        this.antiSnipingMs = antiSnipingMs;
        this.maxOpenLots = maxOpenLots;
        for (final LotSpec spec : specs)
        {
            lots.put(spec.lotId(), new Lot(spec, startEpochMs));
            nextLotId = Math.max(nextLotId, spec.lotId() + 1L);
        }
    }

    /**
     * Checks, in order: INVALID_AMOUNT, UNKNOWN_LOT, LOT_CLOSED, OWN_LOT, ALREADY_LEADING, BID_TOO_LOW.
     */
    public BidOutcome placeBid(
        final int lotId, final String bidderId, final String bidderName, final long amount, final long nowMs)
    {
        final Lot lot = lots.get(lotId);
        final long minNextBid = lot == null ? 0L : lot.minNextBid();

        if (amount <= 0)
        {
            return new BidOutcome.Rejected(lotId, RejectReason.INVALID_AMOUNT, minNextBid);
        }
        if (lot == null)
        {
            return new BidOutcome.Rejected(lotId, RejectReason.UNKNOWN_LOT, 0L);
        }
        if (!lot.isOpenAt(nowMs))
        {
            return new BidOutcome.Rejected(lotId, RejectReason.LOT_CLOSED, minNextBid);
        }
        if (lot.isSoldBy(bidderId))
        {
            return new BidOutcome.Rejected(lotId, RejectReason.OWN_LOT, minNextBid);
        }
        if (lot.isLedBy(bidderId))
        {
            return new BidOutcome.Rejected(lotId, RejectReason.ALREADY_LEADING, minNextBid);
        }
        if (amount < minNextBid)
        {
            return new BidOutcome.Rejected(lotId, RejectReason.BID_TOO_LOW, minNextBid);
        }

        lot.acceptBid(bidderId, bidderName, amount);
        final boolean extended = lot.endsAtMs() - nowMs <= antiSnipingMs;
        if (extended)
        {
            lot.extendTo(Math.max(lot.endsAtMs(), nowMs + antiSnipingMs));
        }
        return new BidOutcome.Accepted(lot.view(), extended);
    }

    /**
     * Opens a new lot at {@code nowMs}. Its id is above every id this book has ever held.
     * Checks, in order: INVALID_LOT (see {@link LotLimits}; whole seconds only), TOO_MANY_LOTS (open lots at
     * {@code nowMs} already at the limit, or no lot id left). A rejected request changes nothing.
     */
    public CreateOutcome createLot(
        final String name,
        final long startingPrice,
        final long minIncrement,
        final long durationMs,
        final String sellerId,
        final String sellerName,
        final long nowMs)
    {
        if (!LotLimits.isValidName(name) || !LotLimits.isValidPrice(startingPrice) ||
            !LotLimits.isValidPrice(minIncrement) || durationMs % 1000 != 0 ||
            !LotLimits.isValidDurationSeconds(durationMs / 1000))
        {
            return new CreateOutcome.Rejected(LotRejectReason.INVALID_LOT);
        }
        if (nextLotId > Integer.MAX_VALUE || openLotCount(nowMs) >= maxOpenLots)
        {
            return new CreateOutcome.Rejected(LotRejectReason.TOO_MANY_LOTS);
        }

        final LotSpec spec = new LotSpec(
            (int)nextLotId, name, startingPrice, minIncrement, durationMs, sellerId, sellerName);
        final Lot lot = new Lot(spec, nowMs);
        lots.put(spec.lotId(), lot);
        nextLotId++;
        return new CreateOutcome.Created(lot.view());
    }

    private int openLotCount(final long nowMs)
    {
        int open = 0;
        for (final Lot lot : lots.values())
        {
            if (lot.isOpenAt(nowMs))
            {
                open++;
            }
        }
        return open;
    }

    public List<LotView> snapshot()
    {
        final List<LotView> views = new ArrayList<>(lots.size());
        for (final Lot lot : lots.values())
        {
            views.add(lot.view());
        }
        return views;
    }

    public List<LotView> closeExpired(final long nowMs)
    {
        List<LotView> closed = List.of();
        for (final Lot lot : lots.values())
        {
            if (!lot.isClosed() && nowMs >= lot.endsAtMs())
            {
                lot.close();
                if (closed.isEmpty())
                {
                    closed = new ArrayList<>();
                }
                closed.add(lot.view());
            }
        }
        return closed;
    }
}
