package com.example.auction.gateway.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PendingRequestsTest
{
    private final PendingRequests pending = new PendingRequests(2_000L);

    @Test
    void expiresExactlyAtDeadline()
    {
        final long correlation = pending.register("bid-A", "r1", 0L);

        assertThat(pending.expire(1_999L)).isEmpty();
        assertThat(pending.expire(2_000L))
            .containsExactly(new PendingRequest(correlation, "bid-A", "r1", 2_000L));
        assertThat(pending.size()).isZero();
    }

    @Test
    void completeRemovesRequest()
    {
        final long first = pending.register("bid-A", "r1", 0L);
        final long second = pending.register("bid-B", "r2", 0L);

        assertThat(first).isNotEqualTo(second);
        assertThat(pending.complete(first)).contains(new PendingRequest(first, "bid-A", "r1", 2_000L));
        assertThat(pending.complete(first)).isEmpty();
        assertThat(pending.size()).isEqualTo(1);
    }

    @Test
    void drainAllReturnsAndClearsEverything()
    {
        pending.register("bid-A", "r1", 0L);
        pending.register("bid-B", "r2", 10L);

        assertThat(pending.drainAll()).extracting(PendingRequest::requestId).containsExactlyInAnyOrder("r1", "r2");
        assertThat(pending.size()).isZero();
    }
}
