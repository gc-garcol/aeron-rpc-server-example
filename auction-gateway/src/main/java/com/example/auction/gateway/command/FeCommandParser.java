package com.example.auction.gateway.command;

import com.example.auction.protocol.LotLimits;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.regex.Pattern;

/**
 * Strict parser for FE commands. The bidderId comes from the MQTT topic, everything else from the
 * JSON payload. Anything unexpected becomes a {@link ValidationException}; nothing invalid reaches
 * the server.
 */
public final class FeCommandParser
{
    public static final int MAX_NAME_CODE_POINTS = 32;
    public static final int MAX_REQUEST_ID_LENGTH = 64;
    private static final Pattern BIDDER_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final ObjectMapper mapper = new ObjectMapper();

    public static boolean isValidBidderId(final String bidderId)
    {
        return bidderId != null && BIDDER_ID.matcher(bidderId).matches();
    }

    public FeCommand parse(final String bidderId, final byte[] payload)
    {
        final JsonNode root = readTree(payload);
        final String requestId = readableRequestId(root);

        if (!isValidBidderId(bidderId))
        {
            throw new ValidationException(requestId, "bidderId in topic must match " + BIDDER_ID.pattern());
        }
        if (requestId == null)
        {
            throw new ValidationException(null, "requestId must be a string of 1.." + MAX_REQUEST_ID_LENGTH +
                " characters");
        }

        final String type = requiredText(root, "type", requestId);
        return switch (type)
        {
            case "PLACE_BID" -> new FeCommand.PlaceBid(
                bidderId,
                requestId,
                requiredInt(root, "lotId", requestId),
                requiredLong(root, "amount", requestId),
                displayName(root, "bidderName", requestId));
            case "CREATE_LOT" -> createLot(root, bidderId, requestId);
            case "GET_SNAPSHOT" -> new FeCommand.GetSnapshot(bidderId, requestId);
            default -> throw new ValidationException(requestId, "unknown type '" + type + "'");
        };
    }

    private JsonNode readTree(final byte[] payload)
    {
        try
        {
            final JsonNode root = mapper.readTree(payload);
            if (root == null || !root.isObject())
            {
                throw new ValidationException(null, "payload must be a JSON object");
            }
            return root;
        }
        catch (final JacksonException ex)
        {
            throw new ValidationException(null, "payload is not valid JSON");
        }
        catch (final java.io.IOException ex)
        {
            throw new ValidationException(null, "payload could not be read");
        }
    }

    private static String readableRequestId(final JsonNode root)
    {
        final JsonNode node = root.get("requestId");
        if (node == null || !node.isTextual())
        {
            return null;
        }
        final String value = node.textValue();
        return value.isEmpty() || value.length() > MAX_REQUEST_ID_LENGTH ? null : value;
    }

    private static String requiredText(final JsonNode root, final String field, final String requestId)
    {
        final JsonNode node = root.get(field);
        if (node == null || !node.isTextual())
        {
            throw new ValidationException(requestId, field + " is required and must be a string");
        }
        return node.textValue();
    }

    private static int requiredInt(final JsonNode root, final String field, final String requestId)
    {
        final JsonNode node = root.get(field);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt())
        {
            throw new ValidationException(requestId, field + " is required and must be an integer");
        }
        return node.intValue();
    }

    private static long requiredLong(final JsonNode root, final String field, final String requestId)
    {
        final JsonNode node = root.get(field);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong())
        {
            throw new ValidationException(requestId, field + " is required and must be an integer");
        }
        return node.longValue();
    }

    private static FeCommand.CreateLot createLot(final JsonNode root, final String bidderId, final String requestId)
    {
        final String name = requiredText(root, "name", requestId);
        if (!LotLimits.isValidName(name))
        {
            throw new ValidationException(requestId, "name must have 1.." + LotLimits.MAX_NAME_CODE_POINTS +
                " characters");
        }
        final long startingPrice = price(root, "startingPrice", requestId);
        final long minIncrement = price(root, "minIncrement", requestId);
        final long durationSeconds = requiredLong(root, "durationSeconds", requestId);
        if (!LotLimits.isValidDurationSeconds(durationSeconds))
        {
            throw new ValidationException(requestId, "durationSeconds must be " + LotLimits.MIN_DURATION_SECONDS +
                ".." + LotLimits.MAX_DURATION_SECONDS);
        }
        return new FeCommand.CreateLot(bidderId, requestId, name.strip(), startingPrice, minIncrement,
            durationSeconds, displayName(root, "sellerName", requestId));
    }

    private static long price(final JsonNode root, final String field, final String requestId)
    {
        final long value = requiredLong(root, field, requestId);
        if (!LotLimits.isValidPrice(value))
        {
            throw new ValidationException(requestId, field + " must be 1.." + LotLimits.MAX_PRICE);
        }
        return value;
    }

    /**
     * A person's display name ({@code bidderName}, {@code sellerName}): stripped, 1..32 code points.
     */
    private static String displayName(final JsonNode root, final String field, final String requestId)
    {
        final String name = requiredText(root, field, requestId).strip();
        final int codePoints = name.codePointCount(0, name.length());
        if (codePoints < 1 || codePoints > MAX_NAME_CODE_POINTS)
        {
            throw new ValidationException(requestId, field + " must have 1.." + MAX_NAME_CODE_POINTS +
                " characters");
        }
        return name;
    }
}
