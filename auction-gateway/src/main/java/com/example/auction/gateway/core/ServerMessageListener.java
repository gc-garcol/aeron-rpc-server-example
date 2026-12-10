package com.example.auction.gateway.core;

import java.util.List;

/**
 * Decoded messages coming back from the auction server.
 */
public interface ServerMessageListener
{
    void onBidAccepted(long correlationId, int lotId, long amount, long endsAtMs);

    void onBidRejected(long correlationId, int lotId, String reason, long minNextBid);

    void onSnapshot(long correlationId, long serverTimeMs, List<LotState> lots);

    void onLotUpdated(LotUpdate update);

    void onLotClosed(int lotId, long winningAmount, String winnerId, String winnerName);

    void onLotCreated(long correlationId, int lotId, long endsAtMs);

    void onLotRejected(long correlationId, String reason);

    void onLotOpened(LotState lot);
}
