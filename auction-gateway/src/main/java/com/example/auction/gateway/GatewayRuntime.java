package com.example.auction.gateway;

import com.example.auction.gateway.aeron.GatewayAgent;
import com.example.auction.gateway.core.GatewayBridge;
import com.example.auction.gateway.core.InboundCommand;
import com.example.auction.gateway.core.PendingRequests;
import com.example.auction.gateway.http.StaticFileServer;
import com.example.auction.gateway.json.ReplyJson;
import com.example.auction.gateway.mqtt.MqttConnector;
import com.example.auction.gateway.mqtt.MqttPort;
import io.aeron.Aeron;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.ManyToOneConcurrentArrayQueue;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.agrona.concurrent.SystemEpochClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Embedded media driver + Aeron client + gateway agent + MQTT connection. {@code main} and the
 * integration tests share this wiring.
 */
public final class GatewayRuntime implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(GatewayRuntime.class);
    private static final int COMMAND_QUEUE_CAPACITY = 4096;

    private final ManyToOneConcurrentArrayQueue<InboundCommand> commands =
        new ManyToOneConcurrentArrayQueue<>(COMMAND_QUEUE_CAPACITY);
    private final MediaDriver mediaDriver;
    private final Aeron aeron;
    private final GatewayAgent agent;
    private final AgentRunner agentRunner;
    private final Thread agentThread;
    private final MqttPort mqtt;
    private final StaticFileServer httpServer;

    private GatewayRuntime(final GatewayConfig config, final MqttConnector connector)
    {
        mediaDriver = MediaDriver.launchEmbedded(new MediaDriver.Context()
            .aeronDirectoryName(config.aeronDir())
            .dirDeleteOnStart(true)
            .dirDeleteOnShutdown(true)
            .threadingMode(ThreadingMode.SHARED));
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(mediaDriver.aeronDirectoryName()));
        mqtt = connector.connect(this::offerCommand);

        final GatewayBridge bridge = new GatewayBridge(
            mqtt, new PendingRequests(config.requestTimeoutMs()), SystemEpochClock.INSTANCE);
        agent = new GatewayAgent(aeron, config.serverUri(), config.gatewayUri(), config.streamId(), bridge, commands,
            SystemEpochClock.INSTANCE);
        agentRunner = new AgentRunner(
            new SleepingMillisIdleStrategy(1), ex -> LOG.error("gateway agent error", ex), null, agent);
        agentThread = AgentRunner.startOnThread(agentRunner);
        httpServer = StaticFileServer.start(config.httpPort(), "web");
        LOG.info("auction gateway started, aeron dir {}", mediaDriver.aeronDirectoryName());
    }

    public static GatewayRuntime start(final GatewayConfig config, final MqttConnector connector)
    {
        return new GatewayRuntime(config, connector);
    }

    /**
     * Called from the MQTT thread. Hands the command to the agent, or answers SERVER_BUSY if the queue is full.
     */
    public void offerCommand(final String bidderId, final byte[] payload)
    {
        if (!commands.offer(new InboundCommand(bidderId, payload)))
        {
            LOG.warn("command queue full, rejecting command from {}", bidderId);
            mqtt.publish(GatewayBridge.replyTopic(bidderId), ReplyJson.error(null, "SERVER_BUSY", "gateway busy"));
        }
    }

    public boolean isReady()
    {
        return agent.state() == GatewayAgent.State.READY;
    }

    public String aeronDirectoryName()
    {
        return mediaDriver.aeronDirectoryName();
    }

    public int httpPort()
    {
        return httpServer.port();
    }

    public Thread agentThread()
    {
        return agentThread;
    }

    @Override
    public void close()
    {
        CloseHelper.quietCloseAll(httpServer, agentRunner, mqtt instanceof AutoCloseable c ? c : null, aeron, mediaDriver);
        LOG.info("auction gateway stopped");
    }
}
