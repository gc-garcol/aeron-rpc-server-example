package com.example.auction.gateway.core;

import com.example.auction.protocol.sbe.CreateLotRequestDecoder;
import com.example.auction.protocol.sbe.PlaceBidRequestDecoder;
import com.example.auction.protocol.sbe.SnapshotRequestDecoder;
import com.fasterxml.jackson.databind.JsonNode;
import org.agrona.concurrent.CachedEpochClock;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayBridgeTest
{
    private static final String REPLY_A = "auction/reply/bid-A";
    private static final String REPLY_SELLER = "auction/reply/seller-1";

    private final FakeMqttPort mqtt = new FakeMqttPort();
    private final CapturingSink sink = new CapturingSink();
    private final CachedEpochClock clock = new CachedEpochClock();
    private final PendingRequests pending = new PendingRequests(2_000L);
    private final GatewayBridge bridge = new GatewayBridge(mqtt, pending, clock);

    @Test
    void encodesPlaceBidAsSbeWithFreshCorrelation()
    {
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");
        sendBid("bid-A", "r2", 1, 1_300_000L, "An");

        assertThat(sink.messages).hasSize(2);
        assertThat(sink.templateId(0)).isEqualTo(PlaceBidRequestDecoder.TEMPLATE_ID);
        final PlaceBidRequestDecoder first = sink.placeBid(0);
        assertThat(first.lotId()).isEqualTo(1);
        assertThat(first.amount()).isEqualTo(1_200_000L);
        assertThat(first.bidderId()).isEqualTo("bid-A");
        assertThat(first.bidderName()).isEqualTo("An");
        assertThat(sink.correlationOf(0)).isNotEqualTo(sink.correlationOf(1));
        assertThat(mqtt.published).isEmpty();
    }

    @Test
    void publishesBidAcceptedToBidderReplyTopic()
    {
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");

        bridge.onBidAccepted(sink.correlationOf(0), 1, 1_200_000L, 305_000L);

        assertThat(mqtt.published).hasSize(1);
        assertThat(mqtt.last().topic()).isEqualTo(REPLY_A);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("BID_ACCEPTED");
        assertThat(json.get("requestId").asText()).isEqualTo("r1");
        assertThat(json.get("lotId").asInt()).isEqualTo(1);
        assertThat(json.get("amount").asLong()).isEqualTo(1_200_000L);
        assertThat(json.get("endsAt").asLong()).isEqualTo(305_000L);
    }

    @Test
    void publishesBidRejectedWithReasonAndMinNextBid()
    {
        sendBid("bid-A", "r1", 1, 1_000L, "An");

        bridge.onBidRejected(sink.correlationOf(0), 1, "BID_TOO_LOW", 1_050_000L);

        assertThat(mqtt.last().topic()).isEqualTo(REPLY_A);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("BID_REJECTED");
        assertThat(json.get("requestId").asText()).isEqualTo("r1");
        assertThat(json.get("reason").asText()).isEqualTo("BID_TOO_LOW");
        assertThat(json.get("minNextBid").asLong()).isEqualTo(1_050_000L);
    }

    @Test
    void publishesLotUpdatedToEventsTopic()
    {
        bridge.onLotUpdated(new LotUpdate(1, 1_050_000L, 1_100_000L, 305_000L, 2, true, "bid-B", "Bình"));

        assertThat(mqtt.published).hasSize(1);
        assertThat(mqtt.last().topic()).isEqualTo(GatewayBridge.EVENTS_TOPIC);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("LOT_UPDATED");
        assertThat(json.get("lotId").asInt()).isEqualTo(1);
        assertThat(json.get("currentPrice").asLong()).isEqualTo(1_050_000L);
        assertThat(json.get("minNextBid").asLong()).isEqualTo(1_100_000L);
        assertThat(json.get("leaderId").asText()).isEqualTo("bid-B");
        assertThat(json.get("leaderName").asText()).isEqualTo("Bình");
        assertThat(json.get("endsAt").asLong()).isEqualTo(305_000L);
        assertThat(json.get("bidCount").asInt()).isEqualTo(2);
        assertThat(json.get("extended").asBoolean()).isTrue();
    }

    @Test
    void publishesLotClosedToEventsTopic()
    {
        bridge.onLotClosed(1, 1_050_000L, "bid-B", "Bình");

        assertThat(mqtt.last().topic()).isEqualTo(GatewayBridge.EVENTS_TOPIC);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("LOT_CLOSED");
        assertThat(json.get("winnerId").asText()).isEqualTo("bid-B");
        assertThat(json.get("winnerName").asText()).isEqualTo("Bình");
        assertThat(json.get("amount").asLong()).isEqualTo(1_050_000L);
    }

    @Test
    void snapshotRequestRoundTripsToBidderReplyTopic()
    {
        command("bid-A", "{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"r2\"}");
        assertThat(sink.templateId(0)).isEqualTo(SnapshotRequestDecoder.TEMPLATE_ID);

        bridge.onSnapshot(sink.correlationOf(0), 4_242L,
            List.of(new LotState(1, "Lô 1", 100L, 100L, 10L, 100L, 1_000L, "OPEN", 0, "", "")));

        assertThat(mqtt.last().topic()).isEqualTo(REPLY_A);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("SNAPSHOT");
        assertThat(json.get("requestId").asText()).isEqualTo("r2");
        assertThat(json.get("serverTime").asLong()).isEqualTo(4_242L);
        assertThat(json.get("lots")).hasSize(1);
        assertThat(json.get("lots").get(0).get("name").asText()).isEqualTo("Lô 1");
        assertThat(json.get("lots").get(0).get("minNextBid").asLong()).isEqualTo(100L);
    }

    @Test
    void invalidCommandRepliesInvalidRequestWithoutContactingServer()
    {
        command("bid-A", "{\"type\":\"PLACE_BID\",\"requestId\":\"r9\",\"lotId\":\"x\"}");

        assertThat(sink.messages).isEmpty();
        assertThat(mqtt.last().topic()).isEqualTo(REPLY_A);
        assertThat(mqtt.last().json().get("type").asText()).isEqualTo("ERROR");
        assertThat(mqtt.last().json().get("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(mqtt.last().json().get("requestId").asText()).isEqualTo("r9");
    }

    @Test
    void dropsCommandWithInvalidBidderIdWithoutReplying()
    {
        command("x".repeat(65), "{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"r1\"}");

        assertThat(sink.messages).isEmpty();
        assertThat(mqtt.published).isEmpty();
    }

    @Test
    void repliesServerUnavailableWhenSendFails()
    {
        sink.accept = false;

        sendBid("bid-A", "r1", 1, 1_200_000L, "An");

        assertError(REPLY_A, "r1", "SERVER_UNAVAILABLE");
        assertThat(pending.size()).isZero();
    }

    @Test
    void repliesServerUnavailableWhenNotReady()
    {
        bridge.onCommand(new InboundCommand("bid-A", bidJson("r1", 1, 1_200_000L, "An")), sink, false);

        assertThat(sink.messages).isEmpty();
        assertError(REPLY_A, "r1", "SERVER_UNAVAILABLE");
        assertThat(pending.size()).isZero();
    }

    @Test
    void failsAllPendingRequestsOnServerDisconnect()
    {
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");
        sendBid("bid-B", "r2", 1, 1_300_000L, "Bình");

        bridge.onServerDisconnected();

        assertThat(mqtt.published).hasSize(2);
        assertThat(mqtt.published).allSatisfy(p ->
            assertThat(p.json().get("code").asText()).isEqualTo("SERVER_UNAVAILABLE"));
        assertThat(mqtt.published).extracting(FakeMqttPort.Published::topic)
            .containsExactlyInAnyOrder(REPLY_A, "auction/reply/bid-B");
        assertThat(pending.size()).isZero();
    }

    @Test
    void repliesTimeoutWhenServerDoesNotAnswer()
    {
        clock.update(0L);
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");

        clock.update(1_999L);
        bridge.onTimer();
        assertThat(mqtt.published).isEmpty();

        clock.update(2_000L);
        bridge.onTimer();
        assertError(REPLY_A, "r1", "TIMEOUT");
    }

    @Test
    void ignoresLateResponseAfterTimeout()
    {
        clock.update(0L);
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");
        clock.update(2_000L);
        bridge.onTimer();

        bridge.onBidAccepted(sink.correlationOf(0), 1, 1_200_000L, 300_000L);

        assertThat(mqtt.published).hasSize(1);
        assertError(REPLY_A, "r1", "TIMEOUT");
    }

    @Test
    void ignoresResponseWithUnknownCorrelation()
    {
        bridge.onBidRejected(12_345L, 1, "BID_TOO_LOW", 1L);

        assertThat(mqtt.published).isEmpty();
    }

    @Test
    void encodesCreateLotAsSbeWithFreshCorrelation()
    {
        sendBid("bid-A", "r1", 1, 1_200_000L, "An");
        command("seller-1", createLotJson("c1", 1_000_000L));

        assertThat(sink.messages).hasSize(2);
        assertThat(sink.templateId(1)).isEqualTo(CreateLotRequestDecoder.TEMPLATE_ID);
        final CreateLotRequestDecoder request = sink.createLot(1);
        assertThat(request.startingPrice()).isEqualTo(1_000_000L);
        assertThat(request.minIncrement()).isEqualTo(50_000L);
        assertThat(request.durationMs()).isEqualTo(300_000L);
        assertThat(request.sellerId()).isEqualTo("seller-1");
        assertThat(request.sellerName()).isEqualTo("Ánh");
        assertThat(request.name()).isEqualTo("Bình gốm");
        assertThat(sink.correlationOf(1)).isNotEqualTo(sink.correlationOf(0));
        assertThat(mqtt.published).isEmpty();
    }

    @Test
    void invalidCreateLotRepliesInvalidRequestWithoutContactingServer()
    {
        command("seller-1", createLotJson("c2", 0L));

        assertThat(sink.messages).isEmpty();
        assertError(REPLY_SELLER, "c2", "INVALID_REQUEST");
        assertThat(pending.size()).isZero();
    }

    @Test
    void createLotRepliesServerUnavailableWhenNotReady()
    {
        bridge.onCommand(new InboundCommand("seller-1",
            createLotJson("c3", 1_000_000L).getBytes(StandardCharsets.UTF_8)), sink, false);

        assertThat(sink.messages).isEmpty();
        assertError(REPLY_SELLER, "c3", "SERVER_UNAVAILABLE");
        assertThat(pending.size()).isZero();
    }

    @Test
    void publishesLotCreatedToSellerReplyTopic()
    {
        command("seller-1", createLotJson("c1", 1_000_000L));

        bridge.onLotCreated(sink.correlationOf(0), 4, 305_000L);

        assertThat(mqtt.published).hasSize(1);
        assertThat(mqtt.last().topic()).isEqualTo(REPLY_SELLER);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("LOT_CREATED");
        assertThat(json.get("requestId").asText()).isEqualTo("c1");
        assertThat(json.get("lotId").asInt()).isEqualTo(4);
        assertThat(json.get("endsAt").asLong()).isEqualTo(305_000L);
        assertThat(pending.size()).isZero();
    }

    @Test
    void publishesLotRejectedWithReason()
    {
        command("seller-1", createLotJson("c1", 1_000_000L));

        bridge.onLotRejected(sink.correlationOf(0), "TOO_MANY_LOTS");

        assertThat(mqtt.last().topic()).isEqualTo(REPLY_SELLER);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("LOT_REJECTED");
        assertThat(json.get("requestId").asText()).isEqualTo("c1");
        assertThat(json.get("reason").asText()).isEqualTo("TOO_MANY_LOTS");
        assertThat(pending.size()).isZero();
    }

    @Test
    void createLotTimesOutAndIgnoresLateReply()
    {
        clock.update(0L);
        command("seller-1", createLotJson("c1", 1_000_000L));
        clock.update(2_000L);
        bridge.onTimer();
        assertError(REPLY_SELLER, "c1", "TIMEOUT");

        bridge.onLotCreated(sink.correlationOf(0), 4, 305_000L);
        bridge.onLotRejected(sink.correlationOf(0), "INVALID_LOT");

        assertThat(mqtt.published).hasSize(1);
    }

    @Test
    void publishesLotOpenedToEventsTopic()
    {
        bridge.onLotOpened(new LotState(4, "Bình gốm", 200_000L, 200_000L, 20_000L, 200_000L, 67_000L, "OPEN", 0,
            "", "", "seller-1", "Ánh"));

        assertThat(mqtt.published).hasSize(1);
        assertThat(mqtt.last().topic()).isEqualTo(GatewayBridge.EVENTS_TOPIC);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("LOT_OPENED");
        assertThat(json.get("lotId").asInt()).isEqualTo(4);
        assertThat(json.get("name").asText()).isEqualTo("Bình gốm");
        assertThat(json.get("sellerId").asText()).isEqualTo("seller-1");
        assertThat(json.get("sellerName").asText()).isEqualTo("Ánh");
    }

    private static String createLotJson(final String requestId, final long startingPrice)
    {
        return "{\"type\":\"CREATE_LOT\",\"requestId\":\"" + requestId + "\",\"name\":\"Bình gốm\"," +
            "\"startingPrice\":" + startingPrice + ",\"minIncrement\":50000,\"durationSeconds\":300," +
            "\"sellerName\":\"Ánh\"}";
    }

    private void assertError(final String topic, final String requestId, final String code)
    {
        assertThat(mqtt.last().topic()).isEqualTo(topic);
        final JsonNode json = mqtt.last().json();
        assertThat(json.get("type").asText()).isEqualTo("ERROR");
        assertThat(json.get("requestId").asText()).isEqualTo(requestId);
        assertThat(json.get("code").asText()).isEqualTo(code);
    }

    private void sendBid(final String bidderId, final String requestId, final int lotId, final long amount,
        final String name)
    {
        bridge.onCommand(new InboundCommand(bidderId, bidJson(requestId, lotId, amount, name)), sink, true);
    }

    private void command(final String bidderId, final String json)
    {
        bridge.onCommand(new InboundCommand(bidderId, json.getBytes(StandardCharsets.UTF_8)), sink, true);
    }

    private static byte[] bidJson(final String requestId, final int lotId, final long amount, final String name)
    {
        return ("{\"type\":\"PLACE_BID\",\"requestId\":\"" + requestId + "\",\"lotId\":" + lotId + ",\"amount\":" +
            amount + ",\"bidderName\":\"" + name + "\"}").getBytes(StandardCharsets.UTF_8);
    }
}
