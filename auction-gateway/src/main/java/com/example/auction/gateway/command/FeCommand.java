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

    record GetSnapshot(String bidderId, String requestId) implements FeCommand
    {
    }
}
