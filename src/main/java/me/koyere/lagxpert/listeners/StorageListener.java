package me.koyere.lagxpert.listeners;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.api.events.ChunkOverloadEvent;
import me.koyere.lagxpert.cache.ChunkDataCache;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AdaptiveThresholdEngine;
import me.koyere.lagxpert.system.AlertCooldownManager;
import me.koyere.lagxpert.utils.ChunkBlockCounter;
import me.koyere.lagxpert.utils.ChunkUtils;
import me.koyere.lagxpert.utils.ChunkUtils.BlockGroup;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stops players from placing more limited blocks in a chunk than storage.yml allows.
 * Blocks that are already there are never removed.
 */
public class StorageListener implements Listener {

    private static final String LIMIT_PERMISSION = "lagxpert.limits.";
    private static final String BYPASS_PERMISSION = "lagxpert.bypass.";

    /** How long the limits granted to a player through permissions are remembered. */
    private static final long PERMISSION_CACHE_MS = 5_000L;

    /** Shortest time between two full recounts, or two log entries, caused by one player. */
    private static final long RECOUNT_INTERVAL_MS = 2_000L;
    private static final long LOG_INTERVAL_MS = 5_000L;

    private static final double NEAR_LIMIT = 0.8;
    private static final int SMALLEST_LIMIT_TO_WARN = 5;

    private static final String TEMPORARY_TEXT =
            "&cOnly {limit} {type} per chunk for now, because the server is under heavy load. "
                    + "The normal limit is {max}; please try again later.";

    private final Map<UUID, PlayerState> players = new ConcurrentHashMap<>();

    private static final class PlayerState {
        private volatile int[] grantedLimits;
        private volatile long grantedAt;
        private volatile long lastRecount;
        private volatile long lastLogged;
    }

    /** Last to decide, so that placements refused by protection plugins cost nothing. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Material material = block.getType();
        BlockGroup group = ChunkUtils.groupOf(material);
        if (group == null || !event.canBuild() || !ConfigManager.isStorageModuleEnabled()) {
            return;
        }

        Player player = event.getPlayer();
        PlayerState state = players.computeIfAbsent(player.getUniqueId(), id -> new PlayerState());
        int configured = group.getLimit(block.getWorld());
        int limit;
        int granted = grantedLimit(player, state, group);
        if (granted > 0) {
            configured = granted;
            limit = granted; // An explicit decision of the owner: never scaled with server load.
        } else {
            limit = AdaptiveThresholdEngine.getInstance().getEffectiveLimit(
                    AdaptiveThresholdEngine.LimitCategory.STORAGE, configured);
        }
        if (limit <= 0 || player.hasPermission(BYPASS_PERMISSION + group.getKey())) {
            return;
        }

        Chunk chunk = block.getChunk();
        int others = countOthers(chunk, group, block, material);
        if (others >= limit && !group.isBlockEntity() && mayRecount(state)) {
            // The remembered number may be too high after an explosion: look again before refusing.
            ChunkBlockCounter.invalidate(chunk);
            others = countOthers(chunk, group, block, material);
        }

        if (others < limit) {
            if (limit >= SMALLEST_LIMIT_TO_WARN && others + 1 >= limit * NEAR_LIMIT) {
                warnNearLimit(player, group, chunk, others + 1, limit);
            }
            return;
        }

        ChunkOverloadEvent overload = new ChunkOverloadEvent(chunk, group.getKey() + "_limit_exceeded_placement");
        Bukkit.getPluginManager().callEvent(overload);
        if (overload.isCancelled()) {
            return;
        }
        event.setCancelled(true);
        explainRefusal(player, group, chunk, others, limit, configured);
        logRefusal(player, state, material, chunk, others, limit);
    }

    /** Counts only placements that really happened. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlaced(BlockPlaceEvent event) {
        if (event.canBuild()) {
            recordChange(event.getBlockPlaced(), 1);
        }
    }

    /** A broken block frees its slot at once. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(BlockBreakEvent event) {
        recordChange(event.getBlock(), -1);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        players.remove(event.getPlayer().getUniqueId());
    }

    private static void recordChange(Block block, int delta) {
        Material material = block.getType();
        BlockGroup group = ChunkUtils.groupOf(material);
        if (group == null) {
            return;
        }
        Chunk chunk = block.getChunk();
        if (!group.isBlockEntity()) {
            ChunkBlockCounter.adjust(chunk, material, delta);
        }
        ChunkDataCache.invalidateChunk(chunk);
    }

    /** Blocks of the group in the chunk, without the one being placed. */
    private static int countOthers(Chunk chunk, BlockGroup group, Block placed, Material material) {
        if (group.isBlockEntity()) {
            return ChunkUtils.countBlocks(chunk, group, placed);
        }
        int known = ChunkUtils.peekBlocks(chunk, group);
        if (known >= 0) {
            return known;
        }
        // During the event the new block is already part of the chunk, so a fresh count
        // includes it. Take it out again: onPlaced adds it once the placement is final.
        ChunkUtils.countBlocks(chunk, group, null);
        ChunkBlockCounter.adjust(chunk, material, -1);
        return ChunkUtils.countBlocks(chunk, group, null);
    }

