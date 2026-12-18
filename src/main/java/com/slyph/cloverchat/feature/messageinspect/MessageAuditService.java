package com.slyph.cloverchat.feature.messageinspect;

import com.slyph.cloverchat.CloverChatPlugin;
import com.slyph.cloverchat.feature.messageinspect.model.ChatMessageAuditRecord;
import com.slyph.cloverchat.util.CompatScheduler;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class MessageAuditService {

    private static final String TABLE_NAME = "cloverchat_message_audit";
    private static final DateTimeFormatter INSPECT_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final CloverChatPlugin plugin;
    private final ConcurrentLinkedDeque<ChatMessageAuditRecord> writeQueue = new ConcurrentLinkedDeque<>();
    private final AtomicInteger queueSize = new AtomicInteger(0);
    private final ConcurrentHashMap<String, ChatMessageAuditRecord> recentRecords = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<String> recentOrder = new ConcurrentLinkedDeque<>();
    private final Set<String> backedUpPendingIds = ConcurrentHashMap.newKeySet();
    private final Object datasourceLock = new Object();
    private final Object enqueueLock = new Object();
    private volatile boolean running;

    private CompatScheduler.TaskHandle flushTask;
    private CompatScheduler.TaskHandle healthTask;
    private volatile HikariDataSource dataSource;
    private volatile long lastConnectAttemptMillis;
    private volatile long lastConnectionErrorLogMillis;
    private volatile long lastInsertErrorLogMillis;
    private volatile long lastBackupErrorLogMillis;
    private volatile long lastQueueOverflowLogMillis;
    private volatile long lastRetentionRunMillis;
    private volatile String activeProfileName = "LOCAL-SQLITE";
    private volatile DatabaseDialect activeDialect = DatabaseDialect.SQLITE;

    public MessageAuditService(CloverChatPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() {
        if (running) {
            stop();
        }
        if (!isEnabled()) {
            return;
        }

        running = true;
        lastConnectAttemptMillis = 0;
        lastRetentionRunMillis = 0;
        plugin.scheduler().runAsync(this::ensureDataSource);
        long flushIntervalTicks = Math.max(20L, Math.min(
                plugin.configuration().getLong("message-inspector.writer.flush-interval-ticks", 40L),
                1200L
        ));
        long healthIntervalTicks = Math.max(200L, Math.min(
                plugin.configuration().getLong("message-inspector.database.health-check-interval-ticks", 1200L),
                72000L
        ));
        flushTask = plugin.scheduler().runAsyncRepeating(this::flushSafely, flushIntervalTicks, flushIntervalTicks);
        healthTask = plugin.scheduler().runAsyncRepeating(this::healthCheckSafely, healthIntervalTicks, healthIntervalTicks);
    }

    public void restart() {
        start();
    }

    public synchronized void stop() {
        synchronized (enqueueLock) {
            if (!running) {
                return;
            }
            running = false;
            // A reload can select another database or disable inspection entirely.
            recentRecords.clear();
            recentOrder.clear();
        }
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        if (healthTask != null) {
            healthTask.cancel();
            healthTask = null;
        }
        // Stop accepting messages before draining. An unavailable database must
        // never turn a requeued batch into an infinite shutdown loop.
        try {
            int before;
            long started = System.nanoTime();
            do {
                before = queueSize.get();
                if (before == 0) {
                    break;
                }
                flushNow();
            } while (queueSize.get() < before && System.nanoTime() - started < 2_000_000_000L);
        } catch (Exception exception) {
            logInsertError("Message audit shutdown flush failed: " + exception.getMessage());
        } finally {
            if (!writeQueue.isEmpty()) {
                plugin.getLogger().warning("[MessageInspector] Pending records not written to database: " + queueSize.get());
                backUpPending(writeQueue);
            }
            closeDataSource();
        }
    }

    public boolean isEnabled() {
        return plugin.configuration().getBoolean("message-inspector.enabled", true);
    }

    public String activeProfileName() {
        return activeProfileName;
    }

    public void trackMessage(ChatMessageAuditRecord record) {
        if (!isEnabled() || record == null) {
            return;
        }
        if (record.messageId().isBlank()) {
            return;
        }

        synchronized (enqueueLock) {
            if (running) {
                cacheRecentRecord(record);
                enqueueRecord(record);
            }
        }
    }

    public List<String> completeMessageIds(String prefix, int limit) {
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit, 100));
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        Iterator<String> iterator = recentOrder.descendingIterator();
        while (iterator.hasNext()) {
            String id = iterator.next();
            if (id == null || id.isBlank()) {
                continue;
            }
            if (!normalized.isEmpty() && !id.toLowerCase(Locale.ROOT).startsWith(normalized)) {
                continue;
            }
            if (!seen.add(id)) {
                continue;
            }
            result.add(id);
            if (result.size() >= max) {
                break;
            }
        }

        return result;
    }

    public void findByMessageIdAsync(
            String messageId,
            Consumer<ChatMessageAuditRecord> onResult,
            Consumer<Throwable> onError
    ) {
        if (onResult == null) {
            return;
        }

        String id = messageId == null ? "" : messageId.trim();
        if (id.isBlank()) {
            onResult.accept(null);
            return;
        }

        plugin.scheduler().runAsync(() -> {
            try {
                ChatMessageAuditRecord result = findByMessageId(id);
                onResult.accept(result);
            } catch (Throwable throwable) {
                if (onError != null) {
                    onError.accept(throwable);
                    return;
                }
                onResult.accept(null);
            }
        });
    }

    private ChatMessageAuditRecord findByMessageId(String messageId) {
        if (!running) {
            return null;
        }
        ChatMessageAuditRecord cached = recentRecords.get(messageId);
        if (cached != null) {
            return cached;
        }

        if (!ensureDataSource()) {
            return null;
        }
        HikariDataSource source = dataSource;
        if (source == null || !running) {
            return null;
        }

        String sql = "SELECT message_id, created_at, message_time, server_id, player_uuid, player_name, player_display_name, " +
                "player_group_name, player_prefix, player_reputation, chat_mode, chat_type_name, group_channel, world_name, " +
                "pos_x, pos_y, pos_z, raw_input, chat_message, final_message_json, view_permission " +
                "FROM " + TABLE_NAME + " WHERE message_id = ? LIMIT 1";

        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, messageId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                ChatMessageAuditRecord record = mapRecord(resultSet);
                synchronized (enqueueLock) {
                    if (!running || source != dataSource) {
                        return null;
                    }
                    cacheRecentRecord(record);
                    return record;
                }
            }
        } catch (Exception exception) {
            // A query from the previous session must never close the new pool.
            // The health check owns connection recovery.
            if (running && source == dataSource) {
                logConnectionError("Message inspect query failed: " + exception.getMessage());
            }
            return null;
        }
    }

    private ChatMessageAuditRecord mapRecord(ResultSet resultSet) throws Exception {
        return new ChatMessageAuditRecord(
                resultSet.getString("message_id"),
                resultSet.getLong("created_at"),
                resultSet.getString("message_time"),
                resultSet.getString("server_id"),
                resultSet.getString("player_uuid"),
                resultSet.getString("player_name"),
                resultSet.getString("player_display_name"),
                resultSet.getString("player_group_name"),
                resultSet.getString("player_prefix"),
                resultSet.getString("player_reputation"),
                resultSet.getString("chat_mode"),
                resultSet.getString("chat_type_name"),
                resultSet.getString("group_channel"),
                resultSet.getString("world_name"),
                resultSet.getDouble("pos_x"),
                resultSet.getDouble("pos_y"),
                resultSet.getDouble("pos_z"),
                resultSet.getString("raw_input"),
                resultSet.getString("chat_message"),
                resultSet.getString("final_message_json"),
                resultSet.getString("view_permission")
        );
    }

    public Map<String, String> buildPlaceholders(ChatMessageAuditRecord record) {
        String createdAt = INSPECT_TIME_FORMAT.format(
                Instant.ofEpochMilli(record.createdAtMillis()).atZone(ZoneId.systemDefault()).toLocalDateTime()
        );
        return Map.ofEntries(
                Map.entry("%message_id%", safe(record.messageId())),
                Map.entry("%message_time%", safe(record.messageTime())),
                Map.entry("%message_created_at%", safe(createdAt)),
                Map.entry("%server_id%", safe(record.serverId())),
                Map.entry("%player_name%", safe(record.playerName())),
                Map.entry("%player_uuid%", safe(record.playerUuid())),
                Map.entry("%player_display_name%", safe(record.playerDisplayName())),
                Map.entry("%player_group%", safe(record.playerGroup())),
                Map.entry("%player_prefix%", safe(record.playerPrefix())),
                Map.entry("%player_reputation%", safe(record.playerReputation())),
                Map.entry("%chat_mode%", safe(record.chatMode())),
                Map.entry("%chat_type%", safe(record.chatType())),
                Map.entry("%group_channel%", safe(record.groupChannel())),
                Map.entry("%world%", safe(record.worldName())),
                Map.entry("%x%", formatCoordinate(record.x())),
                Map.entry("%y%", formatCoordinate(record.y())),
                Map.entry("%z%", formatCoordinate(record.z())),
                Map.entry("%message_raw%", safe(record.rawInput())),
                Map.entry("%message_final%", safe(record.chatMessage())),
                Map.entry("%view_permission%", safe(record.viewPermission()))
        );
    }

    private String formatCoordinate(double value) {
        return String.format(Locale.US, "%.2f", value);
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private void cacheRecentRecord(ChatMessageAuditRecord record) {
        String id = record.messageId();
        if (id.isBlank()) {
            return;
        }
        recentRecords.put(id, record);
        recentOrder.addLast(id);
        trimRecentCache();
    }

    private void trimRecentCache() {
        int limit = Math.max(50, Math.min(
                plugin.configuration().getInt("message-inspector.cache.recent-ids-limit", 500),
                10000
        ));
        while (recentOrder.size() > limit) {
            String removed = recentOrder.pollFirst();
            if (removed == null) {
                break;
            }
            recentRecords.remove(removed);
        }
    }

    private void enqueueRecord(ChatMessageAuditRecord record) {
        writeQueue.addLast(record);
        queueSize.incrementAndGet();

        int queueLimit = queueLimit();
        while (queueSize.get() > queueLimit) {
            ChatMessageAuditRecord removed = writeQueue.pollFirst();
            if (removed == null) {
                break;
            }
            queueSize.decrementAndGet();
            backedUpPendingIds.remove(removed.messageId());
            logQueueOverflow();
        }
    }

    private synchronized void flushSafely() {
        if (!running) {
            return;
        }
        try {
            flushNow();
        } catch (Exception exception) {
            logInsertError("Message audit flush failed: " + exception.getMessage());
        }
    }

    private synchronized void healthCheckSafely() {
        if (!running) {
            return;
        }
        try {
            runHealthCheck();
        } catch (Exception exception) {
            logConnectionError("Message audit health-check failed: " + exception.getMessage());
        }
    }

    private void runHealthCheck() {
        if (!isEnabled()) {
            return;
        }

        if (!ensureDataSource()) {
            return;
        }

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
            runRetentionIfNeeded(connection);
        } catch (Exception exception) {
            closeDataSource();
            logConnectionError("Message audit database ping failed: " + exception.getMessage());
        }
    }

    private void flushNow() {
        if (!isEnabled()) {
            clearQueue();
            return;
        }

        int batchSize = Math.max(10, Math.min(
                plugin.configuration().getInt("message-inspector.writer.batch-size", 100),
                1000
        ));
        List<ChatMessageAuditRecord> batch = pollBatch(batchSize);
        if (batch.isEmpty()) {
            return;
        }

        backUpPending(batch);
        if (!ensureDataSource()) {
            requeueFront(batch);
            return;
        }

        try {
            insertBatch(batch);
            for (ChatMessageAuditRecord record : batch) {
                backedUpPendingIds.remove(record.messageId());
            }
        } catch (Exception exception) {
            closeDataSource();
            requeueFront(batch);
            logInsertError("Message audit insert failed: " + exception.getMessage());
        }
    }

    private void clearQueue() {
        writeQueue.clear();
        queueSize.set(0);
        backedUpPendingIds.clear();
    }

    private List<ChatMessageAuditRecord> pollBatch(int size) {
        List<ChatMessageAuditRecord> batch = new ArrayList<>(size);
        while (batch.size() < size) {
            ChatMessageAuditRecord record = writeQueue.pollFirst();
            if (record == null) {
                break;
            }
            queueSize.decrementAndGet();
            batch.add(record);
        }
        return batch;
    }

    private void requeueFront(List<ChatMessageAuditRecord> batch) {
        for (int index = batch.size() - 1; index >= 0; index--) {
            writeQueue.addFirst(batch.get(index));
            queueSize.incrementAndGet();
        }
        int queueLimit = queueLimit();
        while (queueSize.get() > queueLimit) {
            ChatMessageAuditRecord removed = writeQueue.pollFirst();
            if (removed == null) {
                break;
            }
            queueSize.decrementAndGet();
            backedUpPendingIds.remove(removed.messageId());
            logQueueOverflow();
        }
    }

    private boolean ensureDataSource() {
        HikariDataSource current = dataSource;
        if (current != null && !current.isClosed()) {
            return true;
        }

        long retryMillis = Math.max(5L, Math.min(
                plugin.configuration().getLong("message-inspector.database.retry-connect-seconds", 15L),
                3600L
        )) * 1000L;
        long now = System.currentTimeMillis();
        if (now - lastConnectAttemptMillis < retryMillis) {
            return false;
        }

        synchronized (datasourceLock) {
            if (!running) {
                return false;
            }
            if (dataSource != null && !dataSource.isClosed()) {
                return true;
            }
            now = System.currentTimeMillis();
            if (now - lastConnectAttemptMillis < retryMillis) {
                return false;
            }
            lastConnectAttemptMillis = now;

            HikariDataSource newDataSource = null;
            try {
                newDataSource = createDataSource();
                createTableIfNeeded(newDataSource);
                dataSource = newDataSource;
                plugin.getLogger().info("[MessageInspector] Database connection is ready (" + activeProfileName + ")");
                return true;
            } catch (Exception exception) {
                if (newDataSource != null) {
                    try {
                        newDataSource.close();
                    } catch (Exception ignored) {
                    }
                }
                logConnectionError("Message inspector connection failed: " + exception.getMessage());
                return false;
            }
        }
    }

    private HikariDataSource createDataSource() {
        String mode = plugin.configuration().getString("message-inspector.database.mode", "LOCAL");
        String normalizedMode = mode == null ? "LOCAL" : mode.trim().toUpperCase(Locale.ROOT);
        if (normalizedMode.equals("REMOTE")) {
            activeProfileName = "REMOTE-MYSQL";
            activeDialect = DatabaseDialect.MYSQL;
            return createRemoteMySqlDataSource();
        }
        activeProfileName = "LOCAL-SQLITE";
        activeDialect = DatabaseDialect.SQLITE;
        return createLocalSqliteDataSource();
    }

    private HikariDataSource createLocalSqliteDataSource() {
        File localDatabaseFile = resolveLocalDatabaseFile();
        String jdbcUrl = buildSqliteJdbcUrl(localDatabaseFile);
        String poolName = poolName();
        long connectionTimeout = connectionTimeout();
        long validationTimeout = validationTimeout(connectionTimeout);

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setPoolName(poolName + "-SQLite");
        hikariConfig.setJdbcUrl(jdbcUrl);
        hikariConfig.setMaximumPoolSize(1);
        hikariConfig.setMinimumIdle(1);
        hikariConfig.setConnectionTimeout(connectionTimeout);
        hikariConfig.setValidationTimeout(validationTimeout);
        hikariConfig.setInitializationFailTimeout(-1L);
        hikariConfig.setConnectionTestQuery("SELECT 1");
        hikariConfig.setIdleTimeout(0L);
        hikariConfig.setMaxLifetime(0L);
        hikariConfig.setKeepaliveTime(0L);
        return new HikariDataSource(hikariConfig);
    }

    private HikariDataSource createRemoteMySqlDataSource() {
        String basePath = "message-inspector.database.remote";
        String host = plugin.configuration().getString(basePath + ".host", "127.0.0.1");
        int port = plugin.configuration().getInt(basePath + ".port", 3306);
        String database = plugin.configuration().getString(basePath + ".database", "cloverchat");
        String username = environmentOrConfig("CLOVERCHAT_DB_USERNAME", basePath + ".username", "root");
        String password = environmentOrConfig("CLOVERCHAT_DB_PASSWORD", basePath + ".password", "");
        String sslMode = normalizeSslMode(plugin.configuration().getString(basePath + ".ssl-mode", "VERIFY_IDENTITY"));
        boolean allowPublicKeyRetrieval = plugin.configuration().getBoolean(basePath + ".allow-public-key-retrieval", false);
        String timezone = plugin.configuration().getString(basePath + ".server-timezone", "UTC");
        String jdbcUrl = buildMySqlJdbcUrl(host, port, database, sslMode, allowPublicKeyRetrieval, timezone);

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setPoolName(poolName());
        hikariConfig.setJdbcUrl(jdbcUrl);
        hikariConfig.setUsername(username);
        hikariConfig.setPassword(password);
        int maximumPoolSize = Math.max(2, Math.min(
                plugin.configuration().getInt("message-inspector.database.hikari.maximum-pool-size", 8),
                64
        ));
        int minimumIdle = Math.max(1, Math.min(
                plugin.configuration().getInt("message-inspector.database.hikari.minimum-idle", 2),
                maximumPoolSize
        ));
        hikariConfig.setMaximumPoolSize(maximumPoolSize);
        hikariConfig.setMinimumIdle(minimumIdle);
        long connectionTimeout = connectionTimeout();
        long maxLifetime = Math.max(60000L, Math.min(
                plugin.configuration().getLong("message-inspector.database.hikari.max-lifetime-ms", 1800000L),
                86400000L
        ));
        long keepaliveTime = Math.max(30000L, Math.min(
                plugin.configuration().getLong("message-inspector.database.hikari.keepalive-time-ms", 300000L),
                maxLifetime / 2L
        ));
        hikariConfig.setConnectionTimeout(connectionTimeout);
        hikariConfig.setValidationTimeout(validationTimeout(connectionTimeout));
        hikariConfig.setIdleTimeout(Math.max(10000L, Math.min(
                plugin.configuration().getLong("message-inspector.database.hikari.idle-timeout-ms", 600000L),
                3600000L
        )));
        hikariConfig.setMaxLifetime(maxLifetime);
        hikariConfig.setKeepaliveTime(keepaliveTime);
        hikariConfig.setInitializationFailTimeout(-1L);
        hikariConfig.setConnectionTestQuery("SELECT 1");
        hikariConfig.addDataSourceProperty("cachePrepStmts", "true");
        hikariConfig.addDataSourceProperty("prepStmtCacheSize", "250");
        hikariConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
        hikariConfig.addDataSourceProperty("useServerPrepStmts", "true");
        hikariConfig.addDataSourceProperty("rewriteBatchedStatements", "true");
        hikariConfig.addDataSourceProperty("tcpKeepAlive", "true");
        return new HikariDataSource(hikariConfig);
    }

    private String buildMySqlJdbcUrl(
            String host,
            int port,
            String database,
            String sslMode,
            boolean allowPublicKeyRetrieval,
            String timezone
    ) {
        String resolvedHost = host != null && host.matches("[A-Za-z0-9.\\-\\[\\]:]{1,255}")
                ? host
                : "127.0.0.1";
        int resolvedPort = port >= 1 && port <= 65535 ? port : 3306;
        String resolvedDatabase = database != null && database.matches("[A-Za-z0-9_$-]{1,64}")
                ? database
                : "cloverchat";
        String resolvedTimezone = timezone == null || timezone.isBlank() ? "UTC" : timezone;
        return "jdbc:mysql://" + resolvedHost + ":" + resolvedPort + "/" + resolvedDatabase
                + "?useUnicode=true"
                + "&characterEncoding=utf8"
                + "&sslMode=" + sslMode
                + "&allowPublicKeyRetrieval=" + allowPublicKeyRetrieval
                + "&serverTimezone=" + urlEncode(resolvedTimezone);
    }

    private String environmentOrConfig(String environmentName, String path, String fallback) {
        String environmentValue = System.getenv(environmentName);
        if (environmentValue != null && !environmentValue.isBlank()) {
            return environmentValue;
        }
        String configured = plugin.configuration().getString(path, fallback);
        return configured == null ? fallback : configured;
    }

    private int queueLimit() {
        return Math.max(1000, Math.min(
                plugin.configuration().getInt("message-inspector.writer.queue-limit", 10000),
                100000
        ));
    }

    private String poolName() {
        String configured = plugin.configuration().getString(
                "message-inspector.database.hikari.pool-name",
                "CloverChat-MessageInspector"
        );
        if (configured == null || !configured.matches("[A-Za-z0-9_.-]{1,64}")) {
            return "CloverChat-MessageInspector";
        }
        return configured;
    }

    private long connectionTimeout() {
        return Math.max(3000L, Math.min(
                plugin.configuration().getLong("message-inspector.database.hikari.connection-timeout-ms", 10000L),
                60000L
        ));
    }

    private long validationTimeout(long connectionTimeout) {
        return Math.max(1000L, Math.min(
                plugin.configuration().getLong("message-inspector.database.hikari.validation-timeout-ms", 5000L),
                connectionTimeout - 1L
        ));
    }

    private String normalizeSslMode(String value) {
        String normalized = value == null ? "VERIFY_IDENTITY" : value.trim().toUpperCase(Locale.ROOT);
        if (normalized.equals("DISABLED")
                || normalized.equals("PREFERRED")
                || normalized.equals("REQUIRED")
                || normalized.equals("VERIFY_CA")
                || normalized.equals("VERIFY_IDENTITY")) {
            return normalized;
        }
        return "VERIFY_IDENTITY";
    }

    private String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
            return "UTC";
        }
    }

    private String buildSqliteJdbcUrl(File databaseFile) {
        String path = databaseFile.getAbsolutePath().replace("\\", "/");
        return "jdbc:sqlite:" + path + "?busy_timeout=5000&journal_mode=WAL&synchronous=NORMAL&foreign_keys=on";
    }

    private File resolveLocalDatabaseFile() {
        String configuredPath = plugin.configuration().getString("message-inspector.database.local.file", "storage/message-inspector.db");
        if (configuredPath == null || configuredPath.isBlank()) {
            configuredPath = "storage/message-inspector.db";
        }
        File file = resolveConfinedPath(configuredPath, "storage/message-inspector.db");
        if (file == null) {
            throw new IllegalStateException("No safe SQLite path in the CloverChat data folder");
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return file;
    }

    private File resolveConfinedPath(String configuredPath, String fallbackPath) {
        try {
            Path base = plugin.getDataFolder().toPath().toRealPath();
            File candidate = confinedFile(base, configuredPath);
            if (candidate != null) {
                return candidate;
            }
            logBackupError("Unsafe audit path rejected. Checking default path.");
            return confinedFile(base, fallbackPath);
        } catch (IOException exception) {
            logBackupError("Cannot resolve the CloverChat data folder: " + exception.getMessage());
            return null;
        }
    }

    static File confinedFile(Path base, String name) {
        // SQLite uses forward slashes even on Windows, and treats '?' as the start of JDBC options.
        if (name.indexOf('?') >= 0) {
            return null;
        }
        try {
            Path candidate = base.resolve(name.replace('\\', '/')).normalize();
            if (base.equals(candidate) || !candidate.startsWith(base)) {
                return null;
            }
            // Check even dangling links, including those under the default backup directory.
            for (Path path = candidate; !path.equals(base); path = path.getParent()) {
                if (Files.isSymbolicLink(path)) {
                    return null;
                }
            }
            return candidate.toFile();
        } catch (InvalidPathException exception) {
            return null;
        }
    }

    private void createTableIfNeeded(HikariDataSource source) throws Exception {
        try (Connection connection = source.getConnection();
             Statement statement = connection.createStatement()) {
            if (activeDialect == DatabaseDialect.SQLITE) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "message_id TEXT NOT NULL UNIQUE,"
                        + "created_at INTEGER NOT NULL,"
                        + "message_time TEXT NOT NULL,"
                        + "server_id TEXT NOT NULL,"
                        + "player_uuid TEXT NOT NULL,"
                        + "player_name TEXT NOT NULL,"
                        + "player_display_name TEXT NOT NULL,"
                        + "player_group_name TEXT NOT NULL,"
                        + "player_prefix TEXT,"
                        + "player_reputation TEXT NOT NULL,"
                        + "chat_mode TEXT NOT NULL,"
                        + "chat_type_name TEXT NOT NULL,"
                        + "group_channel TEXT NOT NULL,"
                        + "world_name TEXT NOT NULL,"
                        + "pos_x REAL NOT NULL,"
                        + "pos_y REAL NOT NULL,"
                        + "pos_z REAL NOT NULL,"
                        + "raw_input TEXT NOT NULL,"
                        + "chat_message TEXT NOT NULL,"
                        + "final_message_json TEXT NOT NULL,"
                        + "view_permission TEXT NOT NULL"
                        + ")");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_cloverchat_audit_player_name ON " + TABLE_NAME + "(player_name)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_cloverchat_audit_created_at ON " + TABLE_NAME + "(created_at)");
            } else {
                statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " ("
                        + "id BIGINT NOT NULL AUTO_INCREMENT,"
                        + "message_id VARCHAR(80) NOT NULL,"
                        + "created_at BIGINT NOT NULL,"
                        + "message_time VARCHAR(40) NOT NULL,"
                        + "server_id VARCHAR(80) NOT NULL,"
                        + "player_uuid VARCHAR(40) NOT NULL,"
                        + "player_name VARCHAR(64) NOT NULL,"
                        + "player_display_name VARCHAR(255) NOT NULL,"
                        + "player_group_name VARCHAR(120) NOT NULL,"
                        + "player_prefix TEXT,"
                        + "player_reputation VARCHAR(120) NOT NULL,"
                        + "chat_mode VARCHAR(20) NOT NULL,"
                        + "chat_type_name VARCHAR(120) NOT NULL,"
                        + "group_channel VARCHAR(120) NOT NULL,"
                        + "world_name VARCHAR(120) NOT NULL,"
                        + "pos_x DOUBLE NOT NULL,"
                        + "pos_y DOUBLE NOT NULL,"
                        + "pos_z DOUBLE NOT NULL,"
                        + "raw_input TEXT NOT NULL,"
                        + "chat_message TEXT NOT NULL,"
                        + "final_message_json LONGTEXT NOT NULL,"
                        + "view_permission VARCHAR(255) NOT NULL,"
                        + "PRIMARY KEY (id),"
                        + "UNIQUE KEY uq_message_id (message_id),"
                        + "KEY idx_player_name (player_name),"
                        + "KEY idx_created_at (created_at)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            }
        }
        if (activeDialect == DatabaseDialect.SQLITE) {
            hardenFilePermissions(resolveLocalDatabaseFile());
        }
    }

    private void insertBatch(List<ChatMessageAuditRecord> batch) throws Exception {
        String sql = activeDialect == DatabaseDialect.SQLITE ? sqliteUpsertSql() : mySqlUpsertSql();

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (ChatMessageAuditRecord record : batch) {
                statement.setString(1, record.messageId());
                statement.setLong(2, record.createdAtMillis());
                statement.setString(3, record.messageTime());
                statement.setString(4, record.serverId());
                statement.setString(5, record.playerUuid());
                statement.setString(6, record.playerName());
                statement.setString(7, record.playerDisplayName());
                statement.setString(8, record.playerGroup());
                statement.setString(9, record.playerPrefix());
                statement.setString(10, record.playerReputation());
                statement.setString(11, record.chatMode());
                statement.setString(12, record.chatType());
                statement.setString(13, record.groupChannel());
                statement.setString(14, record.worldName());
                statement.setDouble(15, record.x());
                statement.setDouble(16, record.y());
                statement.setDouble(17, record.z());
                statement.setString(18, record.rawInput());
                statement.setString(19, record.chatMessage());
                statement.setString(20, record.finalMessageJson());
                statement.setString(21, record.viewPermission());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private String mySqlUpsertSql() {
        return "INSERT INTO " + TABLE_NAME + " ("
                + "message_id, created_at, message_time, server_id, player_uuid, player_name, player_display_name, "
                + "player_group_name, player_prefix, player_reputation, chat_mode, chat_type_name, group_channel, world_name, "
                + "pos_x, pos_y, pos_z, raw_input, chat_message, final_message_json, view_permission"
                + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE "
                + "created_at = VALUES(created_at), "
                + "message_time = VALUES(message_time), "
                + "server_id = VALUES(server_id), "
                + "player_uuid = VALUES(player_uuid), "
                + "player_name = VALUES(player_name), "
                + "player_display_name = VALUES(player_display_name), "
                + "player_group_name = VALUES(player_group_name), "
                + "player_prefix = VALUES(player_prefix), "
                + "player_reputation = VALUES(player_reputation), "
                + "chat_mode = VALUES(chat_mode), "
                + "chat_type_name = VALUES(chat_type_name), "
                + "group_channel = VALUES(group_channel), "
                + "world_name = VALUES(world_name), "
                + "pos_x = VALUES(pos_x), "
                + "pos_y = VALUES(pos_y), "
                + "pos_z = VALUES(pos_z), "
                + "raw_input = VALUES(raw_input), "
                + "chat_message = VALUES(chat_message), "
                + "final_message_json = VALUES(final_message_json), "
                + "view_permission = VALUES(view_permission)";
    }

    private String sqliteUpsertSql() {
        return "INSERT INTO " + TABLE_NAME + " ("
                + "message_id, created_at, message_time, server_id, player_uuid, player_name, player_display_name, "
                + "player_group_name, player_prefix, player_reputation, chat_mode, chat_type_name, group_channel, world_name, "
                + "pos_x, pos_y, pos_z, raw_input, chat_message, final_message_json, view_permission"
                + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                + "ON CONFLICT(message_id) DO UPDATE SET "
                + "created_at = excluded.created_at, "
                + "message_time = excluded.message_time, "
                + "server_id = excluded.server_id, "
                + "player_uuid = excluded.player_uuid, "
                + "player_name = excluded.player_name, "
                + "player_display_name = excluded.player_display_name, "
                + "player_group_name = excluded.player_group_name, "
                + "player_prefix = excluded.player_prefix, "
                + "player_reputation = excluded.player_reputation, "
                + "chat_mode = excluded.chat_mode, "
                + "chat_type_name = excluded.chat_type_name, "
                + "group_channel = excluded.group_channel, "
                + "world_name = excluded.world_name, "
                + "pos_x = excluded.pos_x, "
                + "pos_y = excluded.pos_y, "
                + "pos_z = excluded.pos_z, "
                + "raw_input = excluded.raw_input, "
                + "chat_message = excluded.chat_message, "
                + "final_message_json = excluded.final_message_json, "
                + "view_permission = excluded.view_permission";
    }

    private void backUpPending(Iterable<ChatMessageAuditRecord> batch) {
        if (!plugin.configuration().getBoolean("message-inspector.backup.enabled", true)) {
            return;
        }
        List<ChatMessageAuditRecord> pending = new ArrayList<>();
        for (ChatMessageAuditRecord record : batch) {
            if (!backedUpPendingIds.contains(record.messageId())) {
                pending.add(record);
            }
        }
        if (!pending.isEmpty() && writeBackup(pending)) {
            for (ChatMessageAuditRecord record : pending) {
                backedUpPendingIds.add(record.messageId());
            }
        }
    }

    private boolean writeBackup(List<ChatMessageAuditRecord> batch) {
        String folder = plugin.configuration().getString("message-inspector.backup.folder", "backups/message-inspector");
        File backupFolder = resolveConfinedPath(
                folder == null || folder.isBlank() ? "backups/message-inspector" : folder,
                "backups/message-inspector"
        );
        if (backupFolder == null) {
            return false;
        }
        if (!backupFolder.exists() && !backupFolder.mkdirs()) {
            logBackupError("Message audit backup folder is not available: " + backupFolder.getAbsolutePath());
            return false;
        }

        File backupFile = resolveBackupFile(backupFolder);
        try (BufferedWriter writer = Files.newBufferedWriter(
                backupFile.toPath(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
                LinkOption.NOFOLLOW_LINKS
        )) {
            for (ChatMessageAuditRecord record : batch) {
                writer.write(toJson(record));
                writer.newLine();
            }
            hardenFilePermissions(backupFile);
            return true;
        } catch (IOException exception) {
            logBackupError("Message audit backup write failed: " + exception.getMessage());
            return false;
        }
    }

    private File resolveBackupFile(File backupFolder) {
        String baseName = "messages-" + LocalDate.now();
        long maxBytes = Math.max(1L, Math.min(
                plugin.configuration().getLong("message-inspector.backup.max-file-size-mb", 64L),
                1024L
        )) * 1024L * 1024L;
        for (int index = 0; index < 10000; index++) {
            String suffix = index == 0 ? "" : "-" + index;
            File candidate = new File(backupFolder, baseName + suffix + ".jsonl");
            if (Files.isSymbolicLink(candidate.toPath())) {
                continue;
            }
            if (!candidate.exists() || candidate.length() < maxBytes) {
                return candidate;
            }
        }
        return new File(backupFolder, baseName + "-" + System.currentTimeMillis() + ".jsonl");
    }

    private void runRetentionIfNeeded(Connection connection) {
        int retentionDays = plugin.configuration().getInt("message-inspector.retention-days", 90);
        if (retentionDays <= 0) {
            return;
        }
        int limitedDays = Math.min(retentionDays, 36500);
        long now = System.currentTimeMillis();
        if (now - lastRetentionRunMillis < 21600000L) {
            return;
        }
        lastRetentionRunMillis = now;
        long cutoff = now - limitedDays * 86400000L;

        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + TABLE_NAME + " WHERE created_at < ?"
        )) {
            statement.setLong(1, cutoff);
            statement.executeUpdate();
        } catch (Exception exception) {
            logConnectionError("Message audit retention cleanup failed: " + exception.getMessage());
        }

        cleanupExpiredBackups(cutoff);
    }

    private void cleanupExpiredBackups(long cutoffMillis) {
        if (!plugin.configuration().getBoolean("message-inspector.backup.enabled", true)) {
            return;
        }
        String folder = plugin.configuration().getString("message-inspector.backup.folder", "backups/message-inspector");
        File backupFolder = resolveConfinedPath(
                folder == null || folder.isBlank() ? "backups/message-inspector" : folder,
                "backups/message-inspector"
        );
        if (backupFolder == null) {
            return;
        }
        File[] files = backupFolder.listFiles(file -> file.isFile()
                && !Files.isSymbolicLink(file.toPath())
                && file.getName().matches("messages-[0-9]{4}-[0-9]{2}-[0-9]{2}(-[0-9]+)?[.]jsonl"));
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.lastModified() < cutoffMillis) {
                try {
                    Files.deleteIfExists(file.toPath());
                } catch (IOException exception) {
                    logBackupError("Could not delete expired backup " + file.getName() + ": " + exception.getMessage());
                }
            }
        }
    }

    private void hardenFilePermissions(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
    }

    private String toJson(ChatMessageAuditRecord record) {
        return "{"
                + "\"message_id\":\"" + json(record.messageId()) + "\","
                + "\"created_at\":" + record.createdAtMillis() + ","
                + "\"message_time\":\"" + json(record.messageTime()) + "\","
                + "\"server_id\":\"" + json(record.serverId()) + "\","
                + "\"player_uuid\":\"" + json(record.playerUuid()) + "\","
                + "\"player_name\":\"" + json(record.playerName()) + "\","
                + "\"player_display_name\":\"" + json(record.playerDisplayName()) + "\","
                + "\"player_group\":\"" + json(record.playerGroup()) + "\","
                + "\"player_prefix\":\"" + json(record.playerPrefix()) + "\","
                + "\"player_reputation\":\"" + json(record.playerReputation()) + "\","
                + "\"chat_mode\":\"" + json(record.chatMode()) + "\","
                + "\"chat_type\":\"" + json(record.chatType()) + "\","
                + "\"group_channel\":\"" + json(record.groupChannel()) + "\","
                + "\"world\":\"" + json(record.worldName()) + "\","
                + "\"x\":" + record.x() + ","
                + "\"y\":" + record.y() + ","
                + "\"z\":" + record.z() + ","
                + "\"message_raw\":\"" + json(record.rawInput()) + "\","
                + "\"message_final\":\"" + json(record.chatMessage()) + "\","
                + "\"final_message_json\":\"" + json(record.finalMessageJson()) + "\","
                + "\"view_permission\":\"" + json(record.viewPermission()) + "\""
                + "}";
    }

    private String json(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char symbol = value.charAt(index);
            if (symbol == '\\') {
                builder.append("\\\\");
                continue;
            }
            if (symbol == '"') {
                builder.append("\\\"");
                continue;
            }
            if (symbol == '\r') {
                builder.append("\\r");
                continue;
            }
            if (symbol == '\n') {
                builder.append("\\n");
                continue;
            }
            if (symbol == '\t') {
                builder.append("\\t");
                continue;
            }
            if (symbol < 0x20) {
                builder.append(String.format("\\u%04x", (int) symbol));
                continue;
            }
            builder.append(symbol);
        }
        return builder.toString();
    }

    private void closeDataSource() {
        HikariDataSource source;
        synchronized (datasourceLock) {
            source = dataSource;
            dataSource = null;
        }
        if (source != null) {
            try {
                source.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void logConnectionError(String message) {
        long now = System.currentTimeMillis();
        if (now - lastConnectionErrorLogMillis < 15000L) {
            return;
        }
        lastConnectionErrorLogMillis = now;
        plugin.getLogger().warning("[MessageInspector] " + message);
    }

    private void logInsertError(String message) {
        long now = System.currentTimeMillis();
        if (now - lastInsertErrorLogMillis < 15000L) {
            return;
        }
        lastInsertErrorLogMillis = now;
        plugin.getLogger().warning("[MessageInspector] " + message);
    }

    private void logBackupError(String message) {
        long now = System.currentTimeMillis();
        if (now - lastBackupErrorLogMillis < 15000L) {
            return;
        }
        lastBackupErrorLogMillis = now;
        plugin.getLogger().warning("[MessageInspector] " + message);
    }

    private void logQueueOverflow() {
        long now = System.currentTimeMillis();
        if (now - lastQueueOverflowLogMillis < 15000L) {
            return;
        }
        lastQueueOverflowLogMillis = now;
        plugin.getLogger().warning("[MessageInspector] Очередь переполнена, самые старые записи удаляются");
    }

    private enum DatabaseDialect {
        SQLITE,
        MYSQL
    }
}
