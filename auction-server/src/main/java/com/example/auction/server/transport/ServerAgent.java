package com.example.auction.server.transport;

import com.example.auction.protocol.AeronSender;
import com.example.auction.server.domain.AuctionBook;
import io.aeron.Aeron;
import io.aeron.ExclusivePublication;
import io.aeron.FragmentAssembler;
import io.aeron.Subscription;
import org.agrona.CloseHelper;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.EpochClock;
import org.agrona.concurrent.YieldingIdleStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server duty cycle. Unlike the cookbook sample it never blocks: a return publication requested by
 * a ConnectRequest is attached as the response sink only once a later duty cycle sees it connected.
 * The auction book is only touched from this agent's thread.
 */
public final class ServerAgent implements Agent, ServerMessageHandler.ConnectionListener
{
    private static final Logger LOG = LoggerFactory.getLogger(ServerAgent.class);
    private static final int FRAGMENT_LIMIT = 10;

    private final Aeron aeron;
    private final String serverUri;
    private final int streamId;
    private final ServerMessageHandler handler;
    private final FragmentAssembler assembler;

    private Subscription subscription;
    private ExclusivePublication pendingPublication;
    private ExclusivePublication publication;

    public ServerAgent(
        final Aeron aeron, final String serverUri, final int streamId, final AuctionBook book, final EpochClock clock)
    {
        this.aeron = aeron;
        this.serverUri = serverUri;
        this.streamId = streamId;
        this.handler = new ServerMessageHandler(book, clock, this);
        this.assembler = new FragmentAssembler(new ServerAdapter(handler));
    }

    @Override
    public void onStart()
    {
        subscription = aeron.addSubscription(serverUri, streamId);
        LOG.info("server listening on {} stream {}", serverUri, streamId);
    }

    @Override
    public int doWork()
    {
        int work = subscription.poll(assembler, FRAGMENT_LIMIT);
        work += attachReturnChannelWhenConnected();
        work += handler.onTimer();
        return work;
    }

    @Override
    public void onConnectRequest(final String returnUri, final int returnStreamId)
    {
        handler.sink(null);
        CloseHelper.quietCloseAll(pendingPublication, publication);
        publication = null;
        pendingPublication = aeron.addExclusivePublication(returnUri, returnStreamId);
    }

    private int attachReturnChannelWhenConnected()
    {
        if (pendingPublication == null || !pendingPublication.isConnected())
        {
            return 0;
        }
        publication = pendingPublication;
        pendingPublication = null;
        handler.sink(AeronSender.forPublication(publication, new YieldingIdleStrategy()));
        LOG.info("return channel connected: {}", publication.channel());
        return 1;
    }

    @Override
    public void onClose()
    {
        CloseHelper.quietCloseAll(pendingPublication, publication, subscription);
    }

    @Override
    public String roleName()
    {
        return "auction-server";
    }
}
