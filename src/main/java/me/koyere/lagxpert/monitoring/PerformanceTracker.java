package me.koyere.lagxpert.monitoring;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AlertPipeline;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.scheduler.BukkitTask;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Watches memory and chunks, keeps the recent history shown by /tps, and turns
 * bad readings into alerts and a daily summary.
 */
public final class PerformanceTracker implements Listener, Runnable {

    private static final int CHUNK_ALERT_COOLDOWN_SECONDS = 300;

    private static PerformanceTracker instance;

    /** Shared by all instances so that a reload does not erase it. */
    private static final Deque<PerformanceSnapshot> HISTORY = new ArrayDeque<>();

    private BukkitTask task;

    private volatile double currentMemoryUsage;
    private volatile double maxMemoryUsage;
    private volatile long totalChunksLoaded;

    private final LongAdder chunksLoadedSinceRun = new LongAdder();
    private volatile int chunksPerMinute;
    /** Time and number of chunk loads of each run within the last minute. */
    private final Deque<long[]> recentLoads = new ArrayDeque<>();

    private long lastSnapshotTime;

    private final Map<String, Long> lastAlertAt = new ConcurrentHashMap<>();
    private PerformanceState reportedTps = PerformanceState.GOOD;
    private PerformanceState reportedMemory = PerformanceState.GOOD;
    private int lagSpikeAlertsInARow;

    private LocalDate lastReportDay;

    public enum PerformanceState {
        GOOD, WARNING, CRITICAL
    }

    /** Readings at one point in time. */
    public static class PerformanceSnapshot {
        private final long timestamp;
        private final double tps;
        private final double memoryUsage;
        private final long chunksLoaded;
        private final double averageTickTime;

        public PerformanceSnapshot(long timestamp, double tps, double memoryUsage,
                                   long chunksLoaded, double averageTickTime) {
            this.timestamp = timestamp;
            this.tps = tps;
            this.memoryUsage = memoryUsage;
            this.chunksLoaded = chunksLoaded;
            this.averageTickTime = averageTickTime;
        }

        public long getTimestamp() { return timestamp; }
        public double getTps() { return tps; }
        public double getMemoryUsage() { return memoryUsage; }
        public long getChunksLoaded() { return chunksLoaded; }
        public double getAverageTickTime() { return averageTickTime; }
    }

    private PerformanceTracker() {
        // The report is due the next time the configured hour is reached, not at startup.
        lastReportDay = isReportHourReached() ? LocalDate.now() : LocalDate.now().minusDays(1);
    }

    public static synchronized PerformanceTracker getInstance() {
        if (instance == null) {
            instance = new PerformanceTracker();
        }
        return instance;
    }

    public static synchronized void startTracking() {
        stopTracking();
        PerformanceTracker tracker = getInstance();
        if (ConfigManager.isChunkMonitoringEnabled() && ConfigManager.isChunkLoadingRateMonitoring()) {
            Bukkit.getPluginManager().registerEvents(tracker, LagXpert.getInstance());
        }
        long interval = Math.max(20L, ConfigManager.getMemoryUpdateIntervalSeconds() * 20L);
        tracker.task = SchedulerWrapper.runTaskTimer(tracker, 20L, interval);
    }

