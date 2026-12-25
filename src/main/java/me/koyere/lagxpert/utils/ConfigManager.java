package me.koyere.lagxpert.utils;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.WorldConfigManager;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.system.RecentlyBrokenBlocksTracker;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.HashSet;

/**
 * Loads the YAML files into fields that every part of the plugin reads.
 *
 * A file with a syntax error is reported and replaced by its bundled values. The
 * fallbacks in this class equal the bundled files, so both always agree. Limits that
 * can differ per world are resolved by {@link WorldConfigManager}.
 */
public class ConfigManager {

    // Configuration file names
    private static final String MOBS_YML = "mobs.yml";
    private static final String STORAGE_YML = "storage.yml";
    private static final String ALERTS_YML = "alerts.yml";
    private static final String TASK_YML = "task.yml";
    private static final String MESSAGES_YML = "messages.yml";
    private static final String ITEMCLEANER_YML = "itemcleaner.yml";
    private static final String ENTITYCLEANUP_YML = "entitycleanup.yml";
    private static final String MONITORING_YML = "monitoring.yml";
    private static final String CHUNKS_YML = "chunks.yml";
    private static final String CONFIG_YML = "config.yml"; // Main configuration

    // === STORAGE LIMITS (from storage.yml) ===
    private static int maxHoppersPerChunk;
    private static int maxChestsPerChunk;
    private static int maxFurnacesPerChunk;
    private static int maxBlastFurnacesPerChunk;
    private static int maxSmokersPerChunk;
    private static int maxBarrelsPerChunk;
    private static int maxDroppersPerChunk;
    private static int maxDispensersPerChunk;
    private static int maxShulkerBoxesPerChunk;
    private static int maxTntPerChunk;
    private static int maxPistonsPerChunk;
    private static int maxObserversPerChunk;

    // === MOB LIMIT (from mobs.yml) ===
    private static int maxMobsPerChunk;

    // === REDSTONE CONTROL (settings from redstone.yml, module toggle from config.yml) ===
    private static boolean redstoneControlModuleEnabled;

    // === MODULE TOGGLES (all master toggles from config.yml) ===
    private static boolean alertsModuleEnabled; // Overall alerts system toggle
    private static boolean mobsModuleEnabled;
    private static boolean storageModuleEnabled;
    private static boolean autoChunkScanModuleEnabled;
    private static boolean itemCleanerModuleEnabled;
    private static boolean entityCleanupModuleEnabled;
    private static boolean monitoringModuleEnabled;
    private static boolean chunkManagementModuleEnabled;

    // === FINE-GRAINED ALERT TOGGLES (from alerts.yml) ===
    private static boolean alertOnMobsLimitReached;
    private static boolean alertOnHoppersLimitReached;
    private static boolean alertOnChestsLimitReached;
    private static boolean alertOnFurnacesLimitReached;
    private static boolean alertOnBlastFurnacesLimitReached;
    private static boolean alertOnSmokersLimitReached;
    private static boolean alertOnBarrelsLimitReached;
    private static boolean alertOnDroppersLimitReached;
    private static boolean alertOnDispensersLimitReached;
    private static boolean alertOnShulkerBoxesLimitReached;
    private static boolean alertOnTntLimitReached;
    private static boolean alertOnPistonsLimitReached;
    private static boolean alertOnObserversLimitReached;
    private static boolean alertOnRedstoneActivity;

    private static boolean warnOnMobsNearLimit;
    private static boolean warnOnHoppersNearLimit;
    private static boolean warnOnChestsNearLimit;
    private static boolean warnOnFurnacesNearLimit;
    private static boolean warnOnBlastFurnacesNearLimit;
    private static boolean warnOnSmokersNearLimit;
    private static boolean warnOnBarrelsNearLimit;
    private static boolean warnOnDroppersNearLimit;
    private static boolean warnOnDispensersNearLimit;
    private static boolean warnOnShulkerBoxesNearLimit;
    private static boolean warnOnTntNearLimit;
    private static boolean warnOnPistonsNearLimit;
    private static boolean warnOnObserversNearLimit;

    private static boolean autoScanSendOverloadSummary;
    private static boolean autoScanTriggerIndividualNearLimitWarnings;

    // === ALERT COOLDOWN (from alerts.yml) ===
    private static int alertCooldownDefaultSeconds;

    // === TASK CONFIG (from task.yml for AutoChunkScanTask) ===
    private static int scanIntervalTicks;

    // === ITEM CLEANER CONFIG (settings from itemcleaner.yml, module toggle from config.yml) ===
    private static int itemCleanerIntervalTicks;
    private static long itemCleanerInitialDelayTicks;
    private static boolean itemCleanerWarningEnabled;
    private static int itemCleanerWarningTimeSeconds;
    private static String itemCleanerWarningMessage;
    private static String itemCleanerCleanedMessage;
    private static List<String> itemCleanerEnabledWorlds;
    private static List<String> itemCleanerExcludedItems;
    private static int itemCleanerMinItems;
    private static int itemCleanerMinAgeSeconds;
    private static boolean protectDeathDrops;
    private static boolean protectValuableItems;

    // === ITEM CLEANER BROKEN BLOCK TRACKING ===
    private static boolean brokenBlockTrackingEnabled;
    private static long brokenBlockDefaultGracePeriodMs;
    private static final Map<Material, Long> brokenBlockCustomGracePeriods = new HashMap<>();

    // === ABYSS SYSTEM CONFIG (settings from itemcleaner.yml) ===
    private static boolean abyssEnabled;
    private static int abyssRetentionSeconds;
    private static int abyssMaxItemsPerPlayer;
    private static String abyssRecoverMessage;
    private static String abyssEmptyMessage;
    private static String abyssInventoryFullMessage;
    private static String abyssSavedMessage;
    private static boolean abyssSameWorldOnly;

    // === ENTITY CLEANUP CONFIG (settings from entitycleanup.yml, module toggle from config.yml) ===
    private static int entityCleanupIntervalTicks;
    private static long entityCleanupInitialDelayTicks;
    private static List<String> entityCleanupEnabledWorlds;
    private static boolean cleanupInvalidEntities;
    private static boolean cleanupDuplicateEntities;
    private static boolean cleanupOutOfBoundsEntities;
    private static boolean cleanupEmptyItemFrames;
    private static boolean cleanupEmptyArmorStands;
    private static int maxEntitiesPerChunk;
    private static double duplicateDetectionRadius;
    private static boolean skipNamedEntities;
    private static boolean skipTamedAnimals;
    private static boolean skipLeashedEntities;
    private static List<String> protectedEntityTypes;
    private static List<String> blacklistedWorlds;

    // === SMART MOB MANAGER CONFIG ===
    private static boolean autoMobRemovalEnabled;
    private static int mobScanIntervalTicks;
    private static boolean protectNamedMobs;
    private static boolean protectTamedMobs;
    private static boolean protectLeashedMobs;
    private static boolean protectEquippedMobs;
    private static List<String> protectedMobTypes;
    private static List<String> mobManagementEnabledWorlds;
    private static boolean notifyMobRemoval;
    private static String mobRemovalNotificationMessage;
    private static String mobRemovalNotificationPermission = "";
    private static int mobRemovalsPerTick = 10;
    private static int mobChunkCooldownSeconds = 30;
    private static boolean protectPluginMobs = true;
    private static boolean removeFarmAnimals;
    private static Set<String> exemptSpawnReasons = new HashSet<>();

