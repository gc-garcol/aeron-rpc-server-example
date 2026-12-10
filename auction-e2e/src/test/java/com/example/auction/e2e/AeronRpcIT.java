package com.example.auction.e2e;

import com.example.auction.gateway.GatewayConfig;
import com.example.auction.gateway.GatewayRuntime;
import com.example.auction.server.ServerConfig;
import com.example.auction.server.ServerRuntime;
import com.example.auction.server.domain.LotSpecParser;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Server and gateway runtimes in one JVM, each with its own embedded media driver, talking over
 * real UDP on localhost. MQTT is replaced by {@link RecordingMqttPort}.
 */
class AeronRpcIT
{
    @TempDir
    Path dir;

    private final int serverPort = TestPorts.freeUdpPort();
    private final int gatewayPort = TestPorts.freeUdpPort();
    private final RecordingMqttPort mqtt = new RecordingMqttPort();
    private final List<AutoCloseable> toClose = new ArrayList<>();
    private GatewayRuntime gateway;

    @AfterEach
    void closeAll() throws Exception
    {
        for (final AutoCloseable closeable : toClose.reversed())
        {
            closeable.close();
        }
    }

    @Test
    void gatewayBecomesReadyOnlyAfterServerConnectsBack() throws InterruptedException
    {
        startGateway();
        Thread.sleep(500);
        assertThat(gateway.isReady()).isFalse();

        startServer();

        await().atMost(Duration.ofSeconds(5)).until(gateway::isReady);
    }

    @Test
    void serverKeepsServingAfterFirstResponse()
    {
        startServer();
        startGateway();
        await().atMost(Duration.ofSeconds(5)).until(gateway::isReady);

        for (int i = 0; i < 200; i++)
        {
            final String bidder = i % 2 == 0 ? "bid-A" : "bid-B";
            command(bidder, bid("r" + i, 1, 100 + i * 10L));
        }

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(mqtt.replies("bid-A", "BID_ACCEPTED").size() + mqtt.replies("bid-B", "BID_ACCEPTED").size())
                .isEqualTo(200));
        assertThat(mqtt.replies("bid-A", "BID_REJECTED")).isEmpty();
        assertThat(mqtt.replies("bid-B", "ERROR")).isEmpty();
    }

    @Test
    void repliesAreMatchedToRequestsByCorrelation()
    {
        startServer();
        startGateway();
        await().atMost(Duration.ofSeconds(5)).until(gateway::isReady);

        command("bid-A", bid("r1", 1, 100L));
        command("bid-B", "{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"r2\"}");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(mqtt.repliesTo("bid-A")).singleElement().satisfies(json -> {
                assertThat(json.get("type").asText()).isEqualTo("BID_ACCEPTED");
                assertThat(json.get("requestId").asText()).isEqualTo("r1");
            });
            assertThat(mqtt.repliesTo("bid-B")).singleElement().satisfies(json -> {
                assertThat(json.get("type").asText()).isEqualTo("SNAPSHOT");
                assertThat(json.get("requestId").asText()).isEqualTo("r2");
                assertThat(json.get("lots")).hasSize(2);
            });
        });
    }

    @Test
    void runtimesReleaseThreadsAndAeronDirectoriesOnClose() throws Exception
    {
        final ServerRuntime server = ServerRuntime.start(serverConfig());
        final GatewayRuntime gw = GatewayRuntime.start(gatewayConfig(), handler -> mqtt);
        await().atMost(Duration.ofSeconds(5)).until(gw::isReady);

        gw.close();
        server.close();

        assertThat(gw.agentThread().isAlive()).isFalse();
        assertThat(server.agentThread().isAlive()).isFalse();
        assertThat(Files.exists(Path.of(gw.aeronDirectoryName()))).isFalse();
        assertThat(Files.exists(Path.of(server.aeronDirectoryName()))).isFalse();
    }

    @Test
    void gatewayReconnectsAfterServerRestart() throws Exception
    {
        final ServerRuntime first = ServerRuntime.start(serverConfig());
        startGateway();
        await().atMost(Duration.ofSeconds(5)).until(gateway::isReady);

        first.close();
        await().atMost(Duration.ofSeconds(30)).until(() -> !gateway.isReady());
        command("bid-A", bid("down", 1, 100L));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(mqtt.replies("bid-A", "ERROR")).singleElement().satisfies(json -> {
                assertThat(json.get("requestId").asText()).isEqualTo("down");
                assertThat(json.get("code").asText()).isEqualTo("SERVER_UNAVAILABLE");
            }));

        startServer();
        await().atMost(Duration.ofSeconds(30)).until(gateway::isReady);
        command("bid-A", bid("up", 1, 100L));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(mqtt.replies("bid-A", "BID_ACCEPTED"))
                .extracting(json -> json.get("requestId").asText())
                .containsExactly("up"));
    }

    private void startServer()
    {
        toClose.add(ServerRuntime.start(serverConfig()));
    }

    private void startGateway()
    {
        gateway = GatewayRuntime.start(gatewayConfig(), handler -> mqtt);
        toClose.add(gateway);
    }

    private ServerConfig serverConfig()
    {
        return new ServerConfig("aeron:udp?endpoint=localhost:" + serverPort, 1001,
            LotSpecParser.parse("1|Lô 1|100|10|3600;2|Lô 2|1000|100|3600"), 10_000L,
            dir.resolve("server-" + System.nanoTime()).toString());
    }

    private GatewayConfig gatewayConfig()
    {
        return new GatewayConfig("aeron:udp?endpoint=localhost:" + serverPort,
            "aeron:udp?endpoint=localhost:" + gatewayPort, 1001, "tcp://unused:1883", "gw", 2_000L, 0,
            dir.resolve("gateway").toString());
    }

    private void command(final String bidderId, final String json)
    {
        gateway.offerCommand(bidderId, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String bid(final String requestId, final int lotId, final long amount)
    {
        return "{\"type\":\"PLACE_BID\",\"requestId\":\"" + requestId + "\",\"lotId\":" + lotId + ",\"amount\":" +
            amount + ",\"bidderName\":\"Tester\"}";
    }

    @SuppressWarnings("unused")
    private static String text(final JsonNode json, final String field)
    {
        return json.get(field).asText();
    }
}
