package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Decides how much relief the server needs right now.
 *
 * Moves between NORMAL, WARNING, CRITICAL and EMERGENCY from the measured TPS and
 * from memory pressure, meaning the heap still occupied after a garbage collection.
 * Each state has its own set of temporary measures, which the other systems query,
 * and leaving the state undoes them.
 *
 * Several consecutive readings and a minimum time per state are required before a
 * change, so one freeze or one good second does not make the server flap.
 *
 * Evaluated from a single monitoring task. Queries may come from any thread.
 */
public class EmergencyController {

    private static EmergencyController instance;

    public enum ServerState {
        NORMAL,
        WARNING,
        CRITICAL,
        EMERGENCY
    }

    public interface StateChangeListener {
        void onStateChanged(ServerState oldState, ServerState newState);
    }

    private static final int NORMAL_AI_DISTANCE = 64;
    private static final long NORMAL_UNLOAD_MINUTES = 15;

    /**
     * Conversions. The original creature is already gone when these fire, so
     * cancelling the spawn would delete a villager instead of preventing a mob.
     * They are never suppressed, even when listed in the configuration.
     */
    private static final Set<String> CONVERSION_REASONS = new HashSet<>(Arrays.asList(
            "DROWNED", "INFECTION", "FROZEN", "LIGHTNING", "CURED", "PIGLIN_ZOMBIFIED",
            "METAMORPHOSIS", "SHEARED", "EXPLOSION"));

    private static final List<String> DEFAULT_BLOCKED_SPAWN_REASONS = Arrays.asList(
            "NATURAL", "SPAWNER", "REINFORCEMENTS", "PATROL", "SILVERFISH_BLOCK", "TRAP",
            "NETHER_PORTAL", "JOCKEY", "MOUNT", "SLIME_SPLIT", "ENDER_PEARL");

    /** The temporary measures of one state. The defaults are those of NORMAL. */
    private static final class Response {
        double mobCapMultiplier = 1.0;
        boolean blockNaturalSpawns;
        boolean forceItemCleanup;
        boolean aggressiveChunkUnload;
        boolean pauseChunkPreloader;
        boolean disableRedstoneClocks;
        int aiDistanceThreshold = NORMAL_AI_DISTANCE;
        boolean broadcastAlert;
        long unloadInactivityMinutes = NORMAL_UNLOAD_MINUTES;
        boolean freezeAllAI;
        int simulationDistance;
        int viewDistance;
    }

    private static final Response NORMAL_RESPONSE = new Response();

    private final List<StateChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final DistanceManager distances = new DistanceManager();

    // Configuration. Replaced as a whole on reload.
    private volatile boolean enabled;
    private volatile Map<ServerState, Response> responses = Collections.emptyMap();
    private volatile Set<String> blockedSpawnReasons = Collections.emptySet();
    private boolean skipWhenNoPlayers;
    private int minPlayersForEmergency;
    private int readingsToEscalate;
    private int readingsToRecover;
    private long minStateDurationMs;
    private long sustainedCriticalMs;
    private boolean allowForceNormal;
    private boolean broadcastRecovery;
    private List<String> emergencyCommands = Collections.emptyList();
    private double emergencyTps;
    private double criticalTps;
    private double warningTps;
    private double recoveryTps;
    private double emergencyRam;
    private double criticalRam;
    private double warningRam;
    private double recoveryRam;

    // State.
    private volatile ServerState state = ServerState.NORMAL;
    private volatile Response active = NORMAL_RESPONSE;
    private volatile long stateEnteredAt = System.currentTimeMillis();
    private volatile long lastEvaluationTime;
    private int worseReadings;
    private int betterReadings;
    private boolean announced;

    private EmergencyController() {
        loadConfig();
    }

    public static synchronized EmergencyController getInstance() {
        if (instance == null) {
            instance = new EmergencyController();
        }
        return instance;
    }

    // ─── Configuration ──────────────────────────────────────────────────

