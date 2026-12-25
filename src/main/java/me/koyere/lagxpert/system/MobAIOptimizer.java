package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.PlatformDetector;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Stops mobs from thinking when nobody would notice: far from every player, of a
 * type or in a world the owner listed, or everywhere during an emergency freeze.
 *
 * A stopped mob keeps its physics. It still falls, floats, is pushed by water and
 * can be hit, so farms are not broken and nothing hangs in the air; only its goals
 * and path finding, the expensive part, are skipped.
 *
 * The state is saved with the world, so every mob stopped here carries a tag. Only
 * tagged mobs are ever woken up again, which leaves mobs stopped by other plugins
 * or map makers alone. Tagged mobs are woken when the reason is gone, when their
 * chunk unloads or loads, and when the plugin is disabled.
 */
public class MobAIOptimizer {

    private static MobAIOptimizer instance;

    /** A mob stops this many blocks beyond the distance at which it wakes up, so it does not flip. */
    private static final double HYSTERESIS_BLOCKS = 8.0;

    /** Below this mobs would freeze in plain sight. */
    private static final int MINIMUM_DISTANCE = 8;

    private static final long PASS_STALE_MS = 600_000L;
    private static final long REPORT_INTERVAL_MS = 60_000L;

    /** Type and world rules are applied on spawn and load; this pass only catches the rest. */
    private static final int RULE_PASS_EVERY = 12;

    private final NamespacedKey tag = new NamespacedKey(LagXpert.getInstance(), "ai_off");

    private volatile Settings settings;
    private volatile boolean frozen;
    private volatile BukkitTask timer;
    private boolean handlersRegistered;

    /** Passes still to run after the last reason to stop mobs is gone. */
    private final AtomicInteger pendingPasses = new AtomicInteger();
    private final AtomicLong passStartedAt = new AtomicLong();
    private long tickCount;

    private final AtomicInteger stoppedSinceReport = new AtomicInteger();
    private final AtomicInteger wokenSinceReport = new AtomicInteger();
    private long lastReportAt;

    private MobAIOptimizer() {
        reloadConfig();
    }

