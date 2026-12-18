package com.slyph.cloverchat.feature.redis;

import com.slyph.cloverchat.CloverChatPlugin;
import com.slyph.cloverchat.feature.proxysync.ProxyInbox;
import com.slyph.cloverchat.feature.messageinspect.MessageIdGenerator;
import com.slyph.cloverchat.feature.proxysync.ProxyPayloadCodec;
import com.slyph.cloverchat.util.CompatScheduler;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RedisChatService {

    private final CloverChatPlugin plugin;
    private final GsonComponentSerializer serializer = GsonComponentSerializer.gson();
    private volatile Session session;
    private CompatScheduler.TaskHandle retryTask;

    public RedisChatService(CloverChatPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        stop();
        if (!plugin.configuration().getBoolean("proxy-sync.enabled", false)
                || !"REDIS".equalsIgnoreCase(plugin.configuration().getString("proxy-sync.transport", "VELOCITY"))) {
            return;
        }
        try {
            String secret = System.getenv("CLOVERCHAT_PROXY_SECRET");
            if (secret == null || secret.isBlank()) {
                secret = plugin.configuration().getString("proxy-sync.shared-secret", "");
            }
            RedisSettings settings = RedisSettings.read(plugin.configuration().getConfigurationSection("proxy-sync.redis"), System::getenv);
            ProxyPayloadCodec codec = new ProxyPayloadCodec(secret);
            Session next = new Session(settings, codec,
                    MessageIdGenerator.sanitizeServerId(plugin.configuration().getString("proxy-sync.server-id", "server")),
                    new ProxyInbox(codec, plugin.configuration()));
            session = next;
            long retryTicks = Math.max(5, Math.min(300, plugin.configuration().getLong("proxy-sync.redis.retry-seconds", 10))) * 20L;
            retryTask = plugin.scheduler().runAsyncRepeating(() -> connect(next), 1L, retryTicks);
        } catch (Exception exception) {
            plugin.getLogger().warning("[Redis] Configuration rejected: " + exception.getMessage());
        }
    }

    public void stop() {
        Session previous = session;
        session = null;
        if (retryTask != null) {
            retryTask.cancel();
            retryTask = null;
        }
        if (previous != null) {
            synchronized (previous) {
                previous.closed.set(true);
                RedisTransport transport = previous.transport;
                if (transport != null) {
                    transport.close();
                }
            }
        }
    }

    public void restart() {
        start();
    }

    private void connect(Session current) {
        if (session != current || current.closed.get() || !current.connecting.compareAndSet(false, true)) {
            return;
        }
        try {
            RedisTransport previous = current.transport;
            if (previous != null) {
                if (previous.isConnected()) {
                    return;
                }
                current.transport = null;
                previous.close();
            }
            RedisTransport transport = RedisTransport.connect(current.settings, encoded -> receive(current, encoded));
            synchronized (current) {
                if (session != current || current.closed.get()) {
                    transport.close();
                } else {
                    current.transport = transport;
                    plugin.getLogger().info("[Redis] Connected: " + current.settings.mode);
                }
            }
        } catch (Exception exception) {
            logFailure(current);
        } finally {
            current.connecting.set(false);
        }
    }

    public void forwardGlobalMessage(Player sender, String messageId, Component message) {
        Session current = session;
        if (current == null || current.closed.get() || current.transport == null) {
            return;
        }
        byte[] packet = current.codec.encode(new ProxyPayloadCodec.Payload(ProxyPayloadCodec.VERSION,
                System.currentTimeMillis(), current.serverId, messageId, "GLOBAL", "", serializer.serialize(message)));
        if (packet == null) {
            return;
        }
        try {
            current.transport.publish(Base64.getEncoder().encodeToString(packet)).whenComplete((count, error) -> {
                if (error != null) {
                    logFailure(current);
                }
            });
        } catch (Exception exception) {
            logFailure(current);
        }
    }

    private void receive(Session current, String encoded) {
        if (session != current || current.closed.get() || encoded == null || encoded.length() > 40000) {
            return;
        }
        try {
            ProxyPayloadCodec.Payload payload = current.inbox.accept(Base64.getDecoder().decode(encoded));
            if (payload == null) {
                return;
            }
            Component message = serializer.deserialize(payload.componentJson());
            if (plugin.configuration().getBoolean("proxy-sync.server-tag.enabled", true)) {
                String format = plugin.configuration().getString("proxy-sync.server-tag.format", "&7[%server%] ");
                message = plugin.deserializeFormat(format.replace("%server%", payload.sourceServer())).append(message);
            }
            Component delivered = message;
            plugin.scheduler().runGlobal(() -> {
                if (session != current || current.closed.get()) {
                    return;
                }
                for (Player player : Bukkit.getOnlinePlayers()) {
                    plugin.scheduler().runEntity(player, () -> {
                        if (session == current && !current.closed.get() && player.isOnline()
                                && payload.canView(player::hasPermission)) {
                            player.sendMessage(delivered);
                        }
                    });
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void logFailure(Session current) {
        synchronized (current) {
            long now = System.currentTimeMillis();
            if (session == current && !current.closed.get() && now - current.lastWarning >= 30000) {
                current.lastWarning = now;
                plugin.getLogger().warning("[Redis] Connection/publication failed; local chat remains available. Check endpoints, ACL and TLS settings.");
            }
        }
    }

    private static final class Session {
        private final RedisSettings settings;
        private final ProxyPayloadCodec codec;
        private final String serverId;
        private final ProxyInbox inbox;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean connecting = new AtomicBoolean();
        private volatile RedisTransport transport;
        private long lastWarning;

        private Session(RedisSettings settings, ProxyPayloadCodec codec, String serverId, ProxyInbox inbox) {
            this.settings = settings;
            this.codec = codec;
            this.serverId = serverId;
            this.inbox = inbox;
        }
    }
}
