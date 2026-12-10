package com.example.auction.server.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LotSpecParserTest
{
    @Test
    void parsesMultipleLotsWithUnicodeNames()
    {
        final List<LotSpec> specs = LotSpecParser.parse("1|Đồng hồ cổ|1000000|50000|300;2|Tranh|500000|10000|60");

        assertThat(specs).containsExactly(
            new LotSpec(1, "Đồng hồ cổ", 1_000_000L, 50_000L, 300_000L),
            new LotSpec(2, "Tranh", 500_000L, 10_000L, 60_000L));
    }

    @Test
    void rejectsEntryWithMissingFields()
    {
        assertThatThrownBy(() -> LotSpecParser.parse("1|Thiếu field|100"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("1|Thiếu field|100");
    }

    @Test
    void rejectsDuplicateLotIds()
    {
        assertThatThrownBy(() -> LotSpecParser.parse("1|A|100|10|60;1|B|100|10|60"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate lotId 1");
    }
}
