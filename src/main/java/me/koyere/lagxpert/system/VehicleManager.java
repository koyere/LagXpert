package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.MessageType;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keeps chunks from filling up with minecarts and boats: a limit when one is
 * placed, and a periodic removal of empty ones left behind.
 *
 * The limit is applied where the item is used (player or dispenser), before the
 * vehicle exists, so the item stays where it was. VehicleCreateEvent is not used:
 * it also fires for vehicles arriving through a portal, and cancelling it there
 * would destroy a chest minecart together with its contents.
 */
public class VehicleManager implements Listener {

    /** Larger areas could reach into a region of another thread on Folia. */
    private static final double MAX_NEARBY_RADIUS = 32.0;

    /** Below this squared speed a vehicle counts as standing still. */
    private static final double STILL = 0.0001;

    private static final long DISPENSER_LOG_INTERVAL_MS = 10_000L;

    private volatile boolean enabled;
    private volatile int maxMinecartsPerChunk;
    private volatile int maxBoatsPerChunk;
    private volatile boolean removeAbandonedVehicles;
    private volatile long abandonedTimeoutMs;
    private volatile int keepPerChunk;
    private volatile int maxRemovalsPerCycle;
    private volatile double playerNearbyRadius;
    private volatile Set<String> disabledWorlds = Collections.emptySet();

    private BukkitTask cleanupTask;
    private long scheduledInterval = -1;
    private long scheduledDelay = -1;

    /** Last time someone got in or out. Entries end with the timeout, see {@link #runCleanup()}. */
    private final Map<UUID, Long> lastUsed = new ConcurrentHashMap<>();
    private final long startedAt = System.currentTimeMillis();
    private volatile long lastDispenserLog;

    public VehicleManager() {
        reloadConfig();
    }

    public synchronized void reloadConfig() {
        FileConfiguration config = YamlFiles.load("vehicles.yml");

        maxMinecartsPerChunk = config.getInt("limits.minecarts.per-chunk", 32);
        maxBoatsPerChunk = config.getInt("limits.boats.per-chunk", 32);
        removeAbandonedVehicles = config.getBoolean("cleanup.remove-abandoned-vehicles", true);
        abandonedTimeoutMs = Math.max(60, config.getLong("cleanup.abandoned-timeout-seconds", 1800)) * 1000L;
        keepPerChunk = Math.max(0, config.getInt("cleanup.keep-per-chunk", 8));
        maxRemovalsPerCycle = Math.max(1, config.getInt("cleanup.max-removals-per-cycle", 50));
        playerNearbyRadius = Math.min(MAX_NEARBY_RADIUS,
                Math.max(0, config.getDouble("cleanup.player-nearby-radius", 16.0)));

        Set<String> worlds = new HashSet<>();
        for (String world : config.getStringList("disabled-worlds")) {
            worlds.add(world.toLowerCase(Locale.ROOT));
        }
        disabledWorlds = worlds;
        enabled = config.getBoolean("enabled", true);

        schedule(Math.max(1, config.getLong("cleanup.initial-delay-ticks", 600)),
                Math.max(200, config.getLong("cleanup.interval-ticks", 6000)));
    }

    /** Restarts the timer only when its settings changed, so a reload does not postpone it. */
    private void schedule(long delay, long interval) {
        if (cleanupTask != null && delay == scheduledDelay && interval == scheduledInterval) {
            return;
        }
        if (cleanupTask != null) {
            cleanupTask.cancel();
        }
        scheduledDelay = delay;
        scheduledInterval = interval;
        cleanupTask = SchedulerWrapper.runTaskTimer(this::runCleanup, delay, interval);
    }

    // ─── Limit ──────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(EntityPlaceEvent event) {
        Entity vehicle = event.getEntity();
        boolean minecart = vehicle instanceof Minecart;
        if (!minecart && !(vehicle instanceof Boat) || !isActiveIn(vehicle.getWorld())) {
            return;
        }
        int limit = minecart ? maxMinecartsPerChunk : maxBoatsPerChunk;
        Chunk chunk = vehicle.getLocation().getChunk();
        if (!isFull(chunk, minecart, limit)) {
            return;
        }
        event.setCancelled(true); // The item is only taken after this event.
        logBlocked(chunk, minecart, limit);

