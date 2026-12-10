package com.example.auction.gateway.mqtt;

import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
class PahoMqttPortIT
{
    @Container
    static final EmqxContainer EMQX = new EmqxContainer();

    private final List<String> received = new CopyOnWriteArrayList<>();
    private final String clientId = "gw-" + UUID.randomUUID();
    private PahoMqttPort port;
    private MqttClient testClient;

    @BeforeEach
    void connect() throws Exception
    {
        port = PahoMqttPort.connect(EMQX.mqttUrl(), clientId,
            (bidderId, payload) -> received.add(bidderId + ":" + new String(payload, StandardCharsets.UTF_8)));
        await().atMost(Duration.ofSeconds(10)).until(port::isSubscribed);

        testClient = new MqttClient(EMQX.mqttUrl(), "test-" + UUID.randomUUID(), new MemoryPersistence());
        final MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        testClient.connect(options);
    }

    @AfterEach
    void close() throws Exception
    {
        port.close();
        testClient.disconnect();
        testClient.close();
    }

    @Test
    void deliversCommandWithBidderIdFromTopic() throws Exception
    {
        testClient.publish("auction/cmd/bid-A", "{\"x\":1}".getBytes(StandardCharsets.UTF_8), 1, false);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(received).containsExactly("bid-A:{\"x\":1}"));
    }

    @Test
    void publishesToTopic() throws Exception
    {
        final List<String> events = new CopyOnWriteArrayList<>();
        testClient.subscribe("auction/events", 1,
            (topic, message) -> events.add(new String(message.getPayload(), StandardCharsets.UTF_8)));

        port.publish("auction/events", "{\"type\":\"LOT_UPDATED\",\"name\":\"Đồng hồ\"}");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(events).containsExactly("{\"type\":\"LOT_UPDATED\",\"name\":\"Đồng hồ\"}"));
    }

    @Test
    void resubscribesAfterConnectionLoss() throws Exception
    {
        final int connectionsBefore = port.connectionCount();

        EMQX.kickClient(clientId);

        await().atMost(Duration.ofSeconds(15)).until(() -> port.connectionCount() > connectionsBefore);
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(300)).until(() -> {
            testClient.publish("auction/cmd/bid-B", "again".getBytes(StandardCharsets.UTF_8), 1, false);
            return received.contains("bid-B:again");
        });
    }
}