    /** Reads emergency-controller.yml. On reload the current state's measures are re-applied. */
    public synchronized void loadConfig() {
        FileConfiguration config = YamlFiles.load("emergency-controller.yml");

        skipWhenNoPlayers = config.getBoolean("stability.skip-when-no-players-online", true);
        minPlayersForEmergency = config.getInt("stability.min-players-for-emergency", 1);
        readingsToEscalate = Math.max(1, config.getInt("stability.escalation-confirmation-readings", 3));
        readingsToRecover = Math.max(1, config.getInt("stability.de-escalation-confirmation-readings", 5));
        minStateDurationMs = config.getLong("stability.min-state-duration-seconds", 10) * 1000L;
        sustainedCriticalMs = config.getLong("stability.sustained-critical-escalate-seconds", 120) * 1000L;
        allowForceNormal = config.getBoolean("manual.allow-force-normal", true);
        broadcastRecovery = config.getBoolean("recovery.broadcast-recovery", true);

        emergencyTps = config.getDouble("thresholds.tps.emergency", 10.0);
        criticalTps = config.getDouble("thresholds.tps.critical", 15.0);
        warningTps = config.getDouble("thresholds.tps.warning", 18.0);
        recoveryTps = config.getDouble("thresholds.tps.recovery", 19.0);
        emergencyRam = config.getDouble("thresholds.ram.emergency", 95.0);
        criticalRam = config.getDouble("thresholds.ram.critical", 90.0);
        warningRam = config.getDouble("thresholds.ram.warning", 85.0);
        recoveryRam = config.getDouble("thresholds.ram.recovery", 75.0);
        warnAboutUnreachableStates();

        Map<ServerState, Response> loaded = new EnumMap<>(ServerState.class);
        loaded.put(ServerState.WARNING, readResponse(config, "responses.warning"));
        loaded.put(ServerState.CRITICAL, readResponse(config, "responses.critical"));
        loaded.put(ServerState.EMERGENCY, readResponse(config, "responses.emergency"));
        responses = loaded;
        emergencyCommands = config.getStringList("responses.emergency.emergency-commands");
        blockedSpawnReasons = readBlockedSpawnReasons(config);

        enabled = config.getBoolean("enabled", true);
        if (!enabled && state != ServerState.NORMAL) {
            transitionTo(ServerState.NORMAL, "controller disabled");
        }
        active = responses.getOrDefault(state, NORMAL_RESPONSE);
        distances.apply(active.simulationDistance, active.viewDistance);
    }

