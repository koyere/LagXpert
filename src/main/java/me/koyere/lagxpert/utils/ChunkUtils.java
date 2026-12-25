package me.koyere.lagxpert.utils;

import me.koyere.lagxpert.cache.ChunkDataCache;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

/**
 * Counts what a chunk contains. Everything here must run on the thread that owns
 * the chunk (the main thread, or the region thread on Folia).
 */
public final class ChunkUtils {

    private static final Entity[] NO_ENTITIES = new Entity[0];
    private static final Method ENTITIES_LOADED = findEntitiesLoaded();

    /** Blocks that share one limit in storage.yml. */
    public enum BlockGroup {
        HOPPERS("hoppers", "Hoppers", "limits.hopper", true, ConfigManager::getMaxHoppersPerChunk,
                ConfigManager::shouldAlertOnHoppersLimitReached, ConfigManager::shouldWarnOnHoppersNearLimit),
        CHESTS("chests", "Chests", "limits.chest", true, ConfigManager::getMaxChestsPerChunk,
                ConfigManager::shouldAlertOnChestsLimitReached, ConfigManager::shouldWarnOnChestsNearLimit),
        FURNACES("furnaces", "Furnaces", "limits.furnace", true, ConfigManager::getMaxFurnacesPerChunk,
                ConfigManager::shouldAlertOnFurnacesLimitReached, ConfigManager::shouldWarnOnFurnacesNearLimit),
        BLAST_FURNACES("blast_furnaces", "Blast Furnaces", "limits.blast_furnace", true,
                ConfigManager::getMaxBlastFurnacesPerChunk,
                ConfigManager::shouldAlertOnBlastFurnacesLimitReached,
                ConfigManager::shouldWarnOnBlastFurnacesNearLimit),
        SMOKERS("smokers", "Smokers", "limits.smoker", true, ConfigManager::getMaxSmokersPerChunk,
                ConfigManager::shouldAlertOnSmokersLimitReached, ConfigManager::shouldWarnOnSmokersNearLimit),
        BARRELS("barrels", "Barrels", "limits.barrel", true, ConfigManager::getMaxBarrelsPerChunk,
                ConfigManager::shouldAlertOnBarrelsLimitReached, ConfigManager::shouldWarnOnBarrelsNearLimit),
        DROPPERS("droppers", "Droppers", "limits.dropper", true, ConfigManager::getMaxDroppersPerChunk,
                ConfigManager::shouldAlertOnDroppersLimitReached, ConfigManager::shouldWarnOnDroppersNearLimit),
        DISPENSERS("dispensers", "Dispensers", "limits.dispenser", true, ConfigManager::getMaxDispensersPerChunk,
                ConfigManager::shouldAlertOnDispensersLimitReached, ConfigManager::shouldWarnOnDispensersNearLimit),
        SHULKER_BOXES("shulker_boxes", "Shulker Boxes", "limits.shulker_box", true,
                ConfigManager::getMaxShulkerBoxesPerChunk,
                ConfigManager::shouldAlertOnShulkerBoxesLimitReached,
                ConfigManager::shouldWarnOnShulkerBoxesNearLimit),
        TNT("tnt", "TNT", "limits.tnt", false, ConfigManager::getMaxTntPerChunk,
                ConfigManager::shouldAlertOnTntLimitReached, ConfigManager::shouldWarnOnTntNearLimit),
        PISTONS("pistons", "Pistons", "limits.piston", false, ConfigManager::getMaxPistonsPerChunk,
                ConfigManager::shouldAlertOnPistonsLimitReached, ConfigManager::shouldWarnOnPistonsNearLimit),
        OBSERVERS("observers", "Observers", "limits.observer", false, ConfigManager::getMaxObserversPerChunk,
                ConfigManager::shouldAlertOnObserversLimitReached, ConfigManager::shouldWarnOnObserversNearLimit);

        private final String key;
        private final String englishName;
        private final String limitMessage;
        private final boolean blockEntity;
        private final ToIntFunction<World> limit;
        private final BooleanSupplier limitAlert;
        private final BooleanSupplier nearLimitWarning;
        private final Set<Material> materials = EnumSet.noneOf(Material.class);

