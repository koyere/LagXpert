package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.tasks.ItemCleanerTask;
import me.koyere.lagxpert.utils.ConfigManager;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Executes the one-shot corrective actions that the {@link EmergencyController}
 * requests when the server state changes.
 *
 * The controller itself only decides *what* should happen and exposes that as a
 * set of flags. Something has to actually act on those flags, and that is this
 * class. Before it existed, {@code shouldForceItemCleanup()} and
 * {@code shouldFreezeAllAI()} were configured in emergency-controller.yml,
 * reported by /lagxpert emergency, and then quietly ignored.
 *
 * Responsibilities:
 * <ul>
 *   <li>Force an off-cycle item cleanup when entering a state that requests it.</li>
 *   <li>Freeze mob AI server-wide in the most severe states, and lift the freeze
 *       on recovery without trampling the operator's own mobs.yml AI rules.</li>
 * </ul>
 *
 * Safety properties:
 * <ul>
 *   <li>Every action is handed to the scheduler so it never
 *       runs on the thread that evaluated the state transition, and never blocks
 *       the controller's listener notification loop.</li>
 *   <li>Forced cleanups are guarded by a CAS latch plus a cooldown, so a state
 *       that flaps cannot stack cleanup cycles on top of each other.</li>
 *   <li>Mobs are frozen and released only through {@link MobAIOptimizer}, which
 *       tags them and touches each one on the thread that owns it.</li>
 * </ul>
 */
public class EmergencyResponseCoordinator implements EmergencyController.StateChangeListener {

    private static EmergencyResponseCoordinator instance;

    /** Prevents two forced cleanups from overlapping. */
    private final AtomicBoolean forcedCleanupRunning = new AtomicBoolean(false);

    /** Timestamp of the last forced cleanup, for cooldown enforcement. */
    private final AtomicLong lastForcedCleanupAt = new AtomicLong(0L);

    /** Tracks whether an AI freeze is currently applied, so it can be lifted exactly once. */
    private final AtomicBoolean aiFrozen = new AtomicBoolean(false);

    /** Diagnostics counters surfaced through the status command and GUI. */
    private final AtomicInteger forcedCleanupCount = new AtomicInteger(0);
    private final AtomicInteger aiFreezeCount = new AtomicInteger(0);

    private volatile boolean registered = false;

    // Configuration
    private long forcedCleanupCooldownMs = 60_000L;
    private boolean forcedCleanupEnabled = true;
    private boolean aiFreezeEnabled = true;

    private EmergencyResponseCoordinator() {
        loadConfig();
    }

    public static EmergencyResponseCoordinator getInstance() {
        if (instance == null) {
            instance = new EmergencyResponseCoordinator();
        }
        return instance;
    }

    /**
     * Reads coordinator tuning from emergency-controller.yml.
     * Safe to call repeatedly for reloads.
     */
    public void loadConfig() {
        FileConfiguration config = YamlFiles.load("emergency-controller.yml");

        this.forcedCleanupEnabled = config.getBoolean("actions.forced-item-cleanup.enabled", true);
        this.forcedCleanupCooldownMs =
                config.getLong("actions.forced-item-cleanup.cooldown-seconds", 60) * 1000L;
        this.aiFreezeEnabled = config.getBoolean("actions.ai-freeze.enabled", true);

        // A reload may switch the freeze off while it is applied.
        if (!aiFreezeEnabled && aiFrozen.get()) {
            liftAiFreeze();
        }
    }

    /**
     * Registers this coordinator with the EmergencyController.
     *
     * Must be called explicitly during plugin enable. Relying on lazy singleton
     * construction is what left the previous generation of listeners dormant.
     */
    public void register() {
        if (registered) {
            return;
        }
        EmergencyController.getInstance().addStateChangeListener(this);
        registered = true;
        // Carries out the freeze, and repairs mobs left frozen by a crash.
        MobAIOptimizer.getInstance().start();
        // Registering again during an emergency gets no transition to react to.
        if (EmergencyController.getInstance().shouldFreezeAllAI()) {
            applyAiFreeze(EmergencyController.getInstance().getCurrentState());
        }

        if (ConfigManager.isDebugEnabled()) {
            LagXpert.getInstance().getLogger().info(
                    "Registered as state change listener.");
        }
    }

