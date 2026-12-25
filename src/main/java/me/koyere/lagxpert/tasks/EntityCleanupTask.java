package me.koyere.lagxpert.tasks;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AdaptiveThresholdEngine;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.system.EntityProtection;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * Removes entities that are broken, out of reach, or piled up in one chunk.
 *
 * Boats and minecarts are not handled here: VehicleManager owns them. Dropped items
 * belong to ItemCleanerTask, and the mob limit to SmartMobManager.
 */
public class EntityCleanupTask implements Runnable {

    /** A sweep that has not finished after this long is considered lost. */
    private static final long SWEEP_STALE_MS = 600_000L;

    /** The game itself removes what falls below the world, so whatever is this deep is stuck. */
    private static final int VOID_DEPTH = 128;

    /** Two mobs that merely spawned together have moved apart after this many ticks. */
    private static final int DUPLICATE_MIN_AGE_TICKS = 200;

    /** Leaves shooters a few seconds to collect their arrows. */
    private static final int ARROW_MIN_AGE_TICKS = 200;

    private static final Method MIN_HEIGHT = findMinHeight();

    private static final AtomicInteger totalRemoved = new AtomicInteger();
    private static final AtomicInteger invalidRemoved = new AtomicInteger();
    private static final AtomicInteger duplicatesRemoved = new AtomicInteger();
    private static final AtomicInteger emptyHoldersRemoved = new AtomicInteger();
    private static final AtomicInteger outOfBoundsRemoved = new AtomicInteger();
    private static final AtomicInteger overflowRemoved = new AtomicInteger();
    private static final AtomicInteger chunksTrimmed = new AtomicInteger();

    private static final AtomicLong sweepStartedAt = new AtomicLong();
    private static volatile String lastCrowdedReport = "";

    /** Scheduled cycle. Skipped while the previous one is still running. */
    @Override
    public void run() {
        long now = System.currentTimeMillis();
        long startedAt = sweepStartedAt.get();
        if (startedAt != 0L && now - startedAt < SWEEP_STALE_MS) {
            return;
        }
        sweepStartedAt.set(now);
        sweep(removed -> sweepStartedAt.set(0L));
    }

