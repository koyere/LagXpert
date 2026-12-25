package me.koyere.lagxpert.system;

import me.koyere.lagxpert.system.AdaptiveThresholdEngine.LimitCategory;
import me.koyere.lagxpert.utils.ChunkUtils;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Counts what a chunk contains and compares it with the limits in force.
 * Used by /chunkstatus, /lagxpert inspect and the diagnosis, so all show the same.
 */
public final class ChunkInspector {

    /** Everything that has a limit per chunk. */
    public enum Metric {
        MOBS("Mobs", "mobs.yml", "limits.mobs-per-chunk", Material.BONE, ConfigManager::getMaxMobsPerChunk),
        HOPPERS("Hoppers", "storage.yml", "limits.hoppers-per-chunk", Material.HOPPER,
                ConfigManager::getMaxHoppersPerChunk),
        CHESTS("Chests", "storage.yml", "limits.chests-per-chunk", Material.CHEST,
                ConfigManager::getMaxChestsPerChunk),
        BARRELS("Barrels", "storage.yml", "limits.barrels-per-chunk", Material.BARREL,
                ConfigManager::getMaxBarrelsPerChunk),
        SHULKER_BOXES("Shulker boxes", "storage.yml", "limits.shulker_boxes-per-chunk", Material.SHULKER_BOX,
                ConfigManager::getMaxShulkerBoxesPerChunk),
        FURNACES("Furnaces", "storage.yml", "limits.furnaces-per-chunk", Material.FURNACE,
                ConfigManager::getMaxFurnacesPerChunk),
        BLAST_FURNACES("Blast furnaces", "storage.yml", "limits.blast_furnaces-per-chunk", Material.BLAST_FURNACE,
                ConfigManager::getMaxBlastFurnacesPerChunk),
        SMOKERS("Smokers", "storage.yml", "limits.smokers-per-chunk", Material.SMOKER,
                ConfigManager::getMaxSmokersPerChunk),
        DROPPERS("Droppers", "storage.yml", "limits.droppers-per-chunk", Material.DROPPER,
                ConfigManager::getMaxDroppersPerChunk),
        DISPENSERS("Dispensers", "storage.yml", "limits.dispensers-per-chunk", Material.DISPENSER,
                ConfigManager::getMaxDispensersPerChunk),
        PISTONS("Pistons", "storage.yml", "limits.pistons-per-chunk", Material.PISTON,
                ConfigManager::getMaxPistonsPerChunk),
        OBSERVERS("Observers", "storage.yml", "limits.observers-per-chunk", Material.OBSERVER,
                ConfigManager::getMaxObserversPerChunk),
        TNT("TNT", "storage.yml", "limits.tnt-per-chunk", Material.TNT, ConfigManager::getMaxTntPerChunk);

        private final String defaultName;
        private final String file;
        private final String path;
        private final Material icon;
        private final ToIntFunction<World> limit;

        Metric(String defaultName, String file, String path, Material icon, ToIntFunction<World> limit) {
            this.defaultName = defaultName;
            this.file = file;
            this.path = path;
            this.icon = icon;
            this.limit = limit;
        }

        public String getDisplayName() {
            return MessageManager.getTranslation(name().toLowerCase(java.util.Locale.ROOT), defaultName);
        }

        /** File and key of the limit, to tell the owner where to change it. */
        public String getFile() { return file; }
        public String getPath() { return path; }
        public Material getIcon() { return icon; }

        /** The limit in force right now, lowered while the server is struggling. 0 or less = none. */
        public int getLimit(World world) {
            return AdaptiveThresholdEngine.getInstance().getEffectiveLimit(
                    this == MOBS ? LimitCategory.MOBS : LimitCategory.STORAGE, limit.applyAsInt(world));
        }
    }

    /** Contents of one chunk. */
    public static final class ChunkContents {
        private final String world;
        private final int x;
        private final int z;
        private final Map<Metric, Integer> counts = new EnumMap<>(Metric.class);
        private final Map<Metric, Integer> limits;
        private final Map<EntityType, Integer> mobTypes = new EnumMap<>(EntityType.class);
        private int entities;
        private int items;
        private int players;
        private int villagers;
        private int blockEntities;
        private double redstoneRate;

        private ChunkContents(Chunk chunk, Map<Metric, Integer> limits) {
            this.limits = limits;
            this.world = chunk.getWorld().getName();
            this.x = chunk.getX();
            this.z = chunk.getZ();
        }

        public String getWorld() { return world; }
        public int getX() { return x; }
        public int getZ() { return z; }
        public int getEntities() { return entities; }
        public int getItems() { return items; }
        public int getPlayers() { return players; }
        public int getVillagers() { return villagers; }

