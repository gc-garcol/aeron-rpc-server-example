package com.example.auction.gateway.mqtt;

import com.example.auction.gateway.core.GatewayBridge;
import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * EMQX connection with Paho's async client. Keeps trying until the first connect succeeds, then relies
 * on Paho's automatic reconnect; every (re)connect re-subscribes to {@code auction/cmd/+}.
 * Incoming commands are handed to the handler on Paho's callback thread.
 */
public final class PahoMqttPort implements MqttPort, AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(PahoMqttPort.class);
    private static final int QOS = 1;
    private static final long INITIAL_RETRY_MS = 2_000L;

    private final MqttAsyncClient client;
    private final MqttConnectOptions options = new MqttConnectOptions();
    private final MqttConnector.CommandHandler onCommand;
    private final ScheduledExecutorService retry = Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread thread = new Thread(r, "mqtt-connect-retry");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger connections = new AtomicInteger();
    private volatile boolean subscribed;
    private volatile boolean closed;

    private PahoMqttPort(final String url, final String clientId, final MqttConnector.CommandHandler onCommand)
        throws MqttException
    {
        this.onCommand = onCommand;
        this.client = new MqttAsyncClient(url, clientId, new MemoryPersistence());
        options.setCleanSession(true);
        options.setAutomaticReconnect(true);
        options.setMaxReconnectDelay(5_000);
        options.setKeepAliveInterval(10);
        options.setMaxInflight(1_000);
        client.setCallback(new Callback());
    }

    public static PahoMqttPort connect(final String url, final String clientId,
        final MqttConnector.CommandHandler onCommand)
    {
        try
        {
            final PahoMqttPort port = new PahoMqttPort(url, clientId, onCommand);
            port.connectUntilSuccessful();
            return port;
        }
        catch (final MqttException ex)
        {
            throw new IllegalStateException("cannot create MQTT client for " + url, ex);
        }
    }

    public static MqttConnector connector(final String url, final String clientId)
    {
        return onCommand -> connect(url, clientId, onCommand);
    }

    public boolean isSubscribed()
    {
        return subscribed && client.isConnected();
    }

    /**
     * Number of successful connects so far (initial connect included).
     */
    public int connectionCount()
    {
        return connections.get();
    }

    @Override
    public void publish(final String topic, final String json)
    {
        try
        {
            client.publish(topic, json.getBytes(StandardCharsets.UTF_8), QOS, false);
        }
        catch (final MqttException ex)
        {
            LOG.warn("MQTT publish to {} dropped: {}", topic, ex.getMessage());
        }
    }

    @Override
    public void close()
    {
        closed = true;
        retry.shutdownNow();
        try
        {
            if (client.isConnected())
            {
                client.disconnect().waitForCompletion(2_000);
            }
            client.close();
        }
        catch (final MqttException ex)
        {
            LOG.warn("MQTT close: {}", ex.getMessage());
        }
    }

    private void connectUntilSuccessful()
    {
        if (closed)
        {
            return;
        }
        try
        {
            client.connect(options, null, new IMqttActionListener()
            {
                @Override
                public void onSuccess(final IMqttToken token)
                {
                    LOG.info("connected to MQTT broker {}", client.getServerURI());
                }

                @Override
                public void onFailure(final IMqttToken token, final Throwable ex)
                {
                    LOG.warn("MQTT connect to {} failed ({}), retrying", client.getServerURI(), ex.getMessage());
                    scheduleConnect();
                }
            });
        }
        catch (final MqttException ex)
        {
            LOG.warn("MQTT connect failed ({}), retrying", ex.getMessage());
            scheduleConnect();
        }
    }

    private void scheduleConnect()
    {
        if (!closed)
        {
            retry.schedule(this::connectUntilSuccessful, INITIAL_RETRY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private final class Callback implements MqttCallbackExtended
    {
        @Override
        public void connectComplete(final boolean reconnect, final String serverUri)
        {
            connections.incrementAndGet();
            try
            {
                client.subscribe(GatewayBridge.COMMAND_TOPIC_FILTER, QOS, null, new IMqttActionListener()
                {
                    @Override
                    public void onSuccess(final IMqttToken token)
                    {
                        subscribed = true;
                        LOG.info("subscribed to {} ({})", GatewayBridge.COMMAND_TOPIC_FILTER,
                            reconnect ? "reconnect" : "first connect");
                    }

                    @Override
                    public void onFailure(final IMqttToken token, final Throwable ex)
                    {
                        LOG.error("subscribe to {} failed", GatewayBridge.COMMAND_TOPIC_FILTER, ex);
                    }
                });
            }
            catch (final MqttException ex)
            {
                LOG.error("subscribe to {} failed", GatewayBridge.COMMAND_TOPIC_FILTER, ex);
            }
        }

        @Override
        public void connectionLost(final Throwable cause)
        {
            subscribed = false;
            LOG.warn("MQTT connection lost: {}", cause == null ? "unknown" : cause.getMessage());
        }

        @Override
        public void messageArrived(final String topic, final MqttMessage message)
        {
            if (!topic.startsWith(GatewayBridge.COMMAND_TOPIC_PREFIX))
            {
                return;
            }
            onCommand.onCommand(topic.substring(GatewayBridge.COMMAND_TOPIC_PREFIX.length()), message.getPayload());
        }

        @Override
        public void deliveryComplete(final IMqttDeliveryToken token)
        {
        }
    }
}
