package com.example.auction.gateway;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayConfigTest
{
    @Test
    void usesDefaultsWhenNothingConfigured()
    {
        final GatewayConfig config = GatewayConfig.from(Map.of(), new Properties());

        assertThat(config.serverUri()).isEqualTo("aeron:udp?endpoint=localhost:2000");
        assertThat(config.gatewayUri()).isEqualTo("aeron:udp?endpoint=localhost:2001");
        assertThat(config.streamId()).isEqualTo(1001);
        assertThat(config.mqttUrl()).isEqualTo("tcp://localhost:1883");
        assertThat(config.requestTimeoutMs()).isEqualTo(2_000L);
        assertThat(config.httpPort()).isEqualTo(8080);
        assertThat(config.aeronDir()).endsWith("-gateway");
    }

    @Test
    void readsTimeoutFromEnvironment()
    {
        final GatewayConfig config = GatewayConfig.from(Map.of("AUCTION_REQUEST_TIMEOUT_MS", "500"), new Properties());

        assertThat(config.requestTimeoutMs()).isEqualTo(500L);
    }
}
