package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.MessageType;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Delivers the plugin's alerts to console and players.
 *
 * Every alert passes a global burst limit and a cooldown per receiver, kept per
 * alert type and context, so a persisting problem is reported once in a while
 * instead of every time it is noticed. The console counts as a receiver.
 */
public class AlertPipeline {

    private static AlertPipeline instance;

    // Alert severity levels
    public enum AlertLevel {
        DEBUG,
        INFO,
        /** Good news: worth telling staff in chat, but not a warning. */
        NOTICE,
        WARNING,
        CRITICAL,
        EMERGENCY
    }

    // Delivery targets
    public enum AlertTarget {
        CONSOLE,
        PLAYERS_WITH_PERMISSION,
        AFFECTED_PLAYERS,
        ALL_PLAYERS
    }

    // Per-player cooldown tracking
    // Structure: Player UUID → (Alert Key → Timestamp)
    private final Map<UUID, Map<String, Long>> playerCooldowns = new ConcurrentHashMap<>();

    /** Stands for the console in the cooldown map. */
    private static final UUID CONSOLE = new UUID(0L, 0L);

    // Global rate limiting
    private final AtomicInteger alertsThisSecond = new AtomicInteger(0);
    private final AtomicLong secondWindowStart = new AtomicLong(System.currentTimeMillis());
    private int maxAlertsPerSecond = 10;

    private volatile int defaultCooldownSeconds = 15;

    // Statistics
    private final AtomicLong totalAlertsSent = new AtomicLong(0);
    private final AtomicLong totalAlertsSuppressed = new AtomicLong(0);

    private AlertPipeline() {
        loadCooldownConfig();
    }

    public static AlertPipeline getInstance() {
        if (instance == null) {
            instance = new AlertPipeline();
        }
        return instance;
    }

    /**
     * Reloads cooldown configuration from alerts.yml.
     */
    public void loadCooldownConfig() {
        this.defaultCooldownSeconds = ConfigManager.getAlertCooldownDefaultSeconds();

        // The global rate limit is only used here
        this.maxAlertsPerSecond = YamlFiles.load("alerts.yml").getInt("global-rate-limit.max-alerts-per-second", 10);
    }

    /**
     * Context for a single alert. Immutable builder-style.
     */
    public static class AlertContext {
        private final AlertLevel level;
        private final String alertType;
        private final String contextKey;
        private final String messagePath;
        private final Map<String, Object> placeholders;
        private final String rawMessage;
        private final AlertTarget target;
        private final String permission;
        private final UUID targetPlayerUuid;
        private final boolean logToConsole;
        private final boolean logToActionLogger;

        private AlertContext(Builder builder) {
            this.level = builder.level;
            this.alertType = builder.alertType;
            this.contextKey = builder.contextKey;
            this.messagePath = builder.messagePath;
            this.placeholders = builder.placeholders;
            this.rawMessage = builder.rawMessage;
            this.target = builder.target;
            this.permission = builder.permission;
            this.targetPlayerUuid = builder.targetPlayerUuid;
            this.logToConsole = builder.logToConsole;
            this.logToActionLogger = builder.logToActionLogger;
        }

        public AlertLevel getLevel() { return level; }
        public String getAlertType() { return alertType; }
        public String getContextKey() { return contextKey; }
        public String getMessagePath() { return messagePath; }
        public Map<String, Object> getPlaceholders() { return placeholders; }
        public String getRawMessage() { return rawMessage; }
        public AlertTarget getTarget() { return target; }
        public String getPermission() { return permission; }
        public UUID getTargetPlayerUuid() { return targetPlayerUuid; }
        public boolean isLogToConsole() { return logToConsole; }
        public boolean isLogToActionLogger() { return logToActionLogger; }

        /**
         * Generates a deduplication key from alertType + contextKey.
         */
        public String getDedupeKey() {
            if (contextKey != null && !contextKey.isEmpty()) {
                return alertType + "_" + contextKey;
            }
            return alertType;
        }

        public static Builder builder(AlertLevel level, String alertType) {
            return new Builder(level, alertType);
        }

        public static class Builder {
            private final AlertLevel level;
            private final String alertType;
            private String contextKey = null;
            private String messagePath = null;
            private Map<String, Object> placeholders = null;
            private String rawMessage = null;
            private AlertTarget target = AlertTarget.CONSOLE;
            private String permission = null;
            private UUID targetPlayerUuid = null;
            private boolean logToConsole = true;
            private boolean logToActionLogger = true;

