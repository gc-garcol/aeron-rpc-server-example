package com.example.auction.gateway.core;

/**
 * One lot as reported in a server snapshot or {@code LotOpened} event. {@code status} is "OPEN" or "CLOSED".
 * {@code sellerId}/{@code sellerName} are empty for lots loaded from the server configuration.
 */
public record LotState(
    int lotId,
    String name,
    long startingPrice,
    long currentPrice,
    long minIncrement,
    long minNextBid,
    long endsAtMs,
    String status,
    int bidCount,
    String leaderId,
    String leaderName,
    String sellerId,
    String sellerName)
{
    /**
     * A lot without seller.
     */
    public LotState(
        final int lotId,
        final String name,
        final long startingPrice,
        final long currentPrice,
        final long minIncrement,
        final long minNextBid,
        final long endsAtMs,
        final String status,
        final int bidCount,
        final String leaderId,
        final String leaderName)
    {
        this(lotId, name, startingPrice, currentPrice, minIncrement, minNextBid, endsAtMs, status, bidCount,
            leaderId, leaderName, "", "");
    }
}
