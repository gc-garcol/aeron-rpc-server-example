package com.example.auction.gateway;

import com.example.auction.gateway.mqtt.PahoMqttPort;
import org.agrona.concurrent.ShutdownSignalBarrier;

public final class GatewayMain
{
    private GatewayMain()
    {
    }

    public static void main(final String[] args)
    {
        final GatewayConfig config = GatewayConfig.fromSystem();
        try (ShutdownSignalBarrier barrier = new ShutdownSignalBarrier();
            GatewayRuntime ignored = GatewayRuntime.start(
                config, PahoMqttPort.connector(config.mqttUrl(), config.mqttClientId())))
        {
            barrier.await();
        }
    }
}
