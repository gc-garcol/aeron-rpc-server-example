package com.example.auction.server;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ServerConfigTest
{
    @Test
    void usesDefaultsWhenNothingConfigured()
    {
        final ServerConfig config = ServerConfig.from(Map.of(), new Properties());

        assertThat(config.serverUri()).isEqualTo("aeron:udp?endpoint=localhost:2000");
        assertThat(config.streamId()).isEqualTo(1001);
        assertThat(config.antiSnipingMs()).isEqualTo(10_000L);
        assertThat(config.lots()).hasSize(3);
        assertThat(config.aeronDir()).endsWith("-server");
    }

    @Test
    void systemPropertyOverridesEnvironment()
    {
        final Properties props = new Properties();
        props.setProperty("auction.anti.sniping.ms", "7000");

        final ServerConfig config = ServerConfig.from(Map.of("AUCTION_ANTI_SNIPING_MS", "5000"), props);

        assertThat(config.antiSnipingMs()).isEqualTo(7_000L);
    }

    @Test
    void rejectsNonNumericValueNamingTheKey()
    {
        assertThatThrownBy(() -> ServerConfig.from(Map.of("AUCTION_STREAM_ID", "abc"), new Properties()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("AUCTION_STREAM_ID");
    }
}