    /**
     * Reacts to a server state transition.
     *
     * This runs inline on the controller's notification loop, so it must return
     * quickly. All real work is handed off to the scheduler.
     */
    @Override
    public void onStateChanged(EmergencyController.ServerState oldState,
                               EmergencyController.ServerState newState) {
        EmergencyController controller = EmergencyController.getInstance();

        try {
            // ── Forced item cleanup ─────────────────────────────────────────
            // Only on escalation. De-escalating into a state that happens to
            // request cleanup should not trigger another sweep.
            boolean escalating = newState.ordinal() > oldState.ordinal();
            if (escalating && controller.shouldForceItemCleanup()) {
                requestForcedItemCleanup(newState);
            }

            // ── Server-wide AI freeze ───────────────────────────────────────
            if (controller.shouldFreezeAllAI()) {
                applyAiFreeze(newState);
            } else if (aiFrozen.get()) {
                liftAiFreeze();
            }

        } catch (Exception e) {
            // A failure here must never propagate into the controller's loop,
            // or one bad response would stop every other listener from running.
            LagXpert.getInstance().getLogger().warning(
                    "Error handling transition " +
                            oldState + " -> " + newState + ": " + e.getMessage());
        }
    }

    /**
     * Triggers an immediate item cleanup outside the normal schedule.
     *
     * Skips the usual countdown warning: when the server is already critical,
     * waiting ten seconds to announce a cleanup defeats the purpose.
     */
    public void requestForcedItemCleanup(EmergencyController.ServerState state) {
        if (!forcedCleanupEnabled || !ConfigManager.isItemCleanerModuleEnabled()) {
            return;
        }

        long now = System.currentTimeMillis();
        long last = lastForcedCleanupAt.get();
        if (last != 0L && (now - last) < forcedCleanupCooldownMs) {
            if (ConfigManager.isDebugEnabled()) {
                LagXpert.getInstance().getLogger().info(
                        "Forced cleanup suppressed by cooldown (" +
                                ((forcedCleanupCooldownMs - (now - last)) / 1000) + "s remaining).");
            }
            return;
        }

        // Do not stack cleanups, but do not wait for ever on one that got lost either.
        if (!forcedCleanupRunning.compareAndSet(false, true) && now - last < 600_000L) {
            return;
        }
        lastForcedCleanupAt.set(now);

        final long start = System.currentTimeMillis();

        try {
            // The sweep is chunk-dispatched and asynchronous, so the latch is
            // released and the audit entry written from the completion callback.
            ItemCleanerTask.runForcedCleanup("emergency:" + state.name(), removed -> {
                try {
                    forcedCleanupCount.incrementAndGet();

                    LagXpert.getInstance().getLogger().info(
                            "Forced item cleanup in state " +
                                    state.name() + " removed " + removed + " item(s).");

                    ActionLogger.getInstance().log(
                            ActionLogger.ActionType.ITEM_CLEARED_BULK,
                            null, null,
                            "Forced cleanup on entering " + state.name(),
                            removed, "emergency", true,
                            System.currentTimeMillis() - start);
                } finally {
                    forcedCleanupRunning.set(false);
                }
            });
        } catch (Exception e) {
            // Release the latch if the sweep could not even be started, otherwise
            // no further forced cleanup would ever be permitted.
            forcedCleanupRunning.set(false);
            LagXpert.getInstance().getLogger().warning(
                    "Forced item cleanup failed to start: " + e.getMessage());
        }
    }

    /**
     * Stops every mob until the server recovers. MobAIOptimizer does the work, so
     * the freeze follows the same rules and leaves the same tags as its own checks.
     */
    private void applyAiFreeze(EmergencyController.ServerState state) {
        if (!aiFreezeEnabled || !aiFrozen.compareAndSet(false, true)) {
            return;
        }
        aiFreezeCount.incrementAndGet();
        LagXpert.getInstance().getLogger().warning(
                "Freezing mob AI server-wide (state: " + state.name() + ").");
        MobAIOptimizer.getInstance().setFrozen(true);
    }

    /** Releases the mobs stopped by the freeze. Those stopped by mobs.yml rules stay stopped. */
    private void liftAiFreeze() {
        if (!aiFrozen.compareAndSet(true, false)) {
            return;
        }
        LagXpert.getInstance().getLogger().info("Lifting mob AI freeze.");
        MobAIOptimizer.getInstance().setFrozen(false);
    }

    // ─── Diagnostics accessors ──────────────────────────────────────────

    public boolean isAiCurrentlyFrozen() {
        return aiFrozen.get();
    }

    public int getForcedCleanupCount() {
        return forcedCleanupCount.get();
    }

    public int getAiFreezeCount() {
        return aiFreezeCount.get();
    }

    public long getLastForcedCleanupAt() {
        return lastForcedCleanupAt.get();
    }

    /**
     * Unregisters the listener and wakes every mob this plugin stopped, so none is
     * left frozen in the world after the plugin is gone.
     */
    public void shutdown() {
        if (registered) {
            EmergencyController.getInstance().removeStateChangeListener(this);
            registered = false;
        }
        aiFrozen.set(false);
        MobAIOptimizer.getInstance().shutdown();
    }
}
