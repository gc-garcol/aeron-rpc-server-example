package com.example.auction.e2e;

import com.example.auction.gateway.mqtt.MqttPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe stand-in for the broker: the gateway agent thread publishes, the test thread reads.
 */
final class RecordingMqttPort implements MqttPort
{
    private static final ObjectMapper MAPPER = new ObjectMapper();

    record Published(String topic, JsonNode json)
    {
    }

    final List<Published> published = new CopyOnWriteArrayList<>();

    @Override
    public void publish(final String topic, final String json)
    {
        try
        {
            published.add(new Published(topic, MAPPER.readTree(json)));
        }
        catch (final Exception ex)
        {
            throw new IllegalStateException(ex);
        }
    }

    List<JsonNode> repliesTo(final String bidderId)
    {
        return published.stream()
            .filter(p -> p.topic().equals("auction/reply/" + bidderId))
            .map(Published::json)
            .toList();
    }

    List<JsonNode> replies(final String bidderId, final String type)
    {
        return repliesTo(bidderId).stream().filter(j -> j.get("type").asText().equals(type)).toList();
    }
}
