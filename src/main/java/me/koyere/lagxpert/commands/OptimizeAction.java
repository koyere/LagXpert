package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.LagDiagnosticsEngine;
import me.koyere.lagxpert.system.ServerHealth;
import me.koyere.lagxpert.system.SmartMobManager;
import me.koyere.lagxpert.tasks.EntityCleanupTask;
import me.koyere.lagxpert.tasks.InactiveChunkUnloader;
import me.koyere.lagxpert.tasks.ItemCleanerTask;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.command.CommandSender;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * /lagxpert optimize: runs every cleanup that is switched on, once, right now.
 *
 * The steps run one after the other and each reports what it really removed. They
 * are the same tasks that run on a timer, so protected mobs and items stay safe.
 */
public final class OptimizeAction {

    private static final long STUCK_AFTER_MS = 120_000L;
    private static final long FOLLOW_UP_TICKS = 60 * 20L;

    /** Start time of the running pass, or 0. */
    private static final AtomicLong runningSince = new AtomicLong();

    private final CommandSender sender;
    private final long startedAt;
    private final double tpsBefore = ServerHealth.now().getCurrentTps();
    private int removed;
    private boolean waitingForChunks;

    private OptimizeAction(CommandSender sender, long startedAt) {
        this.sender = sender;
        this.startedAt = startedAt;
    }

    public static void execute(CommandSender sender) {
        long now = System.currentTimeMillis();
        long since = runningSince.get();
        if ((since != 0 && now - since < STUCK_AFTER_MS) || !runningSince.compareAndSet(since, now)) {
            sender.sendMessage(MessageManager.prefixed("optimize.already-running"));
            return;
        }
        sender.sendMessage(MessageManager.prefixed("optimize.start"));
        SchedulerWrapper.runTask(() -> new OptimizeAction(sender, now).mobs());
    }

    private void mobs() {
        if (!ConfigManager.isMobsModuleEnabled() || !ConfigManager.isAutoMobRemovalEnabled()) {
            off("mobs");
            entities();
            return;
        }
        SmartMobManager.getInstance().sweep(count -> {
            done("mobs", count);
            entities();
        });
    }

    private void entities() {
        if (!ConfigManager.isEntityCleanupModuleEnabled()) {
            off("entities");
            items();
            return;
        }
        EntityCleanupTask.sweep(count -> {
            done("entities", count);
            items();
        });
    }

    private void items() {
        if (!ConfigManager.isItemCleanerModuleEnabled()) {
            off("items");
            chunks();
            return;
        }
        ItemCleanerTask.runManualCleanup(sender.getName(), null, result -> {
            done("items", result.getRemoved());
            chunks();
        });
    }

    private void chunks() {
        if (!ConfigManager.isChunkManagementModuleEnabled() || !ConfigManager.isAutoUnloadEnabled()) {
            off("chunks");
            finish();
            return;
        }
        // The server needs about 15 seconds to really let go of the chunks.
        sender.sendMessage(MessageManager.get("optimize.chunks-later"));
        InactiveChunkUnloader.runCycle(count -> {
            line("chunks", count);
            if (removed > 0) {
                return; // The rest of the report is already out.
            }
            if (count > 0) {
                watchTps();
            } else {
                ClickableText.send(sender, MessageManager.get("optimize.finished-nothing"));
            }
        });
        waitingForChunks = true;
        finish();
    }

    private void done(String step, int count) {
        removed += count;
        line(step, count);
    }

    private void line(String step, int count) {
        sender.sendMessage(MessageManager.format(count > 0 ? "optimize.removed" : "optimize.nothing",
                "what", MessageManager.get("optimize.steps." + step), "count", count));
    }

    private void off(String step) {
        sender.sendMessage(MessageManager.format("optimize.module-off",
                "what", MessageManager.get("optimize.steps." + step)));
    }

    private void finish() {
        runningSince.set(0);
        LagDiagnosticsEngine.getInstance().invalidateCache();
        long duration = System.currentTimeMillis() - startedAt;
        ActionLogger.getInstance().log(ActionLogger.ActionType.MANUAL_OPTIMIZE, "server", "",
                "Manual cleanup", removed, "player:" + sender.getName(), true, duration);
        if (removed == 0) {
            if (!waitingForChunks) {
                ClickableText.send(sender, MessageManager.get("optimize.finished-nothing"));
            }
            return;
        }
        sender.sendMessage(MessageManager.format("optimize.finished", "removed", removed,
                "seconds", String.format(Locale.ROOT, "%.1f", duration / 1000.0)));
        watchTps();
    }

    /** TPS is an average, so the effect of a cleanup is only visible after a while. */
    private void watchTps() {
        if (ServerHealth.isMeasured()) {
            SchedulerWrapper.runTaskLater(this::followUp, FOLLOW_UP_TICKS);
        }
    }

    private void followUp() {
        ServerHealth health = ServerHealth.now();
        sender.sendMessage(MessageManager.prefixed("optimize.follow-up",
                "before", String.format(Locale.ROOT, "%.1f", tpsBefore),
                "after", String.format(Locale.ROOT, "%.1f", health.getCurrentTps())));
        if (health.getLevel() == ServerHealth.Level.STRUGGLING) {
            ClickableText.send(sender, MessageManager.get("optimize.still-slow"));
        }
    }
}
