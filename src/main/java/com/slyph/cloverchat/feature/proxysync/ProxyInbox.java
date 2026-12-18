package com.slyph.cloverchat.feature.proxysync;

import com.slyph.cloverchat.feature.messageinspect.MessageIdGenerator;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** One signed, bounded receive window per transport session. */
public final class ProxyInbox {
    private final ProxyPayloadCodec codec;
    private final String serverId;
    private final long maxAge;
    private final long retention;
    private final int limit;
    private final LongSupplier clock;
    private final Map<String, Long> received = new LinkedHashMap<>();

    public ProxyInbox(ProxyPayloadCodec codec, ConfigurationSection config) {
        this(codec, MessageIdGenerator.sanitizeServerId(config.getString("proxy-sync.server-id", "server")),
                Math.max(5, Math.min(300, config.getLong("proxy-sync.max-message-age-seconds", 45))) * 1000L,
                Math.max(30, Math.min(3600, config.getLong("proxy-sync.dedup-cache-seconds", 120))) * 1000L,
                Math.max(1000, Math.min(100000, config.getInt("proxy-sync.max-dedup-entries", 10000))),
                System::currentTimeMillis);
    }

    ProxyInbox(ProxyPayloadCodec codec, String serverId, long maxAge, long dedupMillis, int limit, LongSupplier clock) {
        this.codec = codec;
        this.serverId = serverId;
        this.maxAge = maxAge;
        // The codec accepts both endpoints of the validity interval, including future clock skew.
        this.retention = Math.max(dedupMillis, maxAge + ProxyPayloadCodec.FUTURE_TOLERANCE_MILLIS + 1);
        this.limit = limit;
        this.clock = clock;
    }

    public ProxyPayloadCodec.Payload accept(byte[] bytes) {
        long now = clock.getAsLong();
        ProxyPayloadCodec.Payload payload = codec.decode(bytes, now, maxAge);
        if (payload == null || serverId.equalsIgnoreCase(payload.sourceServer())) {
            return null;
        }
        synchronized (received) {
            Iterator<Long> times = received.values().iterator();
            while (times.hasNext() && now - times.next() >= retention) {
                times.remove();
            }
            // Never evict a still-valid ID to accommodate a duplicate or a new message.
            if (received.size() >= limit || received.putIfAbsent(payload.messageId(), now) != null) {
                return null;
            }
        }
        return payload;
    }
}
