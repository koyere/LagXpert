package me.koyere.lagxpert.monitoring;

import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.PlatformDetector;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Measures how well the server keeps up.
 *
 * A one-tick heartbeat counts the ticks that really happened in each second of
 * wall-clock time and times the gap between them. That works identically on every
 * platform, reacts within seconds (the server's own figure is a one minute
 * average) and catches individual freezes.
 *
 * On Folia each region ticks on its own, so a healthy global heartbeat proves
 * nothing. There, every second is recorded as the TPS of the slowest region that
 * has a player in it.
 */
public final class TPSMonitor implements Runnable {

    private static final double TARGET_TPS = 20.0;
    private static final long SECOND_NANOS = 1_000_000_000L;
    private static final int CURRENT_WINDOW_SECONDS = 5;

    /** Nothing is recorded this long after the first tick: a starting server is always slow. */
    private static final long STARTUP_GRACE_NANOS = 15 * SECOND_NANOS;

    /** Spikes further apart than this are unrelated and do not add up to an alert. */
    private static final long SPIKE_SERIES_MS = 30_000L;

    private static TPSMonitor instance;

    private BukkitTask task;
    private final boolean regionised = PlatformDetector.isFolia();
    private final int evaluationInterval;
    private final int shortWindow;
    private final int mediumWindow;
    private final int longWindow;

    // One entry per completed second. Written only by the heartbeat thread.
    private final float[] seconds;
    private int recordedSeconds = 0;
    private int nextSecond = 0;

    /** The first tick, not the moment the plugin loads: worlds may still take minutes then. */
    private long firstTickAt;
    private boolean ticking = false;
    private boolean warmedUp = false;
    private long secondStartedAt;
    private long lastTickAt;
    private int ticksThisSecond = 0;
    private int ticksUntilEvaluation;

    private long lastGcMillis = collectionMillis();
    private int lastChunkCount = -1;

    private volatile double currentTPS = TARGET_TPS;
    private volatile double shortTermTPS = TARGET_TPS;
    private volatile double mediumTermTPS = TARGET_TPS;
    private volatile double longTermTPS = TARGET_TPS;
    private volatile double averageTickTime = 50.0;
    private volatile double maxTickTime = 0.0;
    private volatile double minTickTime = Double.MAX_VALUE;
    private volatile long totalTicks = 0;

    private final Deque<LagSpike> spikes = new ArrayDeque<>();
    private int spikesInSeries = 0;
    private long lastSpikeAt = 0;

    /** One freeze: a tick that took longer than the configured threshold. */
    public static class LagSpike {
        private final long timestamp;
        private final double duration;
        private final String possibleCause;

        public LagSpike(long timestamp, double duration, String possibleCause) {
            this.timestamp = timestamp;
            this.duration = duration;
            this.possibleCause = possibleCause;
        }

        public long getTimestamp() { return timestamp; }

        /** Length of the freeze in milliseconds. */
        public double getDuration() { return duration; }

        /** Same value as {@link #getDuration()}, kept for existing callers. */
        public double getTickTime() { return duration; }

        public String getPossibleCause() { return possibleCause; }
    }

    private TPSMonitor() {
        evaluationInterval = Math.max(1, ConfigManager.getTPSUpdateIntervalTicks());
        ticksUntilEvaluation = evaluationInterval;
        shortWindow = Math.max(CURRENT_WINDOW_SECONDS, ConfigManager.getTPSShortTermWindow());
        mediumWindow = Math.max(shortWindow, ConfigManager.getTPSMediumTermWindow());
        longWindow = Math.max(mediumWindow, ConfigManager.getTPSLongTermWindow());
        seconds = new float[longWindow];
    }

    public static void startMonitoring() {
        TPSMonitor previous = instance;
        stopMonitoring();
        TPSMonitor monitor = new TPSMonitor();
        if (previous != null && previous.seconds.length == monitor.seconds.length) {
            monitor.continueFrom(previous);
        }
        instance = monitor;
        monitor.task = SchedulerWrapper.runTaskTimer(monitor, 1L, 1L);
    }

