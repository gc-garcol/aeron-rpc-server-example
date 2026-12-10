package com.example.auction.server.domain;

/**
 * Mutable lot state, owned by {@link AuctionBook} and only touched from the server agent thread.
 */
final class Lot
{
    private final LotSpec spec;
    private long currentPrice;
    private long endsAtMs;
    private LotStatus status = LotStatus.OPEN;
    private int bidCount;
    private String leaderId = "";
    private String leaderName = "";

    Lot(final LotSpec spec, final long startEpochMs)
    {
        this.spec = spec;
        this.currentPrice = spec.startingPrice();
        this.endsAtMs = startEpochMs + spec.durationMs();
    }

    int lotId()
    {
        return spec.lotId();
    }

    long endsAtMs()
    {
        return endsAtMs;
    }

    boolean isOpenAt(final long nowMs)
    {
        return status == LotStatus.OPEN && nowMs < endsAtMs;
    }

    boolean isLedBy(final String bidderId)
    {
        return bidCount > 0 && leaderId.equals(bidderId);
    }

    boolean isSoldBy(final String bidderId)
    {
        return !spec.sellerId().isEmpty() && spec.sellerId().equals(bidderId);
    }

    long minNextBid()
    {
        return bidCount == 0 ? spec.startingPrice() : currentPrice + spec.minIncrement();
    }

    void acceptBid(final String bidderId, final String bidderName, final long amount)
    {
        currentPrice = amount;
        leaderId = bidderId;
        leaderName = bidderName;
        bidCount++;
    }

    void extendTo(final long newEndsAtMs)
    {
        endsAtMs = newEndsAtMs;
    }

    void close()
    {
        status = LotStatus.CLOSED;
    }

    boolean isClosed()
    {
        return status == LotStatus.CLOSED;
    }

    LotView view()
    {
        return new LotView(spec.lotId(), spec.name(), spec.startingPrice(), currentPrice, spec.minIncrement(),
            endsAtMs, status, bidCount, leaderId, leaderName, spec.sellerId(), spec.sellerName());
    }
}