    /**
     * Spawns the mob limit must not cancel by default: the ones a player or plugin
     * asked for, and conversions, where the old mob is already gone and cancelling
     * the new one would delete it.
     */
    private static final List<String> DEFAULT_EXEMPT_SPAWN_REASONS = java.util.Arrays.asList(
            "CUSTOM", "COMMAND", "DEFAULT", "SPAWNER_EGG", "DISPENSE_EGG", "BUCKET",
            "BUILD_WITHER", "BUILD_IRONGOLEM", "BUILD_SNOWMAN", "BUILD_COPPERGOLEM", "REHYDRATION",
            "CURED", "INFECTION", "DROWNED", "FROZEN", "PIGLIN_ZOMBIFIED", "LIGHTNING",
            "SHEARED", "METAMORPHOSIS", "EXPLOSION", "SHOULDER_ENTITY", "BEEHIVE", "TRIAL_SPAWNER");

    private static String entityCleanupCompleteMessage;
    private static boolean broadcastEntityCleanupCompletion;
    private static int entityCleanupBroadcastThreshold;
    private static int maxEntitiesPerCycle;
    private static boolean detailedLogging;
    private static boolean logStatistics;
    private static boolean includeLocations;

    // === MONITORING CONFIG (settings from monitoring.yml, module toggle from config.yml) ===
    private static boolean tpsMonitoringEnabled;
    private static int tpsUpdateIntervalTicks;
    private static int tpsShortTermWindow;
    private static int tpsMediumTermWindow;
    private static int tpsLongTermWindow;
    private static double tpsCriticalThreshold;
    private static double tpsWarningThreshold;
    private static double tpsGoodThreshold;
    private static boolean tpsHistoryEnabled;
    private static int tpsMaxRecords;
    private static int tpsSnapshotIntervalSeconds;
    private static boolean memoryMonitoringEnabled;
    private static double memoryCriticalThreshold;
    private static double memoryWarningThreshold;
    private static double memoryGoodThreshold;
    private static int memoryUpdateIntervalSeconds;
    private static boolean chunkMonitoringEnabled;
    private static int maxLoadedChunksWarning;
    private static boolean chunkLoadingRateMonitoring;
    private static int chunkLoadingRateThreshold;
    private static boolean lagDetectionEnabled;
    private static double lagDetectionThreshold;
    private static int consecutiveLagSpikesThreshold;
    private static int maxTrackedLagSpikes;
    private static boolean autoAnalyzeLagSpikes;
    private static int lagSpikeAutoMuteAfter;
    private static boolean monitoringAlertsEnabled;
    private static boolean alertsToConsole;
    private static boolean alertsToPlayers;
    private static String playerAlertPermission;
    private static int tpsAlertCooldown;
    private static int memoryAlertCooldown;
    private static int lagSpikeAlertCooldown;
    private static boolean dailyReportsEnabled;
    private static String dailyReportTime;

    // === CHUNK MANAGEMENT CONFIG (settings from chunks.yml, module toggle from config.yml) ===
    private static boolean autoUnloadEnabled;
    private static int inactivityThresholdMinutes;
    private static int playerActivityRadius;
    private static int maxUnloadsPerCycle;
    private static int unloadCycleIntervalTicks;
    private static boolean preloadEnabled;
    private static int preloadRadius;
    private static int maxPreloadsPerCycle;
    private static int preloadCycleIntervalTicks;
    private static double minMovementSpeed;
    private static boolean perWorldSettingsEnabled;

    // === GENERAL OPTIONS (from config.yml) ===
    private static boolean debugEnabled;
    private static boolean cacheEnabled = true;
    private static int cacheMaxEntries = 1000;
    private static int cacheExpirySeconds = 30;

    private static FileConfiguration loadConfigurationFile(File pluginFolder, String fileName) {
        File configFile = new File(pluginFolder, fileName);

        if (!configFile.exists()) {
            LagXpert.getInstance().getLogger().warning("Configuration file not found: " + fileName);
            return new YamlConfiguration(); // Return empty config to prevent null pointer exceptions
        }

        // A file with a syntax error is reported once and replaced by the bundled values.
        return YamlFiles.load(fileName);
    }

