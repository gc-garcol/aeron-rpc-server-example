package com.example.auction.gateway.mqtt;

/**
 * Outbound side of the MQTT broker connection.
 */
@FunctionalInterface
public interface MqttPort
{
    /**
     * Publishes with QoS 1, not retained. Must not block the caller for long.
     */
    void publish(String topic, String json);
}
