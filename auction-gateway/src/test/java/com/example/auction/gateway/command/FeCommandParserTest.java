package com.example.auction.gateway.command;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeCommandParserTest
{
    private final FeCommandParser parser = new FeCommandParser();

    @Test
    void parsesPlaceBid()
    {
        final FeCommand command = parse("bid-A", """
            {"type":"PLACE_BID","requestId":"r1","lotId":1,"amount":1200000,"bidderName":"  Nguyễn An  "}""");

        assertThat(command).isEqualTo(new FeCommand.PlaceBid("bid-A", "r1", 1, 1_200_000L, "Nguyễn An"));
    }

    @Test
    void parsesGetSnapshot()
    {
        final FeCommand command = parse("bid-A", """
            {"type":"GET_SNAPSHOT","requestId":"r2"}""");

        assertThat(command).isEqualTo(new FeCommand.GetSnapshot("bid-A", "r2"));
    }

    @Test
    void rejectsMalformedJson()
    {
        assertThatThrownBy(() -> parse("bid-A", "{not json"))
            .isInstanceOf(ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"type", "requestId", "lotId", "amount", "bidderName"})
    void rejectsMissingRequiredField(final String field)
    {
        final Map<String, String> fields = new LinkedHashMap<>();
        fields.put("type", "\"PLACE_BID\"");
        fields.put("requestId", "\"r1\"");
        fields.put("lotId", "1");
        fields.put("amount", "100");
        fields.put("bidderName", "\"An\"");
        fields.remove(field);
        final String json = fields.entrySet().stream()
            .map(e -> "\"" + e.getKey() + "\":" + e.getValue())
            .collect(Collectors.joining(",", "{", "}"));

        assertThatThrownBy(() -> parse("bid-A", json))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining(field);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5", "\"100\"", "1e30", "99999999999999999999"})
    void rejectsNonIntegerAmount(final String amount)
    {
        final String json = "{\"type\":\"PLACE_BID\",\"requestId\":\"r1\",\"lotId\":1,\"amount\":" + amount +
            ",\"bidderName\":\"An\"}";

        assertThatThrownBy(() -> parse("bid-A", json))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining("amount");
    }

    @Test
    void rejectsBlankBidderName()
    {
        assertThatThrownBy(() -> parse("bid-A", placeBidWithName("   ")))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining("bidderName");
    }

    @Test
    void enforcesBidderNameLengthOf32CodePoints()
    {
        final String thirtyTwo = "Ấ".repeat(31) + "🎯";
        final FeCommand accepted = parse("bid-A", placeBidWithName(thirtyTwo));
        assertThat(((FeCommand.PlaceBid)accepted).bidderName()).isEqualTo(thirtyTwo);

        assertThatThrownBy(() -> parse("bid-A", placeBidWithName("Ấ".repeat(33))))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining("bidderName");
    }

    @Test
    void rejectsUnknownType()
    {
        assertThatThrownBy(() -> parse("bid-A", "{\"type\":\"DELETE_ALL\",\"requestId\":\"r1\"}"))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining("DELETE_ALL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/b", "", "with space", "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"})
    void rejectsInvalidBidderId(final String bidderId)
    {
        assertThatThrownBy(() -> parse(bidderId, "{\"type\":\"GET_SNAPSHOT\",\"requestId\":\"r2\"}"))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining("bidderId");
    }

    @Test
    void keepsRequestIdOnValidationErrorWhenReadable()
    {
        final ValidationException ex = org.junit.jupiter.api.Assertions.assertThrows(ValidationException.class,
            () -> parse("bid-A", "{\"type\":\"PLACE_BID\",\"requestId\":\"r9\",\"lotId\":\"x\"}"));

        assertThat(ex.requestId()).isEqualTo("r9");
    }

    @Test
    void parsesCreateLot()
    {
        final FeCommand command = parse("seller-1", """
            {"type":"CREATE_LOT","requestId":"c1","name":"  Bình gốm Chu Đậu  ","startingPrice":1000000,\
            "minIncrement":50000,"durationSeconds":300,"sellerName":"  Ánh  "}""");

        assertThat(command).isEqualTo(new FeCommand.CreateLot(
            "seller-1", "c1", "Bình gốm Chu Đậu", 1_000_000L, 50_000L, 300L, "Ánh"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<missing>", "42", "\"   \"", "\"ẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤ\""})
    void rejectsInvalidLotName(final String name)
    {
        assertCreateLotRejected("name", name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "1000000000000001", "1.5", "\"100\"", "<missing>"})
    void rejectsInvalidLotPrices(final String price)
    {
        assertCreateLotRejected("startingPrice", price);
        assertCreateLotRejected("minIncrement", price);
    }

    @ParameterizedTest
    @ValueSource(strings = {"9", "86401", "30.5", "\"60\"", "<missing>"})
    void rejectsInvalidLotDuration(final String duration)
    {
        assertCreateLotRejected("durationSeconds", duration);
    }

    @Test
    void acceptsLotBoundaryValues()
    {
        final FeCommand low = parse("seller-1", createLotJson(Map.of(
            "startingPrice", "1", "minIncrement", "1", "durationSeconds", "10")));
        final FeCommand high = parse("seller-1", createLotJson(Map.of(
            "startingPrice", "1000000000000000", "minIncrement", "1000000000000000", "durationSeconds", "86400")));

        assertThat(low).isEqualTo(new FeCommand.CreateLot("seller-1", "c1", "Bình", 1L, 1L, 10L, "Ánh"));
        assertThat(high).isEqualTo(new FeCommand.CreateLot(
            "seller-1", "c1", "Bình", 1_000_000_000_000_000L, 1_000_000_000_000_000L, 86_400L, "Ánh"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<missing>", "\"\"", "\"ẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤẤ\""})
    void rejectsInvalidSellerName(final String sellerName)
    {
        assertCreateLotRejected("sellerName", sellerName);
    }

    private void assertCreateLotRejected(final String field, final String rawValue)
    {
        final String json = createLotJson(Map.of(field, rawValue));

        assertThatThrownBy(() -> parse("seller-1", json))
            .isInstanceOf(ValidationException.class)
            .hasMessageContaining(field)
            .extracting(ex -> ((ValidationException)ex).requestId()).isEqualTo("c1");
    }

    /**
     * A valid CREATE_LOT with some fields replaced by raw JSON values; "&lt;missing&gt;" drops the field.
     */
    private static String createLotJson(final Map<String, String> overrides)
    {
        final Map<String, String> fields = new LinkedHashMap<>();
        fields.put("type", "\"CREATE_LOT\"");
        fields.put("requestId", "\"c1\"");
        fields.put("name", "\"Bình\"");
        fields.put("startingPrice", "1000000");
        fields.put("minIncrement", "50000");
        fields.put("durationSeconds", "300");
        fields.put("sellerName", "\"Ánh\"");
        fields.putAll(overrides);
        return fields.entrySet().stream()
            .filter(e -> !e.getValue().equals("<missing>"))
            .map(e -> "\"" + e.getKey() + "\":" + e.getValue())
            .collect(Collectors.joining(",", "{", "}"));
    }

    private FeCommand parse(final String bidderId, final String json)
    {
        return parser.parse(bidderId, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String placeBidWithName(final String name)
    {
        return "{\"type\":\"PLACE_BID\",\"requestId\":\"r1\",\"lotId\":1,\"amount\":100,\"bidderName\":\"" +
            name + "\"}";
    }
}
