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
