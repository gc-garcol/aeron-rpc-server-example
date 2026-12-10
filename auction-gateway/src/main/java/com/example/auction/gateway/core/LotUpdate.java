package com.example.auction.gateway.core;

public record LotUpdate(
    int lotId,
    long currentPrice,
    long minNextBid,
    long endsAtMs,
    int bidCount,
    boolean extended,
    String leaderId,
    String leaderName)
{
}