        BlockGroup(String key, String englishName, String limitMessage, boolean blockEntity,
                   ToIntFunction<World> limit, BooleanSupplier limitAlert, BooleanSupplier nearLimitWarning) {
            this.key = key;
            this.englishName = englishName;
            this.limitMessage = limitMessage;
            this.blockEntity = blockEntity;
            this.limit = limit;
            this.limitAlert = limitAlert;
            this.nearLimitWarning = nearLimitWarning;
        }

        /** Name used in permissions, event causes and translations, e.g. blast_furnaces. */
        public String getKey() { return key; }

        /** Translated name from messages.yml. */
        public String getDisplayName() { return MessageManager.getTranslation(key, englishName); }

        public String getLimitMessage() { return limitMessage; }

        /** True when the server keeps a list of these blocks, which makes counting them cheap. */
        public boolean isBlockEntity() { return blockEntity; }

        /** Configured limit for the world; 0 or less means unlimited. */
        public int getLimit(World world) { return limit.applyAsInt(world); }

        public boolean isLimitAlertEnabled() { return limitAlert.getAsBoolean(); }

        public boolean isNearLimitWarningEnabled() { return nearLimitWarning.getAsBoolean(); }
    }

    private static final Map<Material, BlockGroup> GROUPS = groupMaterials();

    private ChunkUtils() {
    }

    /** The limit a material counts towards, or null when it is not limited. */
    public static BlockGroup groupOf(Material material) {
        return GROUPS.get(material);
    }

    /**
     * Sorts materials by name instead of listing them, so that variants added by
     * newer versions (copper chests, for example) count as well.
     */
    private static Map<Material, BlockGroup> groupMaterials() {
        Map<Material, BlockGroup> groups = new EnumMap<>(Material.class);
        for (Material material : Material.values()) {
            BlockGroup group = classify(material.name());
            if (group != null) {
                groups.put(material, group);
                group.materials.add(material);
            }
        }
        return groups;
    }

    private static BlockGroup classify(String name) {
        if (name.startsWith("LEGACY_")) {
            return null;
        }
        switch (name) {
            case "HOPPER": return BlockGroup.HOPPERS;
            case "FURNACE": return BlockGroup.FURNACES;
            case "BLAST_FURNACE": return BlockGroup.BLAST_FURNACES;
            case "SMOKER": return BlockGroup.SMOKERS;
            case "BARREL": return BlockGroup.BARRELS;
            case "DROPPER": return BlockGroup.DROPPERS;
            case "DISPENSER": return BlockGroup.DISPENSERS;
            case "TNT": return BlockGroup.TNT;
            case "PISTON":
            case "STICKY_PISTON": return BlockGroup.PISTONS;
            case "OBSERVER": return BlockGroup.OBSERVERS;
            case "ENDER_CHEST": return null;
            default:
                if (name.equals("CHEST") || name.endsWith("_CHEST")) {
                    return BlockGroup.CHESTS;
                }
                return name.endsWith("SHULKER_BOX") ? BlockGroup.SHULKER_BOXES : null;
        }
    }

    // ─── Entities ───────────────────────────────────────────────────────

    /**
     * Entities of a loaded chunk. Since 1.17 entities load after the chunk, and
     * asking too early makes Spigot wait for the disk; those chunks count as empty.
     */
    public static Entity[] getEntities(Chunk chunk) {
        if (ENTITIES_LOADED != null) {
            try {
                if (Boolean.FALSE.equals(ENTITIES_LOADED.invoke(chunk))) {
                    return NO_ENTITIES;
                }
            } catch (ReflectiveOperationException e) {
                // Fall through to the plain call.
            }
        }
        return chunk.getEntities();
    }

    /** True for what counts as a mob: not players, armor stands or player-shaped decorations. */
    public static boolean isMob(Entity entity) {
        return entity instanceof LivingEntity && !(entity instanceof Player) && !(entity instanceof ArmorStand)
                && !entity.getType().name().equals("MANNEQUIN");
    }

