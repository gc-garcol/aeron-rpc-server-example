package com.example.auction.gateway.core;

import com.example.auction.protocol.MessageSink;
import com.example.auction.protocol.sbe.CreateLotRequestDecoder;
import com.example.auction.protocol.sbe.MessageHeaderDecoder;
import com.example.auction.protocol.sbe.PlaceBidRequestDecoder;
import com.example.auction.protocol.sbe.SnapshotRequestDecoder;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.util.ArrayList;
import java.util.List;

final class CapturingSink implements MessageSink
{
    final List<UnsafeBuffer> messages = new ArrayList<>();
    boolean accept = true;

    @Override
    public boolean send(final DirectBuffer buffer, final int offset, final int length)
    {
        if (!accept)
        {
            return false;
        }
        final byte[] copy = new byte[length];
        buffer.getBytes(offset, copy);
        messages.add(new UnsafeBuffer(copy));
        return true;
    }

    int templateId(final int index)
    {
        return new MessageHeaderDecoder().wrap(messages.get(index), 0).templateId();
    }

    PlaceBidRequestDecoder placeBid(final int index)
    {
        return new PlaceBidRequestDecoder().wrapAndApplyHeader(messages.get(index), 0, new MessageHeaderDecoder());
    }

    CreateLotRequestDecoder createLot(final int index)
    {
        return new CreateLotRequestDecoder().wrapAndApplyHeader(messages.get(index), 0, new MessageHeaderDecoder());
    }

    long correlationOf(final int index)
    {
        if (templateId(index) == PlaceBidRequestDecoder.TEMPLATE_ID)
        {
            return placeBid(index).correlationId();
        }
        if (templateId(index) == CreateLotRequestDecoder.TEMPLATE_ID)
        {
            return createLot(index).correlationId();
        }
        return new SnapshotRequestDecoder()
            .wrapAndApplyHeader(messages.get(index), 0, new MessageHeaderDecoder()).correlationId();
    }
}
