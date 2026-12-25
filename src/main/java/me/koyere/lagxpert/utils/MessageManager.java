package me.koyere.lagxpert.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import me.koyere.lagxpert.config.YamlFiles;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * Utility class for retrieving and formatting plugin messages.
 * Messages are loaded from a FileConfiguration object, typically messages.yml.
 *
 * Supports structured message nodes where each message can have 'full' and 'short'
 * variants. When a path points to a configuration section, the 'full' sub-key is
 * resolved automatically for standard retrieval, and 'short' is used for ActionBar.
 */
public class MessageManager {

    private static final String DEFAULT_PREFIX = "&7[&bLagXpert&7] ";
    private static final int ACTIONBAR_MAX_LENGTH = 100;

    private static volatile FileConfiguration messagesConfig;
    /** The messages.yml inside the jar, used for every key the owner's file lacks. */
    private static volatile FileConfiguration bundled;

    public static void initialize(FileConfiguration config) {
        bundled = YamlFiles.bundled("messages.yml");
        messagesConfig = config;
    }

    // ─── Lookup ─────────────────────────────────────────────────────────

    /**
     * Finds a text: first in the owner's file, then in the bundled one. A key may be a
     * single text or a section with a "full" and a "short" version.
     *
     * @return the uncoloured text, or null when no file has it
     */
    private static String find(String path, boolean preferShort) {
        for (FileConfiguration config : new FileConfiguration[]{messagesConfig, bundled}) {
            if (config == null) {
                continue;
            }
            Object value = config.get(path, null);
            if (value instanceof ConfigurationSection) {
                ConfigurationSection section = (ConfigurationSection) value;
                Object text = preferShort ? section.get("short", null) : null;
                value = text != null ? text : section.get("full", null);
            }
            if (value != null && !(value instanceof ConfigurationSection)) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    private static String findOrName(String path, boolean preferShort) {
        String text = find(path, preferShort);
        return text != null ? text : "&cMissing message: " + path;
    }

    private static String fill(String text, Map<String, Object> replacements) {
        // Placeholders are filled in before colours are translated, so that colour
        // codes inside a value work as well.
        if (replacements != null) {
            for (Map.Entry<String, Object> entry : replacements.entrySet()) {
                text = text.replace("{" + entry.getKey() + "}", String.valueOf(entry.getValue()));
            }
        }
        return color(text);
    }

    public static String color(String input) {
        return input == null ? "" : ChatColor.translateAlternateColorCodes('&', input);
    }

    /** The text without colour translation. */
    public static String getRaw(String path) {
        return findOrName(path, false);
    }

    public static String get(String path) {
        return color(getRaw(path));
    }

    public static String getFormatted(String path, Map<String, Object> replacements) {
        return fill(getRaw(path), replacements);
    }

    /**
     * Shorthand for {@link #getFormatted}: names and values in turn, for example
     * {@code format("diagnose.done", "count", 5, "world", "world_nether")}.
     */
    public static String format(String path, Object... namesAndValues) {
        Map<String, Object> replacements = new HashMap<>();
        for (int i = 0; i + 1 < namesAndValues.length; i += 2) {
            replacements.put(String.valueOf(namesAndValues[i]), namesAndValues[i + 1]);
        }
        return getFormatted(path, replacements);
    }

    /** Like {@link #getFormatted}, with a text to use when no file has the key. */
    public static String getOrDefault(String path, String def, Map<String, Object> replacements) {
        String text = find(path, false);
        return fill(text != null ? text : def == null ? "" : def, replacements);
    }

    public static List<String> getListOrDefault(String path, List<String> def, Map<String, Object> replacements) {
        List<String> lines = null;
        for (FileConfiguration config : new FileConfiguration[]{messagesConfig, bundled}) {
            Object value = config == null ? null : config.get(path, null);
            if (value instanceof List) {
                lines = config.getStringList(path);
                break;
            }
            if (value instanceof String) {
                lines = Collections.singletonList((String) value);
                break;
            }
        }
        List<String> result = new ArrayList<>();
        for (String line : lines != null ? lines : def != null ? def : Collections.<String>emptyList()) {
            result.add(fill(line == null ? "" : line, replacements));
        }
        return result;
    }

    public static List<String> getList(String path) {
        return getListOrDefault(path, null, null);
    }

    public static String getPrefix() {
        String prefix = find("prefix", false);
        return color(prefix != null ? prefix : DEFAULT_PREFIX);
    }

    public static String getTranslation(String key, String defaultName) {
        String name = find("translations." + key, false);
        return name != null ? name : defaultName;
    }

    public static String getPrefixedMessage(String path) {
        return getPrefix() + get(path);
    }

    public static String getPrefixedFormattedMessage(String path, Map<String, Object> replacements) {
        return getPrefix() + getFormatted(path, replacements);
    }

    /** {@link #format} with the prefix in front. */
    public static String prefixed(String path, Object... namesAndValues) {
        return getPrefix() + format(path, namesAndValues);
    }

    /** The short version, for the action bar; the full one when there is none. */
    public static String getShortMessage(String path) {
        return color(findOrName(path, true));
    }

    public static String getPrefixedShortMessage(String path) {
        return getPrefix() + getShortMessage(path);
    }

    // ─── Delivery ───────────────────────────────────────────────────────

    /** Where players are told that a limit stopped them: chat, action bar or both. */
    public static MessageType getRestrictionMessageType() {
        return messageType("delivery.restrictions.method");
    }

    public static MessageType getDefaultMessageType() {
        return messageType("delivery.default-method");
    }

    private static MessageType messageType(String path) {
        String method = find(path, false);
        if (method != null) {
            switch (method.trim().toLowerCase(Locale.ROOT)) {
                case "actionbar":
                    return MessageType.ACTIONBAR;
                case "both":
                    return MessageType.BOTH;
                default:
                    break;
            }
        }
        return MessageType.CHAT;
    }

    public static void sendMessage(Player player, String message, MessageType messageType) {
        if (player == null || message == null || messageType == null) {
            return;
        }
        if (messageType != MessageType.ACTIONBAR) {
            player.sendMessage(message);
        }
        if (messageType != MessageType.CHAT) {
            sendActionBarMessage(player, message);
        }
    }

    public static void sendPrefixedMessage(Player player, String path, MessageType messageType) {
        sendMessage(player, getPrefixedMessage(path), messageType);
    }

    public static void sendPrefixedFormattedMessage(Player player, String path, Map<String, Object> replacements,
                                                    MessageType messageType) {
        sendMessage(player, getPrefixedFormattedMessage(path, replacements), messageType);
    }

    public static void sendRestrictionMessage(Player player, String path) {
        sendFormattedRestrictionMessage(player, path, null);
    }

    public static void sendFormattedRestrictionMessage(Player player, String path, Map<String, Object> replacements) {
        MessageType type = getRestrictionMessageType();
        if (type != MessageType.ACTIONBAR) {
            sendMessage(player, getPrefixedFormattedMessage(path, replacements), MessageType.CHAT);
        }
        if (type != MessageType.CHAT) {
            sendMessage(player, getPrefix() + fill(findOrName(path, true), replacements), MessageType.ACTIONBAR);
        }
    }

    private static void sendActionBarMessage(Player player, String message) {
        try {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    TextComponent.fromLegacyText(shorten(message)));
        } catch (RuntimeException | LinkageError e) {
            player.sendMessage(message);
        }
    }

    /** Cuts a text to what fits on the action bar without splitting a colour code. */
    private static String shorten(String message) {
        int visible = 0;
        for (int i = 0; i < message.length(); i++) {
            if (message.charAt(i) == ChatColor.COLOR_CHAR) {
                i++;
            } else if (++visible > ACTIONBAR_MAX_LENGTH) {
                return message.substring(0, i) + "...";
            }
        }
        return message;
    }
}