        Player player = event.getPlayer();
        if (player != null) {
            Map<String, Object> values = new HashMap<>();
            values.put("limit", limit);
            MessageManager.sendMessage(player, MessageManager.getOrDefault(
                    minecart ? "limits.minecarts-per-chunk" : "limits.boats-per-chunk",
                    minecart ? "&cThis chunk already has the maximum of {limit} minecarts."
                            : "&cThis chunk already has the maximum of {limit} boats.",
                    values), MessageType.ACTIONBAR);
            // The client already showed the item as used.
            SchedulerWrapper.runTaskForEntity(player, player::updateInventory);
        }
    }

    /** A cancelled dispense keeps the item inside the dispenser. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (!enabled) {
            return;
        }
        Block dispenser = event.getBlock();
        String item = event.getItem().getType().name();
        boolean minecart = item.equals("MINECART") || item.endsWith("_MINECART");
        boolean boat = item.endsWith("_BOAT") || item.endsWith("_RAFT");
        if (!minecart && !boat || dispenser.getType() != Material.DISPENSER || !isActiveIn(dispenser.getWorld())
                || !(dispenser.getBlockData() instanceof Directional)) {
            return;
        }
        Block front = dispenser.getRelative(((Directional) dispenser.getBlockData()).getFacing());
        if (!placesVehicle(front, minecart)) {
            return; // The dispenser will just drop the item.
        }
        int limit = minecart ? maxMinecartsPerChunk : maxBoatsPerChunk;
        if (isFull(front.getChunk(), minecart, limit)) {
            event.setCancelled(true);
            // A dispenser on a clock would otherwise fill the action log.
            long now = System.currentTimeMillis();
            if (now - lastDispenserLog > DISPENSER_LOG_INTERVAL_MS) {
                lastDispenserLog = now;
                logBlocked(front.getChunk(), minecart, limit);
            }
        }
    }

    private static boolean placesVehicle(Block front, boolean minecart) {
        Block below = front.getRelative(BlockFace.DOWN);
        if (minecart) {
            return Tag.RAILS.isTagged(front.getType())
                    || front.getType().isAir() && Tag.RAILS.isTagged(below.getType());
        }
        return front.getType() == Material.WATER
                || front.getType().isAir() && below.getType() == Material.WATER;
    }

    /** Only runs when a vehicle is being placed, so reading the chunk's entities is fine. */
    private static boolean isFull(Chunk chunk, boolean minecart, int limit) {
        if (limit < 0) {
            return false;
        }
        int count = 0;
        for (Entity entity : chunk.getEntities()) {
            if (minecart ? entity instanceof Minecart : entity instanceof Boat) {
                count++;
            }
        }
        return count >= limit;
    }

    private static void logBlocked(Chunk chunk, boolean minecart, int limit) {
        ActionLogger.getInstance().log(ActionLogger.ActionType.VEHICLE_BLOCKED,
                chunk.getWorld().getName(), chunkKey(chunk),
                (minecart ? "Minecart" : "Boat") + " limit reached (" + limit + ")", 1, "auto", true, 0);
    }

    private static String chunkKey(Chunk chunk) {
        return chunk.getWorld().getName() + "_" + chunk.getX() + "_" + chunk.getZ();
    }

    // ─── Use tracking ───────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        markUsed(event.getVehicle());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent event) {
        markUsed(event.getVehicle());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        lastUsed.remove(event.getVehicle().getUniqueId());
    }

    private void markUsed(Vehicle vehicle) {
        if (enabled && isPlainVehicle(vehicle)) {
            lastUsed.put(vehicle.getUniqueId(), System.currentTimeMillis());
        }
    }

    // ─── Abandoned vehicles ─────────────────────────────────────────────

    private void runCleanup() {
        // An entry older than the timeout says the same as no entry.
        long oldest = System.currentTimeMillis() - abandonedTimeoutMs;
        lastUsed.values().removeIf(time -> time < oldest);

        if (!enabled || !removeAbandonedVehicles) {
            return;
        }
        List<World> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (isActiveIn(world)) {
                worlds.add(world);
            }
        }
        AtomicInteger budget = new AtomicInteger(maxRemovalsPerCycle);
        RegionizedSweeper.sweep(worlds, "vehicle-cleanup", chunk -> cleanChunk(chunk, budget), result -> {
            if (result.getTotal() > 0) {
                LagXpert.getInstance().getLogger().info(
                        "Removed " + result.getTotal() + " abandoned vehicle(s) from crowded chunks.");
            }
        });
    }

    /**
     * Runs on the thread that owns the chunk. Only chunks holding more empty
     * vehicles than keep-per-chunk are touched, and only down to that number.
     */
    private int cleanChunk(Chunk chunk, AtomicInteger budget) {
        if (budget.get() <= 0) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int empty = 0;
        List<Entity> abandoned = new ArrayList<>(0);
        for (Entity entity : chunk.getEntities()) {
            if (isPlainVehicle(entity) && isUnclaimed(entity)) {
                empty++;
                if (isAbandoned(entity, now)) {
                    abandoned.add(entity);
                }
            }
        }
        int excess = Math.min(empty - keepPerChunk, abandoned.size());
        if (excess <= 0 || isPlayerNear(chunk)) {
            return 0;
        }
        int removed = 0;
        for (Entity vehicle : abandoned) {
            if (removed >= excess || budget.getAndDecrement() <= 0) {
                break;
            }
            vehicle.remove();
            lastUsed.remove(vehicle.getUniqueId());
            removed++;
        }
        if (removed > 0) {
            ActionLogger.getInstance().log(ActionLogger.ActionType.VEHICLE_REMOVED,
                    chunk.getWorld().getName(), chunkKey(chunk),
                    removed + " abandoned of " + empty + " empty vehicles", removed, "auto", true, 0);
        }
        return removed;
    }

    /**
     * Ordinary minecarts and boats. Chest, hopper, furnace, command, spawner and TNT
     * minecarts and chest boats are always there for a purpose and never removed,
     * and neither are horses and other animals, which Bukkit also calls vehicles.
     */
    private static boolean isPlainVehicle(Entity entity) {
        return entity instanceof RideableMinecart
                || entity instanceof Boat && !(entity instanceof InventoryHolder);
    }

    private static boolean isUnclaimed(Entity entity) {
        return entity.isValid()
                && entity.getPassengers().isEmpty()
                && !entity.isInsideVehicle()
                && entity.getCustomName() == null
                && entity.getPersistentDataContainer().isEmpty()
                && entity.getScoreboardTags().isEmpty()
                && !entity.isInvulnerable()
                && entity.hasGravity();
    }

    private boolean isAbandoned(Entity entity, long now) {
        // Uses from before the last restart are unknown, so the wait starts again there.
        long used = Math.max(startedAt, now - entity.getTicksLived() * 50L);
        Long known = lastUsed.get(entity.getUniqueId());
        if (known != null) {
            used = Math.max(used, known);
        }
        return now - used >= abandonedTimeoutMs && entity.getVelocity().setY(0).lengthSquared() < STILL;
    }

    private boolean isPlayerNear(Chunk chunk) {
        if (playerNearbyRadius <= 0) {
            return false;
        }
        int x = chunk.getX() << 4;
        int z = chunk.getZ() << 4;
        BoundingBox area = new BoundingBox(x, -4096, z, x + 16, 4096, z + 16)
                .expand(playerNearbyRadius, 0, playerNearbyRadius);
        try {
            return !chunk.getWorld().getNearbyEntities(area, entity -> entity instanceof Player).isEmpty();
        } catch (RuntimeException e) {
            return true; // Part of the area belongs to another region: leave the vehicles for now.
        }
    }

    private boolean isActiveIn(World world) {
        return enabled && !disabledWorlds.contains(world.getName().toLowerCase(Locale.ROOT));
    }
}
