package com.example.auction.server.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses lots from {@code "id|name|startingPrice|minIncrement|durationSeconds;..."}.
 */
public final class LotSpecParser
{
    private LotSpecParser()
    {
    }

    public static List<LotSpec> parse(final String text)
    {
        final List<LotSpec> specs = new ArrayList<>();
        final Set<Integer> ids = new HashSet<>();
        for (final String raw : text.split(";"))
        {
            final String entry = raw.strip();
            if (entry.isEmpty())
            {
                continue;
            }
            final LotSpec spec = parseEntry(entry);
            if (!ids.add(spec.lotId()))
            {
                throw new IllegalArgumentException("duplicate lotId " + spec.lotId() + " in '" + entry + "'");
            }
            specs.add(spec);
        }
        if (specs.isEmpty())
        {
            throw new IllegalArgumentException("no lots configured");
        }
        return List.copyOf(specs);
    }

    private static LotSpec parseEntry(final String entry)
    {
        final String[] parts = entry.split("\\|", -1);
        if (parts.length != 5 || parts[1].isBlank())
        {
            throw new IllegalArgumentException(
                "lot entry must be 'id|name|startingPrice|minIncrement|durationSeconds': '" + entry + "'");
        }
        try
        {
            final LotSpec spec = new LotSpec(
                Integer.parseInt(parts[0].strip()),
                parts[1].strip(),
                Long.parseLong(parts[2].strip()),
                Long.parseLong(parts[3].strip()),
                Math.multiplyExact(Long.parseLong(parts[4].strip()), 1000L));
            if (spec.startingPrice() <= 0 || spec.minIncrement() <= 0 || spec.durationMs() <= 0)
            {
                throw new IllegalArgumentException("prices and duration must be positive: '" + entry + "'");
            }
            return spec;
        }
        catch (final NumberFormatException | ArithmeticException ex)
        {
            throw new IllegalArgumentException("invalid number in lot entry '" + entry + "'", ex);
        }
    }
}
