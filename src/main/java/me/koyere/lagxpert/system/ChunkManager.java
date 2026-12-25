package me.koyere.lagxpert.system;

import me.koyere.lagxpert.cache.ChunkDataCache.ChunkKey;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Remembers since when loaded chunks have been without players, and keeps the totals
 * of chunk management. Holds only chunks that are loaded and not in use.
 */
public final class ChunkManager {

    private static final Map<ChunkKey, Long> IDLE_SINCE = new ConcurrentHashMap<>();
    private static final AtomicLong UNLOADED = new AtomicLong();
    private static final AtomicLong PRELOADED = new AtomicLong();

    private ChunkManager() {
    }

    /** Marks a chunk as unused and returns for how many milliseconds it has been so. */
    public static long markIdle(ChunkKey key, long now) {
        Long since = IDLE_SINCE.putIfAbsent(key, now);
        return since == null ? 0 : now - since;
    }

    public static void markInUse(ChunkKey key) {
        IDLE_SINCE.remove(key);
    }

    /** Starts the idle time of a chunk again, for example because it could not be unloaded. */
    public static void restartIdleTime(ChunkKey key, long now) {
        IDLE_SINCE.replace(key, now);
    }

    /** Forgets chunks that are no longer loaded. Call on the main or global thread. */
    public static void prune() {
        IDLE_SINCE.keySet().removeIf(key -> {
            World world = Bukkit.getWorld(key.getWorld());
            return world == null || !world.isChunkLoaded(key.getX(), key.getZ());
        });
    }

    public static void clear() {
        IDLE_SINCE.clear();
    }

    public static void addUnloaded(int count) {
        UNLOADED.addAndGet(count);
    }

    public static void addPreloaded(int count) {
        PRELOADED.addAndGet(count);
    }

    public static Map<String, Object> getStatistics() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("idle_chunks", IDLE_SINCE.size());
        stats.put("total_chunks_unloaded", UNLOADED.get());
        stats.put("total_chunks_preloaded", PRELOADED.get());
        return stats;
    }

    public static void resetStatistics() {
        UNLOADED.set(0);
        PRELOADED.set(0);
    }
}
