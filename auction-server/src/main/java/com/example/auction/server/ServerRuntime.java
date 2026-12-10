package com.example.auction.server;

import com.example.auction.server.domain.AuctionBook;
import com.example.auction.server.transport.ServerAgent;
import io.aeron.Aeron;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.EpochClock;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.agrona.concurrent.SystemEpochClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Embedded media driver + Aeron client + server agent. {@code main} and the integration tests
 * both use this, so tests run the same wiring as production.
 */
public final class ServerRuntime implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(ServerRuntime.class);

    private final MediaDriver mediaDriver;
    private final Aeron aeron;
    private final AgentRunner agentRunner;
    private final Thread agentThread;

    private ServerRuntime(final MediaDriver mediaDriver, final Aeron aeron, final AgentRunner agentRunner)
    {
        this.mediaDriver = mediaDriver;
        this.aeron = aeron;
        this.agentRunner = agentRunner;
        this.agentThread = AgentRunner.startOnThread(agentRunner);
    }

    public static ServerRuntime start(final ServerConfig config)
    {
        return start(config, SystemEpochClock.INSTANCE);
    }

    public static ServerRuntime start(final ServerConfig config, final EpochClock clock)
    {
        final MediaDriver mediaDriver = MediaDriver.launchEmbedded(new MediaDriver.Context()
            .aeronDirectoryName(config.aeronDir())
            .dirDeleteOnStart(true)
            .dirDeleteOnShutdown(true)
            .threadingMode(ThreadingMode.SHARED));
        final Aeron aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(mediaDriver.aeronDirectoryName()));

        final AuctionBook book = new AuctionBook(
            config.lots(), clock.time(), config.antiSnipingMs(), config.maxOpenLots());
        final ServerAgent agent = new ServerAgent(aeron, config.serverUri(), config.streamId(), book, clock);
        final AgentRunner runner = new AgentRunner(
            new SleepingMillisIdleStrategy(1), ex -> LOG.error("server agent error", ex), null, agent);

        LOG.info("auction server started: {} lots, aeron dir {}", config.lots().size(), mediaDriver.aeronDirectoryName());
        return new ServerRuntime(mediaDriver, aeron, runner);
    }

    public String aeronDirectoryName()
    {
        return mediaDriver.aeronDirectoryName();
    }

    public Thread agentThread()
    {
        return agentThread;
    }

    @Override
    public void close()
    {
        CloseHelper.quietCloseAll(agentRunner, aeron, mediaDriver);
        LOG.info("auction server stopped");
    }
}
