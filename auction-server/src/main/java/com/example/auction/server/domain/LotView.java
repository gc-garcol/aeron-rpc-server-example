package com.example.auction.server.domain;

/**
 * Immutable view of a lot. {@code leaderId}/{@code leaderName} are empty when nobody has bid;
 * {@code sellerId}/{@code sellerName} are empty for lots loaded from configuration.
 */
public record LotView(
    int lotId,
    String name,
    long startingPrice,
    long currentPrice,
    long minIncrement,
    long endsAtMs,
    LotStatus status,
    int bidCount,
    String leaderId,
    String leaderName,
    String sellerId,
    String sellerName)
{
    /**
     * A lot without seller (loaded from configuration).
     */
    public LotView(
        final int lotId,
        final String name,
        final long startingPrice,
        final long currentPrice,
        final long minIncrement,
        final long endsAtMs,
        final LotStatus status,
        final int bidCount,
        final String leaderId,
        final String leaderName)
    {
        this(lotId, name, startingPrice, currentPrice, minIncrement, endsAtMs, status, bidCount, leaderId, leaderName,
            "", "");
    }

    public long minNextBid()
    {
        return bidCount == 0 ? startingPrice : currentPrice + minIncrement;
    }

    public boolean hasLeader()
    {
        return bidCount > 0;
    }

    public boolean hasSeller()
    {
        return !sellerId.isEmpty();
    }
}
