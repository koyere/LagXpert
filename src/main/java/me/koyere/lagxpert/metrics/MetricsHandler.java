package me.koyere.lagxpert.metrics;

import me.koyere.lagxpert.system.AbyssTracker;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.SingleLineChart;

/** Anonymous usage charts for bStats. */
public final class MetricsHandler {

    private MetricsHandler() {
    }

    public static void init(Metrics metrics) {
        metrics.addCustomChart(new SingleLineChart("items_added_to_abyss",
                AbyssTracker::pollItemsAddedToAbyss));
        metrics.addCustomChart(new SingleLineChart("items_recovered_from_abyss",
                AbyssTracker::pollItemsRecoveredFromAbyss));
    }
}