    public static void loadAll() {
        File pluginFolder = LagXpert.getInstance().getDataFolder();
        YamlFiles.checkAll();

        FileConfiguration mainConfig = loadConfigurationFile(pluginFolder, CONFIG_YML);
        FileConfiguration mobsConfig = loadConfigurationFile(pluginFolder, MOBS_YML);
        FileConfiguration storageConfig = loadConfigurationFile(pluginFolder, STORAGE_YML);
        FileConfiguration alertsConfig = loadConfigurationFile(pluginFolder, ALERTS_YML);
        FileConfiguration taskConfig = loadConfigurationFile(pluginFolder, TASK_YML);
        FileConfiguration itemCleanerConfig = loadConfigurationFile(pluginFolder, ITEMCLEANER_YML);
        FileConfiguration entityCleanupConfig = loadConfigurationFile(pluginFolder, ENTITYCLEANUP_YML);
        FileConfiguration monitoringConfig = loadConfigurationFile(pluginFolder, MONITORING_YML);
        FileConfiguration chunksConfig = loadConfigurationFile(pluginFolder, CHUNKS_YML);
        FileConfiguration messagesFileConfig = loadConfigurationFile(pluginFolder, MESSAGES_YML);

        MessageManager.initialize(messagesFileConfig);

        // === MODULE TOGGLES (from config.yml) ===
        mobsModuleEnabled = mainConfig.getBoolean("modules.mobs", true);
        storageModuleEnabled = mainConfig.getBoolean("modules.storage", true);
        redstoneControlModuleEnabled = mainConfig.getBoolean("modules.redstone", true);
        alertsModuleEnabled = mainConfig.getBoolean("modules.alerts", true);
        autoChunkScanModuleEnabled = mainConfig.getBoolean("modules.auto-chunk-scan", true);
        itemCleanerModuleEnabled = mainConfig.getBoolean("modules.item-cleaner", true);
        entityCleanupModuleEnabled = mainConfig.getBoolean("modules.entity-cleanup", true);
        monitoringModuleEnabled = mainConfig.getBoolean("modules.monitoring", true);
        chunkManagementModuleEnabled = mainConfig.getBoolean("modules.chunk-management", true);

        // === FINE-GRAINED ALERT TOGGLES (from alerts.yml) ===
        alertOnMobsLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.mobs", true);
        alertOnHoppersLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.hoppers", true);
        alertOnChestsLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.chests", true);
        alertOnFurnacesLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.furnaces", true);
        alertOnBlastFurnacesLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.blast_furnaces", true);
        alertOnSmokersLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.smokers", true);
        alertOnBarrelsLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.barrels", true);
        alertOnDroppersLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.droppers", true);
        alertOnDispensersLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.dispensers", true);
        alertOnShulkerBoxesLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.shulker_boxes", true);
        alertOnTntLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.tnt", true);
        alertOnPistonsLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.pistons", true);
        alertOnObserversLimitReached = alertsConfig.getBoolean("show-limit-reached-alerts.observers", true);
        alertOnRedstoneActivity = alertsConfig.getBoolean("show-limit-reached-alerts.redstone", true);

        warnOnMobsNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.mobs", true);
        warnOnHoppersNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.hoppers", true);
        warnOnChestsNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.chests", true);
        warnOnFurnacesNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.furnaces", true);
        warnOnBlastFurnacesNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.blast_furnaces", true);
        warnOnSmokersNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.smokers", true);
        warnOnBarrelsNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.barrels", true);
        warnOnDroppersNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.droppers", true);
        warnOnDispensersNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.dispensers", true);
        warnOnShulkerBoxesNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.shulker_boxes", true);
        warnOnTntNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.tnt", true);
        warnOnPistonsNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.pistons", true);
        warnOnObserversNearLimit = alertsConfig.getBoolean("show-near-limit-warnings.observers", true);

        autoScanSendOverloadSummary = alertsConfig.getBoolean("auto-chunk-scan-alerts.send-overload-summary", true);
        autoScanTriggerIndividualNearLimitWarnings = alertsConfig.getBoolean("auto-chunk-scan-alerts.trigger-individual-near-limit-warnings", true);

        // === ALERT COOLDOWN (from alerts.yml) ===
        alertCooldownDefaultSeconds = alertsConfig.getInt("alert-cooldown.default-seconds", 15);

        // === MOB LIMIT (from mobs.yml) ===
        maxMobsPerChunk = mobsConfig.getInt("limits.mobs-per-chunk", 40);

        // === STORAGE LIMITS (from storage.yml) ===
        maxHoppersPerChunk = storageConfig.getInt("limits.hoppers-per-chunk", 48);
        maxChestsPerChunk = storageConfig.getInt("limits.chests-per-chunk", 128);
        maxFurnacesPerChunk = storageConfig.getInt("limits.furnaces-per-chunk", 64);
        maxBlastFurnacesPerChunk = storageConfig.getInt("limits.blast_furnaces-per-chunk", 32);
        maxSmokersPerChunk = storageConfig.getInt("limits.smokers-per-chunk", 32);
        maxBarrelsPerChunk = storageConfig.getInt("limits.barrels-per-chunk", 128);
        maxDroppersPerChunk = storageConfig.getInt("limits.droppers-per-chunk", 48);
        maxDispensersPerChunk = storageConfig.getInt("limits.dispensers-per-chunk", 48);
        maxShulkerBoxesPerChunk = storageConfig.getInt("limits.shulker_boxes-per-chunk", 64);
        maxTntPerChunk = storageConfig.getInt("limits.tnt-per-chunk", 64);
        maxPistonsPerChunk = storageConfig.getInt("limits.pistons-per-chunk", 96);
        maxObserversPerChunk = storageConfig.getInt("limits.observers-per-chunk", 96);


        // === TASK CONFIG (AutoChunkScanTask, settings from task.yml) ===
        scanIntervalTicks = taskConfig.getInt("task.scan-interval-ticks", 600);

        // === ITEM CLEANER CONFIG (settings from itemcleaner.yml) ===
        itemCleanerIntervalTicks = itemCleanerConfig.getInt("item-cleaner.interval-ticks", 6000);
        itemCleanerInitialDelayTicks = itemCleanerConfig.getLong("item-cleaner.initial-delay-ticks", 6000L);
        itemCleanerWarningEnabled = itemCleanerConfig.getBoolean("item-cleaner.warning.enabled", true);
        itemCleanerWarningTimeSeconds = itemCleanerConfig.getInt("item-cleaner.warning.time-seconds", 10);
        itemCleanerWarningMessage = itemCleanerConfig.getString("item-cleaner.messages.warning", "&e[LagXpert] &7Ground items will be cleared in &c{seconds}&7 seconds!");
        itemCleanerCleanedMessage = itemCleanerConfig.getString("item-cleaner.messages.cleaned", "&a[LagXpert] &fCleared &e{count}&f ground item(s).");

        // FIXED: Proper loading of enabled worlds list
        itemCleanerEnabledWorlds = itemCleanerConfig.getStringList("item-cleaner.enabled-worlds");
        if (itemCleanerEnabledWorlds == null || itemCleanerEnabledWorlds.isEmpty()) {
            // Falls back to every world rather than the three vanilla names. Naming
            // them meant the cleaner silently skipped every custom world, and the
            // warning message never reached players standing in one.
            itemCleanerEnabledWorlds = new ArrayList<>();
            itemCleanerEnabledWorlds.add("all");
        }

        // FIXED: Proper loading of excluded items list
        itemCleanerExcludedItems = itemCleanerConfig.getStringList("item-cleaner.excluded-items");
        if (itemCleanerExcludedItems == null) {
            itemCleanerExcludedItems = new ArrayList<>();
        }
        for (String name : itemCleanerExcludedItems) {
            if (Material.getMaterial(name.toUpperCase(java.util.Locale.ROOT)) == null) {
                LagXpert.getInstance().getLogger().warning("itemcleaner.yml: '" + name
                        + "' in excluded-items is not an item of this Minecraft version, so it protects nothing.");
            }
        }
        itemCleanerMinItems = itemCleanerConfig.getInt("item-cleaner.min-items", 20);
        itemCleanerMinAgeSeconds = itemCleanerConfig.getInt("item-cleaner.min-age-seconds", 30);
        protectDeathDrops = itemCleanerConfig.getBoolean("item-cleaner.protect-death-drops", true);
        protectValuableItems = itemCleanerConfig.getBoolean("item-cleaner.protect-valuable-items", true);

        // === ITEM CLEANER BROKEN BLOCK TRACKING ===
        ConfigurationSection brokenBlockSection = itemCleanerConfig.getConfigurationSection("item-cleaner.broken-block-tracking");
        brokenBlockCustomGracePeriods.clear();
        if (brokenBlockSection != null) {
            brokenBlockTrackingEnabled = brokenBlockSection.getBoolean("enabled", true);
            int defaultGraceSeconds = brokenBlockSection.getInt("default-grace-period-seconds", 180);
            if (defaultGraceSeconds < 0) {
                LagXpert.getInstance().getLogger().warning("Broken block tracking grace period must be positive. Using 0 seconds.");
                defaultGraceSeconds = 0;
            }
            brokenBlockDefaultGracePeriodMs = defaultGraceSeconds * 1000L;

            ConfigurationSection customGraceSection = brokenBlockSection.getConfigurationSection("custom-grace-periods");
            if (customGraceSection != null) {
                for (String key : customGraceSection.getKeys(false)) {
                    String upperKey = key.toUpperCase();
                    try {
                        Material material = Material.valueOf(upperKey);
                        long seconds = customGraceSection.getLong(key);
                        if (seconds < 0) {
                            LagXpert.getInstance().getLogger().warning("Invalid grace period for material " + upperKey + ". Skipping.");
                            continue;
                        }
                        brokenBlockCustomGracePeriods.put(material, seconds * 1000L);
                    } catch (IllegalArgumentException ex) {
                        LagXpert.getInstance().getLogger().warning("Unknown material in broken block tracking: " + upperKey);
                    }
                }
            }
        } else {
            brokenBlockTrackingEnabled = true;
            brokenBlockDefaultGracePeriodMs = 180_000L;
        }

        // === ABYSS SYSTEM CONFIG (settings from itemcleaner.yml) ===
        abyssEnabled = itemCleanerModuleEnabled && itemCleanerConfig.getBoolean("abyss.enabled", true);
        abyssRetentionSeconds = itemCleanerConfig.getInt("abyss.retention-seconds", 300);
        abyssMaxItemsPerPlayer = itemCleanerConfig.getInt("abyss.max-items-per-player", 30);
        abyssRecoverMessage = itemCleanerConfig.getString("abyss.messages.recover", "&aYou recovered &f{count} &aitem(s) from the abyss.");
        abyssEmptyMessage = itemCleanerConfig.getString("abyss.messages.empty", "&7You have no items to recover from the abyss.");
        abyssInventoryFullMessage = itemCleanerConfig.getString("abyss.messages.inventory-full", "&cYour inventory is full. &f{count} &citem(s) are still in the abyss: make room and use /abyss again.");
        abyssSavedMessage = itemCleanerConfig.getString("abyss.messages.saved", "&7{count} of your items were cleared. Use &e/abyss &7within {time} to get them back.");
        abyssSameWorldOnly = itemCleanerConfig.getBoolean("abyss.same-world-only", false);

        // === ENTITY CLEANUP CONFIG (settings from entitycleanup.yml) ===
        entityCleanupIntervalTicks = entityCleanupConfig.getInt("entity-cleanup.interval-ticks", 6000);
        entityCleanupInitialDelayTicks = entityCleanupConfig.getLong("entity-cleanup.initial-delay-ticks", 6000L);

        // FIXED: Proper loading of enabled worlds list for entity cleanup
        entityCleanupEnabledWorlds = entityCleanupConfig.getStringList("entity-cleanup.enabled-worlds");
        if (entityCleanupEnabledWorlds == null || entityCleanupEnabledWorlds.isEmpty()) {
            // Falls back to every world rather than the three vanilla names, which
            // silently excluded every custom world on the server.
            entityCleanupEnabledWorlds = new ArrayList<>();
            entityCleanupEnabledWorlds.add("all");
        }

        cleanupInvalidEntities = entityCleanupConfig.getBoolean("entity-cleanup.cleanup-targets.invalid-entities", true);
        cleanupDuplicateEntities = entityCleanupConfig.getBoolean("entity-cleanup.cleanup-targets.duplicate-entities", false);
        cleanupOutOfBoundsEntities = entityCleanupConfig.getBoolean("entity-cleanup.cleanup-targets.out-of-bounds-entities", true);
        cleanupEmptyItemFrames = entityCleanupConfig.getBoolean("entity-cleanup.cleanup-targets.empty-item-frames", false);
        cleanupEmptyArmorStands = entityCleanupConfig.getBoolean("entity-cleanup.cleanup-targets.empty-armor-stands", false);

        maxEntitiesPerChunk = entityCleanupConfig.getInt("entity-cleanup.advanced.max-entities-per-chunk", 200);
        duplicateDetectionRadius = entityCleanupConfig.getDouble("entity-cleanup.advanced.duplicate-detection-radius", 1.0);
        skipNamedEntities = entityCleanupConfig.getBoolean("entity-cleanup.advanced.skip-named-entities", true);
        skipTamedAnimals = entityCleanupConfig.getBoolean("entity-cleanup.advanced.skip-tamed-animals", true);
        skipLeashedEntities = entityCleanupConfig.getBoolean("entity-cleanup.advanced.skip-leashed-entities", true);

        // FIXED: Proper loading of protected entity types list
        protectedEntityTypes = entityCleanupConfig.getStringList("entity-cleanup.exclusions.protected-entity-types");
        if (protectedEntityTypes == null) {
            protectedEntityTypes = new ArrayList<>();
        }
        // Add default protected entities if list is empty
        if (protectedEntityTypes.isEmpty()) {
            protectedEntityTypes.add("VILLAGER");
            protectedEntityTypes.add("IRON_GOLEM");
            protectedEntityTypes.add("ENDER_DRAGON");
            protectedEntityTypes.add("WITHER");
            protectedEntityTypes.add("PLAYER");
        }

        // FIXED: Proper loading of blacklisted worlds list
        blacklistedWorlds = entityCleanupConfig.getStringList("entity-cleanup.exclusions.blacklisted-worlds");
        if (blacklistedWorlds == null) {
            blacklistedWorlds = new ArrayList<>();
        }

        entityCleanupCompleteMessage = entityCleanupConfig.getString("entity-cleanup.messages.cleanup-complete", "&a[LagXpert] Entity cleanup completed. Removed &e{count}&a problematic entities.");
        broadcastEntityCleanupCompletion = entityCleanupConfig.getBoolean("entity-cleanup.messages.broadcast-completion", false);
        entityCleanupBroadcastThreshold = entityCleanupConfig.getInt("entity-cleanup.messages.broadcast-threshold", 10);

        maxEntitiesPerCycle = entityCleanupConfig.getInt("performance.max-entities-per-cycle", 5000);

        detailedLogging = entityCleanupConfig.getBoolean("debug.detailed-logging", false);
        logStatistics = entityCleanupConfig.getBoolean("debug.log-statistics", true);
        includeLocations = entityCleanupConfig.getBoolean("debug.include-locations", false);

        // === MONITORING CONFIG (settings from monitoring.yml) ===
        tpsMonitoringEnabled = monitoringConfig.getBoolean("monitoring.tps.enabled", true);
        tpsUpdateIntervalTicks = monitoringConfig.getInt("monitoring.tps.update-interval-ticks", 20);
        tpsShortTermWindow = monitoringConfig.getInt("monitoring.tps.calculation-windows.short-term", 60);
        tpsMediumTermWindow = monitoringConfig.getInt("monitoring.tps.calculation-windows.medium-term", 300);
        tpsLongTermWindow = monitoringConfig.getInt("monitoring.tps.calculation-windows.long-term", 900);
        tpsCriticalThreshold = monitoringConfig.getDouble("monitoring.tps.alert-thresholds.critical", 15.0);
        tpsWarningThreshold = monitoringConfig.getDouble("monitoring.tps.alert-thresholds.warning", 18.0);
        tpsGoodThreshold = monitoringConfig.getDouble("monitoring.tps.alert-thresholds.good", 19.5);
        tpsHistoryEnabled = monitoringConfig.getBoolean("monitoring.tps.history.enabled", true);
        tpsMaxRecords = monitoringConfig.getInt("monitoring.tps.history.max-records", 2880);
        tpsSnapshotIntervalSeconds = monitoringConfig.getInt("monitoring.tps.history.snapshot-interval-seconds", 30);

        memoryMonitoringEnabled = monitoringConfig.getBoolean("monitoring.memory.enabled", true);
        memoryCriticalThreshold = monitoringConfig.getDouble("monitoring.memory.alert-thresholds.critical", 95.0);
        memoryWarningThreshold = monitoringConfig.getDouble("monitoring.memory.alert-thresholds.warning", 85.0);
        memoryGoodThreshold = monitoringConfig.getDouble("monitoring.memory.alert-thresholds.good", 75.0);
        memoryUpdateIntervalSeconds = monitoringConfig.getInt("monitoring.memory.update-interval-seconds", 10);

        chunkMonitoringEnabled = monitoringConfig.getBoolean("monitoring.chunks.enabled", true);
        maxLoadedChunksWarning = monitoringConfig.getInt("monitoring.chunks.max-loaded-chunks-warning", 10000);
        chunkLoadingRateMonitoring = monitoringConfig.getBoolean("monitoring.chunks.loading-rate-monitoring", true);
        chunkLoadingRateThreshold = monitoringConfig.getInt("monitoring.chunks.max-loads-per-minute", 8000);

        lagDetectionEnabled = monitoringConfig.getBoolean("monitoring.lag-detection.enabled", true);
        lagDetectionThreshold = monitoringConfig.getDouble("monitoring.lag-detection.tick-threshold-ms", 150.0);
        consecutiveLagSpikesThreshold = monitoringConfig.getInt("monitoring.lag-detection.consecutive-spikes-threshold", 3);
        maxTrackedLagSpikes = monitoringConfig.getInt("monitoring.lag-detection.max-tracked-spikes", 100);
        autoAnalyzeLagSpikes = monitoringConfig.getBoolean("monitoring.lag-detection.auto-analyze", true);
        lagSpikeAutoMuteAfter = monitoringConfig.getInt("monitoring.lag-detection.auto-mute-after-alerts", 5);

        monitoringAlertsEnabled = monitoringConfig.getBoolean("alerts.enabled", true);
        alertsToConsole = monitoringConfig.getBoolean("alerts.delivery.console", true);
        alertsToPlayers = monitoringConfig.getBoolean("alerts.delivery.players", true);
        playerAlertPermission = monitoringConfig.getString("alerts.delivery.player-permission", "lagxpert.monitoring.alerts");
        tpsAlertCooldown = monitoringConfig.getInt("alerts.cooldown.tps-alerts", 60);
        memoryAlertCooldown = monitoringConfig.getInt("alerts.cooldown.memory-alerts", 120);
        lagSpikeAlertCooldown = monitoringConfig.getInt("alerts.cooldown.lag-spike-alerts", 60);

        dailyReportsEnabled = monitoringConfig.getBoolean("analytics.reports.daily-reports", true);
        dailyReportTime = monitoringConfig.getString("analytics.reports.daily-report-time", "06:00");

        // === CHUNK MANAGEMENT CONFIG (settings from chunks.yml) ===
        autoUnloadEnabled = chunksConfig.getBoolean("chunk-management.auto-unload.enabled", true);
        inactivityThresholdMinutes = chunksConfig.getInt("chunk-management.auto-unload.inactivity-threshold-minutes", 15);
        playerActivityRadius = chunksConfig.getInt("chunk-management.auto-unload.player-activity-radius", 8);
        maxUnloadsPerCycle = chunksConfig.getInt("chunk-management.auto-unload.max-unloads-per-cycle", 100);
        unloadCycleIntervalTicks = chunksConfig.getInt("chunk-management.auto-unload.unload-cycle-interval-ticks", 1200);

        preloadEnabled = chunksConfig.getBoolean("chunk-management.preload.enabled", false);
        preloadRadius = chunksConfig.getInt("chunk-management.preload.preload-radius", 4);
        maxPreloadsPerCycle = chunksConfig.getInt("chunk-management.preload.max-preloads-per-cycle", 24);
        preloadCycleIntervalTicks = chunksConfig.getInt("chunk-management.preload.preload-cycle-interval-ticks", 40);
        minMovementSpeed = chunksConfig.getDouble("chunk-management.preload.min-movement-speed", 12.0);

        RecentlyBrokenBlocksTracker.configure(
                brokenBlockTrackingEnabled,
                brokenBlockDefaultGracePeriodMs,
                brokenBlockCustomGracePeriods
        );

        perWorldSettingsEnabled = mainConfig.getBoolean("per-world-settings.enabled", false);

        // === GENERAL OPTIONS (from config.yml) ===
        debugEnabled = mainConfig.getBoolean("debug", false);
        cacheEnabled = mainConfig.getBoolean("performance.cache.enabled", true);
        cacheMaxEntries = Math.max(10, mainConfig.getInt("performance.cache.max-entries", 1000));
        cacheExpirySeconds = Math.max(1, mainConfig.getInt("performance.cache.expiry-seconds", 30));

        // === SURPLUS MOB REMOVAL (from config.yml and mobs.yml) ===
        autoMobRemovalEnabled = mainConfig.getBoolean("modules.auto-mob-removal", true)
                && mobsConfig.getBoolean("smart-management.enabled", true);
        mobScanIntervalTicks = Math.max(20, mobsConfig.getInt("smart-management.scan-interval-ticks", 200));
        mobRemovalsPerTick = Math.max(1, mobsConfig.getInt("smart-management.max-mobs-per-tick-removal", 10));
        mobChunkCooldownSeconds = Math.max(0, mobsConfig.getInt("smart-management.chunk-processing-cooldown-seconds", 30));
        protectPluginMobs = mobsConfig.getBoolean("smart-management.protection.plugin-entities", true);
        removeFarmAnimals = mobsConfig.getBoolean("smart-management.remove-farm-animals", false);
        mobRemovalNotificationPermission = mobsConfig.getString(
                "smart-management.notifications.permission", "lagxpert.notifications.mob-removal");
        exemptSpawnReasons = new HashSet<>();
        for (String reason : mobsConfig.isList("limits.exempt-spawn-reasons")
                ? mobsConfig.getStringList("limits.exempt-spawn-reasons") : DEFAULT_EXEMPT_SPAWN_REASONS) {
            exemptSpawnReasons.add(reason.trim().toUpperCase(java.util.Locale.ROOT));
        }
        protectNamedMobs = mobsConfig.getBoolean("smart-management.protection.named-mobs", true);
        protectTamedMobs = mobsConfig.getBoolean("smart-management.protection.tamed-animals", true);
        protectLeashedMobs = mobsConfig.getBoolean("smart-management.protection.leashed-entities", true);
        protectEquippedMobs = mobsConfig.getBoolean("smart-management.protection.equipped-mobs", true);
        protectedMobTypes = mobsConfig.getStringList("smart-management.protected-types");
        if (protectedMobTypes.isEmpty()) {
            protectedMobTypes = java.util.Arrays.asList("WITHER", "ENDER_DRAGON", "VILLAGER", "IRON_GOLEM");
        }
        mobManagementEnabledWorlds = mobsConfig.getStringList("smart-management.enabled-worlds");
        if (mobManagementEnabledWorlds.isEmpty()) {
            mobManagementEnabledWorlds = java.util.Arrays.asList("all");
        }
        notifyMobRemoval = mobsConfig.getBoolean("smart-management.notifications.enabled", true);
        mobRemovalNotificationMessage = mobsConfig.getString("smart-management.notifications.message", "&e[LagXpert] &7Removed &c{removed} &7excess mobs from this chunk. &8({original} → {remaining}, limit: {limit})");

        // === INITIALIZE PER-WORLD CONFIGURATION SYSTEM ===
        WorldConfigManager.initialize();

        reportWorldCoverage();

        // Validate critical configurations
        validateConfigurations();
    }

