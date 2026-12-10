package com.example.auction.server.domain;

public sealed interface BidOutcome
{
    record Accepted(LotView lot, boolean extended) implements BidOutcome
    {
    }

    /**
     * @param minNextBid smallest acceptable bid at the time of rejection, 0 when the lot is unknown.
     */
    record Rejected(int lotId, RejectReason reason, long minNextBid) implements BidOutcome
    {
    }
}