    private static boolean mayRecount(PlayerState state) {
        long now = System.currentTimeMillis();
        if (now - state.lastRecount < RECOUNT_INTERVAL_MS) {
            return false;
        }
        state.lastRecount = now;
        return true;
    }

    // ─── Limits granted by permission ───────────────────────────────────

    /** Highest limit from lagxpert.limits.(type).(number), or 0 when the player has none. */
    private static int grantedLimit(Player player, PlayerState state, BlockGroup group) {
        int[] limits = state.grantedLimits;
        long now = System.currentTimeMillis();
        if (limits == null || now - state.grantedAt > PERMISSION_CACHE_MS) {
            limits = readGrantedLimits(player);
            state.grantedLimits = limits;
            state.grantedAt = now;
        }
        return limits[group.ordinal()];
    }

    private static int[] readGrantedLimits(Player player) {
        BlockGroup[] groups = BlockGroup.values();
        int[] limits = new int[groups.length];
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            String permission = info.getPermission();
            if (!info.getValue() || !permission.startsWith(LIMIT_PERMISSION)) {
                continue;
            }
            int lastDot = permission.lastIndexOf('.');
            if (lastDot < LIMIT_PERMISSION.length()) {
                continue;
            }
            // Earlier versions expected "blast.furnaces"; the documented form is "blast_furnaces".
            String type = permission.substring(LIMIT_PERMISSION.length(), lastDot).replace('.', '_');
            for (BlockGroup group : groups) {
                if (group.getKey().equalsIgnoreCase(type)) {
                    limits[group.ordinal()] = Math.max(limits[group.ordinal()],
                            parse(permission.substring(lastDot + 1)));
                    break;
                }
            }
        }
        return limits;
    }

    private static int parse(String number) {
        try {
            return Integer.parseInt(number);
        } catch (NumberFormatException e) {
            return 0; // lagxpert.limits.hoppers.* and typing mistakes
        }
    }

    // ─── Messages ───────────────────────────────────────────────────────

    /** The player whose block was refused is told why; no staff permission is needed for that. */
    private static void explainRefusal(Player player, BlockGroup group, Chunk chunk, int others, int limit,
                                       int configured) {
        if (!ConfigManager.isAlertsModuleEnabled() || !group.isLimitAlertEnabled()
                || !AlertCooldownManager.canSendAlert(player,
                        AlertCooldownManager.generateAlertKey(group.getKey() + "_limit", chunk))) {
            return;
        }
        Map<String, Object> values = new HashMap<>();
        values.put("type", group.getDisplayName());
        values.put("used", others);
        values.put("limit", limit);
        values.put("max", configured);
        if (limit < configured && others < configured) {
            MessageManager.sendMessage(player, MessageManager.getPrefix()
                            + MessageManager.getOrDefault("limits.temporary", TEMPORARY_TEXT, values),
                    MessageManager.getRestrictionMessageType());
        } else {
            MessageManager.sendFormattedRestrictionMessage(player, group.getLimitMessage(), values);
        }
    }

    private static void warnNearLimit(Player player, BlockGroup group, Chunk chunk, int used, int limit) {
        if (!ConfigManager.isAlertsModuleEnabled() || !group.isNearLimitWarningEnabled()
                || !(player.hasPermission("lagxpert.alerts.receive") || player.hasPermission("lagxpert.alerts.blocks"))
                || !AlertCooldownManager.canSendAlert(player,
                        AlertCooldownManager.generateAlertKey(group.getKey() + "_near_limit", chunk))) {
            return;
        }
        Map<String, Object> values = new HashMap<>();
        values.put("type", group.getDisplayName());
        values.put("used", used);
        values.put("max", limit);
        MessageManager.sendFormattedRestrictionMessage(player, "limits.near-limit", values);
    }

    /** One entry per player every few seconds: holding the mouse button refuses many blocks. */
    private static void logRefusal(Player player, PlayerState state, Material material, Chunk chunk,
                                   int others, int limit) {
        long now = System.currentTimeMillis();
        if (now - state.lastLogged < LOG_INTERVAL_MS) {
            return;
        }
        state.lastLogged = now;
        String world = chunk.getWorld().getName();
        String detail = material + " by " + player.getName() + " (count: " + others + ", limit: " + limit + ")";
        ActionLogger.getInstance().log(ActionLogger.ActionType.PLACEMENT_BLOCKED, world,
                world + "_" + chunk.getX() + "_" + chunk.getZ(), detail, 1, "auto", true, 0);
        if (ConfigManager.isDebugEnabled()) {
            LagXpert.getInstance().getLogger().info("Placement refused: " + detail + " in chunk "
                    + chunk.getX() + "," + chunk.getZ() + " of " + world);
        }
    }
}