    public static void stopMonitoring() {
        if (instance != null) {
            if (instance.task != null) {
                instance.task.cancel();
            }
            instance = null;
        }
    }

    /** Keeps the measurements when the configuration is reloaded. */
    private void continueFrom(TPSMonitor previous) {
        System.arraycopy(previous.seconds, 0, seconds, 0, seconds.length);
        warmedUp = previous.warmedUp;
        recordedSeconds = previous.recordedSeconds;
        nextSecond = previous.nextSecond;
        totalTicks = previous.totalTicks;
        maxTickTime = previous.maxTickTime;
        minTickTime = previous.minTickTime;
        currentTPS = previous.currentTPS;
        shortTermTPS = previous.shortTermTPS;
        mediumTermTPS = previous.mediumTermTPS;
        longTermTPS = previous.longTermTPS;
        synchronized (previous.spikes) {
            spikes.addAll(previous.spikes);
        }
    }

    @Override
    public void run() {
        long now = System.nanoTime();
        if (!ticking) {
            ticking = true;
            firstTickAt = now;
            secondStartedAt = now;
            lastTickAt = now;
            return;
        }
        if (!warmedUp && now - firstTickAt > STARTUP_GRACE_NANOS) {
            warmedUp = true;
            secondStartedAt = lastTickAt;
            ticksThisSecond = 0;
        }
        double gapMillis = (now - lastTickAt) / 1_000_000.0;
        lastTickAt = now;
        totalTicks++;
        ticksThisSecond++;

        if (warmedUp) {
            maxTickTime = Math.max(maxTickTime, gapMillis);
            minTickTime = Math.min(minTickTime, gapMillis);
            if (gapMillis >= ConfigManager.getLagDetectionThreshold() && ConfigManager.isLagDetectionEnabled()) {
                recordSpike(gapMillis);
            }
        }

        if (warmedUp && now - secondStartedAt >= SECOND_NANOS) {
            completeSecond(now);
        }

        if (--ticksUntilEvaluation <= 0) {
            ticksUntilEvaluation = evaluationInterval;
            evaluate();
        }
    }

    /** Files the elapsed time as one or more seconds; a five second freeze is five bad seconds. */
    private void completeSecond(long now) {
        double elapsed = (now - secondStartedAt) / (double) SECOND_NANOS;
        double tps = regionised ? slowestRegionTps() : ticksThisSecond / elapsed;
        int whole = Math.max(1, (int) Math.min(elapsed, longWindow));
        for (int i = 0; i < whole; i++) {
            seconds[nextSecond] = (float) tps;
            nextSecond = (nextSecond + 1) % seconds.length;
            recordedSeconds = Math.min(recordedSeconds + 1, seconds.length);
        }
        secondStartedAt = now;
        ticksThisSecond = 0;
        lastGcMillis = collectionMillis();
        lastChunkCount = regionised ? -1 : ServerCompat.getTotalLoadedChunks();
    }

    private void evaluate() {
        currentTPS = averageOver(CURRENT_WINDOW_SECONDS);
        shortTermTPS = averageOver(shortWindow);
        mediumTermTPS = averageOver(mediumWindow);
        longTermTPS = averageOver(longWindow);

        double reported = ServerCompat.getAverageTickMillis();
        averageTickTime = reported >= 0 ? reported : 1000.0 / Math.max(currentTPS, 0.1);

        if (warmedUp) {
            int online = Bukkit.getOnlinePlayers().size();
            EmergencyController.getInstance().evaluate(
                    currentTPS, ServerCompat.getMemoryPressurePercent(), online, online);
        }
    }

    private double averageOver(int window) {
        int count = Math.min(window, recordedSeconds);
        if (count == 0) {
            return TARGET_TPS;
        }
        double sum = 0;
        for (int i = 1; i <= count; i++) {
            sum += seconds[Math.floorMod(nextSecond - i, seconds.length)];
        }
        return Math.min(TARGET_TPS, sum / count);
    }