        /** Redstone changes per second lately, 0 when quiet or when redstone control is off. */
        public double getRedstoneRate() { return redstoneRate; }

        public int getBlockEntities() { return blockEntities; }
        public Map<EntityType, Integer> getMobTypes() { return mobTypes; }

        public int getCount(Metric metric) { return counts.getOrDefault(metric, 0); }
        public int getLimit(Metric metric) { return limits.getOrDefault(metric, 0); }

        public boolean isOver(Metric metric) {
            return getLimit(metric) > 0 && getCount(metric) > getLimit(metric);
        }

        public void add(Metric metric, int amount) {
            counts.merge(metric, amount, Integer::sum);
        }

        /** The most common mob types, "12 zombie, 4 cow". */
        public String describeMobs(int types) {
            StringBuilder text = new StringBuilder();
            mobTypes.entrySet().stream()
                    .sorted((a, b) -> b.getValue() - a.getValue())
                    .limit(types)
                    .forEach(entry -> text.append(text.length() == 0 ? "" : ", ").append(entry.getValue())
                            .append(' ').append(name(entry.getKey())));
            return text.toString();
        }

        /** Counts and limits of everything that is present, for a report. */
        public Map<Metric, int[]> getPresent() {
            Map<Metric, int[]> present = new LinkedHashMap<>();
            for (Metric metric : Metric.values()) {
                if (getCount(metric) > 0) {
                    present.put(metric, new int[]{getCount(metric), getLimit(metric)});
                }
            }
            return present;
        }
    }

    private ChunkInspector() {
    }

    public static String name(EntityType type) {
        return type.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    /**
     * Counts entities and block entities. Must run on the thread that owns the chunk.
     *
     * @param withPlainBlocks also count pistons, observers and TNT. The first count in
     *                        a chunk reads its blocks, later ones come from a cache.
     */
    public static ChunkContents inspect(Chunk chunk, boolean withPlainBlocks) {
        return inspect(chunk, withPlainBlocks, limitsOf(chunk.getWorld()));
    }

    /** The limits in force in a world. Worth reusing when many chunks are inspected. */
    static Map<Metric, Integer> limitsOf(World world) {
        Map<Metric, Integer> limits = new EnumMap<>(Metric.class);
        for (Metric metric : Metric.values()) {
            limits.put(metric, metric.getLimit(world));
        }
        return limits;
    }

    static ChunkContents inspect(Chunk chunk, boolean withPlainBlocks, Map<Metric, Integer> limits) {
        ChunkContents contents = new ChunkContents(chunk, limits);
        for (Entity entity : ChunkUtils.getEntities(chunk)) {
            contents.entities++;
            if (entity instanceof Player) {
                contents.players++;
            } else if (entity instanceof Item) {
                contents.items++;
            } else if (ChunkUtils.isMob(entity)) {
                contents.add(Metric.MOBS, 1);
                contents.mobTypes.merge(entity.getType(), 1, Integer::sum);
                if (entity.getType() == EntityType.VILLAGER) {
                    contents.villagers++;
                }
            }
        }
        for (BlockState state : ServerCompat.getTileEntities(chunk)) {
            contents.blockEntities++;
            Metric metric = metricOf(state.getType());
            if (metric != null) {
                contents.add(metric, 1);
            }
        }
        contents.redstoneRate = RedstoneCircuitTracker.getRecentChangesPerSecond(
                chunk.getWorld(), chunk.getX(), chunk.getZ());
        if (withPlainBlocks) {
            contents.add(Metric.PISTONS, ChunkUtils.countBlocks(chunk, ChunkUtils.BlockGroup.PISTONS, null));
            contents.add(Metric.OBSERVERS, ChunkUtils.countBlocks(chunk, ChunkUtils.BlockGroup.OBSERVERS, null));
            contents.add(Metric.TNT, ChunkUtils.countBlocks(chunk, ChunkUtils.BlockGroup.TNT, null));
        }
        return contents;
    }

    /** The limit a block entity counts towards, or null. */
    private static Metric metricOf(Material type) {
        ChunkUtils.BlockGroup group = ChunkUtils.groupOf(type);
        return group == null || !group.isBlockEntity() ? null : Metric.valueOf(group.name());
    }

    /** Pistons, observers or TNT are known to be in the chunk, without counting. */
    static boolean hasCountedMachines(Chunk chunk) {
        return ChunkUtils.peekBlocks(chunk, ChunkUtils.BlockGroup.PISTONS) > 0
                || ChunkUtils.peekBlocks(chunk, ChunkUtils.BlockGroup.OBSERVERS) > 0
                || ChunkUtils.peekBlocks(chunk, ChunkUtils.BlockGroup.TNT) > 0;
    }
}
