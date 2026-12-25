package me.koyere.lagxpert.listeners;

import me.koyere.lagxpert.api.events.ChunkOverloadEvent;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AlertCooldownManager;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.system.EntityProtection;
import me.koyere.lagxpert.system.MobAIOptimizer;
import me.koyere.lagxpert.system.SmartMobManager;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Stops mobs from spawning in a chunk that already holds as many as allowed, and
 * suppresses environmental spawning while the server is in an emergency.
 *
 * A full chunk may be asked for a spawn many times per second, so the answer is
 * remembered for a moment, and blocked spawns are logged in groups.
 */
public class EntityListener implements Listener {

    /** How long a chunk is known to be full before its mobs are counted again. */
    private static final long FULL_FOR_MS = 1_000L;
    private static final long REPORT_INTERVAL_MS = 60_000L;
    private static final long FORGET_AFTER_MS = 300_000L;

    private static final double NEAR_LIMIT_RATIO = 0.80;

    private final Map<String, ChunkState> chunks = new ConcurrentHashMap<>();
    private final AtomicLong nextPurgeAt = new AtomicLong();

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (!ConfigManager.isMobsModuleEnabled() || !(event.getEntity() instanceof Mob)) {
            return;
        }

        String reason = event.getSpawnReason().name();
        EmergencyController emergency = EmergencyController.getInstance();
        boolean suppressed = emergency.shouldBlockNaturalSpawns() && emergency.isBlockedSpawnReason(reason);
        boolean exempt = ConfigManager.isExemptSpawnReason(reason);
        if (exempt && !suppressed) {
            return;
        }

        Location location = event.getLocation();
        World world = location.getWorld();
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;
        // False while a chunk is being generated. Asking for it then would load it again.
        if (world == null || !world.isChunkLoaded(chunkX, chunkZ)) {
            return;
        }

        long now = System.currentTimeMillis();
        String key = world.getName() + "_" + chunkX + "_" + chunkZ;
        ChunkState state = chunks.get(key);
        if (!exempt && state != null && now < state.fullUntil) {
            event.setCancelled(true);
            recordBlocked(state, now);
            return;
        }

        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        int mobs = 0;
        List<Player> players = new ArrayList<>(2);
        for (Entity entity : EntityProtection.loadedEntities(chunk)) {
            if (entity instanceof Mob) {
                mobs++;
            } else if (entity instanceof Player) {
                players.add((Player) entity);
            }
        }

        SmartMobManager manager = SmartMobManager.getInstance();
        if (suppressed && !anyBypass(manager, players)) {
            event.setCancelled(true);
            block(key, world, "Spawning paused by server state "
                    + emergency.getCurrentState().name(), "emergency", now);
            return;
        }
        if (exempt) {
            return;
        }

