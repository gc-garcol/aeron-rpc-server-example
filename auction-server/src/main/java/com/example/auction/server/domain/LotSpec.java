package com.example.auction.server.domain;

/**
 * Configuration of one lot. Prices are in the smallest currency unit, duration in milliseconds.
 */
public record LotSpec(int lotId, String name, long startingPrice, long minIncrement, long durationMs)
{
}
