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
public record ServerConfig(String serverUri, int streamId, List<LotSpec> lots, long antiSnipingMs, String aeronDir)
{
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
            settings.string("AUCTION_AERON_DIR", CommonContext.getAeronDirectoryName() + "-server"));
    }

    public static ServerConfig fromSystem()
    {
        return from(System.getenv(), System.getProperties());
    }
}
