package me.koyere.lagxpert.utils;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Access to server features that only exist on some platforms or versions.
 *
 * Everything is resolved once and falls back to plain Bukkit behaviour, so
 * callers never need a platform check.
 */
public final class ServerCompat {

    private static final Method TILE_ENTITIES_NO_SNAPSHOT = find(Chunk.class, "getTileEntities", boolean.class);
    private static final Method ENTITIES_LOADED = find(Chunk.class, "isEntitiesLoaded");
    private static final Method CHUNK_COUNT = find(World.class, "getChunkCount");
    private static final Method AVERAGE_TICK_TIME = find(Bukkit.class, "getAverageTickTime");
    private static final Method REGION_TPS = find(Bukkit.class, "getRegionTPS", Location.class);
    private static final Method CHUNK_ASYNC =
            find(World.class, "getChunkAtAsync", int.class, int.class, boolean.class);

    private static final List<MemoryPoolMXBean> OLD_GEN_POOLS = findOldGenerationPools();

    private ServerCompat() {
    }

    /**
     * Returns the chunk's block entities without copying their contents where the
     * server allows it. The plain Bukkit call clones every inventory in the chunk,
     * which on a storage-heavy chunk costs more than the problem being measured.
     *
     * Must be called on the thread that owns the chunk. The result is for reading
     * block types only.
     */
    public static BlockState[] getTileEntities(Chunk chunk) {
        if (TILE_ENTITIES_NO_SNAPSHOT != null) {
            Object result = invoke(TILE_ENTITIES_NO_SNAPSHOT, chunk, false);
            if (result != null) {
                return (BlockState[]) result;
            }
        }
        return chunk.getTileEntities();
    }

    /**
     * False while a chunk's entities are still being read from disk (1.17 and newer).
     * Asking for them at that point would block the tick until they are.
     */
    public static boolean areEntitiesLoaded(Chunk chunk) {
        return ENTITIES_LOADED == null || !Boolean.FALSE.equals(invoke(ENTITIES_LOADED, chunk));
    }

    /** Number of loaded chunks, without building a chunk array where possible. */
    public static int getLoadedChunkCount(World world) {
        if (CHUNK_COUNT != null) {
            Object result = invoke(CHUNK_COUNT, world);
            if (result != null) {
                return (Integer) result;
            }
        }
        return world.getLoadedChunks().length;
    }

    public static int getTotalLoadedChunks() {
        int total = 0;
        for (World world : Bukkit.getWorlds()) {
            total += getLoadedChunkCount(world);
        }
        return total;
    }

    /**
     * Average milliseconds of work per tick (MSPT) as measured by the server, or
     * -1 when the platform does not report it.
     */
    public static double getAverageTickMillis() {
        if (AVERAGE_TICK_TIME == null || PlatformDetector.isFolia()) {
            return -1;
        }
        Object result = invoke(AVERAGE_TICK_TIME, null);
        return result == null ? -1 : (Double) result;
    }

    /**
     * Recent TPS of the region that owns a location, or -1 when the server is not
     * regionised or the location is not in a ticking region.
     */
    public static double getRegionTps(Location location) {
        if (REGION_TPS == null) {
            return -1;
        }
        Object result = invoke(REGION_TPS, null, location);
        if (!(result instanceof double[]) || ((double[]) result).length == 0) {
            return -1;
        }
        return ((double[]) result)[0];
    }

    /** True when chunks can be loaded without blocking the tick. */
    public static boolean supportsAsyncChunkLoading() {
        return CHUNK_ASYNC != null;
    }

    /**
     * Requests an already generated chunk without blocking and without generating
     * new terrain. Does nothing when the server cannot load asynchronously.
     */
    public static void loadChunkAsync(World world, int chunkX, int chunkZ) {
        if (CHUNK_ASYNC != null) {
            invoke(CHUNK_ASYNC, world, chunkX, chunkZ, false);
        }
    }

    /** Heap currently in use, as a percentage. Includes garbage not collected yet. */
    public static double getHeapUsagePercent() {
        Runtime runtime = Runtime.getRuntime();
        return percent(runtime.totalMemory() - runtime.freeMemory(), runtime.maxMemory());
    }

    /**
     * Percentage of the heap holding data that survived garbage collection.
     *
     * Plain heap usage climbs towards 100% between collections on a perfectly
     * healthy server, so it cannot be used to decide that memory is running out.
     * What survives a collection can. Before the first collection of the old
     * generation this reports 0, meaning "no evidence of a problem".
     */
    public static double getMemoryPressurePercent() {
        long live = 0;
        for (MemoryPoolMXBean pool : OLD_GEN_POOLS) {
            MemoryUsage afterCollection = pool.getCollectionUsage();
            if (afterCollection != null) {
                live += afterCollection.getUsed();
            }
        }
        return Math.min(percent(live, Runtime.getRuntime().maxMemory()), getHeapUsagePercent());
    }

    private static double percent(long part, long total) {
        return total <= 0 ? 0 : part * 100.0 / total;
    }

    private static List<MemoryPoolMXBean> findOldGenerationPools() {
        List<MemoryPoolMXBean> pools = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            String name = pool.getName().toLowerCase(java.util.Locale.ROOT);
            boolean young = name.contains("eden") || name.contains("survivor") || name.contains("young");
            if (pool.getType() == MemoryType.HEAP && !young) {
                pools.add(pool);
            }
        }
        return pools;
    }

    private static Method find(Class<?> owner, String name, Class<?>... parameters) {
        try {
            return owner.getMethod(name, parameters);
        } catch (NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private static Object invoke(Method method, Object target, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
