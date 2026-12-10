package com.example.auction.gateway;

import com.example.auction.protocol.Settings;
import io.aeron.CommonContext;

import java.util.Map;
import java.util.Properties;

/**
 * Gateway settings from environment variables, overridable by system properties.
 *
 * @param httpPort port for the static FE; 0 picks a free port.
 */
public record GatewayConfig(
    String serverUri,
    String gatewayUri,
    int streamId,
    String mqttUrl,
    String mqttClientId,
    long requestTimeoutMs,
    int httpPort,
    String aeronDir)
{
    public static GatewayConfig from(final Map<String, String> env, final Properties props)
    {
        final Settings settings = new Settings(env, props);
        return new GatewayConfig(
            settings.string("AUCTION_SERVER_URI", "aeron:udp?endpoint=localhost:2000"),
            settings.string("AUCTION_GATEWAY_URI", "aeron:udp?endpoint=localhost:2001"),
            settings.integer("AUCTION_STREAM_ID", 1001),
            settings.string("AUCTION_MQTT_URL", "tcp://localhost:1883"),
            settings.string("AUCTION_MQTT_CLIENT_ID", "auction-gateway"),
            settings.number("AUCTION_REQUEST_TIMEOUT_MS", 2_000L),
            settings.integer("AUCTION_HTTP_PORT", 8080),
            settings.string("AUCTION_AERON_DIR", CommonContext.getAeronDirectoryName() + "-gateway"));
    }

    public static GatewayConfig fromSystem()
    {
        return from(System.getenv(), System.getProperties());
    }
}
