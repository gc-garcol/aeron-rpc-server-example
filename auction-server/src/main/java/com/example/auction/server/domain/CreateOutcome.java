package com.example.auction.server.domain;

public sealed interface CreateOutcome
{
    record Created(LotView lot) implements CreateOutcome
    {
    }

    record Rejected(LotRejectReason reason) implements CreateOutcome
    {
    }
}
