package com.example.auction.gateway.core;

import org.agrona.collections.Long2ObjectHashMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Requests sent to the server and not yet answered, keyed by correlation id.
 * Only used from the gateway agent thread, so no synchronisation.
 */
public final class PendingRequests
{
    private final Long2ObjectHashMap<PendingRequest> byCorrelation = new Long2ObjectHashMap<>();
    private final long timeoutMs;
    private long nextCorrelationId = 1;

    public PendingRequests(final long timeoutMs)
    {
        this.timeoutMs = timeoutMs;
    }

    /**
     * @return the new correlation id to put in the SBE request.
     */
    public long register(final String bidderId, final String requestId, final long nowMs)
    {
        final long correlationId = nextCorrelationId++;
        byCorrelation.put(correlationId, new PendingRequest(correlationId, bidderId, requestId, nowMs + timeoutMs));
        return correlationId;
    }

    public Optional<PendingRequest> complete(final long correlationId)
    {
        return Optional.ofNullable(byCorrelation.remove(correlationId));
    }

    public List<PendingRequest> expire(final long nowMs)
    {
        if (byCorrelation.isEmpty())
        {
            return List.of();
        }
        final List<PendingRequest> expired = new ArrayList<>();
        final Long2ObjectHashMap<PendingRequest>.ValueIterator it = byCorrelation.values().iterator();
        while (it.hasNext())
        {
            final PendingRequest request = it.next();
            if (nowMs >= request.deadlineMs())
            {
                expired.add(request);
                it.remove();
            }
        }
        return expired;
    }

    public List<PendingRequest> drainAll()
    {
        final List<PendingRequest> all = new ArrayList<>(byCorrelation.values());
        byCorrelation.clear();
        return all;
    }

    public int size()
    {
        return byCorrelation.size();
    }
}
