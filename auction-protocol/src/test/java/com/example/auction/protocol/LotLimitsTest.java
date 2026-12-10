package com.example.auction.protocol;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LotLimitsTest
{
    @Test
    void nameIsValidFromOneToSixtyFourCodePoints()
    {
        assertThat(LotLimits.isValidName("Đ")).isTrue();
        assertThat(LotLimits.isValidName("  🎯  ")).isTrue();
        assertThat(LotLimits.isValidName("Ấ".repeat(63) + "🎯")).isTrue();
        assertThat(LotLimits.isValidName("🎯".repeat(64))).isTrue();

        assertThat(LotLimits.isValidName(null)).isFalse();
        assertThat(LotLimits.isValidName("")).isFalse();
        assertThat(LotLimits.isValidName(" \t ")).isFalse();
        assertThat(LotLimits.isValidName("Ấ".repeat(64) + "🎯")).isFalse();
    }

    @Test
    void priceIsValidFromOneToTenPowFifteen()
    {
        assertThat(LotLimits.isValidPrice(1L)).isTrue();
        assertThat(LotLimits.isValidPrice(1_000_000_000_000_000L)).isTrue();

        assertThat(LotLimits.isValidPrice(0L)).isFalse();
        assertThat(LotLimits.isValidPrice(-1L)).isFalse();
        assertThat(LotLimits.isValidPrice(1_000_000_000_000_001L)).isFalse();
    }

    @Test
    void durationIsValidFromTenSecondsToOneDay()
    {
        assertThat(LotLimits.isValidDurationSeconds(10L)).isTrue();
        assertThat(LotLimits.isValidDurationSeconds(86_400L)).isTrue();

        assertThat(LotLimits.isValidDurationSeconds(9L)).isFalse();
        assertThat(LotLimits.isValidDurationSeconds(86_401L)).isFalse();
        assertThat(LotLimits.isValidDurationSeconds(0L)).isFalse();
    }
}
