package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * Marks dropped items that must not be cleaned yet, and who they belong to.
 *
 * The mark is stored on the item entity itself instead of in a map of block
 * positions. It therefore follows the item when it rolls away from the broken
 * block, survives chunk unloads and restarts, needs no cleanup, and is only ever
 * touched by the thread that owns the item.
 *
 * Protection is expressed in ticks lived, not in clock time, so it does not run
 * out while the chunk is unloaded and nobody could pick the item up.
 */
public final class RecentlyBrokenBlocksTracker {

    private static final long FOREVER = Long.MAX_VALUE;
    private static final String DEEPSLATE = "DEEPSLATE_";

    private static volatile boolean trackingEnabled = true;
    private static volatile long defaultGracePeriodMs = 180_000L;
    private static volatile Map<Material, Long> customGracePeriods = Collections.emptyMap();

    private RecentlyBrokenBlocksTracker() {
    }

    /** Created on first use, once the plugin instance exists. */
    private static final class Keys {
        static final NamespacedKey KEEP_UNTIL = new NamespacedKey(LagXpert.getInstance(), "keep-until-tick");
        static final NamespacedKey OWNER = new NamespacedKey(LagXpert.getInstance(), "item-owner");
    }

    /** Applies the broken-block-tracking section of itemcleaner.yml. */
    public static void configure(boolean enabled, long defaultGracePeriod, Map<Material, Long> customPeriods) {
        Map<Material, Long> copy = new EnumMap<>(Material.class);
        if (customPeriods != null) {
            copy.putAll(customPeriods);
        }
        customGracePeriods = copy;
        defaultGracePeriodMs = Math.max(0, defaultGracePeriod);
        trackingEnabled = enabled;
    }

    /** Grace period of a broken block, or 0 when tracking is off. Deepslate ores follow the normal ore. */
    public static long getGracePeriodForMaterial(Material material) {
        if (!trackingEnabled) {
            return 0L;
        }
        Long custom = customGracePeriods.get(material);
        if (custom == null && material != null && material.name().startsWith(DEEPSLATE)) {
            Material ore = Material.getMaterial(material.name().substring(DEEPSLATE.length()));
            custom = ore == null ? null : customGracePeriods.get(ore);
        }
        return custom != null ? custom : defaultGracePeriodMs;
    }

    /** Marks a new item: keep it for this long, and remember its owner for the abyss. */
    public static void mark(Item item, long gracePeriodMs, UUID owner) {
        setMark(item, gracePeriodMs / 50L, owner);
    }

    /** Marks an item the cleaner must never take. It still despawns as in vanilla. */
    public static void markPermanently(Item item, UUID owner) {
        setMark(item, FOREVER, owner);
    }

    private static void setMark(Item item, long untilTick, UUID owner) {
        PersistentDataContainer data = item.getPersistentDataContainer();
        if (untilTick > 0) {
            data.set(Keys.KEEP_UNTIL, PersistentDataType.LONG, untilTick);
        }
        if (owner != null) {
            data.set(Keys.OWNER, PersistentDataType.STRING, owner.toString());
        }
    }

    /**
     * True while the item is inside its grace period.
     *
     * @param aheadTicks also accept items whose protection ends within this time
     */
    public static boolean isProtected(Item item, long aheadTicks) {
        return remainingTicks(item) > aheadTicks;
    }

    private static long remainingTicks(Item item) {
        PersistentDataContainer data = item.getPersistentDataContainer();
        if (data.isEmpty()) {
            return 0L;
        }
        Long until = data.get(Keys.KEEP_UNTIL, PersistentDataType.LONG);
        if (until == null) {
            return 0L;
        }
        return until == FOREVER ? FOREVER : until - item.getTicksLived();
    }

    /** When two items merge, the remaining one keeps the longer protection. */
    public static void inheritMark(Item source, Item target) {
        long remaining = remainingTicks(source);
        if (remaining > 0 && remaining > remainingTicks(target)) {
            setMark(target, remaining == FOREVER ? FOREVER : target.getTicksLived() + remaining, null);
        }
    }

    /** The player who dropped the item, broke the block or died, or null when unknown. */
    public static UUID getOwner(Item item) {
        UUID thrower = item.getThrower();
        if (thrower != null) {
            return thrower;
        }
        PersistentDataContainer data = item.getPersistentDataContainer();
        if (data.isEmpty()) {
            return null;
        }
        String stored = data.get(Keys.OWNER, PersistentDataType.STRING);
        try {
            return stored == null ? null : UUID.fromString(stored);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** True when another plugin stored data on the item, which means it manages it. */
    public static boolean hasForeignData(Item item) {
        PersistentDataContainer data = item.getPersistentDataContainer();
        if (data.isEmpty()) {
            return false;
        }
        for (NamespacedKey key : data.getKeys()) {
            if (!key.equals(Keys.KEEP_UNTIL) && !key.equals(Keys.OWNER)) {
                return true;
            }
        }
        return false;
    }
}
