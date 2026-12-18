package com.slyph.cloverchat;

import com.slyph.cloverchat.command.CloverChatCommand;
import com.slyph.cloverchat.command.PrivateMessageCommand;
import com.slyph.cloverchat.command.ReloadCommand;
import com.slyph.cloverchat.command.completer.CloverChatTabCompleter;
import com.slyph.cloverchat.command.completer.PrivateMessageTabCompleter;
import com.slyph.cloverchat.command.completer.ReloadTabCompleter;
import com.slyph.cloverchat.feature.automessage.AutoMessageService;
import com.slyph.cloverchat.feature.cache.ChatCacheService;
import com.slyph.cloverchat.feature.censor.CensorService;
import com.slyph.cloverchat.feature.headmessage.HeadMessageService;
import com.slyph.cloverchat.feature.messageinspect.MessageAuditService;
import com.slyph.cloverchat.feature.messagestyle.MessageStyleService;
import com.slyph.cloverchat.feature.proxysync.VelocityProxyChatService;
import com.slyph.cloverchat.feature.redis.RedisChatService;
import com.slyph.cloverchat.feature.updatechecker.UpdateCheckerService;
import com.slyph.cloverchat.integration.cloverbadges.CloverBadgesMessageColorBridge;
import com.slyph.cloverchat.listener.CardboardChatBridge;
import com.slyph.cloverchat.listener.ChatListener;
import com.slyph.cloverchat.listener.CommandCooldownListener;
import com.slyph.cloverchat.listener.JoinQuitListener;
import com.slyph.cloverchat.listener.ModernChatBridge;
import com.slyph.cloverchat.listener.QuickPrivateMessageListener;
import com.slyph.cloverchat.util.CompatScheduler;
import com.slyph.cloverchat.util.ColorUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class CloverChatPlugin extends JavaPlugin {

    private static final int LOG_BOX_INNER_WIDTH = 58;
    private static final String LOG_TOP = "╔" + "═".repeat(LOG_BOX_INNER_WIDTH + 2) + "╗";
    private static final String LOG_SEPARATOR = "╠" + "═".repeat(LOG_BOX_INNER_WIDTH + 2) + "╣";
    private static final String LOG_BOTTOM = "╚" + "═".repeat(LOG_BOX_INNER_WIDTH + 2) + "╝";
    private static final List<String> SUPPORTED_LANGUAGES = Arrays.asList("ru", "ua", "en", "de");
    private static final String DEFAULT_LANGUAGE = "ru";

    private boolean placeholderApiHooked;
    private ChatCacheService chatCacheService;
    private CompatScheduler compatScheduler;
    private CensorService censorService;
    private HeadMessageService headMessageService;
    private MessageAuditService messageAuditService;
    private MessageStyleService messageStyleService;
    private CloverBadgesMessageColorBridge cloverBadgesMessageColorBridge;
    private UpdateCheckerService updateCheckerService;
    private AutoMessageService autoMessageService;
    private VelocityProxyChatService velocityProxyChatService;
    private RedisChatService redisChatService;
    private FileConfiguration messagesConfiguration;
    private FileConfiguration hoversConfiguration;
    private FileConfiguration autoMessagesConfiguration;
    private boolean modernChatBridgeEnabled;
    private boolean legacyCardboardChat;
    private boolean fabricRuntime;
    private String activeLanguage = DEFAULT_LANGUAGE;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadAdditionalConfigurations();
        placeholderApiHooked = getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
        chatCacheService = new ChatCacheService(this);
        compatScheduler = new CompatScheduler(this);
        censorService = new CensorService(this);
        headMessageService = new HeadMessageService(this);
        messageAuditService = new MessageAuditService(this);
        messageStyleService = new MessageStyleService(this);
        cloverBadgesMessageColorBridge = new CloverBadgesMessageColorBridge(this);
        updateCheckerService = new UpdateCheckerService(this);
        autoMessageService = new AutoMessageService(this);
        velocityProxyChatService = new VelocityProxyChatService(this);
        redisChatService = new RedisChatService(this);

        ChatListener chatListener = new ChatListener(this);
        boolean cardboard = isCardboardServer();
        fabricRuntime = cardboard || isFabricRuntime();
        // Cardboard 26.4 already calls AsyncPlayerChatEvent for player messages.
        // A PlayerChatEvent listener would force a second, legacy dispatch.
        legacyCardboardChat = cardboard && !CardboardChatBridge.hasVerifiedChatEvent(getServer().getBukkitVersion());
        if (fabricRuntime) {
            modernChatBridgeEnabled = false;
            getServer().getPluginManager().registerEvents(chatListener, this);
            if (legacyCardboardChat) {
                getServer().getPluginManager().registerEvents(new CardboardChatBridge(chatListener), this);
            }
        } else {
            modernChatBridgeEnabled = new ModernChatBridge(this, chatListener).register();
            if (!modernChatBridgeEnabled) {
                getServer().getPluginManager().registerEvents(chatListener, this);
            }
        }
        getServer().getPluginManager().registerEvents(new JoinQuitListener(this), this);
        getServer().getPluginManager().registerEvents(new CommandCooldownListener(this), this);
        getServer().getPluginManager().registerEvents(new QuickPrivateMessageListener(this), this);

        PrivateMessageCommand privateMessageCommand = new PrivateMessageCommand(this);
        PluginCommand mCommand = getCommand("m");
        if (mCommand != null) {
            mCommand.setExecutor(privateMessageCommand);
            mCommand.setTabCompleter(new PrivateMessageTabCompleter());
        }

        ReloadCommand reloadCommand = new ReloadCommand(this);
        PluginCommand reloadPluginCommand = getCommand("cloverchatreload");
        if (reloadPluginCommand != null) {
            reloadPluginCommand.setExecutor(reloadCommand);
            reloadPluginCommand.setTabCompleter(new ReloadTabCompleter());
        }

        CloverChatCommand cloverChatCommand = new CloverChatCommand(this);
        PluginCommand cloverCommand = getCommand("cloverchat");
        if (cloverCommand != null) {
            cloverCommand.setExecutor(cloverChatCommand);
            cloverCommand.setTabCompleter(new CloverChatTabCompleter(this));
        }

        messageAuditService.start();
        updateCheckerService.start();
        autoMessageService.start();
        velocityProxyChatService.start();
        redisChatService.start();
        logStartupBanner();
    }

    @Override
    public void onDisable() {
        if (censorService != null) {
            censorService.close();
        }
        if (headMessageService != null) {
            headMessageService.clearAll();
        }
        if (messageAuditService != null) {
            messageAuditService.stop();
        }
        if (updateCheckerService != null) {
            updateCheckerService.stop();
        }
        if (autoMessageService != null) {
            autoMessageService.stop();
        }
        if (velocityProxyChatService != null) {
            velocityProxyChatService.stop();
        }
        if (redisChatService != null) {
            redisChatService.stop();
        }
    }

    public FileConfiguration configuration() {
        return getConfig();
    }

    public FileConfiguration messages() {
        return messagesConfiguration;
    }

    public FileConfiguration hovers() {
        return hoversConfiguration;
    }

    public FileConfiguration autoMessages() {
        return autoMessagesConfiguration;
    }

    public boolean isPlaceholderApiHooked() {
        return placeholderApiHooked;
    }

    public ChatCacheService chatCacheService() {
        return chatCacheService;
    }

    public String messageFormat(String path, String fallback) {
        return chatCacheService.format(path, fallback);
    }

    public List<String> hoverLines(String path) {
        return chatCacheService.hoverLines(path);
    }

    public Component deserializeFormat(String text) {
        return chatCacheService.formatComponent(text);
    }

    public Component deserializeHover(String text) {
        return chatCacheService.hoverComponent(text);
    }

    public String activeLanguage() {
        return activeLanguage;
    }

    public HeadMessageService headMessageService() {
        return headMessageService;
    }

    public CensorService censorService() {
        return censorService;
    }

    public MessageAuditService messageAuditService() {
        return messageAuditService;
    }

    public MessageStyleService messageStyleService() {
        return messageStyleService;
    }

    public CloverBadgesMessageColorBridge cloverBadgesMessageColorBridge() {
        return cloverBadgesMessageColorBridge;
    }

    public CompatScheduler scheduler() {
        return compatScheduler;
    }

    public VelocityProxyChatService proxyChatSyncService() {
        return velocityProxyChatService;
    }

    public RedisChatService redisChatService() {
        return redisChatService;
    }

    public String applyColor(String text) {
        return ColorUtil.colorize(text, configuration().getBoolean("hex-colors", true));
    }

    public Component deserializeColored(String text) {
        return ColorUtil.toComponent(text, configuration().getBoolean("hex-colors", true));
    }

    public String applyPlaceholders(Player player, String text) {
        if (text == null) {
            return "";
        }
        if (!placeholderApiHooked || player == null) {
            return text;
        }
        return chatCacheService.placeholders(player, text);
    }

    public void sendConfiguredLines(CommandSender recipient, Player placeholderContext, List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        for (String line : lines) {
            String resolved = applyPlaceholders(placeholderContext, line);
            recipient.sendMessage(deserializeColored(resolved));
        }
    }

    public void reloadPluginConfiguration() {
        if (messageAuditService != null) {
            messageAuditService.stop();
        }
        reloadConfig();
        placeholderApiHooked = getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
        loadAdditionalConfigurations();
        if (chatCacheService != null) {
            chatCacheService.reload();
        }
        if (censorService != null) {
            censorService.reload();
        }
        if (messageStyleService != null) {
            messageStyleService.reload();
        }
        if (updateCheckerService != null) {
            updateCheckerService.restart();
        }
        if (autoMessageService != null) {
            autoMessageService.restart();
        }
        if (messageAuditService != null) {
            messageAuditService.start();
        }
        if (velocityProxyChatService != null) {
            velocityProxyChatService.restart();
        }
        if (redisChatService != null) {
            redisChatService.restart();
        }
    }

    private void loadAdditionalConfigurations() {
        migrateLegacyLanguageFiles();
        String requestedLanguage = normalizeLanguage(configuration().getString("language", DEFAULT_LANGUAGE));
        if (!SUPPORTED_LANGUAGES.contains(requestedLanguage)) {
            requestedLanguage = DEFAULT_LANGUAGE;
        }
        activeLanguage = requestedLanguage;

        ensureLanguageResources(DEFAULT_LANGUAGE);
        ensureLanguageResources(activeLanguage);

        File messagesFile = ensureLanguageResourceFile(activeLanguage, "messages.yml");
        File hoversFile = ensureLanguageResourceFile(activeLanguage, "hovers.yml");
        File autoMessagesFile = ensureRootResourceFile("auto-messages.yml");
        messagesConfiguration = loadWithDefaults(messagesFile, "langs/" + activeLanguage + "/messages.yml");
        hoversConfiguration = loadWithDefaults(hoversFile, "langs/" + activeLanguage + "/hovers.yml");
        autoMessagesConfiguration = YamlConfiguration.loadConfiguration(autoMessagesFile);
    }

    private FileConfiguration loadWithDefaults(File file, String resourcePath) {
        YamlConfiguration configuration = new YamlConfiguration();
        boolean loaded = false;
        try {
            configuration.load(file);
            loaded = true;
        } catch (IOException | InvalidConfigurationException exception) {
            getLogger().warning("Cannot read " + file.getName() + ". Using bundled defaults and leaving the file unchanged.");
            configuration = new YamlConfiguration();
        }
        try (InputStream inputStream = getResource(resourcePath)) {
            if (inputStream == null) {
                return configuration;
            }
            YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(inputStream, StandardCharsets.UTF_8)
            );
            boolean missingKeys = !configuration.getKeys(true).containsAll(defaults.getKeys(true));
            configuration.setDefaults(defaults);
            configuration.options().copyDefaults(true);
            if (loaded && missingKeys) {
                configuration.save(file);
            }
        } catch (IOException exception) {
            getLogger().warning("Failed to update " + file.getName() + ": " + exception.getMessage());
        }
        return configuration;
    }

    private void ensureLanguageResources(String language) {
        ensureLanguageResourceFile(language, "messages.yml");
        ensureLanguageResourceFile(language, "hovers.yml");
    }

    private File ensureLanguageResourceFile(String language, String fileName) {
        File file = new File(new File(getDataFolder(), "langs" + File.separator + language), fileName);
        if (!file.exists()) {
            saveResource("langs/" + language + "/" + fileName, false);
        }
        return file;
    }

    private File ensureRootResourceFile(String fileName) {
        File file = new File(getDataFolder(), fileName);
        if (!file.exists()) {
            saveResource(fileName, false);
        }
        return file;
    }

    private void migrateLegacyLanguageFiles() {
        File legacyMessages = new File(getDataFolder(), "messages.yml");
        File legacyHovers = new File(getDataFolder(), "hovers.yml");
        File ruDir = new File(getDataFolder(), "langs" + File.separator + DEFAULT_LANGUAGE);
        if (!ruDir.exists()) {
            ruDir.mkdirs();
        }

        File ruMessages = new File(ruDir, "messages.yml");
        File ruHovers = new File(ruDir, "hovers.yml");

        if (legacyMessages.exists() && !ruMessages.exists()) {
            legacyMessages.renameTo(ruMessages);
        }
        if (legacyHovers.exists() && !ruHovers.exists()) {
            legacyHovers.renameTo(ruHovers);
        }
    }

    private boolean isFabricRuntime() {
        try {
            Class.forName("net.fabricmc.loader.api.FabricLoader", false, getClass().getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private String normalizeLanguage(String input) {
        if (input == null) {
            return DEFAULT_LANGUAGE;
        }
        String normalized = input.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return DEFAULT_LANGUAGE;
        }
        return normalized;
    }

    private boolean isCardboardServer() {
        String serverName = getServer().getName();
        String serverVersion = getServer().getVersion();
        String bukkitVersion = getServer().getBukkitVersion();
        String fingerprint = String.join(" ",
                serverName == null ? "" : serverName,
                serverVersion == null ? "" : serverVersion,
                bukkitVersion == null ? "" : bukkitVersion
        ).toLowerCase(Locale.ROOT);
        return fingerprint.contains("cardboard");
    }

    private void logStartupBanner() {
        String version = getDescription().getVersion();
        String placeholderApiStatus = placeholderApiHooked ? "Подключен" : "Не найден";
        String updateCheckerStatus = configuration().getBoolean("update-checker.enabled", true) ? "Включена" : "Выключена";
        String autoMessagesStatus = autoMessages() != null && autoMessages().getBoolean("enabled", false) ? "Включены" : "Выключены";
        String proxySyncStatus = configuration().getBoolean("proxy-sync.enabled", false) ? "Включен" : "Выключен";
        String proxyTransport = configuration().getString("proxy-sync.transport", "VELOCITY").toUpperCase(Locale.ROOT);
        String messageInspectorStatus = messageAuditService != null && messageAuditService.isEnabled() ? "Включен" : "Выключен";
        String messageInspectorProfile = messageAuditService == null ? "-" : messageAuditService.activeProfileName();
        String schedulerMode = compatScheduler != null && compatScheduler.isFolia() ? "Folia" : "Paper/Spigot";
        String chatMode = legacyCardboardChat
                ? "AsyncPlayerChatEvent + PlayerChatEvent fallback"
                : modernChatBridgeEnabled ? "AsyncChatEvent (Paper)"
                : fabricRuntime ? "AsyncPlayerChatEvent (Fabric/Cardboard)" : "AsyncPlayerChatEvent";

        getLogger().info("");
        getLogger().info(LOG_TOP);
        getLogger().info(boxLine("CloverChat"));
        getLogger().info(boxLine("Автор: slyph"));
        getLogger().info(LOG_SEPARATOR);
        getLogger().info(boxLine("Версия: " + version));
        getLogger().info(boxLine("Язык: " + activeLanguage));
        getLogger().info(boxLine("Чат режим: " + chatMode));
        getLogger().info(boxLine("PlaceholderAPI: " + placeholderApiStatus));
        getLogger().info(boxLine("Проверка обновлений: " + updateCheckerStatus));
        getLogger().info(boxLine("Автосообщения: " + autoMessagesStatus));
        getLogger().info(boxLine("Proxy Sync (" + proxyTransport + "): " + proxySyncStatus));
        getLogger().info(boxLine("Message Inspector: " + messageInspectorStatus + " (" + messageInspectorProfile + ")"));
        getLogger().info(boxLine("Scheduler: " + schedulerMode));
        getLogger().info(boxLine("Конфиги: config.yml | auto-messages.yml | langs/" + activeLanguage + "/"));
        getLogger().info(LOG_BOTTOM);
        getLogger().info("");
    }

    private String boxLine(String text) {
        String raw = text == null ? "" : text;
        String normalized = raw.length() > LOG_BOX_INNER_WIDTH ? raw.substring(0, LOG_BOX_INNER_WIDTH) : raw;
        String padding = " ".repeat(Math.max(0, LOG_BOX_INNER_WIDTH - normalized.length()));
        return "║ " + normalized + padding + " ║";
    }
}
