package com.example.auction.gateway.aeron;

import com.example.auction.gateway.command.FeCommand;
import com.example.auction.protocol.sbe.ConnectRequestEncoder;
import com.example.auction.protocol.sbe.CreateLotRequestEncoder;
import com.example.auction.protocol.sbe.MessageHeaderEncoder;
import com.example.auction.protocol.sbe.PlaceBidRequestEncoder;
import com.example.auction.protocol.sbe.SnapshotRequestEncoder;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableDirectByteBuffer;

/**
 * Encodes gateway → server requests into one reused buffer. Each method returns the message length;
 * the bytes are valid in {@link #buffer()} until the next call.
 */
public final class RequestEncoder
{
    private final ExpandableDirectByteBuffer buffer = new ExpandableDirectByteBuffer(512);
    private final MessageHeaderEncoder header = new MessageHeaderEncoder();
    private final ConnectRequestEncoder connectRequest = new ConnectRequestEncoder();
    private final PlaceBidRequestEncoder placeBid = new PlaceBidRequestEncoder();
    private final SnapshotRequestEncoder snapshotRequest = new SnapshotRequestEncoder();
    private final CreateLotRequestEncoder createLot = new CreateLotRequestEncoder();

    public DirectBuffer buffer()
    {
        return buffer;
    }

    public int connectRequest(final String returnUri, final int returnStreamId)
    {
        connectRequest.wrapAndApplyHeader(buffer, 0, header)
            .returnConnectStream(returnStreamId)
            .returnConnectUri(returnUri);
        return MessageHeaderEncoder.ENCODED_LENGTH + connectRequest.encodedLength();
    }

    public int placeBid(final long correlationId, final int lotId, final long amount, final String bidderId,
        final String bidderName)
    {
        placeBid.wrapAndApplyHeader(buffer, 0, header)
            .correlationId(correlationId)
            .lotId(lotId)
            .amount(amount)
            .bidderId(bidderId)
            .bidderName(bidderName);
        return MessageHeaderEncoder.ENCODED_LENGTH + placeBid.encodedLength();
    }

    public int snapshotRequest(final long correlationId)
    {
        snapshotRequest.wrapAndApplyHeader(buffer, 0, header).correlationId(correlationId);
        return MessageHeaderEncoder.ENCODED_LENGTH + snapshotRequest.encodedLength();
    }

    public int createLot(final long correlationId, final FeCommand.CreateLot command)
    {
        createLot.wrapAndApplyHeader(buffer, 0, header)
            .correlationId(correlationId)
            .startingPrice(command.startingPrice())
            .minIncrement(command.minIncrement())
            .durationMs(command.durationSeconds() * 1000L)
            .sellerId(command.bidderId())
            .sellerName(command.sellerName())
            .name(command.name());
        return MessageHeaderEncoder.ENCODED_LENGTH + createLot.encodedLength();
    }
}
