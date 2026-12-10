package com.example.auction.gateway.core;

public record PendingRequest(long correlationId, String bidderId, String requestId, long deadlineMs)
{
}
