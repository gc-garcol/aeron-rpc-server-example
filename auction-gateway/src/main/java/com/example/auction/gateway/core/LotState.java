package com.example.auction.gateway.core;

/**
 * One lot as reported in a server snapshot. {@code status} is "OPEN" or "CLOSED".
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
    String leaderName)
{
}
