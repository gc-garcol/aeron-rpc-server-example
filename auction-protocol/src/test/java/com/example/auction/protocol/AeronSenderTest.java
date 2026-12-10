package com.example.auction.protocol;

import io.aeron.Publication;
import org.agrona.concurrent.NoOpIdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AeronSenderTest
{
    private final UnsafeBuffer buffer = new UnsafeBuffer(new byte[64]);

    @Test
    void retriesOnBackPressureThenSucceeds()
    {
        final ScriptedOfferer offerer = new ScriptedOfferer(
            Publication.BACK_PRESSURED, Publication.BACK_PRESSURED, 128L);
        final AeronSender sender = new AeronSender(offerer, NoOpIdleStrategy.INSTANCE, 3);

        final boolean sent = sender.send(buffer, 0, 16);

        assertThat(sent).isTrue();
        assertThat(offerer.calls).isEqualTo(3);
    }

    @Test
    void givesUpAfterMaxRetries()
    {
        final ScriptedOfferer offerer = new ScriptedOfferer(
            Publication.ADMIN_ACTION, Publication.ADMIN_ACTION, Publication.ADMIN_ACTION, Publication.ADMIN_ACTION);
        final AeronSender sender = new AeronSender(offerer, NoOpIdleStrategy.INSTANCE, 3);

        final boolean sent = sender.send(buffer, 0, 16);

        assertThat(sent).isFalse();
        assertThat(offerer.calls).isEqualTo(3);
    }

    @Test
    void failsFastWhenNotConnected()
    {
        final ScriptedOfferer offerer = new ScriptedOfferer(Publication.NOT_CONNECTED, 128L);
        final AeronSender sender = new AeronSender(offerer, NoOpIdleStrategy.INSTANCE, 3);

        final boolean sent = sender.send(buffer, 0, 16);

        assertThat(sent).isFalse();
        assertThat(offerer.calls).isEqualTo(1);
    }

    private static final class ScriptedOfferer implements AeronSender.Offerer
    {
        private final Deque<Long> results;
        private int calls;

        ScriptedOfferer(final Long... results)
        {
            this.results = new ArrayDeque<>(List.of(results));
        }

        @Override
        public long offer(final org.agrona.DirectBuffer buffer, final int offset, final int length)
        {
            calls++;
            return results.isEmpty() ? Publication.CLOSED : results.poll();
        }
    }
}
