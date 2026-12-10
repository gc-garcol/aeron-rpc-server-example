package com.example.auction.server.domain;

public enum RejectReason
{
    INVALID_AMOUNT,
    UNKNOWN_LOT,
    LOT_CLOSED,
    ALREADY_LEADING,
    BID_TOO_LOW,
    OWN_LOT
}