    /**
     * Validates critical configuration values and logs warnings for invalid settings.
     * ADDED: Configuration validation to prevent runtime issues.
     */
    private static void validateConfigurations() {
        // Validate item cleaner settings
        if (itemCleanerWarningTimeSeconds < 0) {
            LagXpert.getInstance().getLogger().warning("Invalid item cleaner warning time (negative), using default: 10 seconds");
            itemCleanerWarningTimeSeconds = 10;
        }

        if (itemCleanerIntervalTicks < 200) {
            LagXpert.getInstance().getLogger().warning("Item cleaner interval too low (< 10 seconds), using minimum: 200 ticks");
            itemCleanerIntervalTicks = 200;
        }

        // Validate entity cleanup settings
        if (entityCleanupIntervalTicks < 600) {
            LagXpert.getInstance().getLogger().warning("Entity cleanup interval too low (< 30 seconds), using minimum: 600 ticks");
            entityCleanupIntervalTicks = 600;
        }

        if (duplicateDetectionRadius < 0.1 || duplicateDetectionRadius > 10.0) {
            LagXpert.getInstance().getLogger().warning("Invalid duplicate detection radius, using default: 1.0");
            duplicateDetectionRadius = 1.0;
        }

        // Validate abyss settings
        if (abyssRetentionSeconds < 30) {
            LagXpert.getInstance().getLogger().warning("Abyss retention time too low (< 30 seconds), using minimum: 30 seconds");
            abyssRetentionSeconds = 30;
        }

        if (abyssMaxItemsPerPlayer < 1) {
            LagXpert.getInstance().getLogger().warning("Invalid abyss max items per player, using default: 30");
            abyssMaxItemsPerPlayer = 30;
        }

        // Log loaded configurations if debug is enabled
        if (debugEnabled) {
            LagXpert.getInstance().getLogger().info("Configuration validation completed:");
            LagXpert.getInstance().getLogger().info("  - Item Cleaner Module: " + (itemCleanerModuleEnabled ? "Enabled" : "Disabled"));
            LagXpert.getInstance().getLogger().info("  - Entity Cleanup Module: " + (entityCleanupModuleEnabled ? "Enabled" : "Disabled"));
            LagXpert.getInstance().getLogger().info("  - Abyss System: " + (abyssEnabled ? "Enabled" : "Disabled"));
            LagXpert.getInstance().getLogger().info("  - Excluded Items: " + itemCleanerExcludedItems.size());
            LagXpert.getInstance().getLogger().info("  - Protected Entity Types: " + protectedEntityTypes.size());
        }
    }

