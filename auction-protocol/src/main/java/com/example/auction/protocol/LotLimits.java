package com.example.auction.protocol;

/**
 * Input limits for a new lot, shared by the gateway (early validation) and the server (authoritative check).
 */
public final class LotLimits
{
    public static final int MAX_NAME_CODE_POINTS = 64;
    public static final long MAX_PRICE = 1_000_000_000_000_000L;
    public static final long MIN_DURATION_SECONDS = 10;
    public static final long MAX_DURATION_SECONDS = 86_400;

    private LotLimits()
    {
    }

    /**
     * @param name lot name; surrounding whitespace is ignored.
     * @return true if the stripped name has 1..{@link #MAX_NAME_CODE_POINTS} code points.
     */
    public static boolean isValidName(final String name)
    {
        if (name == null)
        {
            return false;
        }
        final String stripped = name.strip();
        final int codePoints = stripped.codePointCount(0, stripped.length());
        return codePoints >= 1 && codePoints <= MAX_NAME_CODE_POINTS;
    }

    public static boolean isValidPrice(final long value)
    {
        return value >= 1 && value <= MAX_PRICE;
    }

    public static boolean isValidDurationSeconds(final long seconds)
    {
        return seconds >= MIN_DURATION_SECONDS && seconds <= MAX_DURATION_SECONDS;
    }
}