    public static int countAllLivingEntitiesInChunk(Chunk chunk) {
        if (chunk == null || !chunk.isLoaded()) {
            return 0;
        }
        int count = 0;
        for (Entity entity : getEntities(chunk)) {
            if (isMob(entity)) {
                count++;
            }
        }
        return count;
    }

    // ─── Blocks ─────────────────────────────────────────────────────────

    /**
     * Current number of blocks of a group.
     *
     * @param except a block to leave out, or null. During a placement the server may
     *               or may not have added the new block already, depending on version.
     */
    public static int countBlocks(Chunk chunk, BlockGroup group, Block except) {
        int count = 0;
        if (group.isBlockEntity()) {
            for (BlockState state : ServerCompat.getTileEntities(chunk)) {
                if (GROUPS.get(state.getType()) == group && !isAt(state, except)) {
                    count++;
                }
            }
            return count;
        }
        for (Material material : group.materials) {
            count += ChunkBlockCounter.count(chunk, material);
        }
        return count;
    }

    private static boolean isAt(BlockState state, Block block) {
        return block != null && state.getX() == block.getX() && state.getY() == block.getY()
                && state.getZ() == block.getZ();
    }

    /** Number of TNT, pistons or observers if the chunk was counted recently, otherwise -1. */
    public static int peekBlocks(Chunk chunk, BlockGroup group) {
        int count = 0;
        for (Material material : group.materials) {
            int known = ChunkBlockCounter.peek(chunk, material);
            if (known < 0) {
                return -1;
            }
            count += known;
        }
        return count;
    }

    /** Adds the chunk's block entities to a count per group, indexed by ordinal. */
    public static int[] countBlockEntityGroups(Chunk chunk) {
        int[] counts = new int[BlockGroup.values().length];
        for (BlockState state : ServerCompat.getTileEntities(chunk)) {
            BlockGroup group = GROUPS.get(state.getType());
            if (group != null) {
                counts[group.ordinal()]++;
            }
        }
        return counts;
    }

    public static int countTileEntitiesInChunk(Chunk chunk, Material material) {
        if (chunk == null || !chunk.isLoaded() || material == null) {
            return 0;
        }
        int count = 0;
        for (BlockState state : ServerCompat.getTileEntities(chunk)) {
            if (state.getType() == material) {
                count++;
            }
        }
        return count;
    }

    public static int countAllShulkerBoxesInChunk(Chunk chunk) {
        return chunk == null || !chunk.isLoaded() ? 0 : countBlocks(chunk, BlockGroup.SHULKER_BOXES, null);
    }

    // ─── Full analysis ──────────────────────────────────────────────────

    /** Counts mobs, block entities, TNT, pistons and observers. */
    public static ChunkDataCache.ChunkData performCompleteChunkAnalysis(Chunk chunk) {
        return performCompleteChunkAnalysis(chunk, true);
    }

    /**
     * Analyses a loaded chunk, reusing a recent result.
     *
     * @param countAllBlocks also count TNT, pistons and observers. A quick look at the
     *                       chunk's block palette rules most chunks out; only those that
     *                       do hold such blocks are read, at most once a minute. With
     *                       false, numbers already known from placements are used.
     * @return the result, or null when the chunk is not loaded
     */
    public static ChunkDataCache.ChunkData performCompleteChunkAnalysis(Chunk chunk, boolean countAllBlocks) {
        if (chunk == null || !chunk.isLoaded()) {
            return null;
        }
        ChunkDataCache.ChunkData cached = ChunkDataCache.getCachedData(chunk);
        if (cached != null && (cached.isComplete() || !countAllBlocks)) {
            return cached;
        }

        Entity[] entities = getEntities(chunk);
        int living = 0;
        for (Entity entity : entities) {
            if (isMob(entity)) {
                living++;
            }
        }

        Map<Material, Integer> blocks = new EnumMap<>(Material.class);
        BlockState[] states = ServerCompat.getTileEntities(chunk);
        for (BlockState state : states) {
            blocks.merge(state.getType(), 1, Integer::sum);
        }

        boolean complete = countOtherBlocks(chunk, blocks, countAllBlocks);
        ChunkDataCache.ChunkData data = new ChunkDataCache.ChunkData(living, entities.length, states.length,
                blocks, combine(blocks), complete);
        ChunkDataCache.cacheData(chunk, data);
        return data;
    }