    /**
     * Runs a full cleanup cycle across every enabled world.
     *
     * @param onComplete receives the number of entities really removed, on the
     *                   global thread. May be null.
     */
    public static void sweep(IntConsumer onComplete) {
        if (!ConfigManager.isEntityCleanupEnabled()) {
            if (onComplete != null) {
                onComplete.accept(0);
            }
            return;
        }
        List<World> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (isWorldEnabled(world)) {
                worlds.add(world);
            }
        }
        Cycle cycle = new Cycle();
        RegionizedSweeper.sweep(worlds, "entity-cleanup", cycle::cleanChunk, result -> {
            try {
                cycle.report(result.getTotal(), result.getDurationMs());
            } finally {
                if (onComplete != null) {
                    onComplete.accept(result.getTotal());
                }
            }
        });
    }

    /** Same as {@link #sweep(IntConsumer)}. */
    public static void runImmediate(IntConsumer onComplete) {
        sweep(onComplete);
    }

    private static boolean isWorldEnabled(World world) {
        for (String name : ConfigManager.getBlacklistedWorlds()) {
            if (name.equalsIgnoreCase(world.getName())) {
                return false;
            }
        }
        for (String name : ConfigManager.getEntityCleanupEnabledWorlds()) {
            if (name.equalsIgnoreCase("all") || name.equalsIgnoreCase(world.getName())) {
                return true;
            }
        }
        return false;
    }

    // ─── Statistics ─────────────────────────────────────────────────────

    public static Map<String, Object> getStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("total_entities_removed", totalRemoved.get());
        stats.put("invalid_entities_removed", invalidRemoved.get());
        stats.put("duplicate_entities_removed", duplicatesRemoved.get());
        stats.put("empty_containers_removed", emptyHoldersRemoved.get());
        stats.put("out_of_bounds_entities_removed", outOfBoundsRemoved.get());
        stats.put("overflow_entities_removed", overflowRemoved.get());
        stats.put("overpopulated_chunks_trimmed", chunksTrimmed.get());
        return stats;
    }

    public static void resetStatistics() {
        totalRemoved.set(0);
        invalidRemoved.set(0);
        duplicatesRemoved.set(0);
        emptyHoldersRemoved.set(0);
        outOfBoundsRemoved.set(0);
        overflowRemoved.set(0);
        chunksTrimmed.set(0);
    }

    // ─── One cycle ──────────────────────────────────────────────────────

    /** State of one cycle. Chunks may be visited by several region threads at once. */
    private static final class Cycle {
        private final AtomicInteger budget = new AtomicInteger(Math.max(1, ConfigManager.getMaxEntitiesPerCycle()));
        private final AtomicInteger trimmed = new AtomicInteger();
        private final Set<String> protectedTypes = new HashSet<>();
        private int crowdedChunks;
        private int crowdedWorst;
        private String crowdedPlace = "";

        Cycle() {
            for (String type : ConfigManager.getProtectedEntityTypes()) {
                protectedTypes.add(type.trim().toUpperCase(Locale.ROOT));
            }
        }

        int cleanChunk(Chunk chunk) {
            if (budget.get() <= 0) {
                return 0;
            }
            Entity[] entities = EntityProtection.loadedEntities(chunk);
            if (entities.length == 0) {
                return 0;
            }

            World world = chunk.getWorld();
            WorldBorder border = ConfigManager.shouldCleanupOutOfBoundsEntities() ? world.getWorldBorder() : null;
            Location borderCenter = border == null ? null : border.getCenter();
            double borderRadius = border == null ? 0 : border.getSize() / 2.0;
            double voidLevel = minHeight(world) - VOID_DEPTH;

            int removed = 0;
            int present = 0;
            List<Entity> kept = new ArrayList<>(entities.length);
            Location location = new Location(null, 0, 0, 0);
            for (Entity entity : entities) {
                if (entity instanceof Player || !entity.isValid()) {
                    continue;
                }
                present++;
                if (isProtected(entity)) {
                    continue;
                }
                entity.getLocation(location);
                if (ConfigManager.shouldCleanupInvalidEntities() && isBroken(location, voidLevel)) {
                    removed += remove(entity, invalidRemoved, "invalid position");
                } else if (border != null && isOutside(location, borderCenter, borderRadius) && isExpendable(entity)) {
                    removed += remove(entity, outOfBoundsRemoved, "outside the world border");
                } else if (isEmptyHolder(entity)) {
                    removed += remove(entity, emptyHoldersRemoved, "empty");
                } else {
                    kept.add(entity);
                }
            }

            if (ConfigManager.shouldCleanupDuplicateEntities()) {
                removed += removeDuplicates(kept);
            }
            removed += trimToCeiling(chunk, kept, present - removed);
            return removed;
        }

        private boolean isProtected(Entity entity) {
            return entity instanceof Boat || entity instanceof Minecart
                    || protectedTypes.contains(entity.getType().name())
                    || EntityProtection.isRidingOrRidden(entity)
                    || (ConfigManager.shouldSkipNamedEntities() && EntityProtection.isNamed(entity))
                    || (ConfigManager.shouldSkipTamedAnimals() && EntityProtection.isTamed(entity))
                    || (ConfigManager.shouldSkipLeashedEntities() && EntityProtection.isLeashed(entity))
                    || EntityProtection.isPluginOwned(entity);
        }

        /**
         * Removes copies: mobs of one type, born on the same tick and facing exactly
         * the same way. Real neighbours do not match, because every mob spawns with a
         * random rotation and keeps turning.
         */
        private int removeDuplicates(List<Entity> kept) {
            double radius = ConfigManager.getDuplicateDetectionRadius();
            Map<String, List<Location>> originals = new HashMap<>();
            List<Entity> gone = new ArrayList<>();
            for (Entity entity : kept) {
                if (!(entity instanceof Mob) || entity.getTicksLived() < DUPLICATE_MIN_AGE_TICKS) {
                    continue;
                }
                Location location = entity.getLocation();
                List<Location> same = originals.computeIfAbsent(entity.getType().name() + ':' + entity.getTicksLived()
                        + ':' + location.getYaw() + ':' + location.getPitch(), key -> new ArrayList<>(1));
                boolean copy = false;
                for (Location original : same) {
                    copy |= original.distanceSquared(location) <= radius * radius;
                }
                if (!copy) {
                    same.add(location);
                } else if (isExpendable(entity) && remove(entity, duplicatesRemoved, "duplicate") == 1) {
                    gone.add(entity);
                }
            }
            kept.removeAll(gone);
            return gone.size();
        }

        /** Brings an overcrowded chunk down to the ceiling, using only entities nobody owns. */
        private int trimToCeiling(Chunk chunk, List<Entity> kept, int present) {
            World world = chunk.getWorld();
            int configured = ConfigManager.getMaxEntitiesPerChunk(world);
            if (configured <= 0) {
                return 0;
            }
            int ceiling = AdaptiveThresholdEngine.getInstance().getEffectiveLimit(
                    AdaptiveThresholdEngine.LimitCategory.ENTITIES, configured);
            int excess = present - ceiling;
            if (excess <= 0) {
                return 0;
            }

            List<Entity> candidates = new ArrayList<>();
            for (Entity entity : kept) {
                if (isExpendable(entity)) {
                    candidates.add(entity);
                }
            }
            // Arrows before mobs, then the ones that have been there the longest.
            candidates.sort(Comparator.comparing((Entity entity) -> entity instanceof Mob)
                    .thenComparing(Comparator.comparingInt(Entity::getTicksLived).reversed()));

            int removed = 0;
            for (Entity entity : candidates) {
                if (removed >= excess || budget.get() <= 0) {
                    break;
                }
                removed += remove(entity, overflowRemoved, "too many entities in the chunk");
            }

            if (removed > 0) {
                chunksTrimmed.incrementAndGet();
                trimmed.addAndGet(removed);
                ActionLogger.getInstance().log(ActionLogger.ActionType.ENTITY_CLEANED_BULK,
                        world.getName(), world.getName() + "_" + chunk.getX() + "_" + chunk.getZ(),
                        "Chunk over entity ceiling: " + present + " > " + ceiling
                                + (ceiling == configured ? "" : " (configured " + configured + ")"),
                        removed, trigger(), true, 0);
            }
            if (removed == candidates.size() && present - removed > configured) {
                noteCrowded(chunk, present - removed);
            }
            return removed;
        }

        /** Counts, logs and removes. Returns 1 when the entity is really gone. */
        private int remove(Entity entity, AtomicInteger counter, String reason) {
            if (budget.getAndDecrement() <= 0) {
                return 0;
            }
            if (ConfigManager.isDetailedLogging()) {
                Location at = entity.getLocation();
                LagXpert.getInstance().getLogger().info("Removed " + entity.getType().name()
                        + " (" + reason + ")" + (ConfigManager.shouldIncludeLocations()
                        ? " at " + entity.getWorld().getName() + " " + at.getBlockX() + " " + at.getBlockY()
                        + " " + at.getBlockZ() : ""));
            }
            entity.remove();
            counter.incrementAndGet();
            totalRemoved.incrementAndGet();
            return 1;
        }

        private synchronized void noteCrowded(Chunk chunk, int count) {
            crowdedChunks++;
            if (count > crowdedWorst) {
                crowdedWorst = count;
                crowdedPlace = chunk.getWorld().getName() + " x=" + ((chunk.getX() << 4) + 8)
                        + " z=" + ((chunk.getZ() << 4) + 8);
            }
        }

        void report(int removed, long durationMs) {
            if (removed >= Math.max(1, ConfigManager.getEntityCleanupBroadcastThreshold())
                    && ConfigManager.shouldBroadcastEntityCleanupCompletion()) {
                Bukkit.broadcastMessage(MessageManager.color(ConfigManager.getEntityCleanupCompleteMessage()
                        .replace("{count}", String.valueOf(removed))));
            }
            // Trimmed chunks already have their own entry.
            int rest = removed - trimmed.get();
            if (rest > 0) {
                ActionLogger.getInstance().log(ActionLogger.ActionType.ENTITY_CLEANED_BULK, null, null,
                        "Broken, lost or leftover entities removed", rest, trigger(), true, durationMs);
            }
            if (!ConfigManager.shouldLogStatistics() && !ConfigManager.isDebugEnabled()) {
                return;
            }
            if (removed > 0 || ConfigManager.isDebugEnabled()) {
                LagXpert.getInstance().getLogger().info(
                        "Removed " + removed + " entities in " + durationMs + "ms.");
            }
            reportCrowded();
        }

        /** Tells the owner where a person has to look, once per place and not every cycle. */
        private synchronized void reportCrowded() {
            if (crowdedPlace.equals(lastCrowdedReport)) {
                return;
            }
            lastCrowdedReport = crowdedPlace;
            if (crowdedChunks > 0) {
                LagXpert.getInstance().getLogger().info("" + crowdedChunks
                        + " chunk(s) hold more entities than allowed, but what is left there is protected."
                        + " Fullest: " + crowdedWorst + " entities at " + crowdedPlace + ".");
            }
        }
    }

    // ─── Checks ─────────────────────────────────────────────────────────

    private static boolean isBroken(Location location, double voidLevel) {
        return !Double.isFinite(location.getX()) || !Double.isFinite(location.getY())
                || !Double.isFinite(location.getZ()) || location.getY() < voidLevel;
    }

    private static boolean isOutside(Location location, Location center, double radius) {
        return Math.abs(location.getX() - center.getX()) > radius
                || Math.abs(location.getZ() - center.getZ()) > radius;
    }

    /** True for what nobody would miss: wild mobs without loot, and arrows stuck in a block. */
    private static boolean isExpendable(Entity entity) {
        if (entity instanceof Mob) {
            Mob mob = (Mob) entity;
            return EntityProtection.kindOf(mob) == EntityProtection.Kind.EXPENDABLE
                    && !EntityProtection.isKeptByGame(mob)
                    && !EntityProtection.hasValuableGear(mob);
        }
        return entity instanceof AbstractArrow && !(entity instanceof Trident)
                && ((AbstractArrow) entity).isInBlock() && entity.getTicksLived() > ARROW_MIN_AGE_TICKS;
    }

    /** Item frames and armour stands without content, if the owner asked for them to go. */
    private static boolean isEmptyHolder(Entity entity) {
        if (entity instanceof ItemFrame) {
            return ConfigManager.shouldCleanupEmptyItemFrames() && isEmpty(((ItemFrame) entity).getItem());
        }
        if (entity instanceof ArmorStand && ConfigManager.shouldCleanupEmptyArmorStands()) {
            ArmorStand stand = (ArmorStand) entity;
            // Invisible and marker stands are the building blocks of holograms and maps.
            if (!stand.isVisible() || stand.isMarker()) {
                return false;
            }
            EntityEquipment gear = stand.getEquipment();
            return gear != null && isEmpty(gear.getItemInMainHand()) && isEmpty(gear.getItemInOffHand())
                    && isEmpty(gear.getHelmet()) && isEmpty(gear.getChestplate())
                    && isEmpty(gear.getLeggings()) && isEmpty(gear.getBoots());
        }
        return false;
    }

    private static boolean isEmpty(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    /** Worlds always started at 0 before 1.17 made the height configurable. */
    private static int minHeight(World world) {
        if (MIN_HEIGHT != null) {
            try {
                return (Integer) MIN_HEIGHT.invoke(world);
            } catch (ReflectiveOperationException e) {
                // Fall through to the lowest value any version uses by default.
                return -64;
            }
        }
        return 0;
    }

    private static Method findMinHeight() {
        try {
            return World.class.getMethod("getMinHeight");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static String trigger() {
        return EmergencyController.getInstance().getCurrentState() == EmergencyController.ServerState.NORMAL
                ? "auto" : "emergency";
    }
}
