package com.example.auction.server.transport;

import com.example.auction.protocol.MessageSink;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.util.ArrayList;
import java.util.List;

/**
 * Copies every sent message so tests can decode it afterwards.
 */
final class CapturingSink implements MessageSink
{
    final List<UnsafeBuffer> messages = new ArrayList<>();

    @Override
    public boolean send(final DirectBuffer buffer, final int offset, final int length)
    {
        final byte[] copy = new byte[length];
        buffer.getBytes(offset, copy);
        messages.add(new UnsafeBuffer(copy));
        return true;
    }

    List<Integer> templateIds()
    {
        final MessageHeaderDecoder header = new MessageHeaderDecoder();
        return messages.stream().map(m -> header.wrap(m, 0).templateId()).toList();
    }

    UnsafeBuffer last()
    {
        return messages.getLast();
    }
}
