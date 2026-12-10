package com.example.auction.protocol;

import io.aeron.Publication;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.IdleStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Offers a message to a publication, retrying a bounded number of times on transient results
 * (back pressure, admin action) and giving up immediately on terminal ones (not connected, closed,
 * max position exceeded). Never blocks the calling agent for long.
 */
public final class AeronSender implements MessageSink
{
    private static final Logger LOG = LoggerFactory.getLogger(AeronSender.class);

    @FunctionalInterface
    public interface Offerer
    {
        long offer(DirectBuffer buffer, int offset, int length);
    }

    private final Offerer offerer;
    private final IdleStrategy retryIdle;
    private final int maxRetries;

    public AeronSender(final Offerer offerer, final IdleStrategy retryIdle, final int maxRetries)
    {
        if (maxRetries < 1)
        {
            throw new IllegalArgumentException("maxRetries must be >= 1: " + maxRetries);
        }
        this.offerer = offerer;
        this.retryIdle = retryIdle;
        this.maxRetries = maxRetries;
    }

    public static AeronSender forPublication(final Publication publication, final IdleStrategy retryIdle)
    {
        return new AeronSender(publication::offer, retryIdle, 3);
    }

    @Override
    public boolean send(final DirectBuffer buffer, final int offset, final int length)
    {
        long result = 0;
        for (int attempt = 1; attempt <= maxRetries; attempt++)
        {
            result = offerer.offer(buffer, offset, length);
            if (result > 0)
            {
                retryIdle.reset();
                return true;
            }
            if (result != Publication.BACK_PRESSURED && result != Publication.ADMIN_ACTION)
            {
                break;
            }
            retryIdle.idle();
        }
        retryIdle.reset();
        LOG.warn("offer failed with {} after retries, message dropped", describe(result));
        return false;
    }

    static String describe(final long result)
    {
        if (result == Publication.NOT_CONNECTED)
        {
            return "NOT_CONNECTED";
        }
        if (result == Publication.BACK_PRESSURED)
        {
            return "BACK_PRESSURED";
        }
        if (result == Publication.ADMIN_ACTION)
        {
            return "ADMIN_ACTION";
        }
        if (result == Publication.CLOSED)
        {
            return "CLOSED";
        }
        if (result == Publication.MAX_POSITION_EXCEEDED)
        {
            return "MAX_POSITION_EXCEEDED";
        }
        return String.valueOf(result);
    }
}
