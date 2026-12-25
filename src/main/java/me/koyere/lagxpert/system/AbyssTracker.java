package me.koyere.lagxpert.system;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts item stacks stored in and recovered from the abyss, for the bStats
 * charts. The counters are read and reset by the metrics poller.
 */
public final class AbyssTracker {

    private static final AtomicInteger itemsAddedToAbyss = new AtomicInteger(0);
    private static final AtomicInteger itemsRecoveredFromAbyss = new AtomicInteger(0);

    private AbyssTracker() {
    }

    public static void itemAddedToAbyss(int count) {
        if (count > 0) {
            itemsAddedToAbyss.addAndGet(count);
        }
    }

    public static void itemRecoveredFromAbyss(int count) {
        if (count > 0) {
            itemsRecoveredFromAbyss.addAndGet(count);
        }
    }

    /** Returns the count since the last call and starts again at zero. */
    public static int pollItemsAddedToAbyss() {
        return itemsAddedToAbyss.getAndSet(0);
    }

    /** Returns the count since the last call and starts again at zero. */
    public static int pollItemsRecoveredFromAbyss() {
        return itemsRecoveredFromAbyss.getAndSet(0);
    }
}