    private static Response readResponse(FileConfiguration config, String path) {
        Response response = new Response();
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section == null) {
            return response;
        }
        response.mobCapMultiplier = Math.max(0.05, Math.min(1.0, section.getDouble("mob-cap-multiplier", 1.0)));
        response.blockNaturalSpawns = section.getBoolean("block-natural-spawns", false);
        response.forceItemCleanup = section.getBoolean("force-item-cleanup", false);
        response.aggressiveChunkUnload = section.getBoolean("aggressive-chunk-unload", false);
        response.pauseChunkPreloader = section.getBoolean("pause-chunk-preloader", false);
        response.disableRedstoneClocks = section.getBoolean("disable-redstone-clocks", false);
        response.aiDistanceThreshold = section.getInt("ai-distance-threshold", NORMAL_AI_DISTANCE);
        response.broadcastAlert = section.getBoolean("broadcast-alert", false);
        response.unloadInactivityMinutes = section.getLong("unload-inactivity-minutes", NORMAL_UNLOAD_MINUTES);
        response.freezeAllAI = section.getBoolean("freeze-all-ai", false);
        response.simulationDistance = section.getInt("simulation-distance", 0);
        response.viewDistance = section.getInt("view-distance", 0);
        return response;
    }

    private static Set<String> readBlockedSpawnReasons(FileConfiguration config) {
        List<String> configured = config.getStringList("actions.block-natural-spawns.spawn-reasons");
        if (configured.isEmpty()) {
            configured = DEFAULT_BLOCKED_SPAWN_REASONS;
        }
        Set<String> reasons = new HashSet<>();
        for (String reason : configured) {
            reasons.add(reason.trim().toUpperCase(Locale.ROOT));
        }
        reasons.removeAll(CONVERSION_REASONS);
        return Collections.unmodifiableSet(reasons);
    }

    /** Misordered thresholds silently disable a state, so they are reported. */
    private void warnAboutUnreachableStates() {
        Logger log = LagXpert.getInstance().getLogger();
        if (!(emergencyTps < criticalTps && criticalTps < warningTps && warningTps <= recoveryTps)) {
            log.warning("emergency-controller.yml: thresholds.tps must satisfy "
                    + "emergency < critical < warning <= recovery. Some states will not work.");
        }
        if (!(recoveryRam <= warningRam && warningRam < criticalRam && criticalRam < emergencyRam)) {
            log.warning("emergency-controller.yml: thresholds.ram must satisfy "
                    + "recovery <= warning < critical < emergency. Some states will not work.");
        }
    }

    // ─── Evaluation ─────────────────────────────────────────────────────

    /**
     * Takes one reading. Called by the TPS monitor.
     *
     * @param tps            TPS of the last few seconds
     * @param memoryPressure percentage of the heap in use after garbage collection
     */
    public synchronized void evaluate(double tps, double memoryPressure,
                                      int onlinePlayers, int activePlayers) {
        if (!enabled) {
            return;
        }
        lastEvaluationTime = System.currentTimeMillis();

        if (skipWhenNoPlayers && onlinePlayers == 0) {
            transitionTo(ServerState.NORMAL, "no players online");
            return;
        }

        ServerState target = targetState(tps, memoryPressure);
        if (target == ServerState.EMERGENCY && onlinePlayers < minPlayersForEmergency) {
            target = ServerState.CRITICAL;
        }

        int direction = target.compareTo(state);
        worseReadings = direction > 0 ? worseReadings + 1 : 0;
        betterReadings = direction < 0 ? betterReadings + 1 : 0;

        if (System.currentTimeMillis() - stateEnteredAt < minStateDurationMs) {
            return;
        }
        if (worseReadings >= readingsToEscalate || betterReadings >= readingsToRecover) {
            transitionTo(target, String.format(Locale.ROOT, "TPS %.1f, memory %.0f%%", tps, memoryPressure));
        }
    }

    private ServerState targetState(double tps, double ram) {
        if (tps < emergencyTps || ram > emergencyRam) {
            return ServerState.EMERGENCY;
        }
        if (tps < criticalTps || ram > criticalRam) {
            // Stuck in CRITICAL means its measures are not enough.
            boolean stuck = sustainedCriticalMs > 0 && state == ServerState.CRITICAL
                    && getTimeInCurrentStateMs() >= sustainedCriticalMs;
            return stuck || state == ServerState.EMERGENCY ? ServerState.EMERGENCY : ServerState.CRITICAL;
        }
        if (tps < warningTps || ram > warningRam) {
            return ServerState.WARNING;
        }
        boolean recovered = tps >= recoveryTps && ram <= recoveryRam;
        // Between "warning" and "recovery" an existing alert is kept, a new one is not raised.
        return recovered || state == ServerState.NORMAL ? ServerState.NORMAL : ServerState.WARNING;
    }

    private void transitionTo(ServerState newState, String reason) {
        ServerState oldState = state;
        worseReadings = 0;
        betterReadings = 0;
        if (oldState == newState) {
            return;
        }

        state = newState;
        stateEnteredAt = System.currentTimeMillis();
        active = responses.getOrDefault(newState, NORMAL_RESPONSE);
        distances.apply(active.simulationDistance, active.viewDistance);

        ActionLogger.getInstance().logStateTransition(oldState.name(), newState.name(), reason);
        if (!announce(oldState, newState)) {
            LagXpert.getInstance().getLogger().info(
                    "Server state: " + oldState + " -> " + newState + " (" + reason + ")");
        }
        if (newState == ServerState.EMERGENCY) {
            runEmergencyCommands();
        }
        for (StateChangeListener listener : listeners) {
            try {
                listener.onStateChanged(oldState, newState);
            } catch (RuntimeException e) {
                LagXpert.getInstance().getLogger().log(java.util.logging.Level.WARNING,
                        "A state change listener failed", e);
            }
        }
    }

    /** Tells staff about a change. Recovery is only announced when the problem was. */
    private boolean announce(ServerState oldState, ServerState newState) {
        boolean worse = newState.compareTo(oldState) > 0;
        String message;
        if (worse && active.broadcastAlert) {
            message = newState.name().toLowerCase(Locale.ROOT) + "-activated";
            announced = true;
        } else if (newState == ServerState.NORMAL && announced) {
            announced = false;
            if (!broadcastRecovery) {
                return false;
            }
            message = "recovery-activated";
        } else {
            return false;
        }

        Map<String, Object> values = new HashMap<>();
        values.put("tps", String.format(Locale.ROOT, "%.1f", TPSMonitor.getCurrentTPS()));
        values.put("memory", String.format(Locale.ROOT, "%.0f", ServerCompat.getMemoryPressurePercent()));
        return AlertPipeline.getInstance().send(AlertPipeline.AlertContext
                .builder(worse ? AlertPipeline.AlertLevel.WARNING : AlertPipeline.AlertLevel.NOTICE, "server-state")
                .contextKey(newState.name())
                .messagePath("alerts.messages.emergency-controller." + message)
                .placeholders(values)
                .target(AlertPipeline.AlertTarget.PLAYERS_WITH_PERMISSION)
                .permission("lagxpert.emergency.notify")
                .build());
    }

    private void runEmergencyCommands() {
        if (emergencyCommands.isEmpty()) {
            return;
        }
        List<String> commands = new ArrayList<>(emergencyCommands);
        SchedulerWrapper.runTask(() -> {
            for (String command : commands) {
                boolean success = false;
                try {
                    success = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                } catch (RuntimeException e) {
                    LagXpert.getInstance().getLogger().warning(
                            "Emergency command failed: " + command + " - " + e.getMessage());
                }
                ActionLogger.getInstance().log(ActionLogger.ActionType.EMERGENCY_COMMAND_EXECUTED,
                        null, null, command, 1, "emergency", success, 0);
            }
        });
    }

    /**
     * Returns to NORMAL on an administrator's request.
     *
     * @return false when the configuration does not allow it
     */
    public synchronized boolean forceNormal() {
        if (!allowForceNormal) {
            return false;
        }
        announced = false;
        transitionTo(ServerState.NORMAL, "cleared by an administrator");
        return true;
    }

    public synchronized void shutdown() {
        announced = false;
        transitionTo(ServerState.NORMAL, "plugin shutdown");
        distances.restore();
        listeners.clear();
        enabled = false;
    }

    public void addStateChangeListener(StateChangeListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeStateChangeListener(StateChangeListener listener) {
        listeners.remove(listener);
    }

    // ─── Queries ────────────────────────────────────────────────────────

    public ServerState getCurrentState() {
        return state;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** True when entering the given state is announced to staff. */
    public boolean announces(ServerState candidate) {
        return enabled && responses.getOrDefault(candidate, NORMAL_RESPONSE).broadcastAlert;
    }

    /** Share of the configured mob limit that applies now; 1.0 means no reduction. */
    public double getMobCapMultiplier() {
        return active.mobCapMultiplier;
    }

    /** @deprecated use {@link AdaptiveThresholdEngine#getEffectiveMobLimit(World)}, which this delegates to. */
    @Deprecated
    public int getEffectiveMobLimit(World world) {
        return AdaptiveThresholdEngine.getInstance().getEffectiveMobLimit(world);
    }

    public boolean shouldBlockNaturalSpawns() {
        return active.blockNaturalSpawns;
    }

    /** True if the named {@code CreatureSpawnEvent.SpawnReason} may be suppressed during an emergency. */
    public boolean isBlockedSpawnReason(String spawnReasonName) {
        return spawnReasonName != null && blockedSpawnReasons.contains(spawnReasonName);
    }

    public Set<String> getBlockedSpawnReasons() {
        return blockedSpawnReasons;
    }

    public boolean shouldForceItemCleanup() {
        return active.forceItemCleanup;
    }

    public boolean shouldAggressiveChunkUnload() {
        return active.aggressiveChunkUnload;
    }

    public boolean shouldPauseChunkPreloader() {
        return active.pauseChunkPreloader;
    }

    public boolean shouldDisableRedstoneClocks() {
        return active.disableRedstoneClocks;
    }

    public int getAIDistanceThreshold() {
        return active.aiDistanceThreshold;
    }

    public long getUnloadInactivityMinutes() {
        return active.unloadInactivityMinutes;
    }

    public boolean shouldFreezeAllAI() {
        return active.freezeAllAI;
    }

    /** Simulation distance currently enforced, or 0 when it has not been lowered. */
    public boolean isSimulationDistanceLowered() {
        return distances.isSimulationLowered();
    }

    public int getSimulationDistanceCap() {
        return distances.isSupported() ? active.simulationDistance : 0;
    }

    public long getLastEvaluationTime() {
        return lastEvaluationTime;
    }

    public long getTimeInCurrentStateMs() {
        return System.currentTimeMillis() - stateEnteredAt;
    }

    /** Current status for commands and the API. */
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("state", state.name());
        status.put("enabled", enabled);
        status.put("time_in_state_ms", getTimeInCurrentStateMs());
        status.put("mob_cap_multiplier", getMobCapMultiplier());
        status.put("block_natural_spawns", shouldBlockNaturalSpawns());
        status.put("force_item_cleanup", shouldForceItemCleanup());
        status.put("aggressive_chunk_unload", shouldAggressiveChunkUnload());
        status.put("pause_preloader", shouldPauseChunkPreloader());
        status.put("disable_redstone_clocks", shouldDisableRedstoneClocks());
        status.put("ai_distance_threshold", getAIDistanceThreshold());
        status.put("freeze_all_ai", shouldFreezeAllAI());
        status.put("simulation_distance_cap", getSimulationDistanceCap());
        return status;
    }
}
