package com.example.auction.gateway.json;

import com.example.auction.gateway.core.LotState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReplyJsonTest
{
    @Test
    void lotClosedWithoutWinnerOmitsWinnerFields()
    {
        final String json = ReplyJson.lotClosed(3, 0L, "", "");

        assertThat(json).isEqualTo("{\"type\":\"LOT_CLOSED\",\"lotId\":3}");
    }

    @Test
    void lotClosedWithWinnerIncludesWinnerFields()
    {
        final String json = ReplyJson.lotClosed(1, 1_050_000L, "bid-B", "Bình");

        assertThat(json).isEqualTo(
            "{\"type\":\"LOT_CLOSED\",\"lotId\":1,\"winnerId\":\"bid-B\",\"winnerName\":\"Bình\",\"amount\":1050000}");
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void lotOpenedHasSnapshotLotFieldsPlusSeller() throws Exception
    {
        final LotState lot = new LotState(4, "Bình gốm", 200_000L, 200_000L, 20_000L, 200_000L, 67_000L, "OPEN", 0,
            "", "", "seller-1", "Ánh");

        final JsonNode opened = MAPPER.readTree(ReplyJson.lotOpened(lot));
        final JsonNode snapshotLot = MAPPER.readTree(ReplyJson.snapshot("r1", 1L, List.of(lot))).get("lots").get(0);

        final List<String> expectedFields = new ArrayList<>(List.of("type"));
        snapshotLot.fieldNames().forEachRemaining(expectedFields::add);
        final List<String> openedFields = new ArrayList<>();
        opened.fieldNames().forEachRemaining(openedFields::add);
        assertThat(openedFields).containsExactlyInAnyOrderElementsOf(expectedFields)
            .contains("sellerId", "sellerName", "minNextBid", "status", "bidCount");
        assertThat(opened.get("type").asText()).isEqualTo("LOT_OPENED");
        assertThat(opened.get("lotId").asInt()).isEqualTo(4);
        assertThat(opened.get("name").asText()).isEqualTo("Bình gốm");
        assertThat(opened.get("startingPrice").asLong()).isEqualTo(200_000L);
        assertThat(opened.get("currentPrice").asLong()).isEqualTo(200_000L);
        assertThat(opened.get("minNextBid").asLong()).isEqualTo(200_000L);
        assertThat(opened.get("minIncrement").asLong()).isEqualTo(20_000L);
        assertThat(opened.get("leaderId").asText()).isEmpty();
        assertThat(opened.get("endsAt").asLong()).isEqualTo(67_000L);
        assertThat(opened.get("status").asText()).isEqualTo("OPEN");
        assertThat(opened.get("bidCount").asInt()).isZero();
        assertThat(opened.get("sellerId").asText()).isEqualTo("seller-1");
        assertThat(opened.get("sellerName").asText()).isEqualTo("Ánh");
    }

    @Test
    void lotCreatedLotRejectedAndSnapshotSellerJson() throws Exception
    {
        assertThat(ReplyJson.lotCreated("c1", 4, 67_000L))
            .isEqualTo("{\"type\":\"LOT_CREATED\",\"requestId\":\"c1\",\"lotId\":4,\"endsAt\":67000}");
        assertThat(ReplyJson.lotRejected("c2", "TOO_MANY_LOTS"))
            .isEqualTo("{\"type\":\"LOT_REJECTED\",\"requestId\":\"c2\",\"reason\":\"TOO_MANY_LOTS\"}");

        final JsonNode lots = MAPPER.readTree(ReplyJson.snapshot("r1", 1L, List.of(
            new LotState(1, "Lô 1", 100L, 100L, 10L, 100L, 1_000L, "OPEN", 0, "", ""),
            new LotState(4, "Bình", 100L, 100L, 10L, 100L, 1_000L, "OPEN", 0, "", "", "seller-1", "Ánh"))))
            .get("lots");
        assertThat(lots.get(0).get("sellerId").asText()).isEmpty();
        assertThat(lots.get(0).get("sellerName").asText()).isEmpty();
        assertThat(lots.get(1).get("sellerId").asText()).isEqualTo("seller-1");
        assertThat(lots.get(1).get("sellerName").asText()).isEqualTo("Ánh");
    }
}
