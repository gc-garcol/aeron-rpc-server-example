package com.example.auction.gateway.json;

import org.junit.jupiter.api.Test;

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
}
