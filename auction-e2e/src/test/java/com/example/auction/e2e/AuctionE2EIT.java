package com.example.auction.e2e;

import com.example.auction.gateway.GatewayConfig;
import com.example.auction.gateway.GatewayRuntime;
import com.example.auction.gateway.mqtt.PahoMqttPort;
import com.example.auction.server.ServerConfig;
import com.example.auction.server.ServerRuntime;
import com.example.auction.server.domain.LotSpecParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Whole system: two MQTT clients play two browser tabs → EMQX → gateway → Aeron UDP → server and back.
 */
@Testcontainers(disabledWithoutDocker = true)
class AuctionE2EIT
{
    @Container
    static final GenericContainer<?> EMQX =
        new GenericContainer<>(DockerImageName.parse(System.getProperty("emqx.image", "emqx/emqx:5.10.6")))
            .withExposedPorts(1883, 18083)
            .waitingFor(Wait.forHttp("/status").forPort(18083).forStatusCode(200)
                .withStartupTimeout(Duration.ofMinutes(2)));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    static Path dir;

    private static ServerRuntime server;
    private static GatewayRuntime gateway;
    private static Tab tabA;
    private static Tab tabB;

    @BeforeAll
    static void startSystem() throws Exception
    {
        final String mqttUrl = "tcp://" + EMQX.getHost() + ":" + EMQX.getMappedPort(1883);
        final int serverPort = TestPorts.freeUdpPort();
        final int gatewayPort = TestPorts.freeUdpPort();
        server = ServerRuntime.start(new ServerConfig("aeron:udp?endpoint=localhost:" + serverPort, 1001,
            LotSpecParser.parse("1|Đồng hồ cổ|100|10|3600;2|Tranh|1000|100|3600;3|Đàn|5000|500|3600"), 10_000L,
            dir.resolve("server").toString()));
        final GatewayConfig gatewayConfig = new GatewayConfig("aeron:udp?endpoint=localhost:" + serverPort,
            "aeron:udp?endpoint=localhost:" + gatewayPort, 1001, mqttUrl, "gw-" + UUID.randomUUID(), 2_000L, 0,
            dir.resolve("gateway").toString());
        gateway = GatewayRuntime.start(gatewayConfig,
            PahoMqttPort.connector(gatewayConfig.mqttUrl(), gatewayConfig.mqttClientId()));

        tabA = new Tab(mqttUrl, "bid-A");
        tabB = new Tab(mqttUrl, "bid-B");
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(500)).until(() -> {
            tabA.send("{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"warmup\"}");
            return !tabA.replies("SNAPSHOT").isEmpty();
        });
        tabA.clear();
        tabB.clear();
    }

    @AfterAll
    static void stopSystem() throws Exception
    {
        tabA.close();
        tabB.close();
        gateway.close();
        server.close();
    }

    @Test
    void acceptedBidFromOneTabReachesOtherTabWithinOneSecond() throws Exception
    {
        tabA.send(bid("e2e-1", 1, 100L, "An"));

        await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
            assertThat(tabB.events("LOT_UPDATED")).anySatisfy(json -> {
                assertThat(json.get("lotId").asInt()).isEqualTo(1);
                assertThat(json.get("leaderName").asText()).isEqualTo("An");
                assertThat(json.get("currentPrice").asLong()).isEqualTo(100L);
            }));
        await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
            assertThat(tabA.replies("BID_ACCEPTED"))
                .anySatisfy(json -> assertThat(json.get("requestId").asText()).isEqualTo("e2e-1")));
    }

    @Test
    void rejectedBidIsVisibleOnlyToSender() throws Exception
    {
        final int eventsBefore = tabB.events.size();
        final int repliesBefore = tabB.replies.size();

        tabA.send(bid("e2e-low", 2, 1L, "An"));

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
            assertThat(tabA.replies("BID_REJECTED")).anySatisfy(json -> {
                assertThat(json.get("requestId").asText()).isEqualTo("e2e-low");
                assertThat(json.get("reason").asText()).isEqualTo("BID_TOO_LOW");
                assertThat(json.get("minNextBid").asLong()).isEqualTo(1_000L);
            }));
        Thread.sleep(500);
        assertThat(tabB.events.subList(eventsBefore, tabB.events.size()))
            .noneSatisfy(json -> assertThat(json.get("lotId").asInt()).isEqualTo(2));
        assertThat(tabB.replies).hasSize(repliesBefore);
    }

    @Test
    void newClientReceivesSnapshot() throws Exception
    {
        try (Tab newcomer = new Tab("tcp://" + EMQX.getHost() + ":" + EMQX.getMappedPort(1883), "bid-C"))
        {
            newcomer.send("{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"hello\"}");

            await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
                assertThat(newcomer.replies("SNAPSHOT")).singleElement().satisfies(json -> {
                    assertThat(json.get("requestId").asText()).isEqualTo("hello");
                    // Other tests in this class may have created lots; the configured ones always come first.
                    final List<String> names = new ArrayList<>();
                    json.get("lots").forEach(lot -> names.add(lot.get("name").asText()));
                    assertThat(names).startsWith("Đồng hồ cổ", "Tranh", "Đàn");
                }));
        }
    }

    @Test
    void createdLotIsBroadcastAndOpenToOtherBidders() throws Exception
    {
        tabA.send("{\"type\":\"CREATE_LOT\",\"requestId\":\"e2e-create\",\"name\":\"Bình gốm\"," +
            "\"startingPrice\":2000,\"minIncrement\":200,\"durationSeconds\":600,\"sellerName\":\"An\"}");

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
            assertThat(tabA.replies("LOT_CREATED")).anySatisfy(json ->
                assertThat(json.get("requestId").asText()).isEqualTo("e2e-create")));
        final int lotId = tabA.replies("LOT_CREATED").stream()
            .filter(json -> json.get("requestId").asText().equals("e2e-create"))
            .findFirst().orElseThrow().get("lotId").asInt();
        assertThat(lotId).isGreaterThan(3);
        await().atMost(Duration.ofSeconds(1)).untilAsserted(() ->
            assertThat(tabB.events("LOT_OPENED")).anySatisfy(json -> {
                assertThat(json.get("lotId").asInt()).isEqualTo(lotId);
                assertThat(json.get("name").asText()).isEqualTo("Bình gốm");
                assertThat(json.get("sellerId").asText()).isEqualTo("bid-A");
                assertThat(json.get("sellerName").asText()).isEqualTo("An");
                assertThat(json.get("minNextBid").asLong()).isEqualTo(2_000L);
            }));

        tabB.send(bid("e2e-new-lot-bid", lotId, 2_000L, "Bình"));
        tabA.send(bid("e2e-own-lot-bid", lotId, 5_000L, "An"));

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
            assertThat(tabB.replies("BID_ACCEPTED")).anySatisfy(json -> {
                assertThat(json.get("requestId").asText()).isEqualTo("e2e-new-lot-bid");
                assertThat(json.get("lotId").asInt()).isEqualTo(lotId);
            }));
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
            assertThat(tabA.replies("BID_REJECTED")).anySatisfy(json -> {
                assertThat(json.get("requestId").asText()).isEqualTo("e2e-own-lot-bid");
                assertThat(json.get("reason").asText()).isEqualTo("OWN_LOT");
            }));
    }

    private static String bid(final String requestId, final int lotId, final long amount, final String name)
    {
        return "{\"type\":\"PLACE_BID\",\"requestId\":\"" + requestId + "\",\"lotId\":" + lotId + ",\"amount\":" +
            amount + ",\"bidderName\":\"" + name + "\"}";
    }

    /**
     * A browser tab: subscribes to the broadcast topic and its own reply topic, like app.js does.
     */
    private static final class Tab implements AutoCloseable
    {
        private final MqttClient client;
        private final String bidderId;
        final List<JsonNode> events = new CopyOnWriteArrayList<>();
        final List<JsonNode> replies = new CopyOnWriteArrayList<>();

        Tab(final String mqttUrl, final String bidderId) throws Exception
        {
            this.bidderId = bidderId;
            client = new MqttClient(mqttUrl, "tab-" + bidderId + "-" + UUID.randomUUID(), new MemoryPersistence());
            final MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(true);
            client.connect(options);
            client.subscribe("auction/events", 1, (topic, message) -> events.add(MAPPER.readTree(message.getPayload())));
            client.subscribe("auction/reply/" + bidderId, 1,
                (topic, message) -> replies.add(MAPPER.readTree(message.getPayload())));
        }

        void send(final String json) throws Exception
        {
            client.publish("auction/cmd/" + bidderId, json.getBytes(StandardCharsets.UTF_8), 1, false);
        }

        List<JsonNode> replies(final String type)
        {
            return replies.stream().filter(json -> json.get("type").asText().equals(type)).toList();
        }

        List<JsonNode> events(final String type)
        {
            return events.stream().filter(json -> json.get("type").asText().equals(type)).toList();
        }

        void clear()
        {
            events.clear();
            replies.clear();
        }

        @Override
        public void close() throws Exception
        {
            client.disconnect();
            client.close();
        }
    }
}
