package com.example.auction.server.domain;

/**
 * Definition of one lot. Prices are in the smallest currency unit, duration in milliseconds.
 * {@code sellerId}/{@code sellerName} are empty for lots loaded from configuration.
 */
public record LotSpec(
    int lotId,
    String name,
    long startingPrice,
    long minIncrement,
    long durationMs,
    String sellerId,
    String sellerName)
{
    /**
     * A lot without seller (loaded from configuration).
     */
    public LotSpec(
        final int lotId, final String name, final long startingPrice, final long minIncrement, final long durationMs)
    {
        this(lotId, name, startingPrice, minIncrement, durationMs, "", "");
    }
}
