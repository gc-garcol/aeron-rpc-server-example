package com.example.auction.gateway.json;

import com.example.auction.gateway.core.LotState;
import com.example.auction.gateway.core.LotUpdate;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * JSON payloads published to the FE. Field names are the FE contract described in design.md.
 */
public final class ReplyJson
{
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ReplyJson()
    {
    }

    public static String bidAccepted(final String requestId, final int lotId, final long amount, final long endsAtMs)
    {
        final ObjectNode node = typed("BID_ACCEPTED");
        node.put("requestId", requestId);
        node.put("lotId", lotId);
        node.put("amount", amount);
        node.put("endsAt", endsAtMs);
        return write(node);
    }

    public static String bidRejected(final String requestId, final int lotId, final String reason,
        final long minNextBid)
    {
        final ObjectNode node = typed("BID_REJECTED");
        node.put("requestId", requestId);
        node.put("lotId", lotId);
        node.put("reason", reason);
        node.put("minNextBid", minNextBid);
        return write(node);
    }

    public static String snapshot(final String requestId, final long serverTimeMs, final List<LotState> lots)
    {
        final ObjectNode node = typed("SNAPSHOT");
        node.put("requestId", requestId);
        node.put("serverTime", serverTimeMs);
        final ArrayNode array = node.putArray("lots");
        for (final LotState lot : lots)
        {
            writeLot(array.addObject(), lot);
        }
        return write(node);
    }

    public static String lotCreated(final String requestId, final int lotId, final long endsAtMs)
    {
        final ObjectNode node = typed("LOT_CREATED");
        node.put("requestId", requestId);
        node.put("lotId", lotId);
        node.put("endsAt", endsAtMs);
        return write(node);
    }

    public static String lotRejected(final String requestId, final String reason)
    {
        final ObjectNode node = typed("LOT_REJECTED");
        node.put("requestId", requestId);
        node.put("reason", reason);
        return write(node);
    }

    /**
     * Same fields as one lot of {@link #snapshot}, so the FE handles both the same way.
     */
    public static String lotOpened(final LotState lot)
    {
        final ObjectNode node = typed("LOT_OPENED");
        writeLot(node, lot);
        return write(node);
    }

    private static void writeLot(final ObjectNode item, final LotState lot)
    {
        item.put("lotId", lot.lotId());
        item.put("name", lot.name());
        item.put("startingPrice", lot.startingPrice());
        item.put("currentPrice", lot.currentPrice());
        item.put("minIncrement", lot.minIncrement());
        item.put("minNextBid", lot.minNextBid());
        item.put("leaderId", lot.leaderId());
        item.put("leaderName", lot.leaderName());
        item.put("endsAt", lot.endsAtMs());
        item.put("status", lot.status());
        item.put("bidCount", lot.bidCount());
        item.put("sellerId", lot.sellerId());
        item.put("sellerName", lot.sellerName());
    }

    public static String error(final String requestId, final String code, final String message)
    {
        final ObjectNode node = typed("ERROR");
        if (requestId != null)
        {
            node.put("requestId", requestId);
        }
        node.put("code", code);
        node.put("message", message);
        return write(node);
    }

    public static String lotUpdated(final LotUpdate update)
    {
        final ObjectNode node = typed("LOT_UPDATED");
        node.put("lotId", update.lotId());
        node.put("currentPrice", update.currentPrice());
        node.put("minNextBid", update.minNextBid());
        node.put("leaderId", update.leaderId());
        node.put("leaderName", update.leaderName());
        node.put("endsAt", update.endsAtMs());
        node.put("bidCount", update.bidCount());
        node.put("extended", update.extended());
        return write(node);
    }

    public static String lotClosed(final int lotId, final long winningAmount, final String winnerId,
        final String winnerName)
    {
        final ObjectNode node = typed("LOT_CLOSED");
        node.put("lotId", lotId);
        if (winnerId != null && !winnerId.isEmpty())
        {
            node.put("winnerId", winnerId);
            node.put("winnerName", winnerName);
            node.put("amount", winningAmount);
        }
        return write(node);
    }

    private static ObjectNode typed(final String type)
    {
        final ObjectNode node = MAPPER.createObjectNode();
        node.put("type", type);
        return node;
    }

    private static String write(final ObjectNode node)
    {
        try
        {
            return MAPPER.writeValueAsString(node);
        }
        catch (final JsonProcessingException ex)
        {
            throw new IllegalStateException("cannot serialise reply", ex);
        }
    }
}
