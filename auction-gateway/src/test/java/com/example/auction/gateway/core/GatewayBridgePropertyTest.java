package com.example.auction.gateway.core;

import org.agrona.concurrent.CachedEpochClock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * P-5: every request the gateway receives gets exactly one reply, whatever the interleaving of
 * responses (on time, late, duplicated), timeouts, send failures and disconnects.
 */
class GatewayBridgePropertyTest
{
    static LongStream seeds()
    {
        return LongStream.range(0, 50);
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void everyValidRequestGetsExactlyOneReply(final long seed)
    {
        final Random random = new Random(seed);
        final FakeMqttPort mqtt = new FakeMqttPort();
        final CapturingSink sink = new CapturingSink();
        final CachedEpochClock clock = new CachedEpochClock();
        final GatewayBridge bridge = new GatewayBridge(mqtt, new PendingRequests(2_000L), clock);
        final List<Long> correlationsSeen = new ArrayList<>();
        int requests = 0;

        for (int step = 0; step < 300; step++)
        {
            switch (random.nextInt(8))
            {
                case 0, 1, 2 ->
                {
                    final String requestId = "r" + requests++;
                    final String bidder = "bid-" + random.nextInt(4);
                    final String json = random.nextInt(5) == 0
                        ? "{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"" + requestId + "\"}"
                        : random.nextInt(8) == 0
                            ? "{\"type\":\"PLACE_BID\",\"requestId\":\"" + requestId + "\",\"amount\":1.5}"
                            : "{\"type\":\"PLACE_BID\",\"requestId\":\"" + requestId + "\",\"lotId\":1," +
                                "\"amount\":" + (1 + random.nextInt(1000)) + ",\"bidderName\":\"N\"}";
                    sink.accept = random.nextInt(10) != 0;
                    final int before = sink.messages.size();
                    bridge.onCommand(new InboundCommand(bidder, json.getBytes(StandardCharsets.UTF_8)), sink,
                        random.nextInt(10) != 0);
                    if (sink.messages.size() > before)
                    {
                        correlationsSeen.add(sink.correlationOf(sink.messages.size() - 1));
                    }
                }
                case 3, 4 ->
                {
                    if (!correlationsSeen.isEmpty())
                    {
                        final long correlation = correlationsSeen.get(random.nextInt(correlationsSeen.size()));
                        switch (random.nextInt(3))
                        {
                            case 0 -> bridge.onBidAccepted(correlation, 1, 10L, 20L);
                            case 1 -> bridge.onBidRejected(correlation, 1, "BID_TOO_LOW", 30L);
                            default -> bridge.onSnapshot(correlation, 1L, List.of());
                        }
                    }
                }
                case 5 -> bridge.onBidAccepted(1_000_000L + random.nextInt(1000), 1, 1L, 1L);
                case 6 ->
                {
                    clock.advance(random.nextInt(1_500));
                    bridge.onTimer();
                }
                default ->
                {
                    if (random.nextInt(10) == 0)
                    {
                        bridge.onServerDisconnected();
                    }
                    else
                    {
                        bridge.onLotUpdated(new LotUpdate(1, 1L, 2L, 3L, 1, false, "x", "y"));
                    }
                }
            }
        }
        clock.advance(10_000L);
        bridge.onTimer();

        final Map<String, Integer> repliesPerRequest = new HashMap<>();
        for (final FakeMqttPort.Published published : mqtt.published)
        {
            if (published.topic().startsWith("auction/reply/"))
            {
                repliesPerRequest.merge(published.json().get("requestId").asText(), 1, Integer::sum);
            }
        }
        assertThat(repliesPerRequest).hasSize(requests);
        assertThat(repliesPerRequest.values()).containsOnly(1);
    }
}
