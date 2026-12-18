package com.slyph.cloverchat.feature.proxysync;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class ProxyInboxTest {
    private final ProxyPayloadCodec codec = new ProxyPayloadCodec("0123456789abcdef0123456789abcdef");
    private final AtomicLong now = new AtomicLong(1000000);
    private final ProxyInbox inbox = new ProxyInbox(codec, "lobby", 45000, 30000, 2, now::get);

    private byte[] packet(String source, String id, String permission, long timestamp) {
        return codec.encode(new ProxyPayloadCodec.Payload(ProxyPayloadCodec.VERSION, timestamp, source,
                id, "GLOBAL", permission, "{\"text\":\"hello\"}"));
    }

    @Test
    void checksViewPermissionBeforeDelivery() {
        ProxyPayloadCodec.Payload restricted = inbox.accept(packet("hub", "1", "chat.vip", now.get()));
        assertNotNull(restricted);
        assertFalse(restricted.canView(p -> false));
        assertTrue(restricted.canView("chat.vip"::equals));
        assertTrue(inbox.accept(packet("hub", "2", "", now.get())).canView(p -> false));
    }

    @Test
    void invalidAndLoopedPacketsNeverConsumeSpace() {
        byte[] bad = packet("hub", "1", "", now.get());
        bad[bad.length - 1] ^= 1;
        assertNull(inbox.accept(bad));
        assertNull(inbox.accept(packet("Lobby", "2", "", now.get())));
        assertNotNull(inbox.accept(packet("hub", "1", "", now.get())));
        assertNotNull(inbox.accept(packet("hub", "2", "", now.get())));
    }

    @Test
    void keepsIdsWhilePacketsAreValidEvenAtCapacityAndWithClockSkew() {
        byte[] first = packet("hub", "1", "", now.get() + 10000);
        assertNotNull(inbox.accept(first));
        assertNotNull(inbox.accept(packet("hub", "2", "", now.get())));
        assertNull(inbox.accept(packet("hub", "3", "", now.get())));
        now.addAndGet(55000);
        assertNotNull(codec.decode(first, now.get(), 45000));
        assertNull(inbox.accept(first));
        now.incrementAndGet();
        assertNull(inbox.accept(first));
        assertNotNull(inbox.accept(packet("hub", "3", "", now.get())));
    }

    @Test
    void concurrentDeliveriesAreAcceptedOnce() {
        byte[] data = packet("hub", "id", "", now.get());
        assertEquals(1, IntStream.range(0, 64).parallel().filter(i -> inbox.accept(data) != null).count());
    }
}
