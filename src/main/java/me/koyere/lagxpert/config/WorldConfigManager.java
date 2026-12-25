package me.koyere.lagxpert.config;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.utils.ConfigManager;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Settings that differ per world, read from {@code config/worlds/<world>.yml}.
 *
 * Active only with {@code per-world-settings.enabled: true} in config.yml. A key that
 * is absent from a world's file uses the global value.
 */
public class WorldConfigManager {

    /** Folder inside the plugin folder. */
    static final String FOLDER = "config" + File.separator + "worlds";

    private static final String[] EXAMPLES = {"world.yml", "world_nether.yml", "world_the_end.yml"};

    private static final String INACTIVITY = "chunk-management.auto-unload.inactivity-threshold-minutes";
    private static final String PRELOAD = "chunk-management.preload.enabled";
    private static final String MAX_ENTITIES = "entity-cleanup.advanced.max-entities-per-chunk";

    /** Every key that can be overridden. */
    private static final Set<String> SUPPORTED = new HashSet<>(Arrays.asList(
            "limits.mobs-per-chunk", "limits.hoppers-per-chunk", "limits.chests-per-chunk",
            "limits.furnaces-per-chunk", "limits.blast_furnaces-per-chunk", "limits.smokers-per-chunk",
            "limits.barrels-per-chunk", "limits.droppers-per-chunk", "limits.dispensers-per-chunk",
            "limits.shulker_boxes-per-chunk", "limits.tnt-per-chunk", "limits.pistons-per-chunk",
            "limits.observers-per-chunk", MAX_ENTITIES, INACTIVITY, PRELOAD));

    private static volatile boolean enabled;
    /** Lower-case world name to its overrides. Replaced as a whole, never modified. */
    private static volatile Map<String, Map<String, Object>> worlds = Collections.emptyMap();

    private WorldConfigManager() {
    }

    // ─── Loading ────────────────────────────────────────────────────────

    /** Writes the commented example files that are missing. They override nothing. */
    public static void saveDefaultFiles() {
        saveDefaultFiles(LagXpert.getInstance().getDataFolder());
    }

    static void saveDefaultFiles(File dataFolder) {
        File folder = new File(dataFolder, FOLDER);
        for (String name : EXAMPLES) {
            File file = new File(folder, name);
            String text = YamlFiles.bundledText("worlds/" + name);
            if (file.exists() || text == null) {
                continue;
            }
            try {
                YamlFiles.write(file, text);
            } catch (IOException e) {
                YamlFiles.logger().warning("Could not create " + file.getPath() + ": " + e.getMessage());
            }
        }
    }

    public static void initialize() {
        reloadAll();
    }

    public static void reloadAll() {
        enabled = ConfigManager.isPerWorldSettingsEnabled();
        worlds = enabled
                ? loadFolder(new File(LagXpert.getInstance().getDataFolder(), FOLDER))
                : Collections.emptyMap();
    }