    private double slowestRegionTps() {
        double slowest = TARGET_TPS;
        for (Player player : Bukkit.getOnlinePlayers()) {
            double tps = ServerCompat.getRegionTps(player.getLocation());
            if (tps >= 0) {
                slowest = Math.min(slowest, tps);
            }
        }
        return slowest;
    }

    private void recordSpike(double millis) {
        long now = System.currentTimeMillis();
        spikesInSeries = now - lastSpikeAt <= SPIKE_SERIES_MS ? spikesInSeries + 1 : 1;
        lastSpikeAt = now;

        LagSpike spike = new LagSpike(now, millis, findCause(millis));
        synchronized (spikes) {
            spikes.addLast(spike);
            while (spikes.size() > Math.max(1, ConfigManager.getMaxTrackedLagSpikes())) {
                spikes.removeFirst();
            }
        }
        if (spikesInSeries >= ConfigManager.getConsecutiveLagSpikesThreshold()) {
            PerformanceTracker.getInstance().handleLagSpikeAlert(spike, spikesInSeries);
        }
    }

    /** Only names a cause that was measured during the freeze. */
    private String findCause(double millis) {
        if (!ConfigManager.shouldAutoAnalyzeLagSpikes()) {
            return "Not analysed";
        }
        long gcMillis = collectionMillis() - lastGcMillis;
        if (gcMillis >= millis * 0.5) {
            return "Garbage collection paused the server for " + gcMillis + " ms (memory pressure)";
        }
        if (lastChunkCount >= 0) {
            int loaded = ServerCompat.getTotalLoadedChunks() - lastChunkCount;
            if (loaded >= 50) {
                return "Chunk loading: " + loaded + " chunks were loaded in about a second";
            }
        }
        return "One slow tick (entities, redstone or a plugin) - a spark profile names it exactly";
    }

    /** Total stop-the-world collection time. Concurrent phases do not pause the server. */
    private static long collectionMillis() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            String name = bean.getName().toLowerCase(Locale.ROOT);
            if (!name.contains("concurrent") && !name.contains("cycles")) {
                total += Math.max(0, bean.getCollectionTime());
            }
        }
        return total;
    }

    // ─── Readings ───────────────────────────────────────────────────────

    /** Average of the last five seconds. On Folia, of the slowest region with players. */
    public static double getCurrentTPS() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.currentTPS : TARGET_TPS;
    }

    public static double getShortTermTPS() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.shortTermTPS : TARGET_TPS;
    }

    public static double getMediumTermTPS() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.mediumTermTPS : TARGET_TPS;
    }

    public static double getLongTermTPS() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.longTermTPS : TARGET_TPS;
    }

    /**
     * Milliseconds of work per tick where the server reports it (Paper). Elsewhere
     * the average time between ticks, which never drops below 50.
     */
    public static double getAverageTickTime() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.averageTickTime : 50.0;
    }

    /** Longest time between two ticks since start or the last reset. */
    public static double getMaxTickTime() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.maxTickTime : 0.0;
    }

    public static double getMinTickTime() {
        TPSMonitor monitor = instance;
        return monitor != null && monitor.minTickTime != Double.MAX_VALUE ? monitor.minTickTime : 50.0;
    }

    public static long getTotalTicks() {
        TPSMonitor monitor = instance;
        return monitor != null ? monitor.totalTicks : 0;
    }

    public static List<LagSpike> getRecentLagSpikes() {
        TPSMonitor monitor = instance;
        if (monitor == null) {
            return Collections.emptyList();
        }
        synchronized (monitor.spikes) {
            return new ArrayList<>(monitor.spikes);
        }
    }

    public static void resetStatistics() {
        TPSMonitor monitor = instance;
        if (monitor != null) {
            monitor.maxTickTime = 0.0;
            monitor.minTickTime = Double.MAX_VALUE;
            monitor.totalTicks = 0;
            synchronized (monitor.spikes) {
                monitor.spikes.clear();
            }
        }
    }
}
