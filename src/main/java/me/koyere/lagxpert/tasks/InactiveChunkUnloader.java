package me.koyere.lagxpert.tasks;

import me.koyere.lagxpert.cache.ChunkDataCache.ChunkKey;
import me.koyere.lagxpert.config.WorldConfigManager;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.ChunkManager;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Releases chunks that stay loaded although nobody needs them.
 *
 * The server unloads chunks by itself once players leave. What it cannot unload are
 * chunks another plugin loaded and never gave back. This class asks the server to
 * drop that hold. The server still decides: a chunk that is needed for any other
 * reason stays, and a chunk that does go is saved first, so nothing is lost.
 */
public final class InactiveChunkUnloader {

    /** The server needs some seconds to unload; only then can the result be counted. */
    private static final long VERIFY_DELAY_TICKS = 300L;
    /** Around the world spawn, where the server or other plugins keep chunks on purpose. */
    private static final int SPAWN_RADIUS = 12;

    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static BukkitTask task;

    private InactiveChunkUnloader() {
    }

    public static synchronized void start() {
        stop();
        long interval = Math.max(200L, ConfigManager.getUnloadCycleIntervalTicks());
        task = SchedulerWrapper.runTaskTimer(() -> runCycle(false, null), interval, interval);
    }

    public static synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        // A sweep cancelled together with the plugin's tasks would leave the flag set.
        RUNNING.set(false);
        ChunkManager.clear();
    }

    /**
     * Releases all unused chunks now, however short they have been unused.
     *
     * @param onComplete receives, on the main or global thread, how many chunks were
     *                   really unloaded: at once when there was nothing to release,
     *                   otherwise about 15 seconds later. May be null.
     */
    public static void runCycle(Consumer<Integer> onComplete) {
        runCycle(true, onComplete);
    }

    /**
     * Starts a cycle without waiting for it.
     *
     * @return always 0, because the result is not known yet
     * @deprecated use {@link #runCycle(Consumer)}
     */
    @Deprecated
    public static int runImmediate() {
        runCycle(true, null);
        return 0;
    }

    private static void runCycle(boolean manual, Consumer<Integer> onComplete) {
        if (!RUNNING.compareAndSet(false, true)) {
            finish(onComplete, 0);
            return;
        }
        SchedulerWrapper.runTask(() -> sweep(manual, onComplete));
    }

    private static void sweep(boolean manual, Consumer<Integer> onComplete) {
        Map<UUID, List<int[]>> players = playerChunks();
        int radius = Math.max(ConfigManager.getPlayerActivityRadius(), Bukkit.getViewDistance() + 2);
        int maximum = Math.max(1, ConfigManager.getMaxUnloadsPerCycle());
        AtomicInteger requests = new AtomicInteger();
        Queue<ChunkKey> requested = new ConcurrentLinkedQueue<>();
        long now = System.currentTimeMillis();

        RegionizedSweeper.sweep(Bukkit.getWorlds(), "chunk release", chunk -> {
            ChunkKey key = ChunkKey.of(chunk);
            if (isInUse(chunk, players.getOrDefault(key.getWorld(), Collections.emptyList()), radius)) {
                ChunkManager.markInUse(key);
                return 0;
            }
            long idle = ChunkManager.markIdle(key, now);
            if (!manual) {
                long needed = idleTimeNeeded(chunk.getWorld());
                if (needed <= 0 || idle < needed) {
                    return 0;
                }
            }
            if (requests.incrementAndGet() > maximum) {
                return 0;
            }
            if (chunk.getWorld().unloadChunkRequest(chunk.getX(), chunk.getZ())) {
                requested.add(key);
                return 1;
            }
            return 0;
        }, result -> {
            RUNNING.set(false);
            ChunkManager.prune();
            if (requested.isEmpty()) {
                finish(onComplete, 0);
            } else {
                SchedulerWrapper.runTaskLater(() -> verify(requested, manual, onComplete), VERIFY_DELAY_TICKS);
            }
        });
    }

    /** Milliseconds a chunk of this world must be unused, 0 or less to leave the world alone. */
    private static long idleTimeNeeded(World world) {
        long minutes = WorldConfigManager.getChunkInactivityThreshold(world);
        EmergencyController controller = EmergencyController.getInstance();
        if (minutes > 0 && controller.isEnabled() && controller.shouldAggressiveChunkUnload()) {
            minutes = Math.min(minutes, Math.max(1, controller.getUnloadInactivityMinutes()));
        }
        return minutes * 60_000L;
    }

    private static Map<UUID, List<int[]>> playerChunks() {
        Map<UUID, List<int[]>> result = new HashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location location = player.getLocation();
            result.computeIfAbsent(player.getWorld().getUID(), id -> new ArrayList<>())
                    .add(new int[]{location.getBlockX() >> 4, location.getBlockZ() >> 4});
        }
        return result;
    }

    private static boolean isInUse(Chunk chunk, List<int[]> players, int radius) {
        int x = chunk.getX();
        int z = chunk.getZ();
        for (int[] player : players) {
            if (Math.abs(player[0] - x) <= radius && Math.abs(player[1] - z) <= radius) {
                return true;
            }
        }
        Location spawn = chunk.getWorld().getSpawnLocation();
        return Math.abs((spawn.getBlockX() >> 4) - x) <= SPAWN_RADIUS
                && Math.abs((spawn.getBlockZ() >> 4) - z) <= SPAWN_RADIUS
                || chunk.isForceLoaded()
                || !chunk.getPluginChunkTickets().isEmpty();
    }

    /** Counts the chunks that are really gone. */
    private static void verify(Queue<ChunkKey> requested, boolean manual, Consumer<Integer> onComplete) {
        long now = System.currentTimeMillis();
        Map<String, Integer> perWorld = new HashMap<>();
        int unloaded = 0;
        for (ChunkKey key : requested) {
            World world = Bukkit.getWorld(key.getWorld());
            if (world == null) {
                continue;
            }
            if (world.isChunkLoaded(key.getX(), key.getZ())) {
                ChunkManager.restartIdleTime(key, now); // Needed for something else.
            } else {
                ChunkManager.markInUse(key);
                perWorld.merge(world.getName(), 1, Integer::sum);
                unloaded++;
            }
        }
        ChunkManager.addUnloaded(unloaded);
        for (Map.Entry<String, Integer> entry : perWorld.entrySet()) {
            ActionLogger.getInstance().log(ActionLogger.ActionType.CHUNK_UNLOADED, entry.getKey(), entry.getKey(),
                    "Released " + entry.getValue() + " unused chunks", entry.getValue(),
                    manual ? "manual" : "auto", true, 0);
        }
        finish(onComplete, unloaded);
    }

    private static void finish(Consumer<Integer> onComplete, int count) {
        if (onComplete != null) {
            SchedulerWrapper.runTask(() -> onComplete.accept(count));
        }
    }

    public static Map<String, Object> getStatistics() {
        return ChunkManager.getStatistics();
    }

    public static void resetStatistics() {
        ChunkManager.resetStatistics();
    }
}
