package com.example.auction.gateway.command;

/**
 * A validated command received from a browser over MQTT.
 */
public sealed interface FeCommand
{
    String bidderId();

    String requestId();

    record PlaceBid(String bidderId, String requestId, int lotId, long amount, String bidderName)
        implements FeCommand
    {
    }

    /**
     * A new lot listed by {@code bidderId}; {@code name} and {@code sellerName} are already stripped.
     */
    record CreateLot(
        String bidderId,
        String requestId,
        String name,
        long startingPrice,
        long minIncrement,
        long durationSeconds,
        String sellerName) implements FeCommand
    {
    }

    record GetSnapshot(String bidderId, String requestId) implements FeCommand
    {
    }
}
