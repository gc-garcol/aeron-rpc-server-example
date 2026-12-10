package com.example.auction.gateway.mqtt;

/**
 * Creates the broker connection. Incoming commands are handed to {@code onCommand} from the
 * MQTT client's own thread.
 */
@FunctionalInterface
public interface MqttConnector
{
    @FunctionalInterface
    interface CommandHandler
    {
        void onCommand(String bidderId, byte[] payload);
    }

    MqttPort connect(CommandHandler onCommand);
}