    /** Adds TNT, pistons and observers. Returns whether their numbers are known. */
    private static boolean countOtherBlocks(Chunk chunk, Map<Material, Integer> blocks, boolean read) {
        boolean known = ChunkBlockCounter.peek(chunk, Material.TNT) >= 0;
        if (!known && !read) {
            return false;
        }
        if (!known && !mayContainOtherBlocks(chunk)) {
            return true;
        }
        for (BlockGroup group : BlockGroup.values()) {
            if (group.isBlockEntity()) {
                continue;
            }
            for (Material material : group.materials) {
                int count = ChunkBlockCounter.count(chunk, material);
                if (count > 0) {
                    blocks.put(material, count);
                }
            }
        }
        return true;
    }

    private static Map<String, Integer> combine(Map<Material, Integer> blocks) {
        Map<String, Integer> combined = new HashMap<>();
        for (Map.Entry<Material, Integer> entry : blocks.entrySet()) {
            BlockGroup group = GROUPS.get(entry.getKey());
            String key = group == null ? null : combinedKey(group);
            if (key != null) {
                combined.merge(key, entry.getValue(), Integer::sum);
            }
        }
        return combined;
    }

    private static String combinedKey(BlockGroup group) {
        switch (group) {
            case CHESTS: return "all_chests";
            case SHULKER_BOXES: return "all_shulker_boxes";
            case PISTONS: return "all_pistons";
            case FURNACES:
            case BLAST_FURNACES:
            case SMOKERS: return "all_furnaces";
            case DROPPERS:
            case DISPENSERS: return "all_droppers_dispensers";
            default: return null;
        }
    }

    /** Checks only the list of block types each section uses, never the blocks themselves. */
    private static boolean mayContainOtherBlocks(Chunk chunk) {
        for (BlockData data : OtherBlockStates.ALL) {
            if (chunk.contains(data)) {
                return true;
            }
        }
        return OtherBlockStates.ALL.isEmpty();
    }

    /** Every state of the counted blocks. Built on first use, when the server is ready for it. */
    private static final class OtherBlockStates {
        static final List<BlockData> ALL = create();

        private static List<BlockData> create() {
            List<BlockData> states = new ArrayList<>();
            try {
                for (String value : new String[]{"true", "false"}) {
                    states.add(Bukkit.createBlockData("minecraft:tnt[unstable=" + value + "]"));
                    for (String face : new String[]{"up", "down", "north", "south", "east", "west"}) {
                        states.add(Bukkit.createBlockData(
                                "minecraft:observer[facing=" + face + ",powered=" + value + "]"));
                        states.add(Bukkit.createBlockData(
                                "minecraft:piston[facing=" + face + ",extended=" + value + "]"));
                        states.add(Bukkit.createBlockData(
                                "minecraft:sticky_piston[facing=" + face + ",extended=" + value + "]"));
                    }
                }
                return states;
            } catch (IllegalArgumentException e) {
                return Collections.emptyList(); // Unknown state: every chunk is read instead.
            }
        }
    }

    // ─── Cache ──────────────────────────────────────────────────────────

    public static void invalidateChunkCache(Chunk chunk) {
        ChunkDataCache.invalidateChunk(chunk);
    }

    public static Map<String, Object> getCacheStatistics() {
        return ChunkDataCache.getCacheStats();
    }

    public static void clearAllCache() {
        ChunkDataCache.clearAll();
        ChunkBlockCounter.clear();
    }

    private static Method findEntitiesLoaded() {
        try {
            return Chunk.class.getMethod("isEntitiesLoaded");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }
}
