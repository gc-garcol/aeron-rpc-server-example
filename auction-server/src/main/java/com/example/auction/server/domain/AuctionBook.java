package com.example.auction.server.domain;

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

    public AuctionBook(final List<LotSpec> specs, final long startEpochMs, final long antiSnipingMs)
    {
        this.antiSnipingMs = antiSnipingMs;
        for (final LotSpec spec : specs)
        {
            lots.put(spec.lotId(), new Lot(spec, startEpochMs));
        }
    }

    /**
     * Checks, in order: INVALID_AMOUNT, UNKNOWN_LOT, LOT_CLOSED, ALREADY_LEADING, BID_TOO_LOW.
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
