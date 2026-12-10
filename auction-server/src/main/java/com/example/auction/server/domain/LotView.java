package com.example.auction.server.domain;

/**
 * Immutable view of a lot. {@code leaderId}/{@code leaderName} are empty when nobody has bid.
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
    String leaderName)
{
    public long minNextBid()
    {
        return bidCount == 0 ? startingPrice : currentPrice + minIncrement;
    }

    public boolean hasLeader()
    {
        return bidCount > 0;
    }
}