    public static synchronized void stopTracking() {
        if (instance != null) {
            HandlerList.unregisterAll(instance);
            if (instance.task != null) {
                instance.task.cancel();
            }
            instance = null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        chunksLoadedSinceRun.increment();
    }

    @Override
    public void run() {
        long now = System.currentTimeMillis();
        updateMemory();
        updateChunks(now);
        if (ConfigManager.isMonitoringAlertsEnabled()) {
            checkTps();
            checkMemory();
            checkChunks();
        }
        takeSnapshot(now);
        sendDailyReport();
    }

    private void updateMemory() {
        if (!ConfigManager.isMemoryMonitoringEnabled()) {
            return;
        }
        currentMemoryUsage = ServerCompat.getHeapUsagePercent();
        maxMemoryUsage = Math.max(maxMemoryUsage, currentMemoryUsage);
    }

    private void updateChunks(long now) {
        if (!ConfigManager.isChunkMonitoringEnabled()) {
            return;
        }
        totalChunksLoaded = ServerCompat.getTotalLoadedChunks();
        recentLoads.addLast(new long[]{now, chunksLoadedSinceRun.sumThenReset()});
        while (now - recentLoads.getFirst()[0] >= 60_000L) {
            recentLoads.removeFirst();
        }
        long loads = 0;
        for (long[] run : recentLoads) {
            loads += run[1];
        }
        chunksPerMinute = (int) loads;
    }

    // ─── Alerts ─────────────────────────────────────────────────────────

    private void checkTps() {
        double tps = TPSMonitor.getCurrentTPS();
        PerformanceState state = tps <= ConfigManager.getTPSCriticalThreshold() ? PerformanceState.CRITICAL
                : tps <= ConfigManager.getTPSWarningThreshold() ? PerformanceState.WARNING
                : PerformanceState.GOOD;
        if (state == reportedTps
                || state == PerformanceState.GOOD && tps < ConfigManager.getTPSGoodThreshold()) {
            return;
        }
        if (state == PerformanceState.CRITICAL && !Bukkit.getOnlinePlayers().isEmpty()
                && EmergencyController.getInstance().announces(EmergencyController.ServerState.CRITICAL)) {
            return; // The controller reports this itself, together with what is being done.
        }
        if (sendStateAlert("tps", state, "tps", tps, ConfigManager.getTPSAlertCooldown())) {
            reportedTps = state;
        }
    }

    /** Judged by what survives garbage collection; plain heap usage is high on any healthy server. */
    private void checkMemory() {
        if (!ConfigManager.isMemoryMonitoringEnabled()) {
            return;
        }
        double pressure = ServerCompat.getMemoryPressurePercent();
        PerformanceState state = pressure >= ConfigManager.getMemoryCriticalThreshold() ? PerformanceState.CRITICAL
                : pressure >= ConfigManager.getMemoryWarningThreshold() ? PerformanceState.WARNING
                : PerformanceState.GOOD;
        if (state == reportedMemory
                || state == PerformanceState.GOOD && pressure > ConfigManager.getMemoryGoodThreshold()) {
            return;
        }
        if (sendStateAlert("memory", state, "usage", pressure, ConfigManager.getMemoryAlertCooldown())) {
            reportedMemory = state;
        }
    }

    private boolean sendStateAlert(String subject, PerformanceState state,
                                   String placeholder, double value, int cooldownSeconds) {
        String suffix = state == PerformanceState.GOOD ? "recovery" : state.name().toLowerCase(Locale.ROOT);
        String key = subject + "-" + suffix;
        return isDue(key, cooldownSeconds) && send(key,
                state == PerformanceState.GOOD ? AlertPipeline.AlertLevel.NOTICE : AlertPipeline.AlertLevel.WARNING,
                Collections.singletonMap(placeholder, String.format(Locale.ROOT, "%.1f", value)));
    }

    private void checkChunks() {
        if (!ConfigManager.isChunkMonitoringEnabled()) {
            return;
        }
        int maxChunks = ConfigManager.getMaxLoadedChunksWarning();
        if (maxChunks > 0 && totalChunksLoaded > maxChunks
                && isDue("chunks-loaded", CHUNK_ALERT_COOLDOWN_SECONDS)) {
            Map<String, Object> values = new HashMap<>();
            values.put("chunks", totalChunksLoaded);
            values.put("limit", maxChunks);
            send("chunks-loaded", AlertPipeline.AlertLevel.WARNING, values);
        }
        int maxRate = ConfigManager.getChunkLoadingRateThreshold();
        if (ConfigManager.isChunkLoadingRateMonitoring() && maxRate > 0 && chunksPerMinute > maxRate
                && isDue("chunk-rate", CHUNK_ALERT_COOLDOWN_SECONDS)) {
            Map<String, Object> values = new HashMap<>();
            values.put("rate", chunksPerMinute);
            values.put("limit", maxRate);
            send("chunk-rate", AlertPipeline.AlertLevel.WARNING, values);
        }
    }

    /**
     * Reports a series of freezes. Single freezes on a server that otherwise keeps
     * up are only recorded, and a permanently lagging server is not reported forever.
     */
    public void handleLagSpikeAlert(TPSMonitor.LagSpike spike, int spikesInSeries) {
        if (!ConfigManager.isMonitoringAlertsEnabled()) {
            return;
        }
        if (TPSMonitor.getCurrentTPS() >= ConfigManager.getTPSWarningThreshold()) {
            lagSpikeAlertsInARow = 0;
            return;
        }
        int muteAfter = ConfigManager.getLagSpikeAutoMuteAfter();
        if (muteAfter > 0 && lagSpikeAlertsInARow >= muteAfter
                || !isDue("lag-spike", ConfigManager.getLagSpikeAlertCooldown())) {
            return;
        }
        lagSpikeAlertsInARow++;
        String millis = String.format(Locale.ROOT, "%.0f", spike.getDuration());
        Map<String, Object> values = new HashMap<>();
        values.put("duration", millis);
        values.put("tick_time", millis);
        values.put("count", spikesInSeries);
        values.put("cause", spike.getPossibleCause());
        send("lag-spike", AlertPipeline.AlertLevel.WARNING, values);
    }

    private boolean isDue(String key, int cooldownSeconds) {
        long now = System.currentTimeMillis();
        Long last = lastAlertAt.get(key);
        if (last != null && now - last < cooldownSeconds * 1000L) {
            return false;
        }
        lastAlertAt.put(key, now);
        return true;
    }

    private static boolean send(String messageKey, AlertPipeline.AlertLevel level, Map<String, Object> values) {
        boolean toPlayers = ConfigManager.shouldSendAlertsToPlayers();
        return AlertPipeline.getInstance().send(AlertPipeline.AlertContext
                .builder(level, "performance")
                .contextKey(messageKey)
                .messagePath("alerts.messages." + messageKey)
                .placeholders(values)
                .target(toPlayers ? AlertPipeline.AlertTarget.PLAYERS_WITH_PERMISSION
                        : AlertPipeline.AlertTarget.CONSOLE)
                .permission(ConfigManager.getPlayerAlertPermission())
                .logToConsole(ConfigManager.shouldSendAlertsToConsole())
                .build());
    }

    // ─── History and daily report ───────────────────────────────────────

    private void takeSnapshot(long now) {
        if (!ConfigManager.isTPSHistoryEnabled()
                || now - lastSnapshotTime < ConfigManager.getTPSSnapshotIntervalSeconds() * 1000L) {
            return;
        }
        lastSnapshotTime = now;
        synchronized (HISTORY) {
            HISTORY.addLast(new PerformanceSnapshot(now, TPSMonitor.getCurrentTPS(),
                    currentMemoryUsage, totalChunksLoaded, TPSMonitor.getAverageTickTime()));
            while (HISTORY.size() > Math.max(1, ConfigManager.getTPSMaxRecords())) {
                HISTORY.removeFirst();
            }
        }
    }

    private static boolean isReportHourReached() {
        try {
            return !LocalTime.now().isBefore(LocalTime.parse(ConfigManager.getDailyReportTime()));
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /** Once a day: how the server did and what the plugin removed or limited. */
    private void sendDailyReport() {
        LocalDate today = LocalDate.now();
        if (!ConfigManager.isDailyReportsEnabled() || today.equals(lastReportDay) || !isReportHourReached()) {
            return;
        }
        lastReportDay = today;

        long since = System.currentTimeMillis() - 86_400_000L;
        double tpsSum = 0;
        double lowest = 20.0;
        int readings = 0;
        synchronized (HISTORY) {
            for (PerformanceSnapshot snapshot : HISTORY) {
                if (snapshot.getTimestamp() >= since) {
                    tpsSum += snapshot.getTps();
                    lowest = Math.min(lowest, snapshot.getTps());
                    readings++;
                }
            }
        }
        Map<ActionLogger.ActionType, Integer> affected = new EnumMap<>(ActionLogger.ActionType.class);
        for (ActionLogger.ActionRecord record : ActionLogger.getInstance().getSince(since)) {
            affected.merge(record.getType(), Math.max(1, record.getCount()), Integer::sum);
        }

        Map<String, Object> values = new HashMap<>();
        values.put("tps", String.format(Locale.ROOT, "%.1f", readings > 0 ? tpsSum / readings : TPSMonitor.getLongTermTPS()));
        values.put("lowest", String.format(Locale.ROOT, "%.1f", lowest));
        values.put("mobs", affected.getOrDefault(ActionLogger.ActionType.MOB_REMOVED, 0)
                + affected.getOrDefault(ActionLogger.ActionType.MOB_REMOVED_BULK, 0));
        values.put("items", affected.getOrDefault(ActionLogger.ActionType.ITEM_CLEARED, 0)
                + affected.getOrDefault(ActionLogger.ActionType.ITEM_CLEARED_BULK, 0));
        values.put("entities", affected.getOrDefault(ActionLogger.ActionType.ENTITY_CLEANED, 0)
                + affected.getOrDefault(ActionLogger.ActionType.ENTITY_CLEANED_BULK, 0));
        values.put("chunks", affected.getOrDefault(ActionLogger.ActionType.CHUNK_UNLOADED, 0));
        values.put("clocks", affected.getOrDefault(ActionLogger.ActionType.REDSTONE_DISABLED, 0)
                + affected.getOrDefault(ActionLogger.ActionType.REDSTONE_CIRCUIT_BROKEN, 0));
        LagXpert.getInstance().getLogger().info(org.bukkit.ChatColor.stripColor(
                MessageManager.getFormatted("alerts.messages.daily-report", values)));
    }

    // ─── Readings ───────────────────────────────────────────────────────

    /** Heap in use as a percentage, including garbage that has not been collected yet. */
    public static double getCurrentMemoryUsage() {
        return instance != null ? instance.currentMemoryUsage : ServerCompat.getHeapUsagePercent();
    }

    public static double getMaxMemoryUsage() {
        return instance != null ? instance.maxMemoryUsage : ServerCompat.getHeapUsagePercent();
    }

    public static long getTotalMemory() {
        return Runtime.getRuntime().maxMemory();
    }

    public static long getUsedMemory() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    public static long getFreeMemory() {
        return getTotalMemory() - getUsedMemory();
    }

    public static long getTotalChunksLoaded() {
        PerformanceTracker tracker = instance;
        return tracker != null && tracker.totalChunksLoaded > 0
                ? tracker.totalChunksLoaded : ServerCompat.getTotalLoadedChunks();
    }

    /** Chunks loaded per minute, measured since the previous reading. */
    public static int getChunkLoadingRate() {
        return instance != null ? instance.chunksPerMinute : 0;
    }

    public static List<PerformanceSnapshot> getPerformanceHistory() {
        synchronized (HISTORY) {
            return new ArrayList<>(HISTORY);
        }
    }

    public static Map<String, Object> getPerformanceStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("memory_usage_percent", getCurrentMemoryUsage());
        stats.put("memory_pressure_percent", ServerCompat.getMemoryPressurePercent());
        stats.put("memory_used_mb", getUsedMemory() / 1024 / 1024);
        stats.put("memory_total_mb", getTotalMemory() / 1024 / 1024);
        stats.put("memory_free_mb", getFreeMemory() / 1024 / 1024);
        stats.put("chunks_loaded", getTotalChunksLoaded());
        stats.put("chunk_loading_rate", getChunkLoadingRate());
        stats.put("performance_snapshots", getPerformanceHistory().size());
        stats.put("current_tps", TPSMonitor.getCurrentTPS());
        stats.put("average_tick_time", TPSMonitor.getAverageTickTime());
        stats.put("max_tick_time", TPSMonitor.getMaxTickTime());
        return stats;
    }

    public static void resetStatistics() {
        PerformanceTracker tracker = instance;
        if (tracker != null) {
            tracker.maxMemoryUsage = 0.0;
            tracker.chunksLoadedSinceRun.reset();
            tracker.lastAlertAt.clear();
        }
        synchronized (HISTORY) {
            HISTORY.clear();
        }
        TPSMonitor.resetStatistics();
    }
}