    /**
     * Logs which worlds the world-scoped cleanup modules actually cover.
     *
     * A per-module {@code enabled-worlds} list that omits a world makes that module
     * completely silent there: nothing is cleaned and no message is delivered to
     * players standing in it. That silence is indistinguishable from a bug, and it
     * is what made a translated item-cleaner warning appear not to work at all.
     *
     * Two problems are reported:
     * <ul>
     *   <li>a configured world that does not exist, which is almost always a typo</li>
     *   <li>an existing world that no list covers, which is usually an oversight</li>
     * </ul>
     */
    private static void reportWorldCoverage() {
        try {
            List<String> serverWorlds = new ArrayList<>();
            for (World world : org.bukkit.Bukkit.getWorlds()) {
                serverWorlds.add(world.getName());
            }
            if (serverWorlds.isEmpty()) {
                return; // Called before worlds are loaded; nothing to verify yet.
            }

            checkWorldList("item-cleaner", itemCleanerEnabledWorlds, serverWorlds);
            checkWorldList("entity-cleanup", entityCleanupEnabledWorlds, serverWorlds);
        } catch (Exception e) {
            // Diagnostics only; never allow this to interfere with config loading.
            if (debugEnabled) {
                LagXpert.getInstance().getLogger().warning(
                        "World coverage check failed: " + e.getMessage());
            }
        }
    }

