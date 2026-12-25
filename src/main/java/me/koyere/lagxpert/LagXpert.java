package me.koyere.lagxpert;

import me.koyere.lagxpert.commands.AbyssCommand;
import me.koyere.lagxpert.commands.ChunkStatusCommand;
import me.koyere.lagxpert.commands.ClearItemsCommand;
import me.koyere.lagxpert.commands.LagXpertCommand;
import me.koyere.lagxpert.commands.LagXpertGUICommand;
import me.koyere.lagxpert.commands.TPSCommand;
import me.koyere.lagxpert.config.ConfigMigrator;
import me.koyere.lagxpert.config.WorldConfigManager;
import me.koyere.lagxpert.gui.GUIManager;
import me.koyere.lagxpert.listeners.EntityListener;
import me.koyere.lagxpert.listeners.ItemCleanerListener;
import me.koyere.lagxpert.listeners.PlayerQuitListener;
import me.koyere.lagxpert.listeners.RedstoneListener;
import me.koyere.lagxpert.listeners.StorageListener;
import me.koyere.lagxpert.metrics.MetricsHandler;
import me.koyere.lagxpert.monitoring.PerformanceTracker;
import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.system.AbilityLimiter;
import me.koyere.lagxpert.system.AbyssManager;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AdaptiveThresholdEngine;
import me.koyere.lagxpert.system.AlertPipeline;
import me.koyere.lagxpert.system.ConsoleFilter;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.system.EmergencyResponseCoordinator;
import me.koyere.lagxpert.system.ExplosionController;
import me.koyere.lagxpert.system.MobAIOptimizer;
import me.koyere.lagxpert.system.PerformanceHistory;
import me.koyere.lagxpert.system.ProfileManager;
import me.koyere.lagxpert.system.RedstoneCircuitTracker;
import me.koyere.lagxpert.system.SmartMobManager;
import me.koyere.lagxpert.system.VehicleManager;
import me.koyere.lagxpert.tasks.AutoChunkScanTask;
import me.koyere.lagxpert.tasks.ChunkPreloader;
import me.koyere.lagxpert.tasks.EntityCleanupTask;
import me.koyere.lagxpert.tasks.InactiveChunkUnloader;
import me.koyere.lagxpert.tasks.ItemCleanerTask;
import me.koyere.lagxpert.utils.BedrockPlayerUtils;
import me.koyere.lagxpert.utils.ChunkUtils;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.PlatformDetector;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bstats.bukkit.Metrics;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;

/**
 * Plugin entry point: loads the configuration and starts the modules it enables.
 *
 * Starting and reloading share the same path. A reload stops every module, reads
 * all files again and starts what is enabled now, so switching a module on or off
 * or changing an interval never needs a restart.
 */
public class LagXpert extends JavaPlugin {

    private static final int BSTATS_PLUGIN_ID = 25746;

    private static final String[] CONFIG_FILES = {
            "mobs.yml", "storage.yml", "redstone.yml", "alerts.yml", "task.yml", "messages.yml",
            "itemcleaner.yml", "entitycleanup.yml", "monitoring.yml", "chunks.yml",
            "emergency-controller.yml", "profiles.yml", "explosions.yml", "vehicles.yml",
            "abilities.yml", "console-filter.yml"
    };

    private static LagXpert instance;

    /** Listeners and timers of the modules that are currently running. */
    private final List<Listener> moduleListeners = new ArrayList<>();
    private final List<BukkitTask> moduleTasks = new ArrayList<>();
    private final List<String> activeModules = new ArrayList<>();

    private ExplosionController explosionController;
    private VehicleManager vehicleManager;
    private AbilityLimiter abilityLimiter;
    private ConsoleFilter consoleFilter;
    private Metrics metrics;