            public Builder(AlertLevel level, String alertType) {
                this.level = level;
                this.alertType = alertType;
            }

            public Builder contextKey(String contextKey) {
                this.contextKey = contextKey;
                return this;
            }

            public Builder messagePath(String messagePath) {
                this.messagePath = messagePath;
                return this;
            }

            public Builder placeholders(Map<String, Object> placeholders) {
                this.placeholders = placeholders;
                return this;
            }

            public Builder rawMessage(String rawMessage) {
                this.rawMessage = rawMessage;
                return this;
            }

            public Builder target(AlertTarget target) {
                this.target = target;
                return this;
            }

            public Builder permission(String permission) {
                this.permission = permission;
                return this;
            }

            public Builder targetPlayerUuid(UUID targetPlayerUuid) {
                this.targetPlayerUuid = targetPlayerUuid;
                return this;
            }

            public Builder logToConsole(boolean logToConsole) {
                this.logToConsole = logToConsole;
                return this;
            }

            public Builder logToActionLogger(boolean logToActionLogger) {
                this.logToActionLogger = logToActionLogger;
                return this;
            }

            public AlertContext build() {
                return new AlertContext(this);
            }
        }
    }

    /**
     * Sends an alert through the pipeline.
     * This is the SINGLE entry point for all plugin alerts.
     *
     * @param ctx AlertContext with all delivery parameters
     * @return true if the alert was delivered, false if suppressed
     */
    public boolean send(AlertContext ctx) {
        if (ctx == null) {
            return false;
        }

        // Resolve the message text
        String message = resolveMessage(ctx);
        if (message == null || message.isEmpty()) {
            return false;
        }

        // Global burst protection
        if (!checkGlobalRateLimit()) {
            totalAlertsSuppressed.incrementAndGet();
            return false;
        }

        boolean delivered = false;

        // Deliver to console
        if (ctx.isLogToConsole() && isOffCooldown(CONSOLE, ctx)) {
            deliverToConsole(ctx.getLevel(), message);
            delivered = true;
        }

        // Deliver to players based on target
        switch (ctx.getTarget()) {
            case ALL_PLAYERS:
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (canSendToPlayer(player, ctx)) {
                        deliverToPlayer(player, message, ctx.getLevel());
                        delivered = true;
                    }
                }
                break;

            case PLAYERS_WITH_PERMISSION:
                if (ctx.getPermission() != null) {
                    for (Player player : Bukkit.getOnlinePlayers()) {
                        if (player.hasPermission(ctx.getPermission())) {
                            if (canSendToPlayer(player, ctx)) {
                                deliverToPlayer(player, message, ctx.getLevel());
                                delivered = true;
                            }
                        }
                    }
                }
                break;

            case AFFECTED_PLAYERS:
                if (ctx.getTargetPlayerUuid() != null) {
                    Player player = Bukkit.getPlayer(ctx.getTargetPlayerUuid());
                    if (player != null && player.isOnline()) {
                        if (canSendToPlayer(player, ctx)) {
                            deliverToPlayer(player, message, ctx.getLevel());
                            delivered = true;
                        }
                    }
                }
                break;

            case CONSOLE:
            default:
                // Already delivered to console above
                break;
        }

        if (delivered) {
            totalAlertsSent.incrementAndGet();
        } else {
            totalAlertsSuppressed.incrementAndGet();
        }

