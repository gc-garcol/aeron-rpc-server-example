package com.example.auction.gateway.command;

/**
 * An FE command was rejected before reaching the server. Carries the requestId when it was readable.
 */
public final class ValidationException extends RuntimeException
{
    private final String requestId;

    public ValidationException(final String requestId, final String message)
    {
        super(message);
        this.requestId = requestId;
    }

    public String requestId()
    {
        return requestId;
    }
}
