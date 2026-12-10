package com.example.auction.gateway.core;

import com.example.auction.gateway.mqtt.MqttPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

final class FakeMqttPort implements MqttPort
{
    private static final ObjectMapper MAPPER = new ObjectMapper();

    record Published(String topic, JsonNode json)
    {
    }

    final List<Published> published = new ArrayList<>();

    @Override
    public void publish(final String topic, final String json)
    {
        try
        {
            published.add(new Published(topic, MAPPER.readTree(json)));
        }
        catch (final Exception ex)
        {
            throw new AssertionError("bridge published invalid JSON: " + json, ex);
        }
    }

    List<Published> on(final String topic)
    {
        return published.stream().filter(p -> p.topic().equals(topic)).toList();
    }

    Published last()
    {
        return published.getLast();
    }
}
