package com.slyph.cloverchat.command;

import com.slyph.cloverchat.CloverChatPlugin;
import com.slyph.cloverchat.feature.messageinspect.model.ChatMessageAuditRecord;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CloverChatCommand implements CommandExecutor {

    private static final Pattern AUDIT_FIELD = Pattern.compile("%[a-z_]+%");

    private final CloverChatPlugin plugin;

    public CloverChatCommand(CloverChatPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.usage", fallbackUsage()));
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        if (!subcommand.equals("inspect")) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.usage", fallbackUsage()));
            return true;
        }

        if (!sender.hasPermission("cloverchat.command.inspect")) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.no-permission", fallbackNoPermission()));
            return true;
        }

        if (!plugin.messageAuditService().isEnabled()) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.disabled", fallbackDisabled()));
            return true;
        }

        if (args.length < 2 || args[1].isBlank()) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.usage", fallbackUsage()));
            return true;
        }

        String messageId = args[1].trim();
        if (!messageId.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,79}")) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.not-found", fallbackNotFound()));
            return true;
        }
        sendList(sender, senderAsPlayer(sender), readList("inspect-messages.loading", fallbackLoading()));

        plugin.messageAuditService().findByMessageIdAsync(
                messageId,
                record -> scheduleForSender(sender, () -> onInspectLoaded(sender, record)),
                throwable -> scheduleForSender(
                        sender,
                        () -> sendList(sender, senderAsPlayer(sender), readList("inspect-messages.error", fallbackError()))
                )
        );
        return true;
    }

    private void onInspectLoaded(CommandSender sender, ChatMessageAuditRecord record) {
        if (!sender.hasPermission("cloverchat.command.inspect") || !plugin.messageAuditService().isEnabled()) {
            return;
        }
        if (record == null) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.not-found", fallbackNotFound()));
            return;
        }
        if (!canInspect(sender, record)) {
            sendList(sender, senderAsPlayer(sender), readList("inspect-messages.restricted", fallbackRestricted()));
            return;
        }

        List<String> lines = readList("inspect-messages.result", fallbackResult());
        Map<String, String> placeholders = plugin.messageAuditService().buildPlaceholders(record);
        sendListWithReplacements(sender, senderAsPlayer(sender), lines, placeholders);
    }

    private Player senderAsPlayer(CommandSender sender) {
        return sender instanceof Player ? (Player) sender : null;
    }

    private void scheduleForSender(CommandSender sender, Runnable runnable) {
        Player player = senderAsPlayer(sender);
        if (player == null) {
            plugin.scheduler().runGlobal(runnable);
            return;
        }
        plugin.scheduler().runEntity(player, () -> {
            if (player.isOnline()) {
                runnable.run();
            }
        });
    }

    private boolean canInspect(CommandSender sender, ChatMessageAuditRecord record) {
        if (!(sender instanceof Player) || sender.hasPermission("cloverchat.command.inspect.all")) {
            return true;
        }
        String permission = record.viewPermission();
        return permission == null || permission.isBlank() || sender.hasPermission(permission);
    }

    private List<String> readList(String path, List<String> fallback) {
        List<String> lines = plugin.messages().getStringList(path);
        if (lines == null || lines.isEmpty()) {
            return fallback;
        }
        return lines;
    }

    private void sendList(CommandSender sender, Player context, List<String> lines) {
        for (String line : lines) {
            String resolved = plugin.applyPlaceholders(context, line);
            sender.sendMessage(plugin.deserializeColored(resolved));
        }
    }

    private void sendListWithReplacements(
            CommandSender sender,
            Player context,
            List<String> lines,
            Map<String, String> placeholders
    ) {
        for (String line : lines) {
            String replaced = renderLine(line, placeholders, part -> plugin.applyPlaceholders(context, part));
            sender.sendMessage(plugin.deserializeColored(replaced));
        }
    }

    // Recorded fields win over viewer-specific PlaceholderAPI expansions. Never evaluate
    // stored player text as another template, regardless of map iteration order.
    static String renderLine(String line, Map<String, String> fields, UnaryOperator<String> expand) {
        Matcher matcher = AUDIT_FIELD.matcher(line);
        StringBuilder result = new StringBuilder();
        int offset = 0;
        while (matcher.find()) {
            String value = fields.get(matcher.group());
            if (value != null) {
                result.append(expand.apply(line.substring(offset, matcher.start()))).append(value);
                offset = matcher.end();
            }
        }
        return result.append(expand.apply(line.substring(offset))).toString();
    }

    private List<String> fallbackUsage() {
        return Arrays.asList(
                "&7",
                "&#24e765★ Inspect  &#89ffa6|  &#24e765Использование: /cloverchat inspect <message_id>",
                "&7"
        );
    }

    private List<String> fallbackNoPermission() {
        return Arrays.asList(
                "&7",
                "&#ff6b6b✖ Ошибка  &#ffc1c1|  &#ff8f8fУ вас нет права на эту команду",
                "&7"
        );
    }

    private List<String> fallbackDisabled() {
        return Arrays.asList(
                "&7",
                "&#ff6b6b✖ Ошибка  &#ffc1c1|  &#ff8f8fMessage Inspector выключен в config.yml",
                "&7"
        );
    }

    private List<String> fallbackLoading() {
        return Arrays.asList(
                "&7",
                "&#24e765★ Inspect  &#89ffa6|  &#24e765Поиск сообщения по ID...",
                "&7"
        );
    }

    private List<String> fallbackNotFound() {
        return Arrays.asList(
                "&7",
                "&#ff6b6b✖ Ошибка  &#ffc1c1|  &#ff8f8fСообщение с таким ID не найдено",
                "&7"
        );
    }

    private List<String> fallbackError() {
        return Arrays.asList(
                "&7",
                "&#ff6b6b✖ Ошибка  &#ffc1c1|  &#ff8f8fНе удалось получить данные из базы",
                "&7"
        );
    }

    private List<String> fallbackRestricted() {
        return Arrays.asList(
                "&7",
                "&#ff6b6b✖ Ошибка  &#ffc1c1|  &#ff8f8fУ вас нет доступа к этому каналу сообщений",
                "&7"
        );
    }

    private List<String> fallbackResult() {
        return Arrays.asList(
                "&7",
                "&#24e765★ Inspect  &#89ffa6|  &#24e765ID: &#d6fff7%message_id%",
                "&#CBFFF7✎ Автор: &#90FFE7%player_name% &#A5A5A5(%player_uuid%)",
                "&#CBFFF7⚑ Группа: &#90FFE7%player_group%",
                "&#CBFFF7⚑ Префикс: &#90FFE7%player_prefix%",
                "&#CBFFF7⚑ Репутация: &#90FFE7%player_reputation%",
                "&#CBFFF7🕓 Время: &#90FFE7%message_time% &#A5A5A5(%message_created_at%)",
                "&#CBFFF7🌐 Сервер: &#90FFE7%server_id% &#A5A5A5| &#90FFE7%world% &#A5A5A5X:%x% Y:%y% Z:%z%",
                "&#CBFFF7📡 Режим: &#90FFE7%chat_mode% &#A5A5A5| &#90FFE7%chat_type% &#A5A5A5| &#90FFE7%group_channel%",
                "&#CBFFF7🔒 View permission: &#90FFE7%view_permission%",
                "&#CBFFF7🧾 Raw: &#90FFE7%message_raw%",
                "&#CBFFF7💬 Final: &#90FFE7%message_final%",
                "&7"
        );
    }
}