    public static synchronized MobAIOptimizer getInstance() {
        if (instance == null) {
            instance = new MobAIOptimizer();
        }
        return instance;
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    public void reloadConfig() {
        settings = new Settings(YamlFiles.load("mobs.yml"));
        if (timer != null) {
            start();
        }
    }

    /** Starts the periodic check, or restarts it with the current settings. */
    public void start() {
        registerChunkHandlers();
        BukkitTask previous = timer;
        if (previous != null) {
            previous.cancel();
        }
        // Repairs mobs left asleep by a crash or by the previous settings.
        pendingPasses.set(2);
        passStartedAt.set(0L);
        timer = SchedulerWrapper.runTaskTimer(this::tick, 100L, settings.intervalTicks);
    }

    /**
     * Wakes every mob this plugin stopped. Called while the plugin is being
     * disabled, when nothing can be scheduled any more. On Folia no thread may touch
     * all worlds, so there the next start does it as chunks load.
     */
    public void shutdown() {
        BukkitTask previous = timer;
        timer = null;
        frozen = false;
        if (previous != null) {
            previous.cancel();
        }
        if (PlatformDetector.isFolia() || !Bukkit.isPrimaryThread()) {
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            for (LivingEntity entity : world.getLivingEntities()) {
                if (entity instanceof Mob) {
                    wake((Mob) entity);
                }
            }
        }
    }

    /** Stops or releases all mobs, for the most severe emergency states. */
    public void setFrozen(boolean freeze) {
        frozen = freeze;
        SchedulerWrapper.runTask(() -> {
            if (timer == null) {
                start();
            }
            tick();
        });
    }

    // ─── Periodic pass ──────────────────────────────────────────────────

    private void tick() {
        long now = System.currentTimeMillis();
        long startedAt = passStartedAt.get();
        if (startedAt != 0L && now - startedAt < PASS_STALE_MS) {
            return;
        }

        Settings current = settings;
        boolean distance = isDistanceActive(current);
        boolean rules = current.hasRules() && tickCount++ % RULE_PASS_EVERY == 0;
        if (frozen || distance) {
            pendingPasses.set(2);
        } else if (pendingPasses.get() > 0) {
            pendingPasses.decrementAndGet();
        } else if (!rules) {
            report(now, true);
            return;
        }

        Map<UUID, double[]> players = null;
        if (distance) {
            players = locatePlayers();
            if (players == null) {
                return;
            }
        }

        Pass pass = new Pass(current, frozen, distance, getEffectiveDistanceThreshold(), players);
        passStartedAt.set(now);
        RegionizedSweeper.sweep(Bukkit.getWorlds(), "mob-ai", chunk -> visit(chunk, pass), result -> {
            passStartedAt.set(0L);
            report(System.currentTimeMillis(), false);
        });
    }

    private boolean isDistanceActive(Settings current) {
        if (!current.enabled || !current.distanceEnabled || !ConfigManager.isMobsModuleEnabled()) {
            return false;
        }
        EmergencyController controller = EmergencyController.getInstance();
        return current.distanceAlways
                || (controller.isEnabled() && controller.getCurrentState() != EmergencyController.ServerState.NORMAL);
    }

    /** Player positions per world, read once per pass. Null when they cannot be trusted. */
    private static Map<UUID, double[]> locatePlayers() {
        Map<UUID, double[]> positions = new HashMap<>();
        try {
            for (World world : Bukkit.getWorlds()) {
                List<Player> players = world.getPlayers();
                double[] coordinates = new double[players.size() * 3];
                int i = 0;
                for (Player player : players) {
                    Location location = player.getLocation();
                    coordinates[i++] = location.getX();
                    coordinates[i++] = location.getY();
                    coordinates[i++] = location.getZ();
                }
                positions.put(world.getUID(), coordinates);
            }
            return positions;
        } catch (RuntimeException e) {
            // Missing one player would stop the mobs around them; skip this pass instead.
            return null;
        }
    }

    private int visit(Chunk chunk, Pass pass) {
        int changed = 0;
        Location reused = new Location(null, 0, 0, 0);
        double[] players = pass.players == null ? null : pass.players.get(chunk.getWorld().getUID());
        for (Entity entity : EntityProtection.loadedEntities(chunk)) {
            if (!(entity instanceof Mob)) {
                continue;
            }
            Mob mob = (Mob) entity;
            boolean asleep = isAsleep(mob);
            if (!asleep && !mob.isAware()) {
                continue; // Stopped by someone else.
            }
            if (shouldSleep(mob, asleep, pass, players, reused)) {
                if (!asleep && canSleep(mob)) {
                    sleep(mob);
                    stoppedSinceReport.incrementAndGet();
                    changed++;
                }
            } else if (asleep) {
                wake(mob);
                wokenSinceReport.incrementAndGet();
                changed++;
            }
        }
        return changed;
    }

    private static boolean shouldSleep(Mob mob, boolean asleep, Pass pass, double[] players, Location reused) {
        if (pass.frozen || pass.settings.matchesRule(mob)) {
            return true;
        }
        if (!pass.distance || players == null) {
            // Unknown world: leave the mob as it is.
            return pass.distance && asleep;
        }
        double range = asleep ? pass.wakeDistance : pass.wakeDistance + HYSTERESIS_BLOCKS;
        mob.getLocation(reused);
        for (int i = 0; i < players.length; i += 3) {
            double dx = players[i] - reused.getX();
            double dy = players[i + 1] - reused.getY();
            double dz = players[i + 2] - reused.getZ();
            if (dx * dx + dy * dy + dz * dz <= range * range) {
                return false;
            }
        }
        return true;
    }

    // ─── Single mobs ────────────────────────────────────────────────────

    /** Applies the type and world rules to a mob that is about to spawn. */
    public void onSpawn(Mob mob) {
        if (settings.hasRules() && settings.matchesRule(mob) && mob.isAware() && canSleep(mob)) {
            sleep(mob);
        }
    }

    private static boolean canSleep(Mob mob) {
        if (EntityProtection.isBoss(mob)) {
            return false;
        }
        for (Entity passenger : mob.getPassengers()) {
            if (passenger instanceof Player) {
                return false;
            }
        }
        return !EntityProtection.isPluginOwned(mob);
    }

    private boolean isAsleep(Mob mob) {
        return !mob.isAware() && mob.getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private void sleep(Mob mob) {
        mob.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        mob.setAware(false);
    }

    /** Wakes the mob only if this plugin stopped it. */
    private void wake(Mob mob) {
        if (isAsleep(mob)) {
            mob.setAware(true);
            mob.getPersistentDataContainer().remove(tag);
        }
    }

    // ─── Chunk loading ──────────────────────────────────────────────────

    /**
     * Entities load and unload with their own events since 1.17. Those classes are
     * missing from the API this plugin is compiled against, hence the lookup.
     */
    private void registerChunkHandlers() {
        if (handlersRegistered) {
            return;
        }
        handlersRegistered = true;
        try {
            Class<? extends Event> load = Class.forName("org.bukkit.event.world.EntitiesLoadEvent")
                    .asSubclass(Event.class);
            Class<? extends Event> unload = Class.forName("org.bukkit.event.world.EntitiesUnloadEvent")
                    .asSubclass(Event.class);
            Method loaded = load.getMethod("getEntities");
            Method unloaded = unload.getMethod("getEntities");
            register(load, event -> onEntitiesLoad(entitiesOf(loaded, event)));
            register(unload, event -> onEntitiesUnload(entitiesOf(unloaded, event)));
        } catch (ReflectiveOperationException | LinkageError e) {
            register(ChunkLoadEvent.class, event -> onEntitiesLoad(entitiesOf(event)));
            register(ChunkUnloadEvent.class, event -> onEntitiesUnload(entitiesOf(event)));
        }
    }

    private static void register(Class<? extends Event> type, java.util.function.Consumer<Event> handler) {
        Bukkit.getPluginManager().registerEvent(type, new Listener() { }, EventPriority.MONITOR,
                (listener, event) -> {
                    if (type.isInstance(event)) {
                        handler.accept(event);
                    }
                }, LagXpert.getInstance());
    }

    private static Collection<Entity> entitiesOf(Event chunkEvent) {
        return Arrays.asList(((ChunkEvent) chunkEvent).getChunk().getEntities());
    }

    @SuppressWarnings("unchecked")
    private static Collection<Entity> entitiesOf(Method getEntities, Event event) {
        try {
            return (Collection<Entity>) getEntities.invoke(event);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void onEntitiesLoad(Collection<Entity> entities) {
        Settings current = settings;
        // While mobs are being stopped, the periodic pass decides who may wake up.
        boolean keepAsleep = frozen || isDistanceActive(current);
        for (Entity entity : entities) {
            if (!(entity instanceof Mob)) {
                continue;
            }
            Mob mob = (Mob) entity;
            if (current.hasRules() && current.matchesRule(mob)) {
                onSpawn(mob);
            } else if (!keepAsleep) {
                wake(mob);
            }
        }
    }

    /** Runs before the chunk is saved, so nothing is left asleep if the plugin is removed. */
    private void onEntitiesUnload(Collection<Entity> entities) {
        for (Entity entity : entities) {
            if (entity instanceof Mob) {
                wake((Mob) entity);
            }
        }
    }

    // ─── Queries and reporting ──────────────────────────────────────────

    /** The distance configured in mobs.yml. */
    public int getConfiguredDistanceThreshold() {
        return settings.distance;
    }

    /** The distance in force now. A strained server may shorten it, never extend it. */
    public int getEffectiveDistanceThreshold() {
        int configured = settings.distance;
        EmergencyController controller = EmergencyController.getInstance();
        if (!controller.isEnabled() || controller.getCurrentState() == EmergencyController.ServerState.NORMAL) {
            return configured;
        }
        return Math.max(MINIMUM_DISTANCE, Math.min(configured, controller.getAIDistanceThreshold()));
    }

    public boolean isEnabled() {
        return settings.enabled;
    }

    /** Writes at most one audit entry of each kind per minute. */
    private void report(long now, boolean force) {
        if (!force && now - lastReportAt < REPORT_INTERVAL_MS) {
            return;
        }
        int stopped = stoppedSinceReport.getAndSet(0);
        int woken = wokenSinceReport.getAndSet(0);
        if (stopped > 0 || woken > 0) {
            lastReportAt = now;
        }
        if (stopped > 0) {
            ActionLogger.getInstance().log(ActionLogger.ActionType.AI_DISABLED, null, null,
                    frozen ? "All mobs stopped thinking" : "Mobs stopped thinking (far away or listed in mobs.yml)",
                    stopped, frozen ? "emergency" : "auto", true, 0);
        }
        if (woken > 0) {
            ActionLogger.getInstance().log(ActionLogger.ActionType.AI_ENABLED, null, null,
                    "Mobs think normally again", woken, "auto", true, 0);
        }
    }

    // ─── Data holders ───────────────────────────────────────────────────

    private static final class Settings {
        private final boolean enabled;
        private final Set<String> types = new HashSet<>();
        private final Set<String> worlds = new HashSet<>();
        private final boolean distanceEnabled;
        private final boolean distanceAlways;
        private final int distance;
        private final long intervalTicks;

        Settings(FileConfiguration config) {
            enabled = config.getBoolean("ai-optimizer.enabled", true);
            for (String type : config.getStringList("ai-optimizer.disable-ai-types")) {
                types.add(type.trim().toUpperCase(Locale.ROOT));
            }
            for (String world : config.getStringList("ai-optimizer.disable-ai-worlds")) {
                worlds.add(world.trim().toLowerCase(Locale.ROOT));
            }
            String path = "ai-optimizer.distance-optimization.";
            distanceEnabled = config.getBoolean(path + "enabled", true);
            distanceAlways = config.getBoolean(path + "always-active", false);
            distance = Math.max(MINIMUM_DISTANCE, config.getInt(path + "distance-threshold", 64));
            intervalTicks = Math.max(20L, config.getLong(path + "check-interval-ticks", 100L));
        }

        boolean hasRules() {
            return enabled && !(types.isEmpty() && worlds.isEmpty()) && ConfigManager.isMobsModuleEnabled();
        }

        boolean matchesRule(Mob mob) {
            if (!enabled || !ConfigManager.isMobsModuleEnabled()) {
                return false;
            }
            return types.contains(mob.getType().name())
                    || (!worlds.isEmpty() && worlds.contains(mob.getWorld().getName().toLowerCase(Locale.ROOT)));
        }
    }

    /** What applies during one sweep of all worlds. */
    private static final class Pass {
        private final Settings settings;
        private final boolean frozen;
        private final boolean distance;
        private final double wakeDistance;
        private final Map<UUID, double[]> players;

        Pass(Settings settings, boolean frozen, boolean distance, double wakeDistance, Map<UUID, double[]> players) {
            this.settings = settings;
            this.frozen = frozen;
            this.distance = distance;
            this.wakeDistance = wakeDistance;
            this.players = players;
        }
    }
}
