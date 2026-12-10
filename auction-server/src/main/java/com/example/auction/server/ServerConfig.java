package com.example.auction.server;

import com.example.auction.protocol.Settings;
import com.example.auction.server.domain.LotSpec;
import com.example.auction.server.domain.LotSpecParser;
import io.aeron.CommonContext;

import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Server settings from environment variables, overridable by system properties.
 */
public record ServerConfig(
    String serverUri, int streamId, List<LotSpec> lots, long antiSnipingMs, String aeronDir, int maxOpenLots)
{
    public static final int DEFAULT_MAX_OPEN_LOTS = 50;

    public static final String DEFAULT_LOTS =
        "1|1920 Swiss pocket watch|1000000|50000|300;" +
        "2|Hanoi Old Quarter oil painting|500000|20000|420;" +
        "3|Signed acoustic guitar|2000000|100000|600";

    public static ServerConfig from(final Map<String, String> env, final Properties props)
    {
        final Settings settings = new Settings(env, props);
        return new ServerConfig(
            settings.string("AUCTION_SERVER_URI", "aeron:udp?endpoint=localhost:2000"),
            settings.integer("AUCTION_STREAM_ID", 1001),
            LotSpecParser.parse(settings.string("AUCTION_LOTS", DEFAULT_LOTS)),
            settings.number("AUCTION_ANTI_SNIPING_MS", 10_000L),
            settings.string("AUCTION_AERON_DIR", CommonContext.getAeronDirectoryName() + "-server"),
            positive(settings, "AUCTION_MAX_OPEN_LOTS", DEFAULT_MAX_OPEN_LOTS));
    }

    private static int positive(final Settings settings, final String envName, final int defaultValue)
    {
        final int value = settings.integer(envName, defaultValue);
        if (value <= 0)
        {
            throw new IllegalArgumentException(
                envName + " (-D" + Settings.propertyName(envName) + ") must be > 0 but was " + value);
        }
        return value;
    }

    /**
     * Config with the default open-lot limit.
     */
    public ServerConfig(
        final String serverUri, final int streamId, final List<LotSpec> lots, final long antiSnipingMs,
        final String aeronDir)
    {
        this(serverUri, streamId, lots, antiSnipingMs, aeronDir, DEFAULT_MAX_OPEN_LOTS);
    }

    public static ServerConfig fromSystem()
    {
        return from(System.getenv(), System.getProperties());
    }
}
