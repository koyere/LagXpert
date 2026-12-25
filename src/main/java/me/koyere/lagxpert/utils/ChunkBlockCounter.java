package me.koyere.lagxpert.utils;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts limited blocks that are not block entities (TNT, pistons, observers).
 *
 * Bukkit offers no index for these, so the chunk has to be read block by block.
 * The first question about a chunk pays for one read that skips empty sections;
 * after that, placements and breaks keep the numbers current. Counts expire so
 * that changes nobody reports (explosions, pistons, other plugins) are corrected.
 */
public final class ChunkBlockCounter {

    private static final long EXPIRY_MS = 60_000L;
    private static final int PRUNE_ABOVE = 512;

    private static final Map<Key, Counts> CACHE = new ConcurrentHashMap<>();

    private ChunkBlockCounter() {
    }

    public static boolean isTracked(Material material) {
        return material == Material.TNT || material == Material.PISTON
                || material == Material.STICKY_PISTON || material == Material.OBSERVER;
    }

    /** Number of blocks of this type in the chunk. Call on the thread that owns the chunk. */
    public static int count(Chunk chunk, Material material) {
        return countsFor(chunk).get(material);
    }

    /** Known count without reading the chunk, or -1 when it has not been counted recently. */
    public static int peek(Chunk chunk, Material material) {
        Counts counts = CACHE.get(new Key(chunk));
        return counts == null || counts.isExpired() ? -1 : counts.get(material);
    }

    /** Records a placement (+1) or a break (-1). Ignored if the chunk has not been counted. */
    public static void adjust(Chunk chunk, Material material, int delta) {
        Counts counts = CACHE.get(new Key(chunk));
        if (counts != null) {
            counts.add(material, delta);
        }
    }

    public static void invalidate(Chunk chunk) {
        CACHE.remove(new Key(chunk));
    }

    public static void clear() {
        CACHE.clear();
    }

    /**
     * Counts tracked blocks in a snapshot. Safe on any thread, which lets bulk
     * scans take the snapshot on the owning thread and do the reading elsewhere.
     */
    public static Map<Material, Integer> countInSnapshot(ChunkSnapshot snapshot, int minHeight, int maxHeight) {
        Map<Material, Integer> result = new EnumMap<>(Material.class);
        for (int base = minHeight, section = 0; base < maxHeight; base += 16, section++) {
            if (snapshot.isSectionEmpty(section)) {
                continue;
            }
            for (int y = base; y < base + 16; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        Material type = snapshot.getBlockType(x, y, z);
                        if (isTracked(type)) {
                            result.merge(type, 1, Integer::sum);
                        }
                    }
                }
            }
        }
        return result;
    }

    private static Counts countsFor(Chunk chunk) {
        Key key = new Key(chunk);
        Counts counts = CACHE.get(key);
        if (counts == null || counts.isExpired()) {
            World world = chunk.getWorld();
            counts = new Counts(countInSnapshot(chunk.getChunkSnapshot(false, false, false),
                    world.getMinHeight(), world.getMaxHeight()));
            if (CACHE.size() > PRUNE_ABOVE) {
                CACHE.values().removeIf(Counts::isExpired);
            }
            CACHE.put(key, counts);
        }
        return counts;
    }

    private static final class Counts {
        private final Map<Material, Integer> values;
        private final long createdAt = System.currentTimeMillis();

        Counts(Map<Material, Integer> values) {
            this.values = values;
        }

        synchronized int get(Material material) {
            return values.getOrDefault(material, 0);
        }

        synchronized void add(Material material, int delta) {
            values.put(material, Math.max(0, get(material) + delta));
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > EXPIRY_MS;
        }
    }

    private static final class Key {
        private final UUID world;
        private final int x;
        private final int z;

        Key(Chunk chunk) {
            this.world = chunk.getWorld().getUID();
            this.x = chunk.getX();
            this.z = chunk.getZ();
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key)) {
                return false;
            }
            Key key = (Key) other;
            return x == key.x && z == key.z && world.equals(key.world);
        }

        @Override
        public int hashCode() {
            return (world.hashCode() * 31 + x) * 31 + z;
        }
    }
}
