package me.koyere.lagxpert.cache;

import me.koyere.lagxpert.utils.ConfigManager;
import org.bukkit.Chunk;
import org.bukkit.Material;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Short-lived results of chunk analyses, so that two reports in a row do not read
 * the same chunks twice. Used for reporting only: block limits always count the
 * chunk itself, because a stale number would block or allow the wrong placement.
 *
 * Size and lifetime come from performance.cache in config.yml.
 */
public final class ChunkDataCache {

    private static final Map<ChunkKey, ChunkData> CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();

    private ChunkDataCache() {
    }

    /** Identifies a chunk without keeping it, or its world, in memory. */
    public static final class ChunkKey {
        private final UUID world;
        private final int x;
        private final int z;

        public ChunkKey(UUID world, int x, int z) {
            this.world = world;
            this.x = x;
            this.z = z;
        }

        public static ChunkKey of(Chunk chunk) {
            return new ChunkKey(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        }

        public UUID getWorld() { return world; }
        public int getX() { return x; }
        public int getZ() { return z; }

        public boolean matches(UUID otherWorld, int otherX, int otherZ) {
            return x == otherX && z == otherZ && world.equals(otherWorld);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ChunkKey
                    && matches(((ChunkKey) other).world, ((ChunkKey) other).x, ((ChunkKey) other).z);
        }

        @Override
        public int hashCode() {
            return (world.hashCode() * 31 + x) * 31 + z;
        }
    }

    /** What one chunk contained when it was analysed. Immutable. */
    public static final class ChunkData {
        private final int livingEntities;
        private final int totalEntities;
        private final int tileEntities;
        private final Map<Material, Integer> blockCounts;
        private final Map<String, Integer> customCounts;
        private final boolean complete;
        private final long timestamp = System.currentTimeMillis();

        public ChunkData(int livingEntities, int totalEntities, int tileEntities,
                         Map<Material, Integer> blockCounts, Map<String, Integer> customCounts,
                         boolean complete) {
            this.livingEntities = livingEntities;
            this.totalEntities = totalEntities;
            this.tileEntities = tileEntities;
            this.blockCounts = blockCounts.isEmpty()
                    ? Collections.emptyMap() : new EnumMap<>(blockCounts);
            this.customCounts = new HashMap<>(customCounts);
            this.complete = complete;
        }

        /** Living entities without players and armor stands. */
        public int getLivingEntities() { return livingEntities; }

        public int getTotalEntities() { return totalEntities; }

        public int getTileEntityCount() { return tileEntities; }

        public Map<Material, Integer> getBlockCounts() { return Collections.unmodifiableMap(blockCounts); }

        public Map<String, Integer> getCustomCounts() { return Collections.unmodifiableMap(customCounts); }

        public long getTimestamp() { return timestamp; }

        /** False when TNT, pistons and observers were not counted, so their numbers may be too low. */
        public boolean isComplete() { return complete; }

        public boolean isValid() {
            return System.currentTimeMillis() - timestamp < expiryMs();
        }

        public int getBlockCount(Material material) {
            return blockCounts.getOrDefault(material, 0);
        }

        /** Combined counts: all_chests, all_furnaces, all_pistons, all_shulker_boxes, all_droppers_dispensers. */
        public int getCustomCount(String key) {
            return customCounts.getOrDefault(key, 0);
        }
    }

    /** Returns the stored analysis, or null when there is none or it is too old. */
    public static ChunkData getCachedData(Chunk chunk) {
        if (chunk == null || !ConfigManager.isCacheEnabled()) {
            return null;
        }
        ChunkKey key = ChunkKey.of(chunk);
        ChunkData data = CACHE.get(key);
        if (data != null && data.isValid()) {
            HITS.incrementAndGet();
            return data;
        }
        if (data != null) {
            CACHE.remove(key, data);
        }
        MISSES.incrementAndGet();
        return null;
    }

    public static void cacheData(Chunk chunk, ChunkData data) {
        if (chunk == null || data == null || !ConfigManager.isCacheEnabled()) {
            return;
        }
        if (CACHE.size() >= ConfigManager.getCacheMaxEntries()) {
            makeRoom();
        }
        CACHE.put(ChunkKey.of(chunk), data);
    }

    /** Drops expired entries, and if that is not enough a tenth of the rest. */
    private static void makeRoom() {
        forceCleanup();
        int max = ConfigManager.getCacheMaxEntries();
        int excess = CACHE.size() - max;
        if (excess < 0) {
            return;
        }
        int remove = excess + Math.max(1, max / 10);
        Iterator<ChunkKey> keys = CACHE.keySet().iterator();
        while (remove-- > 0 && keys.hasNext()) {
            keys.next();
            keys.remove();
        }
    }

    public static void invalidateChunk(Chunk chunk) {
        if (chunk != null && !CACHE.isEmpty()) {
            CACHE.remove(ChunkKey.of(chunk));
        }
    }

    public static void clearAll() {
        CACHE.clear();
        HITS.set(0);
        MISSES.set(0);
    }

    public static void forceCleanup() {
        CACHE.values().removeIf(data -> !data.isValid());
    }

    public static Map<String, Object> getCacheStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        long hits = HITS.get();
        long lookups = hits + MISSES.get();
        stats.put("enabled", ConfigManager.isCacheEnabled());
        stats.put("total_entries", CACHE.size());
        stats.put("max_entries", ConfigManager.getCacheMaxEntries());
        stats.put("hits", hits);
        stats.put("misses", lookups - hits);
        stats.put("hit_rate_percent", lookups == 0 ? 0.0 : hits * 100.0 / lookups);
        return stats;
    }

    private static long expiryMs() {
        return ConfigManager.getCacheExpirySeconds() * 1000L;
    }
}
