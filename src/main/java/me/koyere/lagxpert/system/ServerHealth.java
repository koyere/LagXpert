package me.koyere.lagxpert.system;

import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.ServerCompat;

import java.util.Locale;

/** Answers "is my server fine?" from the current measurements, without scanning anything. */
public final class ServerHealth {

    public enum Level { UNKNOWN, HEALTHY, BUSY, STRUGGLING }

    /** A tick may take 50 ms. Above this there is no room left for a busy moment. */
    private static final double BUSY_TICK_MILLIS = 40.0;
    private static final long RECENT_MILLIS = 10 * 60_000L;

    private final Level level;
    private final String cause;
    private final double tps = TPSMonitor.getShortTermTPS();
    private final double currentTps = TPSMonitor.getCurrentTPS();
    private final double tickMillis = ServerCompat.getAverageTickMillis();
    private final double memory = ServerCompat.getMemoryPressurePercent();
    private final int freezes;
    private final int memoryFreezes;

    private ServerHealth() {
        int all = 0;
        int byMemory = 0;
        long since = System.currentTimeMillis() - RECENT_MILLIS;
        for (TPSMonitor.LagSpike spike : TPSMonitor.getRecentLagSpikes()) {
            if (spike.getTimestamp() >= since) {
                all++;
                if (String.valueOf(spike.getPossibleCause()).startsWith("Garbage collection")) {
                    byMemory++;
                }
            }
        }
        freezes = all;
        memoryFreezes = byMemory;

        boolean slow = Math.min(tps, currentTps) < ConfigManager.getTPSWarningThreshold() || tickMillis > 50;
        boolean memoryLow = memory >= ConfigManager.getMemoryWarningThreshold()
                || (freezes >= 3 && memoryFreezes * 2 >= freezes);
        if (!isMeasured()) {
            level = Level.UNKNOWN;
            cause = "unknown";
        } else if (slow || memory >= ConfigManager.getMemoryCriticalThreshold()) {
            level = Level.STRUGGLING;
            cause = memoryLow ? "memory" : "tps";
        } else if (memoryLow) {
            level = Level.BUSY;
            cause = "memory";
        } else if (freezes >= 3) {
            level = Level.BUSY;
            cause = "freezes";
        } else if (tickMillis >= BUSY_TICK_MILLIS) {
            level = Level.BUSY;
            cause = "ticks";
        } else {
            level = Level.HEALTHY;
            cause = "none";
        }
    }

    public static ServerHealth now() {
        return new ServerHealth();
    }

    /** False when the monitoring module is off, so there are no numbers to judge. */
    public static boolean isMeasured() {
        return ConfigManager.isMonitoringModuleEnabled() && ConfigManager.isTPSMonitoringEnabled();
    }

    public Level getLevel() { return level; }

    /** none, tps, memory, freezes, ticks or unknown. */
    public String getCause() { return cause; }

    public double getTps() { return tps; }
    public double getCurrentTps() { return currentTps; }

    /** Milliseconds of work per tick, or -1 when the server does not report it. */
    public double getTickMillis() { return tickMillis; }

    public double getMemory() { return memory; }

    /** Freezes in the last ten minutes. */
    public int getFreezes() { return freezes; }
    public int getMemoryFreezes() { return memoryFreezes; }

    /** One sentence: how the server is doing and why. */
    public String getHeadline() {
        String key = "health." + (level == Level.BUSY ? "busy" : level == Level.STRUGGLING ? "struggling"
                : level.name().toLowerCase(Locale.ROOT));
        if (level == Level.BUSY || level == Level.STRUGGLING) {
            key += "-" + cause;
        }
        return MessageManager.format(key, "tps", one(currentTps), "mspt", one(tickMillis),
                "memory", Math.round(memory), "count", freezes);
    }

    /** The measurements on one line. */
    public String getNumbers() {
        return MessageManager.format(tickMillis < 0 ? "health.numbers-no-mspt" : "health.numbers",
                "tps", one(currentTps), "mspt", one(tickMillis), "memory", percent(memory),
                "chunks", ServerCompat.getTotalLoadedChunks());
    }

    /** Until Java has cleaned the memory for the first time, its real use is unknown. */
    public static String percent(double memory) {
        return memory <= 0 ? "?" : String.valueOf(Math.round(memory));
    }

    static String one(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
