package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.monitoring.PerformanceTracker;
import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.system.ServerHealth;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The measurements in detail. Most servers have a /tps of their own that comes first,
 * so this is also available as /lagxpert tps.
 */
public class TPSCommand implements CommandExecutor, TabCompleter {

    static final List<String> SUBCOMMANDS =
            Arrays.asList("summary", "memory", "chunks", "lagspikes", "history", "reset");
    private static final int SHOWN_SPIKES = 8;

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender.hasPermission("lagxpert.tps")) {
            show(sender, args);
        } else {
            sender.sendMessage(MessageManager.prefixed("general.no-permission"));
        }
        return true;
    }

    static void show(CommandSender sender, String[] args) {
        if (!ServerHealth.isMeasured()) {
            sender.sendMessage(MessageManager.prefixed("tps.monitoring-off"));
            return;
        }
        String topic = args.length == 0 ? "summary" : args[0].toLowerCase(Locale.ROOT);
        switch (topic) {
            case "summary":
            case "detailed":
                summary(sender);
                break;
            case "memory":
                memory(sender);
                break;
            case "chunks":
                chunks(sender);
                break;
            case "lagspikes":
                lagSpikes(sender);
                break;
            case "history":
                history(sender);
                break;
            case "reset":
                if (sender.hasPermission("lagxpert.admin")) {
                    PerformanceTracker.resetStatistics();
                    TPSMonitor.resetStatistics();
                    sender.sendMessage(MessageManager.prefixed("tps.reset"));
                } else {
                    sender.sendMessage(MessageManager.prefixed("general.no-permission"));
                }
                break;
            default:
                sender.sendMessage(MessageManager.prefixed("tps.unknown", "topic", args[0],
                        "topics", String.join(", ", SUBCOMMANDS)));
        }
    }

    private static void summary(CommandSender sender) {
        ServerHealth health = ServerHealth.now();
        sender.sendMessage(MessageManager.get("tps.title"));
        ClickableText.send(sender, health.getHeadline());
        sender.sendMessage(MessageManager.format("tps.averages",
                "now", tps(TPSMonitor.getCurrentTPS()), "short", tps(TPSMonitor.getShortTermTPS()),
                "medium", tps(TPSMonitor.getMediumTermTPS()), "long", tps(TPSMonitor.getLongTermTPS())));
        if (health.getTickMillis() >= 0) {
            sender.sendMessage(MessageManager.format("tps.tick-time", "mspt", one(health.getTickMillis())));
        }
        sender.sendMessage(MessageManager.format("tps.memory", "percent", ServerHealth.percent(health.getMemory())));
        sender.sendMessage(MessageManager.format("tps.chunks", "chunks", ServerCompat.getTotalLoadedChunks(),
                "rate", PerformanceTracker.getChunkLoadingRate()));
        sender.sendMessage(MessageManager.format("tps.freezes", "count", health.getFreezes()));
    }

    private static void memory(CommandSender sender) {
        double pressure = ServerCompat.getMemoryPressurePercent();
        String level = pressure >= ConfigManager.getMemoryCriticalThreshold() ? "critical"
                : pressure >= ConfigManager.getMemoryWarningThreshold() ? "warning" : "good";
        sender.sendMessage(MessageManager.format("tps.memory", "percent", ServerHealth.percent(pressure)));
        sender.sendMessage(MessageManager.format("tps.memory-heap", "used", megabytes(PerformanceTracker.getUsedMemory()),
                "max", megabytes(Runtime.getRuntime().maxMemory())));
        sender.sendMessage(MessageManager.get("tps.memory-" + level));
    }

    private static void chunks(CommandSender sender) {
        sender.sendMessage(MessageManager.format("tps.chunks", "chunks", ServerCompat.getTotalLoadedChunks(),
                "rate", PerformanceTracker.getChunkLoadingRate()));
        for (World world : Bukkit.getWorlds()) {
            sender.sendMessage(MessageManager.format("tps.chunks-world", "world", world.getName(),
                    "chunks", ServerCompat.getLoadedChunkCount(world), "players", world.getPlayers().size()));
        }
    }

    private static void lagSpikes(CommandSender sender) {
        List<TPSMonitor.LagSpike> spikes = TPSMonitor.getRecentLagSpikes();
        if (spikes.isEmpty()) {
            sender.sendMessage(MessageManager.prefixed("tps.no-spikes"));
            return;
        }
        sender.sendMessage(MessageManager.format("tps.spikes", "count", spikes.size()));
        for (TPSMonitor.LagSpike spike : spikes.subList(Math.max(0, spikes.size() - SHOWN_SPIKES), spikes.size())) {
            sender.sendMessage(MessageManager.format("tps.spike",
                    "age", (System.currentTimeMillis() - spike.getTimestamp()) / 60_000,
                    "duration", Math.round(spike.getDuration()), "cause", spike.getPossibleCause()));
        }
    }

    private static void history(CommandSender sender) {
        List<PerformanceTracker.PerformanceSnapshot> history = PerformanceTracker.getPerformanceHistory();
        if (history.isEmpty()) {
            sender.sendMessage(MessageManager.prefixed("tps.no-history"));
            return;
        }
        sender.sendMessage(MessageManager.get("tps.history"));
        long now = System.currentTimeMillis();
        for (int hours : new int[]{1, 6, 24}) {
            double sum = 0;
            double lowest = 20;
            int readings = 0;
            for (PerformanceTracker.PerformanceSnapshot snapshot : history) {
                if (now - snapshot.getTimestamp() <= hours * 3_600_000L) {
                    sum += snapshot.getTps();
                    lowest = Math.min(lowest, snapshot.getTps());
                    readings++;
                }
            }
            if (readings > 0) {
                sender.sendMessage(MessageManager.format("tps.history-line", "hours", hours,
                        "average", tps(sum / readings), "lowest", tps(lowest)));
            }
        }
    }

    private static String tps(double value) {
        return MessageManager.color(value >= 19 ? "&a" : value >= 16 ? "&e" : "&c") + one(value);
    }

    private static String one(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static long megabytes(long bytes) {
        return bytes / (1024 * 1024);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 ? LagXpertCommand.matching(args[0], SUBCOMMANDS) : Collections.emptyList();
    }
}
