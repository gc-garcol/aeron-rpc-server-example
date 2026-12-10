package com.example.auction.gateway.core;

/**
 * Raw command from the MQTT callback thread: bidderId taken from the topic, payload as received.
 */
public record InboundCommand(String bidderId, byte[] payload)
{
}