    static Map<String, Map<String, Object>> loadFolder(File folder) {
        Map<String, Map<String, Object>> loaded = new HashMap<>();
        YamlFiles.forgetBroken("config/worlds/");
        File[] files = folder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) {
            return loaded;
        }
        for (File file : files) {
            String name = "config/worlds/" + file.getName();
            try {
                Map<String, Object> values = YamlFiles.flatten(YamlFiles.parse(YamlFiles.read(file)));
                values.entrySet().removeIf(entry -> !accept(name, entry.getKey(), entry.getValue()));
                if (!values.isEmpty()) {
                    String world = file.getName().substring(0, file.getName().length() - 4);
                    loaded.put(world.toLowerCase(Locale.ROOT), values);
                }
            } catch (InvalidConfigurationException | IOException e) {
                YamlFiles.reportBroken(name, e);
            }
        }
        return loaded;
    }

    private static boolean accept(String file, String key, Object value) {
        if (!SUPPORTED.contains(key)) {
            YamlFiles.logger().warning(file + ": '" + key + "' cannot be set per world and is ignored.");
            return false;
        }
        boolean valid = key.equals(PRELOAD) ? value instanceof Boolean : value instanceof Number;
        if (!valid) {
            YamlFiles.logger().warning(file + ": '" + key + "' has an invalid value (" + value
                    + "), the global value is used.");
        }
        return valid;
    }

    // ─── Values ─────────────────────────────────────────────────────────

    private static Object override(World world, String key) {
        if (!enabled || world == null) {
            return null;
        }
        Map<String, Object> values = worlds.get(world.getName().toLowerCase(Locale.ROOT));
        return values == null ? null : values.get(key);
    }

    private static int number(World world, String key, int global) {
        Object value = override(world, key);
        return value instanceof Number ? ((Number) value).intValue() : global;
    }

    public static int getMobsPerChunk(World world) {
        return number(world, "limits.mobs-per-chunk", ConfigManager.getMaxMobsPerChunk());
    }

    public static int getHoppersPerChunk(World world) {
        return number(world, "limits.hoppers-per-chunk", ConfigManager.getMaxHoppersPerChunk());
    }

    public static int getChestsPerChunk(World world) {
        return number(world, "limits.chests-per-chunk", ConfigManager.getMaxChestsPerChunk());
    }

    public static int getFurnacesPerChunk(World world) {
        return number(world, "limits.furnaces-per-chunk", ConfigManager.getMaxFurnacesPerChunk());
    }

    public static int getBlastFurnacesPerChunk(World world) {
        return number(world, "limits.blast_furnaces-per-chunk", ConfigManager.getMaxBlastFurnacesPerChunk());
    }

    public static int getSmokersPerChunk(World world) {
        return number(world, "limits.smokers-per-chunk", ConfigManager.getMaxSmokersPerChunk());
    }

    public static int getBarrelsPerChunk(World world) {
        return number(world, "limits.barrels-per-chunk", ConfigManager.getMaxBarrelsPerChunk());
    }

    public static int getDroppersPerChunk(World world) {
        return number(world, "limits.droppers-per-chunk", ConfigManager.getMaxDroppersPerChunk());
    }

    public static int getDispensersPerChunk(World world) {
        return number(world, "limits.dispensers-per-chunk", ConfigManager.getMaxDispensersPerChunk());
    }

    public static int getShulkerBoxesPerChunk(World world) {
        return number(world, "limits.shulker_boxes-per-chunk", ConfigManager.getMaxShulkerBoxesPerChunk());
    }

    public static int getTntPerChunk(World world) {
        return number(world, "limits.tnt-per-chunk", ConfigManager.getMaxTntPerChunk());
    }

    public static int getPistonsPerChunk(World world) {
        return number(world, "limits.pistons-per-chunk", ConfigManager.getMaxPistonsPerChunk());
    }

    public static int getObserversPerChunk(World world) {
        return number(world, "limits.observers-per-chunk", ConfigManager.getMaxObserversPerChunk());
    }

    public static int getMaxEntitiesPerChunk(World world) {
        return number(world, MAX_ENTITIES, ConfigManager.getMaxEntitiesPerChunk());
    }

    /** Minutes without players before a chunk of this world may be unloaded. */
    public static int getChunkInactivityThreshold(World world) {
        return number(world, INACTIVITY, ConfigManager.getChunkInactivityThresholdMinutes());
    }

    public static boolean isChunkPreloadEnabled(World world) {
        Object value = override(world, PRELOAD);
        return value instanceof Boolean ? (Boolean) value : ConfigManager.isChunkPreloadEnabled();
    }

    // ─── Information ────────────────────────────────────────────────────

    public static boolean isPerWorldEnabled() {
        return enabled;
    }

    /** Worlds with at least one active override. */
    public static List<String> getConfiguredWorlds() {
        List<String> names = new ArrayList<>(worlds.keySet());
        Collections.sort(names);
        return names;
    }

    public static Map<String, Object> getStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("per_world_enabled", enabled);
        stats.put("custom_configs", worlds.size());
        stats.put("configured_worlds", getConfiguredWorlds());
        return stats;
    }
}
