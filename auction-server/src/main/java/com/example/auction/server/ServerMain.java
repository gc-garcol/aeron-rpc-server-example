package com.example.auction.server;

import org.agrona.concurrent.ShutdownSignalBarrier;

public final class ServerMain
{
    private ServerMain()
    {
    }

    public static void main(final String[] args)
    {
        try (ShutdownSignalBarrier barrier = new ShutdownSignalBarrier();
            ServerRuntime ignored = ServerRuntime.start(ServerConfig.fromSystem()))
        {
            barrier.await();
        }
    }
}
