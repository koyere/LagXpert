package me.koyere.lagxpert.tasks;

import me.koyere.lagxpert.api.events.ChunkOverloadEvent;
import me.koyere.lagxpert.system.AdaptiveThresholdEngine;
import me.koyere.lagxpert.system.SmartMobManager;
import me.koyere.lagxpert.utils.ChunkUtils;
import me.koyere.lagxpert.utils.ChunkUtils.BlockGroup;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Looks through all loaded chunks from time to time. Chunks with too many mobs are
 * thinned out at once; staff standing in a chunk with too many limited blocks are told.
 *
 * The work is spread over many ticks and a new scan never starts before the last ended.
 */
public class AutoChunkScanTask implements Runnable {

    private static final double NEAR_LIMIT = 0.8;
    private static final int SMALLEST_LIMIT_TO_WARN = 5;

    /** The same message about the same chunk is not repeated to a player within this time. */
    private static final long REPEAT_MS = 10 * 60_000L;

    private final AtomicBoolean running = new AtomicBoolean();
    /** Per player: what was already said, and when. */
    private final Map<UUID, Map<String, Long>> lastNotices = new ConcurrentHashMap<>();

    @Override
    public void run() {
        if (!ConfigManager.isAutoChunkScanModuleEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        RegionizedSweeper.sweep(Bukkit.getWorlds(), "chunk scan", this::scan, result -> {
            lastNotices.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
            running.set(false);
        });
    }

    /** @return the number of mobs removed */
    private int scan(Chunk chunk) {
        int mobs = 0;
        List<Player> staff = null;
        for (Entity entity : ChunkUtils.getEntities(chunk)) {
            if (ChunkUtils.isMob(entity)) {
                mobs++;
            } else if (entity instanceof Player && receivesAlerts((Player) entity)) {
                if (staff == null) {
                    staff = new ArrayList<>(2);
                }
                staff.add((Player) entity);
            }
        }

        StringBuilder overloaded = null;
        int removed = 0;
        int mobLimit = AdaptiveThresholdEngine.getInstance().getEffectiveMobLimit(chunk.getWorld());
        if (mobLimit > 0 && mobs > mobLimit) {
            if (allowed(chunk, "mobs") && ConfigManager.isMobsModuleEnabled()
                    && ConfigManager.isAutoMobRemovalEnabled()) {
                removed = SmartMobManager.getInstance().processChunkImmediately(chunk);
            }
            if (removed == 0) { // Otherwise it is being solved right now.
                overloaded = append(null, mobs, MessageManager.getTranslation("mobs", "Mobs"));
            }
        } else if (staff != null && isNear(mobs, mobLimit) && ConfigManager.shouldWarnOnMobsNearLimit()) {
            warnNearLimit(staff, chunk, MessageManager.getTranslation("mobs", "Mobs"), mobs, mobLimit);
        }

        // Counting blocks is only useful when somebody gets to know the result.
        if (staff != null || ChunkOverloadEvent.getHandlerList().getRegisteredListeners().length > 0) {
            overloaded = scanBlocks(chunk, staff, overloaded);
        }
        if (overloaded != null && staff != null && ConfigManager.shouldAutoScanSendOverloadSummary()) {
            sendSummary(staff, chunk, overloaded.toString());
        }
        return removed;
    }

    /**
     * Compares blocks with the configured limits, not with limits lowered under load:
     * those only pause building and do not make existing builds a problem.
     */
    private StringBuilder scanBlocks(Chunk chunk, List<Player> staff, StringBuilder overloaded) {
        int[] counts = ChunkUtils.countBlockEntityGroups(chunk);
        for (BlockGroup group : BlockGroup.values()) {
            int limit = group.getLimit(chunk.getWorld());
            if (limit <= 0) {
                continue;
            }
            // TNT, pistons and observers only when known from a recent placement: never read a chunk here.
            int count = group.isBlockEntity() ? counts[group.ordinal()] : ChunkUtils.peekBlocks(chunk, group);
            if (count > limit) {
                overloaded = append(overloaded, count, group.getDisplayName());
                allowed(chunk, group.getKey());
            } else if (staff != null && isNear(count, limit) && group.isNearLimitWarningEnabled()) {
                warnNearLimit(staff, chunk, group.getDisplayName(), count, limit);
            }
        }
        return overloaded;
    }

    private static boolean isNear(int count, int limit) {
        return limit >= SMALLEST_LIMIT_TO_WARN && count >= limit * NEAR_LIMIT;
    }

    private static StringBuilder append(StringBuilder summary, int count, String name) {
        StringBuilder result = summary == null ? new StringBuilder() : summary.append(", ");
        return result.append(count).append(' ').append(name);
    }

    /** Announces the overload to other plugins, which may forbid acting on it. */
    private static boolean allowed(Chunk chunk, String cause) {
        ChunkOverloadEvent event = new ChunkOverloadEvent(chunk, cause + "_scan_overload");
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    // ─── Messages ───────────────────────────────────────────────────────

    private static boolean receivesAlerts(Player player) {
        return ConfigManager.isAlertsModuleEnabled()
                && (player.hasPermission("lagxpert.alerts.receive") || player.hasPermission("lagxpert.alerts.blocks"));
    }

    private void sendSummary(List<Player> staff, Chunk chunk, String details) {
        Map<String, Object> values = new HashMap<>();
        values.put("chunk_x", chunk.getX());
        values.put("chunk_z", chunk.getZ());
        values.put("world", chunk.getWorld().getName());
        values.put("details", details);
        // Players see block coordinates, not chunk coordinates.
        values.put("block_x", (chunk.getX() << 4) + 8);
        values.put("block_z", (chunk.getZ() << 4) + 8);
        String message = MessageManager.getPrefixedFormattedMessage("alerts.chunk-scan.overloaded-summary", values);
        for (Player player : staff) {
            if (isNews(player, chunk.getX() + "," + chunk.getZ() + " over")) {
                player.sendMessage(message);
            }
        }
    }

    private void warnNearLimit(List<Player> staff, Chunk chunk, String type, int used, int max) {
        if (!ConfigManager.shouldAutoScanTriggerIndividualNearLimitWarnings()) {
            return;
        }
        Map<String, Object> values = new HashMap<>();
        values.put("type", type);
        values.put("used", used);
        values.put("max", max);
        for (Player player : staff) {
            if (isNews(player, chunk.getX() + "," + chunk.getZ() + " " + type)) {
                MessageManager.sendFormattedRestrictionMessage(player, "limits.near-limit", values);
            }
        }
    }

    private boolean isNews(Player player, String text) {
        long now = System.currentTimeMillis();
        Map<String, Long> said = lastNotices.computeIfAbsent(player.getUniqueId(), id -> new ConcurrentHashMap<>());
        if (said.size() > 50) {
            said.values().removeIf(time -> now - time >= REPEAT_MS);
        }
        Long last = said.get(text);
        if (last != null && now - last < REPEAT_MS) {
            return false;
        }
        said.put(text, now);
        return true;
    }
}