        return delivered;
    }

    /**
     * Resolves the message string from messagePath or rawMessage.
     * Does NOT add prefix — the prefix is handled by delivery methods (console logger, player messages).
     */
    private String resolveMessage(AlertContext ctx) {
        if (ctx.getRawMessage() != null && !ctx.getRawMessage().isEmpty()) {
            return MessageManager.color(ctx.getRawMessage());
        }

        if (ctx.getMessagePath() != null && !ctx.getMessagePath().isEmpty()) {
            if (ctx.getPlaceholders() != null && !ctx.getPlaceholders().isEmpty()) {
                return MessageManager.getFormatted(ctx.getMessagePath(), ctx.getPlaceholders());
            }
            return MessageManager.get(ctx.getMessagePath());
        }

        return null;
    }

    /**
     * Checks global bursts — max N alerts per second across ALL types.
     */
    private boolean checkGlobalRateLimit() {
        long now = System.currentTimeMillis();
        long windowStart = secondWindowStart.get();

        if (now - windowStart > 1000) {
            // New second window
            if (secondWindowStart.compareAndSet(windowStart, now)) {
                alertsThisSecond.set(0);
            }
        }

        return alertsThisSecond.incrementAndGet() <= maxAlertsPerSecond;
    }

    /**
     * Checks if an alert can be sent to a specific player considering cooldowns.
     */
    private boolean canSendToPlayer(Player player, AlertContext ctx) {
        if (player == null || !player.isOnline()) {
            return false;
        }

        if (ctx.getPermission() != null && !player.hasPermission(ctx.getPermission())) {
            return false;
        }
        return isOffCooldown(player.getUniqueId(), ctx);
    }

    /** Checks the receiver's cooldown for this alert and starts it when it has expired. */
    private boolean isOffCooldown(UUID receiver, AlertContext ctx) {
        long cooldownMillis = defaultCooldownSeconds * 1000L;
        if (cooldownMillis <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        Map<String, Long> sent = playerCooldowns.computeIfAbsent(receiver, k -> new ConcurrentHashMap<>());
        if (sent.size() > 200) {
            sent.values().removeIf(at -> now - at >= cooldownMillis);
        }
        Long last = sent.get(ctx.getDedupeKey());
        if (last != null && now - last < cooldownMillis) {
            return false;
        }
        sent.put(ctx.getDedupeKey(), now);
        return true;
    }

    /**
     * Delivers a message to console with appropriate log level.
     */
    private void deliverToConsole(AlertLevel level, String message) {
        String strippedMessage = org.bukkit.ChatColor.stripColor(
                org.bukkit.ChatColor.translateAlternateColorCodes('&', message));

        switch (level) {
            case EMERGENCY:
            case CRITICAL:
                LagXpert.getInstance().getLogger().severe(strippedMessage);
                break;
            case WARNING:
                LagXpert.getInstance().getLogger().warning(strippedMessage);
                break;
            case NOTICE:
            case INFO:
                LagXpert.getInstance().getLogger().info(strippedMessage);
                break;
            case DEBUG:
                if (ConfigManager.isDebugEnabled()) {
                    LagXpert.getInstance().getLogger().info("[DEBUG] " + strippedMessage);
                }
                break;
        }
    }

    /**
     * Delivers a message to a specific player.
     */
    private void deliverToPlayer(Player player, String message, AlertLevel level) {
        if (player == null || !player.isOnline()) {
            return;
        }

        String prefixedMessage = MessageManager.getPrefix() + message;

        MessageType messageType;
        switch (level) {
            case EMERGENCY:
            case CRITICAL:
                messageType = MessageType.BOTH;
                break;
            case WARNING:
            case NOTICE:
                messageType = MessageType.CHAT;
                break;
            default:
                messageType = MessageType.ACTIONBAR;
                break;
        }

        MessageManager.sendMessage(player, prefixedMessage, messageType);
    }

    /**
     * Clears all cooldowns for a player (call on PlayerQuitEvent).
     */
    public void clearCooldowns(UUID playerUuid) {
        if (playerUuid != null) {
            playerCooldowns.remove(playerUuid);
        }
    }

    /**
     * Clears all cooldown data and resets statistics.
     */
    public void reset() {
        playerCooldowns.clear();
        totalAlertsSent.set(0);
        totalAlertsSuppressed.set(0);
        alertsThisSecond.set(0);
    }

    /**
     * Returns pipeline statistics for commands/API.
     */
    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new ConcurrentHashMap<>();
        stats.put("total_sent", totalAlertsSent.get());
        stats.put("total_suppressed", totalAlertsSuppressed.get());
        stats.put("active_player_cooldowns", playerCooldowns.size());
        return stats;
    }

    /**
     * Generates a context key from an alert type and chunk.
     * Compatible with existing AlertCooldownManager.generateAlertKey().
     */
    public static String generateContextKey(String alertType, org.bukkit.Chunk chunk) {
        if (alertType == null || chunk == null) {
            return "invalid";
        }
        return alertType + "_" + chunk.getWorld().getName() +
                "_c_" + chunk.getX() + "_" + chunk.getZ();
    }
}