        int limit = manager.resolveLimit(world, players);
        if (limit <= 0) {
            return;
        }
        if (mobs >= limit) {
            event.setCancelled(true);
            block(key, world, "Mob limit reached (" + limit + ")", "auto", now).fullUntil = now + FULL_FOR_MS;
            Bukkit.getPluginManager().callEvent(new ChunkOverloadEvent(chunk, "mobs_limit_reached"));
            if (mobs > limit) {
                manager.requestTrim(chunk);
            }
            alertLimitReached(chunk, players);
        } else if (mobs >= limit * NEAR_LIMIT_RATIO) {
            warnNearLimit(chunk, players, location, mobs, limit);
        }
    }

    /** Runs last, so mobs another plugin cancels are never touched. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawned(CreatureSpawnEvent event) {
        // Plugins and players mark their own mobs after spawning them, so leave those
        // to the periodic check, which can see the marks.
        if (event.getEntity() instanceof Mob
                && !ConfigManager.isExemptSpawnReason(event.getSpawnReason().name())) {
            MobAIOptimizer.getInstance().onSpawn((Mob) event.getEntity());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        SmartMobManager.getInstance().forgetPlayer(event.getPlayer().getUniqueId());
    }

    private static boolean anyBypass(SmartMobManager manager, List<Player> players) {
        for (Player player : players) {
            if (manager.hasBypass(player)) {
                return true;
            }
        }
        return false;
    }

    // ─── Logging ────────────────────────────────────────────────────────

    private ChunkState block(String key, World world, String detail, String trigger, long now) {
        purge(now);
        ChunkState state = chunks.computeIfAbsent(key, k -> new ChunkState(k, world.getName()));
        state.detail = detail;
        state.trigger = trigger;
        recordBlocked(state, now);
        return state;
    }

    /** Writes one entry for the first blocked spawn, then one per minute with the total. */
    private static void recordBlocked(ChunkState state, long now) {
        state.lastBlockedAt = now;
        state.blocked.incrementAndGet();
        if (now >= state.nextReportAt) {
            state.nextReportAt = now + REPORT_INTERVAL_MS;
            flush(state);
        }
    }

    private static void flush(ChunkState state) {
        int count = state.blocked.getAndSet(0);
        if (count > 0) {
            ActionLogger.getInstance().log(ActionLogger.ActionType.SPAWN_BLOCKED,
                    state.world, state.key, state.detail, count, state.trigger, true, 0);
        }
    }

    private void purge(long now) {
        long due = nextPurgeAt.get();
        if (now < due || !nextPurgeAt.compareAndSet(due, now + REPORT_INTERVAL_MS)) {
            return;
        }
        chunks.values().removeIf(state -> {
            if (now - state.lastBlockedAt < FORGET_AFTER_MS) {
                return false;
            }
            flush(state);
            return true;
        });
    }

    // ─── Alerts ─────────────────────────────────────────────────────────

    private static void alertLimitReached(Chunk chunk, List<Player> players) {
        if (players.isEmpty() || !ConfigManager.isAlertsModuleEnabled()
                || !ConfigManager.shouldAlertOnMobsLimitReached()) {
            return;
        }
        String key = AlertCooldownManager.generateAlertKey("mobs_limit_reached", chunk);
        for (Player player : players) {
            if (receivesAlerts(player) && AlertCooldownManager.canSendAlert(player, key)) {
                MessageManager.sendRestrictionMessage(player, "limits.mobs");
            }
        }
    }

    private static void warnNearLimit(Chunk chunk, List<Player> players, Location spawn, int mobs, int limit) {
        if (players.isEmpty() || !ConfigManager.isAlertsModuleEnabled()
                || !ConfigManager.shouldWarnOnMobsNearLimit()) {
            return;
        }
        Player nearest = null;
        double best = Double.MAX_VALUE;
        for (Player player : players) {
            double distance = player.getLocation().distanceSquared(spawn);
            if (distance < best) {
                best = distance;
                nearest = player;
            }
        }
        if (nearest == null || !receivesAlerts(nearest) || !AlertCooldownManager.canSendAlert(nearest,
                AlertCooldownManager.generateAlertKey("mobs_near_limit", chunk))) {
            return;
        }
        Map<String, Object> placeholders = new HashMap<>();
        placeholders.put("used", String.valueOf(mobs));
        placeholders.put("max", String.valueOf(limit));
        placeholders.put("type", "mobs");
        MessageManager.sendFormattedRestrictionMessage(nearest, "limits.near-limit", placeholders);
    }

    private static boolean receivesAlerts(Player player) {
        return player.hasPermission("lagxpert.alerts.receive") || player.hasPermission("lagxpert.alerts.mobs");
    }

    /** Blocked spawns of one chunk. */
    private static final class ChunkState {
        private final String key;
        private final String world;
        private final AtomicInteger blocked = new AtomicInteger();
        private volatile long fullUntil;
        private volatile long lastBlockedAt;
        private volatile long nextReportAt;
        private volatile String detail;
        private volatile String trigger;

        ChunkState(String key, String world) {
            this.key = key;
            this.world = world;
        }
    }
}