    /**
     * Compares one module's world list against the worlds that actually exist.
     */
    private static void checkWorldList(String moduleName, List<String> configured, List<String> serverWorlds) {
        if (configured == null || configured.isEmpty()) {
            return;
        }

        // "all" covers everything; nothing can be missed.
        for (String entry : configured) {
            if (entry != null && entry.equalsIgnoreCase("all")) {
                return;
            }
        }

        List<String> unknown = new ArrayList<>();
        for (String entry : configured) {
            boolean exists = false;
            for (String world : serverWorlds) {
                if (world.equalsIgnoreCase(entry)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                unknown.add(entry);
            }
        }

        List<String> uncovered = new ArrayList<>();
        for (String world : serverWorlds) {
            boolean covered = false;
            for (String entry : configured) {
                if (world.equalsIgnoreCase(entry)) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                uncovered.add(world);
            }
        }

        if (!unknown.isEmpty()) {
            LagXpert.getInstance().getLogger().warning(
                    "" + moduleName + ".enabled-worlds lists world(s) that do not exist: " +
                            unknown + ". Check for typos.");
        }
        if (!uncovered.isEmpty()) {
            LagXpert.getInstance().getLogger().warning(
                    "" + moduleName + " will NOT run in: " + uncovered +
                            ". Players there receive no messages from this module. " +
                            "Add the world name, or use \"all\", in its enabled-worlds list.");
        }
    }

    // --- Getters for Mob Limits ---
    public static int getMaxMobsPerChunk() { return maxMobsPerChunk; }
    public static int getMaxMobsPerChunk(World world) { return WorldConfigManager.getMobsPerChunk(world); }

    // --- Getters for Storage Limits ---
    public static int getMaxHoppersPerChunk() { return maxHoppersPerChunk; }
    public static int getMaxHoppersPerChunk(World world) { return WorldConfigManager.getHoppersPerChunk(world); }
    public static int getMaxChestsPerChunk() { return maxChestsPerChunk; }
    public static int getMaxChestsPerChunk(World world) { return WorldConfigManager.getChestsPerChunk(world); }
    public static int getMaxFurnacesPerChunk() { return maxFurnacesPerChunk; }
    public static int getMaxFurnacesPerChunk(World world) { return WorldConfigManager.getFurnacesPerChunk(world); }
    public static int getMaxBlastFurnacesPerChunk() { return maxBlastFurnacesPerChunk; }
    public static int getMaxBlastFurnacesPerChunk(World world) { return WorldConfigManager.getBlastFurnacesPerChunk(world); }
    public static int getMaxSmokersPerChunk() { return maxSmokersPerChunk; }
    public static int getMaxSmokersPerChunk(World world) { return WorldConfigManager.getSmokersPerChunk(world); }
    public static int getMaxBarrelsPerChunk() { return maxBarrelsPerChunk; }
    public static int getMaxBarrelsPerChunk(World world) { return WorldConfigManager.getBarrelsPerChunk(world); }
    public static int getMaxDroppersPerChunk() { return maxDroppersPerChunk; }
    public static int getMaxDroppersPerChunk(World world) { return WorldConfigManager.getDroppersPerChunk(world); }
    public static int getMaxDispensersPerChunk() { return maxDispensersPerChunk; }
    public static int getMaxDispensersPerChunk(World world) { return WorldConfigManager.getDispensersPerChunk(world); }
    public static int getMaxShulkerBoxesPerChunk() { return maxShulkerBoxesPerChunk; }
    public static int getMaxShulkerBoxesPerChunk(World world) { return WorldConfigManager.getShulkerBoxesPerChunk(world); }
    public static int getMaxTntPerChunk() { return maxTntPerChunk; }
    public static int getMaxTntPerChunk(World world) { return WorldConfigManager.getTntPerChunk(world); }
    public static int getMaxPistonsPerChunk() { return maxPistonsPerChunk; }
    public static int getMaxPistonsPerChunk(World world) { return WorldConfigManager.getPistonsPerChunk(world); }
    public static int getMaxObserversPerChunk() { return maxObserversPerChunk; }
    public static int getMaxObserversPerChunk(World world) { return WorldConfigManager.getObserversPerChunk(world); }


    // --- Getters for the chunk analysis cache (performance.cache in config.yml) ---
    public static boolean isCacheEnabled() { return cacheEnabled; }
    public static int getCacheMaxEntries() { return cacheMaxEntries; }
    public static int getCacheExpirySeconds() { return cacheExpirySeconds; }

    // --- Getters for Task Configuration (AutoChunkScanTask) ---
    public static int getScanIntervalTicks() { return scanIntervalTicks; }

    // --- Getters for Item Cleaner Configuration ---
    public static int getItemCleanerIntervalTicks() { return itemCleanerIntervalTicks; }
    public static long getItemCleanerInitialDelayTicks() { return itemCleanerInitialDelayTicks; }
    public static boolean isItemCleanerWarningEnabled() { return itemCleanerWarningEnabled; }
    public static int getItemCleanerWarningTimeSeconds() { return itemCleanerWarningTimeSeconds; }
    public static String getItemCleanerWarningMessage() { return itemCleanerWarningMessage; }
    public static String getItemCleanerCleanedMessage() { return itemCleanerCleanedMessage; }
    public static List<String> getItemCleanerEnabledWorlds() { return Collections.unmodifiableList(itemCleanerEnabledWorlds); }
    public static List<String> getItemCleanerExcludedItems() { return Collections.unmodifiableList(itemCleanerExcludedItems); }
    /** A scheduled cleanup is skipped when fewer removable items than this are on the ground. */
    public static int getItemCleanerMinItems() { return itemCleanerMinItems; }
    public static int getItemCleanerMinAgeSeconds() { return itemCleanerMinAgeSeconds; }
    public static boolean isProtectDeathDrops() { return protectDeathDrops; }
    public static boolean isProtectValuableItems() { return protectValuableItems; }

    // --- Getters for Abyss System Configuration ---
    public static boolean isAbyssEnabled() { return abyssEnabled; }
    public static int getAbyssRetentionSeconds() { return abyssRetentionSeconds; }
    public static int getAbyssMaxItemsPerPlayer() { return abyssMaxItemsPerPlayer; }
    public static String getAbyssRecoverMessage() { return abyssRecoverMessage; }
    public static String getAbyssEmptyMessage() { return abyssEmptyMessage; }
    public static String getAbyssInventoryFullMessage() { return abyssInventoryFullMessage; }
    public static String getAbyssSavedMessage() { return abyssSavedMessage; }
    /** True when items can only be recovered in the world they were cleared in. */
    public static boolean isAbyssSameWorldOnly() { return abyssSameWorldOnly; }

    // --- Getters for Entity Cleanup Configuration ---
    public static boolean isEntityCleanupEnabled() { return entityCleanupModuleEnabled; }
    public static int getEntityCleanupIntervalTicks() { return entityCleanupIntervalTicks; }
    public static long getEntityCleanupInitialDelayTicks() { return entityCleanupInitialDelayTicks; }
    public static List<String> getEntityCleanupEnabledWorlds() { return Collections.unmodifiableList(entityCleanupEnabledWorlds); }
    public static boolean shouldCleanupInvalidEntities() { return cleanupInvalidEntities; }
    public static boolean shouldCleanupDuplicateEntities() { return cleanupDuplicateEntities; }
    public static boolean shouldCleanupOutOfBoundsEntities() { return cleanupOutOfBoundsEntities; }
    public static boolean shouldCleanupEmptyItemFrames() { return cleanupEmptyItemFrames; }
    public static boolean shouldCleanupEmptyArmorStands() { return cleanupEmptyArmorStands; }
    public static int getMaxEntitiesPerChunk() { return maxEntitiesPerChunk; }
    public static int getMaxEntitiesPerChunk(World world) { return WorldConfigManager.getMaxEntitiesPerChunk(world); }
    public static double getDuplicateDetectionRadius() { return duplicateDetectionRadius; }
    public static boolean shouldSkipNamedEntities() { return skipNamedEntities; }
    public static boolean shouldSkipTamedAnimals() { return skipTamedAnimals; }
    public static boolean shouldSkipLeashedEntities() { return skipLeashedEntities; }
    public static List<String> getProtectedEntityTypes() { return Collections.unmodifiableList(protectedEntityTypes); }
    public static List<String> getBlacklistedWorlds() { return Collections.unmodifiableList(blacklistedWorlds); }
    public static String getEntityCleanupCompleteMessage() { return entityCleanupCompleteMessage; }
    public static boolean shouldBroadcastEntityCleanupCompletion() { return broadcastEntityCleanupCompletion; }
    public static int getEntityCleanupBroadcastThreshold() { return entityCleanupBroadcastThreshold; }
    public static int getMaxEntitiesPerCycle() { return maxEntitiesPerCycle; }
    public static boolean isDetailedLogging() { return detailedLogging; }
    public static boolean shouldLogStatistics() { return logStatistics; }
    public static boolean shouldIncludeLocations() { return includeLocations; }

    // --- Getters for Monitoring Configuration ---
    public static boolean isMonitoringModuleEnabled() { return monitoringModuleEnabled; }
    public static boolean isTPSMonitoringEnabled() { return tpsMonitoringEnabled; }
    public static int getTPSUpdateIntervalTicks() { return tpsUpdateIntervalTicks; }
    public static int getTPSShortTermWindow() { return tpsShortTermWindow; }
    public static int getTPSMediumTermWindow() { return tpsMediumTermWindow; }
    public static int getTPSLongTermWindow() { return tpsLongTermWindow; }
    public static double getTPSCriticalThreshold() { return tpsCriticalThreshold; }
    public static double getTPSWarningThreshold() { return tpsWarningThreshold; }
    public static double getTPSGoodThreshold() { return tpsGoodThreshold; }
    public static boolean isTPSHistoryEnabled() { return tpsHistoryEnabled; }
    public static int getTPSMaxRecords() { return tpsMaxRecords; }
    public static int getTPSSnapshotIntervalSeconds() { return tpsSnapshotIntervalSeconds; }
    public static boolean isMemoryMonitoringEnabled() { return memoryMonitoringEnabled; }
    public static double getMemoryCriticalThreshold() { return memoryCriticalThreshold; }
    public static double getMemoryWarningThreshold() { return memoryWarningThreshold; }
    public static double getMemoryGoodThreshold() { return memoryGoodThreshold; }
    public static int getMemoryUpdateIntervalSeconds() { return memoryUpdateIntervalSeconds; }
    public static boolean isChunkMonitoringEnabled() { return chunkMonitoringEnabled; }
    public static int getMaxLoadedChunksWarning() { return maxLoadedChunksWarning; }
    public static int getChunkLoadingRateThreshold() { return chunkLoadingRateThreshold; }
    public static boolean isChunkLoadingRateMonitoring() { return chunkLoadingRateMonitoring; }
    public static boolean isLagDetectionEnabled() { return lagDetectionEnabled; }
    public static double getLagDetectionThreshold() { return lagDetectionThreshold; }
    public static int getConsecutiveLagSpikesThreshold() { return consecutiveLagSpikesThreshold; }
    public static int getMaxTrackedLagSpikes() { return maxTrackedLagSpikes; }
    public static boolean shouldAutoAnalyzeLagSpikes() { return autoAnalyzeLagSpikes; }
    public static int getLagSpikeAutoMuteAfter() { return lagSpikeAutoMuteAfter; }
    public static boolean isMonitoringAlertsEnabled() { return monitoringAlertsEnabled; }
    public static boolean shouldSendAlertsToConsole() { return alertsToConsole; }
    public static boolean shouldSendAlertsToPlayers() { return alertsToPlayers; }
    public static String getPlayerAlertPermission() { return playerAlertPermission; }
    public static int getTPSAlertCooldown() { return tpsAlertCooldown; }
    public static int getMemoryAlertCooldown() { return memoryAlertCooldown; }
    public static int getLagSpikeAlertCooldown() { return lagSpikeAlertCooldown; }
    public static boolean isDailyReportsEnabled() { return dailyReportsEnabled; }
    public static String getDailyReportTime() { return dailyReportTime; }

    // --- Getters for Chunk Management Configuration ---
    public static boolean isChunkManagementModuleEnabled() { return chunkManagementModuleEnabled; }
    public static boolean isAutoUnloadEnabled() { return autoUnloadEnabled; }
    public static int getChunkInactivityThresholdMinutes() { return inactivityThresholdMinutes; }
    public static int getPlayerActivityRadius() { return playerActivityRadius; }
    public static int getMaxUnloadsPerCycle() { return maxUnloadsPerCycle; }
    public static int getUnloadCycleIntervalTicks() { return unloadCycleIntervalTicks; }
    public static boolean isChunkPreloadEnabled() { return preloadEnabled; }
    public static int getPreloadRadius() { return preloadRadius; }
    public static int getMaxPreloadsPerCycle() { return maxPreloadsPerCycle; }
    public static int getPreloadCycleIntervalTicks() { return preloadCycleIntervalTicks; }
    public static double getMinMovementSpeed() { return minMovementSpeed; }
    public static boolean isPerWorldSettingsEnabled() { return perWorldSettingsEnabled; }

    // --- Getters for Module Toggles (Master switches from config.yml) ---
    public static boolean isAlertsModuleEnabled() { return alertsModuleEnabled; }
    public static boolean isMobsModuleEnabled() { return mobsModuleEnabled; }
    public static boolean isStorageModuleEnabled() { return storageModuleEnabled; }
    public static boolean isRedstoneControlModuleEnabled() { return redstoneControlModuleEnabled; }
    public static boolean isAutoChunkScanModuleEnabled() { return autoChunkScanModuleEnabled; }
    
    // --- Getters for Smart Mob Manager ---
    public static boolean isAutoMobRemovalEnabled() { return autoMobRemovalEnabled; }
    public static int getMobScanIntervalTicks() { return mobScanIntervalTicks; }
    public static boolean shouldProtectNamedMobs() { return protectNamedMobs; }
    public static boolean shouldProtectTamedMobs() { return protectTamedMobs; }
    public static boolean shouldProtectLeashedMobs() { return protectLeashedMobs; }
    public static boolean shouldProtectEquippedMobs() { return protectEquippedMobs; }
    public static List<String> getProtectedMobTypes() { return protectedMobTypes; }
    public static List<String> getMobManagementEnabledWorlds() { return mobManagementEnabledWorlds; }
    public static boolean shouldNotifyMobRemoval() { return notifyMobRemoval; }
    public static String getMobRemovalNotificationMessage() { return mobRemovalNotificationMessage; }
    public static String getMobRemovalNotificationPermission() { return mobRemovalNotificationPermission; }
    public static int getMobRemovalsPerTick() { return mobRemovalsPerTick; }
    public static int getMobChunkCooldownSeconds() { return mobChunkCooldownSeconds; }
    public static boolean shouldProtectPluginMobs() { return protectPluginMobs; }
    public static boolean shouldRemoveFarmAnimals() { return removeFarmAnimals; }
    public static boolean isExemptSpawnReason(String reason) { return exemptSpawnReasons.contains(reason); }
    
    public static boolean isItemCleanerModuleEnabled() { return itemCleanerModuleEnabled; }
    public static boolean isEntityCleanupModuleEnabled() { return entityCleanupModuleEnabled; }

    // --- Getters for Fine-Grained Alert Toggles (from alerts.yml) ---
    public static boolean shouldAlertOnMobsLimitReached() { return alertOnMobsLimitReached; }
    public static boolean shouldAlertOnHoppersLimitReached() { return alertOnHoppersLimitReached; }
    public static boolean shouldAlertOnChestsLimitReached() { return alertOnChestsLimitReached; }
    public static boolean shouldAlertOnFurnacesLimitReached() { return alertOnFurnacesLimitReached; }
    public static boolean shouldAlertOnBlastFurnacesLimitReached() { return alertOnBlastFurnacesLimitReached; }
    public static boolean shouldAlertOnSmokersLimitReached() { return alertOnSmokersLimitReached; }
    public static boolean shouldAlertOnBarrelsLimitReached() { return alertOnBarrelsLimitReached; }
    public static boolean shouldAlertOnDroppersLimitReached() { return alertOnDroppersLimitReached; }
    public static boolean shouldAlertOnDispensersLimitReached() { return alertOnDispensersLimitReached; }
    public static boolean shouldAlertOnShulkerBoxesLimitReached() { return alertOnShulkerBoxesLimitReached; }
    public static boolean shouldAlertOnTntLimitReached() { return alertOnTntLimitReached; }
    public static boolean shouldAlertOnPistonsLimitReached() { return alertOnPistonsLimitReached; }
    public static boolean shouldAlertOnObserversLimitReached() { return alertOnObserversLimitReached; }
    public static boolean shouldAlertOnRedstoneActivity() { return alertOnRedstoneActivity; }

    public static boolean shouldWarnOnMobsNearLimit() { return warnOnMobsNearLimit; }
    public static boolean shouldWarnOnHoppersNearLimit() { return warnOnHoppersNearLimit; }
    public static boolean shouldWarnOnChestsNearLimit() { return warnOnChestsNearLimit; }
    public static boolean shouldWarnOnFurnacesNearLimit() { return warnOnFurnacesNearLimit; }
    public static boolean shouldWarnOnBlastFurnacesNearLimit() { return warnOnBlastFurnacesNearLimit; }
    public static boolean shouldWarnOnSmokersNearLimit() { return warnOnSmokersNearLimit; }
    public static boolean shouldWarnOnBarrelsNearLimit() { return warnOnBarrelsNearLimit; }
    public static boolean shouldWarnOnDroppersNearLimit() { return warnOnDroppersNearLimit; }
    public static boolean shouldWarnOnDispensersNearLimit() { return warnOnDispensersNearLimit; }
    public static boolean shouldWarnOnShulkerBoxesNearLimit() { return warnOnShulkerBoxesNearLimit; }
    public static boolean shouldWarnOnTntNearLimit() { return warnOnTntNearLimit; }
    public static boolean shouldWarnOnPistonsNearLimit() { return warnOnPistonsNearLimit; }
    public static boolean shouldWarnOnObserversNearLimit() { return warnOnObserversNearLimit; }

    public static boolean shouldAutoScanSendOverloadSummary() { return autoScanSendOverloadSummary; }
    public static boolean shouldAutoScanTriggerIndividualNearLimitWarnings() { return autoScanTriggerIndividualNearLimitWarnings; }

    // --- Getter for Alert Cooldown (from alerts.yml) ---
    public static int getAlertCooldownDefaultSeconds() { return alertCooldownDefaultSeconds; }

    // --- Getter for Debug Mode ---
    public static boolean isDebugEnabled() { return debugEnabled; }

    /**
     * Reloads all configurations including per-world settings.
     * This method should be called when configurations need to be refreshed.
     */
    public static void reloadAll() {
        loadAll(); // This will also reinitialize WorldConfigManager
    }
}