    public static LagXpert getInstance() {
        return instance;
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    @Override
    public void onEnable() {
        instance = this;
        PlatformDetector.detectPlatform();
        SchedulerWrapper.initializeFoliaSchedulers();
        BedrockPlayerUtils.initializeBedrockAPIs();

        saveDefaultFiles();
        ConfigMigrator.migrateConfigurations();
        ConfigManager.loadAll();
        AbyssManager.loadConfig();
        ActionLogger.getInstance().initialize();

        registerCommands();
        getServer().getPluginManager().registerEvents(new PlayerQuitListener(), this);
        getServer().getPluginManager().registerEvents(new ItemCleanerListener(), this);
        explosionController = new ExplosionController();
        vehicleManager = new VehicleManager();
        abilityLimiter = new AbilityLimiter();
        for (Listener listener : Arrays.asList(explosionController, vehicleManager, abilityLimiter)) {
            getServer().getPluginManager().registerEvents(listener, this);
        }
        consoleFilter = new ConsoleFilter();
        GUIManager.initialize(this);
        ProfileManager.getInstance();
        EmergencyResponseCoordinator.getInstance().register();

        startModules();

        metrics = new Metrics(this, BSTATS_PLUGIN_ID);
        MetricsHandler.init(metrics);

        getLogger().info("Running on " + PlatformDetector.getPlatformSummary()
                + (BedrockPlayerUtils.hasBedrockSupport() ? ", Bedrock players supported" : "") + ".");
        getLogger().info("Active modules: " + (activeModules.isEmpty() ? "none" : String.join(", ", activeModules)) + ".");
        getLogger().info("Use /lagxpert diagnose to find out what is slowing the server down.");
    }

    @Override
    public void onDisable() {
        // Every step runs even when an earlier one fails: frozen mobs and lowered
        // distances must be undone in any case.
        attempt("GUI", GUIManager::shutdown);
        attempt("modules", this::stopModules);
        attempt("emergency measures", () -> {
            EmergencyController.getInstance().shutdown();
            EmergencyResponseCoordinator.getInstance().shutdown();
        });
        attempt("monitoring", () -> {
            TPSMonitor.stopMonitoring();
            PerformanceTracker.stopTracking();
        });
        attempt("abyss", AbyssManager::shutdown);
        attempt("performance history", () -> PerformanceHistory.getInstance().saveToDisk());
        attempt("profiles", () -> ProfileManager.getInstance().shutdown());
        attempt("console filter", () -> {
            if (consoleFilter != null) {
                consoleFilter.shutdown();
            }
        });
        attempt("caches", ChunkUtils::clearAllCache);
        attempt("metrics", () -> {
            if (metrics != null) {
                metrics.shutdown();
            }
        });
        SchedulerWrapper.cancelAllTasks();
    }

    /**
     * Reads every configuration file again and restarts the modules.
     *
     * @return the names of the parts that failed; empty when everything was reloaded
     */
    public List<String> reloadAllConfigurations() {
        List<String> failures = new ArrayList<>();
        reload(failures, "modules", this::stopModules);
        reload(failures, "configuration files", () -> {
            saveDefaultFiles();
            ConfigMigrator.migrateConfigurations(); // Finishes files that were broken last time.
            ConfigManager.loadAll();
        });
        reload(failures, "abyss", AbyssManager::loadConfig);
        reload(failures, "worlds", WorldConfigManager::reloadAll);
        reload(failures, "alerts", () -> AlertPipeline.getInstance().loadCooldownConfig());
        reload(failures, "action log", () -> ActionLogger.getInstance().loadConfig());
        reload(failures, "adaptive thresholds", () -> AdaptiveThresholdEngine.getInstance().loadConfig());
        reload(failures, "emergency responses", () -> EmergencyResponseCoordinator.getInstance().loadConfig());
        reload(failures, "emergency controller", () -> EmergencyController.getInstance().loadConfig());
        reload(failures, "performance history", () -> PerformanceHistory.getInstance().loadConfig());
        reload(failures, "profiles", () -> ProfileManager.getInstance().loadConfig());
        reload(failures, "mob AI", () -> MobAIOptimizer.getInstance().reloadConfig());
        reload(failures, "explosions", () -> explosionController.reloadConfig());
        reload(failures, "vehicles", () -> vehicleManager.reloadConfig());
        reload(failures, "abilities", () -> abilityLimiter.reloadConfig());
        reload(failures, "console filter", () -> consoleFilter.reloadConfig());
        reload(failures, "Bedrock detection", BedrockPlayerUtils::clearCache);
        reload(failures, "module start", this::startModules);
        return failures;
    }

    private void reload(List<String> failures, String name, Runnable action) {
        if (!attempt(name, action)) {
            failures.add(name);
        }
    }

    private boolean attempt(String name, Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.WARNING, "Problem with " + name, e);
            return false;
        }
    }

    // ─── Modules ────────────────────────────────────────────────────────

    private void startModules() {
        activeModules.clear();

        if (ConfigManager.isMonitoringModuleEnabled() && ConfigManager.isTPSMonitoringEnabled()) {
            TPSMonitor.startMonitoring();
        } else {
            TPSMonitor.stopMonitoring();
        }
        if (ConfigManager.isMonitoringModuleEnabled()) {
            PerformanceTracker.startTracking();
            activeModules.add("monitoring");
        } else {
            PerformanceTracker.stopTracking();
        }

        if (ConfigManager.isMobsModuleEnabled()) {
            listen(new EntityListener());
            if (ConfigManager.isAutoMobRemovalEnabled()) {
                SmartMobManager.getInstance().startManagement();
            }
            activeModules.add("mobs");
        }
        if (ConfigManager.isStorageModuleEnabled()) {
            listen(new StorageListener());
            activeModules.add("storage limits");
        }
        if (ConfigManager.isRedstoneControlModuleEnabled()) {
            listen(new RedstoneListener());
            RedstoneCircuitTracker.startCleanupTask();
            activeModules.add("redstone");
        }
        if (ConfigManager.isItemCleanerModuleEnabled()) {
            repeat(new ItemCleanerTask(), ConfigManager.getItemCleanerInitialDelayTicks(),
                    ConfigManager.getItemCleanerIntervalTicks());
            activeModules.add("item cleaner");
        }
        if (ConfigManager.isEntityCleanupModuleEnabled()) {
            repeat(new EntityCleanupTask(), ConfigManager.getEntityCleanupInitialDelayTicks(),
                    ConfigManager.getEntityCleanupIntervalTicks());
            activeModules.add("entity cleanup");
        }
        if (ConfigManager.isAutoChunkScanModuleEnabled()) {
            repeat(new AutoChunkScanTask(), 100L, ConfigManager.getScanIntervalTicks());
            activeModules.add("chunk scan");
        }
        if (ConfigManager.isChunkManagementModuleEnabled()) {
            startChunkManagement();
            activeModules.add("chunk management");
        }

        PerformanceHistory history = PerformanceHistory.getInstance();
        repeat(history::recordSnapshot, history.getSnapshotIntervalTicks(), history.getSnapshotIntervalTicks());
    }

    private void startChunkManagement() {
        if (ConfigManager.isAutoUnloadEnabled()) {
            InactiveChunkUnloader.start();
        }
        if (ConfigManager.isChunkPreloadEnabled()) {
            ChunkPreloader.start();
        }
    }

    private void stopModules() {
        moduleListeners.forEach(HandlerList::unregisterAll);
        moduleListeners.clear();
        moduleTasks.forEach(BukkitTask::cancel);
        moduleTasks.clear();
        SmartMobManager.getInstance().stopManagement();
        InactiveChunkUnloader.stop();
        ChunkPreloader.stop();
        RedstoneCircuitTracker.clearAll();
    }

    private void listen(Listener listener) {
        getServer().getPluginManager().registerEvents(listener, this);
        moduleListeners.add(listener);
    }

    private void repeat(Runnable task, long delay, long interval) {
        if (interval > 0) {
            moduleTasks.add(SchedulerWrapper.runTaskTimer(task, Math.max(1L, delay), interval));
        }
    }

    /** Names of the running modules, for status output. */
    public List<String> getActiveModules() {
        return new ArrayList<>(activeModules);
    }

    // ─── Setup ──────────────────────────────────────────────────────────

    private void saveDefaultFiles() {
        saveDefaultConfig();
        for (String name : CONFIG_FILES) {
            if (!new File(getDataFolder(), name).exists()) {
                saveResource(name, false);
            }
        }
        WorldConfigManager.saveDefaultFiles();
    }

    private void registerCommands() {
        register("lagxpert", new LagXpertCommand());
        register("chunkstatus", new ChunkStatusCommand());
        register("abyss", new AbyssCommand());
        register("clearitems", new ClearItemsCommand());
        register("lagxpertgui", new LagXpertGUICommand());
        register("tps", new TPSCommand());
    }

    private void register(String name, CommandExecutor executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            return;
        }
        command.setExecutor(executor);
        if (executor instanceof TabCompleter) {
            command.setTabCompleter((TabCompleter) executor);
        }
    }
}
