package com.example.auction.server.transport;

import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;

/**
 * Aeron fragment handler that hands complete messages to the {@link ServerMessageHandler}.
 * Wrap it in a {@code FragmentAssembler} so large snapshots arrive whole.
 */
public final class ServerAdapter implements FragmentHandler
{
    private final ServerMessageHandler handler;

    public ServerAdapter(final ServerMessageHandler handler)
    {
        this.handler = handler;
    }

    @Override
    public void onFragment(final DirectBuffer buffer, final int offset, final int length, final Header header)
    {
        handler.onMessage(buffer, offset, length);
    }
}
