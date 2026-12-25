package me.koyere.lagxpert.tasks;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.cache.ChunkDataCache.ChunkKey;
import me.koyere.lagxpert.config.WorldConfigManager;
import me.koyere.lagxpert.system.ChunkManager;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reads chunks from disk shortly before a fast player (elytra, boat on ice) reaches them.
 *
 * Only uses the server's background loading, never generates terrain, and loads
 * nothing the server would not need a moment later anyway. Works on Paper and its
 * forks; on servers without background loading it stays off, because loading ahead
 * there would freeze the server instead of helping it.
 */
public final class ChunkPreloader {

    /** Slower players are served well enough by the server itself. Blocks per second. */
    private static final double MIN_USEFUL_SPEED = 8;
    /** Anything faster is a teleport. */
    private static final double MAX_SPEED = 150;
    private static final int SIDE_CHUNKS = 2;
    private static final int REMEMBERED_REQUESTS = 512;

    private static BukkitTask task;
    /** Used by the timer only, which always runs on the main or global thread. */
    private static Map<UUID, Traveller> travellers = new HashMap<>();

    private static final class Traveller {
        private UUID world;
        private double x;
        private double z;
        private long time;
        private final Set<ChunkKey> requested = new HashSet<>();
    }

    private ChunkPreloader() {
    }

    public static synchronized void start() {
        stop();
        if (!ServerCompat.supportsAsyncChunkLoading()) {
            LagXpert.getInstance().getLogger().info(
                    "Chunk preloading needs Paper or a fork of it and stays off on this server.");
            return;
        }
        long interval = Math.max(20L, ConfigManager.getPreloadCycleIntervalTicks());
        task = SchedulerWrapper.runTaskTimer(ChunkPreloader::cycle, interval, interval);
    }

    public static synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        travellers = new HashMap<>();
    }

    private static void cycle() {
        if (EmergencyController.getInstance().shouldPauseChunkPreloader()) {
            return;
        }
        Map<UUID, Traveller> previous = travellers;
        Map<UUID, Traveller> current = new HashMap<>();
        int budget = Math.max(0, ConfigManager.getMaxPreloadsPerCycle());
        int used = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            Traveller traveller = previous.get(player.getUniqueId());
            used += follow(player, traveller == null ? new Traveller() : traveller, current, budget - used);
        }
        travellers = current; // Players who left are forgotten.
        ChunkManager.addPreloaded(used);
    }

    private static int follow(Player player, Traveller traveller, Map<UUID, Traveller> current, int budget) {
        Location location = player.getLocation();
        World world = player.getWorld();
        long now = System.currentTimeMillis();
        double dx = location.getX() - traveller.x;
        double dz = location.getZ() - traveller.z;
        double seconds = (now - traveller.time) / 1000.0;
        boolean comparable = world.getUID().equals(traveller.world) && seconds > 0;

        traveller.world = world.getUID();
        traveller.x = location.getX();
        traveller.z = location.getZ();
        traveller.time = now;
        current.put(player.getUniqueId(), traveller);

        double distance = Math.sqrt(dx * dx + dz * dz);
        double speed = comparable ? distance / seconds : 0;
        if (budget <= 0 || speed < Math.max(MIN_USEFUL_SPEED, ConfigManager.getMinMovementSpeed())
                || speed > MAX_SPEED || !WorldConfigManager.isChunkPreloadEnabled(world)) {
            return 0;
        }
        return loadAhead(world, location, dx / distance, dz / distance, traveller.requested, budget);
    }

    /** Requests a strip of chunks just outside the view distance in the direction of travel. */
    private static int loadAhead(World world, Location from, double dirX, double dirZ,
                                 Set<ChunkKey> requested, int budget) {
        if (requested.size() > REMEMBERED_REQUESTS) {
            requested.clear();
        }
        int edge = world.getViewDistance() + 1;
        int used = 0;
        for (int ahead = 1; ahead <= ConfigManager.getPreloadRadius(); ahead++) {
            for (int side = -SIDE_CHUNKS; side <= SIDE_CHUNKS; side++) {
                double x = from.getX() / 16 + dirX * (edge + ahead) - dirZ * side;
                double z = from.getZ() / 16 + dirZ * (edge + ahead) + dirX * side;
                int chunkX = (int) Math.floor(x);
                int chunkZ = (int) Math.floor(z);
                if (used >= budget) {
                    return used;
                }
                if (!world.isChunkLoaded(chunkX, chunkZ)
                        && requested.add(new ChunkKey(world.getUID(), chunkX, chunkZ))) {
                    ServerCompat.loadChunkAsync(world, chunkX, chunkZ);
                    used++;
                }
            }
        }
        return used;
    }

    public static Map<String, Object> getStatistics() {
        return ChunkManager.getStatistics();
    }

    public static void resetStatistics() {
        ChunkManager.resetStatistics();
    }
}
