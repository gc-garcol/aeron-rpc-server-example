package com.example.auction.protocol;

import org.agrona.DirectBuffer;

/**
 * Destination for an encoded message. Implemented by {@link AeronSender} in production and by
 * capturing fakes in tests.
 */
@FunctionalInterface
public interface MessageSink
{
    /**
     * @return true if the message was handed to the transport, false if it was dropped.
     */
    boolean send(DirectBuffer buffer, int offset, int length);
}
