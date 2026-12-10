package com.example.auction.protocol;

import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Reads a setting by its environment name ({@code AUCTION_STREAM_ID}); the system property
 * with the derived name ({@code auction.stream.id}) takes precedence.
 */
public final class Settings
{
    private final Map<String, String> env;
    private final Properties props;

    public Settings(final Map<String, String> env, final Properties props)
    {
        this.env = env;
        this.props = props;
    }

    public static String propertyName(final String envName)
    {
        return envName.toLowerCase(Locale.ROOT).replace('_', '.');
    }

    public String string(final String envName, final String defaultValue)
    {
        final String fromProps = props.getProperty(propertyName(envName));
        if (fromProps != null && !fromProps.isBlank())
        {
            return fromProps.strip();
        }
        final String fromEnv = env.get(envName);
        if (fromEnv != null && !fromEnv.isBlank())
        {
            return fromEnv.strip();
        }
        return defaultValue;
    }

    public int integer(final String envName, final int defaultValue)
    {
        return Math.toIntExact(number(envName, defaultValue));
    }

    public long number(final String envName, final long defaultValue)
    {
        final String value = string(envName, null);
        if (value == null)
        {
            return defaultValue;
        }
        try
        {
            return Long.parseLong(value);
        }
        catch (final NumberFormatException ex)
        {
            throw new IllegalArgumentException(
                envName + " (-D" + propertyName(envName) + ") must be a number but was '" + value + "'", ex);
        }
    }
}
