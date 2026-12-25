package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.api.events.ChunkOverloadEvent;
import me.koyere.lagxpert.cache.ChunkDataCache.ChunkKey;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.utils.ChunkBlockCounter;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.PlatformDetector;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Finds chunks whose redstone changes so often that it costs tick time, and calms them.
 *
 * Every chunk has a counter of redstone changes. Only when a chunk is busy enough to
 * matter are its single parts watched for one window, to learn which ones toggle fast.
 * Those parts are then kept from switching on for some seconds. Nothing is destroyed,
 * and doors, levers and slow signals in the same chunk keep working.
 *
 * Steady redstone (a lamp that is simply on) never changes and so is never touched.
 *
 * Threads: redstone events of a chunk always arrive on the thread that owns it, so the
 * mutable state of {@link Activity} needs no locking. Fields other threads read are volatile.
 */
public final class RedstoneCircuitTracker {

    private enum Action { THROTTLE, BREAK, NOTIFY }

    private static final long HEARTBEAT_TICKS = 20L;
    private static final long FORGET_AFTER_MS = 10 * 60_000L;
    /** A chunk held again within this time counts as a repeat offender. */
    private static final long REPEAT_WINDOW_MS = 5 * 60_000L;
    private static final long EXEMPT_MS = 60_000L;
    private static final long NOTIFY_INTERVAL_MS = 5 * 60_000L;
    private static final long LATE_RELEASE_MS = 60_000L;

    private static final int MAX_WATCHED_PARTS = 4096;
    private static final int MAX_RESTARTED_PARTS = 512;
    private static final int RESTARTS_PER_TICK = 64;

    private static final BlockFace[] FACES = {BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH,
            BlockFace.EAST, BlockFace.WEST, BlockFace.DOWN};

    private static final Map<ChunkKey, Activity> CHUNKS = new ConcurrentHashMap<>();
    private static final AtomicLong INTERVENTIONS = new AtomicLong();

    private static volatile Settings settings = new Settings();
    /** Null while the module is not running. */
    private static volatile Policy policy;
    private static BukkitTask heartbeat;

    private RedstoneCircuitTracker() {
    }

    /** Values of redstone.yml. */
    private static final class Settings {
        private boolean always;
        private Action action = Action.THROTTLE;
        private int maxChangesPerSecond = 1000;
        private double extremeMultiplier = 5;
        private long windowMs = 5_000L;
        private double clockPulsesPerSecond = 2;
        private int holdSeconds = 10;
        private int maxHoldSeconds = 120;
        private int maxBrokenParts = 10;
        private int notifyRadius = 48;
    }

    /** What applies right now. Recomputed once a second so that events only read it. */
    private static final class Policy {
        private final double limit;
        private final boolean strained;
        private final boolean suppressClocks;
        /** 20 divided by TPS: a slow server also shows fewer changes per second. */
        private final double lagFactor;

        Policy(double limit, boolean strained, boolean suppressClocks, double lagFactor) {
            this.limit = limit;
            this.strained = strained;
            this.suppressClocks = suppressClocks;
            this.lagFactor = lagFactor;
        }
    }

    /** Redstone activity of one chunk. */
    private static final class Activity {
        private final ChunkKey key;
        private volatile long windowStart;
        private volatile double lastRate;

        private int changes;
        private int watchAt = Integer.MAX_VALUE;
        private boolean strained;
        private double lagFactor = 1;
        /** Pulses per part during a watching window, otherwise null. */
        private Map<Integer, int[]> pulses;
        private long exemptUntil;
        private long nextNotice;

        /** Parts that must not switch on, and those that tried. Null when nothing is held. */
        private volatile Set<Integer> held;
        private Set<Integer> heldBack;
        private long holdUntil;
        private long lastHoldEnd;
        private int repeats;

        Activity(ChunkKey key) {
            this.key = key;
        }
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    /** Loads the settings and starts the once-a-second update. Safe to call again after a reload. */
    public static synchronized void startCleanupTask() {
        loadConfig();
        if (heartbeat != null) {
            heartbeat.cancel();
        }
        refreshPolicy();
        heartbeat = SchedulerWrapper.runTaskTimer(RedstoneCircuitTracker::beat, HEARTBEAT_TICKS, HEARTBEAT_TICKS);
    }

    public static void loadConfig() {
        FileConfiguration config = YamlFiles.load("redstone.yml");
        Settings loaded = new Settings();
        loaded.always = "always".equalsIgnoreCase(config.getString("control.when", "under-load"));
        String action = config.getString("control.action", "throttle");
        if ("break".equalsIgnoreCase(action)) {
            loaded.action = Action.BREAK;
        } else if ("notify".equalsIgnoreCase(action)) {
            loaded.action = Action.NOTIFY;
        } else if (!"throttle".equalsIgnoreCase(action)) {
            LagXpert.getInstance().getLogger().warning("redstone.yml: unknown action '" + action
                    + "', using throttle. Valid: throttle, break, notify.");
        }
        loaded.maxChangesPerSecond = Math.max(50, config.getInt("control.max-changes-per-second", 1000));
        loaded.extremeMultiplier = config.getDouble("control.extreme-multiplier", 5);
        loaded.windowMs = clamp(config.getInt("control.window-seconds", 5), 2, 60) * 1000L;
        loaded.clockPulsesPerSecond = Math.max(0.5, config.getDouble("control.clock-pulses-per-second", 2));
        loaded.holdSeconds = clamp(config.getInt("control.hold-seconds", 10), 1, 600);
        loaded.maxHoldSeconds = clamp(config.getInt("control.max-hold-seconds", 120), loaded.holdSeconds, 3600);
        loaded.maxBrokenParts = clamp(config.getInt("control.max-broken-parts", 10), 1, 100);
        loaded.notifyRadius = clamp(config.getInt("control.notify-radius", 48), 0, 256);
        settings = loaded;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /**
     * Stops tracking and lets every held part run again. A regionised server has no
     * working world left when it disables plugins; there the parts stay off until
     * something next to them changes.
     */
    public static synchronized void clearAll() {
        policy = null;
        if (heartbeat != null) {
            heartbeat.cancel();
            heartbeat = null;
        }
        boolean running = LagXpert.getInstance().isEnabled();
        for (Activity activity : CHUNKS.values()) {
            if (!running && PlatformDetector.isFolia()) {
                break;
            }
            World world = activity.held == null ? null : Bukkit.getWorld(activity.key.getWorld());
            if (world == null) {
                continue;
            }
            int x = activity.key.getX();
            int z = activity.key.getZ();
            if (SchedulerWrapper.isOwned(world, x, z)) {
                release(activity, world, true);
            } else if (running) {
                SchedulerWrapper.runTaskForRegion(world, x, z, () -> release(activity, world, true));
            }
        }
        CHUNKS.clear();
    }

    private static void beat() {
        refreshPolicy();
        long now = System.currentTimeMillis();
        CHUNKS.values().removeIf(activity ->
                activity.held == null && now - activity.windowStart >= FORGET_AFTER_MS);
    }

    private static void refreshPolicy() {
        EmergencyController controller = EmergencyController.getInstance();
        double tps = TPSMonitor.getShortTermTPS();
        boolean strained = controller.isEnabled()
                ? controller.getCurrentState() != EmergencyController.ServerState.NORMAL
                : tps < ConfigManager.getTPSWarningThreshold();
        double multiplier = AdaptiveThresholdEngine.getInstance().getRedstoneMultiplier();
        policy = new Policy(settings.maxChangesPerSecond * multiplier, strained,
                controller.isEnabled() && controller.shouldDisableRedstoneClocks(), lagFactor(tps));
    }

    private static double lagFactor(double tps) {
        return 20.0 / Math.max(2.0, Math.min(20.0, tps));
    }

    // ─── Events ─────────────────────────────────────────────────────────

    /**
     * Records one change of a redstone signal.
     *
     * @return true when the part is being held and must keep its old signal. Only
     *         switching on is ever refused: a part refused to switch off could stay
     *         on for ever, because the server does not ask a second time.
     */
    public static boolean handle(Block block, int oldCurrent, int newCurrent) {
        Policy current = policy;
        if (current == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        Activity activity = activityOf(block, now);
        if (now - activity.windowStart >= settings.windowMs) {
            finishWindow(activity, block, current, now);
        }
        activity.changes++;

        boolean switchesOn = oldCurrent == 0 && newCurrent > 0;
        Set<Integer> held = activity.held;
        if (held != null) {
            if (now > activity.holdUntil + LATE_RELEASE_MS) {
                activity.holdUntil = now; // The scheduled release never came: ask once more.
                World world = block.getWorld();
                SchedulerWrapper.runTaskForRegion(world, activity.key.getX(), activity.key.getZ(),
                        () -> release(activity, world, false));
            } else if (switchesOn) {
                Integer part = pack(block);
                if (held.contains(part)) {
                    activity.heldBack.add(part);
                    return true;
                }
            }
            return false;
        }

        if (activity.pulses != null) {
            if (switchesOn) {
                countPulse(activity.pulses, pack(block));
            }
        } else if (activity.changes >= activity.watchAt) {
            activity.pulses = new HashMap<>();
            activity.changes = 0;
            activity.windowStart = now; // Watch the single parts for one full window.
        }
        return false;
    }

    private static Activity activityOf(Block block, long now) {
        ChunkKey key = new ChunkKey(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4);
        Activity activity = CHUNKS.get(key);
        if (activity == null) {
            activity = new Activity(key);
            activity.windowStart = now;
            activity.watchAt = watchThreshold(activity, policy);
            Activity existing = CHUNKS.putIfAbsent(key, activity);
            activity = existing == null ? activity : existing;
        }
        return activity;
    }

    private static void countPulse(Map<Integer, int[]> pulses, Integer part) {
        int[] count = pulses.get(part);
        if (count != null) {
            count[0]++;
        } else if (pulses.size() < MAX_WATCHED_PARTS) {
            pulses.put(part, new int[]{1});
        }
    }

    private static void finishWindow(Activity activity, Block block, Policy current, long now) {
        long elapsed = Math.max(1L, now - activity.windowStart);
        int changes = activity.changes;
        Map<Integer, int[]> pulses = activity.pulses;

        activity.changes = 0;
        activity.pulses = null;
        activity.windowStart = now;
        updateLoad(activity, block, current, changes * 1000.0 / elapsed);
        activity.lastRate = changes * 1000.0 / elapsed * activity.lagFactor;
        activity.watchAt = watchThreshold(activity, current);

        if (pulses != null && activity.held == null && now >= activity.exemptUntil) {
            evaluate(activity, block, current, pulses, elapsed, now);
        }
    }

    /** Takes the load from the chunk's own region on Folia, where each region has its own TPS. */
    private static void updateLoad(Activity activity, Block block, Policy current, double rate) {
        activity.strained = current != null && current.strained;
        activity.lagFactor = current == null ? 1 : current.lagFactor;
        if (current == null || !PlatformDetector.isFolia() || rate < current.limit / 10) {
            return;
        }
        double tps = ServerCompat.getRegionTps(block.getLocation());
        if (tps >= 0) {
            activity.lagFactor = lagFactor(tps);
            activity.strained |= tps < ConfigManager.getTPSWarningThreshold();
        }
    }

    /** Changes per second above which the chunk may be acted on now. */
    private static double actionLimit(Activity activity, Policy current) {
        if (settings.always || activity.strained) {
            return current.limit;
        }
        return settings.extremeMultiplier > 0
                ? settings.maxChangesPerSecond * Math.max(1, settings.extremeMultiplier)
                : Double.MAX_VALUE;
    }

    /** Number of changes in one window from which on the single parts are watched. */
    private static int watchThreshold(Activity activity, Policy current) {
        if (current == null) {
            return Integer.MAX_VALUE;
        }
        double rate = actionLimit(activity, current) / 2;
        if (current.suppressClocks) {
            rate = Math.min(rate, settings.clockPulsesPerSecond); // Half of on + off.
        }
        double changes = rate * settings.windowMs / 1000.0 / activity.lagFactor;
        return changes >= Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(4, (int) changes);
    }

    // ─── Decision ───────────────────────────────────────────────────────

    private static void evaluate(Activity activity, Block block, Policy current,
                                 Map<Integer, int[]> pulses, long elapsed, long now) {
        boolean overLimit = activity.lastRate >= actionLimit(activity, current);
        if (!overLimit && !current.suppressClocks) {
            return;
        }
        World world = block.getWorld();
        Chunk chunk = block.getChunk(); // Loaded and owned: its redstone is ticking.
        double pulsesNeeded = settings.clockPulsesPerSecond * (overLimit ? 0.5 : 1)
                * elapsed / 1000.0 / activity.lagFactor;
        List<Integer> fast = findFastParts(chunk, pulses, Math.max(2, pulsesNeeded));
        if (fast.isEmpty() && !overLimit) {
            return;
        }

        Location centre = blockAt(chunk, fast.isEmpty() ? pack(block) : fast.get(0)).getLocation();
        List<Player> nearby = playersNear(world, centre, Math.max(16, settings.notifyRadius));
        for (Player player : nearby) {
            if (player.hasPermission("lagxpert.bypass.redstone")) {
                activity.exemptUntil = now + EXEMPT_MS;
                return;
            }
        }
        ChunkOverloadEvent event = new ChunkOverloadEvent(chunk, "redstone_activity");
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            activity.exemptUntil = now + EXEMPT_MS;
            return;
        }

        if (fast.isEmpty() || settings.action == Action.NOTIFY) {
            if (now >= activity.nextNotice) {
                activity.nextNotice = now + NOTIFY_INTERVAL_MS;
                report(activity, centre, nearby, ActionLogger.ActionType.REDSTONE_DISABLED, "limits.redstone-busy",
                        "&eBusy redstone at &f{x} {y} {z}&e: &f{rate}&e changes per second.",
                        "Busy redstone, nothing changed", 0, 0, true);
            }
        } else if (settings.action == Action.BREAK) {
            breakLater(activity, world, fast.subList(0, Math.min(fast.size(), settings.maxBrokenParts)),
                    centre, nearby);
        } else {
            hold(activity, world, fast, centre, nearby, now);
        }
    }

    /**
     * Parts that switched on often enough, fastest first. Wire only follows other parts,
     * so it is returned only when nothing else in the chunk is driving it. Holding the
     * driver instead also means that its lost pulse can be repeated afterwards.
     */
    private static List<Integer> findFastParts(Chunk chunk, Map<Integer, int[]> pulses, double needed) {
        List<Integer> drivers = new ArrayList<>();
        List<Integer> wires = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : pulses.entrySet()) {
            if (entry.getValue()[0] < needed) {
                continue;
            }
            Material type = blockAt(chunk, entry.getKey()).getType();
            if (type == Material.REDSTONE_WIRE) {
                wires.add(entry.getKey());
            } else if (isDriver(type)) {
                drivers.add(entry.getKey());
            }
        }
        List<Integer> fast = drivers.isEmpty() ? wires : drivers;
        fast.sort((a, b) -> Integer.compare(pulses.get(b)[0], pulses.get(a)[0]));
        return fast;
    }

    /** Parts that make clocks run. Levers, buttons, doors and the like are never touched. */
    private static boolean isDriver(Material type) {
        return type == Material.REPEATER || type == Material.COMPARATOR || type == Material.OBSERVER
                || type == Material.REDSTONE_TORCH || type == Material.REDSTONE_WALL_TORCH;
    }

    // ─── Throttle ───────────────────────────────────────────────────────

    private static void hold(Activity activity, World world, List<Integer> parts, Location centre,
                             List<Player> nearby, long now) {
        activity.repeats = activity.lastHoldEnd > 0 && now - activity.lastHoldEnd < REPEAT_WINDOW_MS
                ? Math.min(activity.repeats + 1, 10) : 0;
        long seconds = Math.min(settings.maxHoldSeconds, (long) settings.holdSeconds << activity.repeats);

        activity.heldBack = new HashSet<>();
        activity.holdUntil = now + seconds * 1000L;
        activity.held = new HashSet<>(parts);
        // Fewer ticks when the server is slow, so that the pause lasts as long as announced.
        long ticks = Math.max(1L, Math.round(seconds * 20 / activity.lagFactor));
        SchedulerWrapper.runTaskForRegionLater(world, activity.key.getX(), activity.key.getZ(),
                () -> release(activity, world, false), ticks);

        INTERVENTIONS.incrementAndGet();
        report(activity, centre, nearby, ActionLogger.ActionType.REDSTONE_DISABLED, "limits.redstone-throttled",
                "&eFast redstone at &f{x} {y} {z}&e is paused for &f{seconds}&e s ({rate} changes per second). "
                        + "Nothing was removed.",
                "Paused " + parts.size() + " parts for " + seconds + " s", parts.size(), seconds,
                activity.repeats == 0);
    }

    /** Ends a hold and restarts the parts that were kept off. Runs on the thread owning the chunk. */
    private static void release(Activity activity, World world, boolean immediately) {
        if (activity.held == null) {
            return;
        }
        List<Integer> parts = new ArrayList<>(activity.heldBack);
        activity.held = null;
        activity.heldBack = null;
        activity.lastHoldEnd = System.currentTimeMillis();
        activity.windowStart = activity.lastHoldEnd;
        activity.changes = 0;
        if (parts.size() > MAX_RESTARTED_PARTS) {
            parts = parts.subList(0, MAX_RESTARTED_PARTS);
        }
        restart(activity.key, world, parts, 0, immediately);
    }

    private static void restart(ChunkKey key, World world, List<Integer> parts, int from, boolean immediately) {
        int x = key.getX();
        int z = key.getZ();
        if (from >= parts.size() || !world.isChunkLoaded(x, z)) {
            return;
        }
        Chunk chunk = world.getChunkAt(x, z);
        int to = immediately ? parts.size() : Math.min(parts.size(), from + RESTARTS_PER_TICK);
        for (Integer part : parts.subList(from, to)) {
            restart(blockAt(chunk, part));
        }
        if (to < parts.size()) {
            SchedulerWrapper.runTaskForRegionLater(world, x, z,
                    () -> restart(key, world, parts, to, false), 1L);
        }
    }

    /**
     * Makes a part that was kept off work again. The server asked it once to switch on
     * and will not ask again by itself, so a clock would otherwise stay dead.
     */
    private static void restart(Block block) {
        Material type = block.getType();
        if (type != Material.REDSTONE_WIRE && !isDriver(type)) {
            return; // Changed in the meantime.
        }
        BlockData data = block.getBlockData();
        if (data instanceof Powerable) { // Repeater, comparator, observer: repeat the lost pulse.
            Powerable powerable = (Powerable) data;
            if (powerable.isPowered() || data instanceof Repeater && ((Repeater) data).isLocked()) {
                return;
            }
            powerable.setPowered(true);
            block.setBlockData(data, true);
            if (type == Material.OBSERVER) {
                powerable.setPowered(false); // Only its own timer would switch it off.
                block.setBlockData(data, true);
                return;
            }
        }
        updateNextTo(block);
    }

    /**
     * Gives the block a neighbour update, so that it compares its state with its input:
     * a nearby air block becomes cave air and air again, which looks the same to players.
     */
    private static void updateNextTo(Block block) {
        World world = block.getWorld();
        for (BlockFace face : FACES) {
            Block air = block.getRelative(face);
            int x = air.getX() >> 4;
            int z = air.getZ() >> 4;
            boolean sameChunk = x == block.getX() >> 4 && z == block.getZ() >> 4;
            if (!sameChunk && !(world.isChunkLoaded(x, z) && SchedulerWrapper.isOwned(world, x, z))) {
                continue;
            }
            if (air.getType() == Material.AIR && !isWatched(air)) {
                air.setType(Material.CAVE_AIR, true);
                air.setType(Material.AIR, true);
                return;
            }
        }
    }

    /** True when an observer touches the block: it would take the update for a real change. */
    private static boolean isWatched(Block air) {
        World world = air.getWorld();
        for (BlockFace face : FACES) {
            int x = air.getX() + face.getModX() >> 4;
            int z = air.getZ() + face.getModZ() >> 4;
            if (world.isChunkLoaded(x, z) && SchedulerWrapper.isOwned(world, x, z)
                    && air.getRelative(face).getType() == Material.OBSERVER) {
                return true;
            }
        }
        return false;
    }

    // ─── Break ──────────────────────────────────────────────────────────

    /** Breaks the parts on the next tick: the server is in the middle of updating them now. */
    private static void breakLater(Activity activity, World world, List<Integer> parts, Location centre,
                                   List<Player> nearby) {
        int x = activity.key.getX();
        int z = activity.key.getZ();
        SchedulerWrapper.runTaskForRegionLater(world, x, z, () -> {
            if (!world.isChunkLoaded(x, z)) {
                return;
            }
            Chunk chunk = world.getChunkAt(x, z);
            int broken = 0;
            for (Integer part : parts) {
                Block block = blockAt(chunk, part);
                Material type = block.getType();
                if ((type == Material.REDSTONE_WIRE || isDriver(type)) && block.breakNaturally()) {
                    broken++;
                }
            }
            if (broken == 0) {
                return;
            }
            ChunkBlockCounter.invalidate(chunk);
            INTERVENTIONS.incrementAndGet();
            report(activity, centre, nearby, ActionLogger.ActionType.REDSTONE_CIRCUIT_BROKEN, "limits.redstone-broken",
                    "&eFast redstone at &f{x} {y} {z}&e was stopped: &f{count}&e parts were broken and dropped.",
                    "Broke " + broken + " parts", broken, 0, true);
        }, 1L);
    }

    // ─── Reporting ──────────────────────────────────────────────────────

    private static void report(Activity activity, Location where, List<Player> nearby,
                               ActionLogger.ActionType type, String messageKey, String fallback,
                               String summary, int count, long seconds, boolean console) {
        World world = where.getWorld();
        long rate = Math.round(activity.lastRate);
        String detail = summary + " at " + where.getBlockX() + " " + where.getBlockY() + " " + where.getBlockZ()
                + " (" + rate + " changes/s)";
        boolean underLoad = activity.strained;
        ActionLogger.getInstance().log(type, world.getName(),
                world.getName() + "_" + activity.key.getX() + "_" + activity.key.getZ(),
                detail, count, underLoad ? "emergency" : "auto", true, 0);
        if (console) {
            LagXpert.getInstance().getLogger().info("Redstone in " + world.getName() + ": " + detail);
        }
        if (!ConfigManager.isAlertsModuleEnabled() || !ConfigManager.shouldAlertOnRedstoneActivity()) {
            return;
        }
        Map<String, Object> values = new HashMap<>();
        values.put("x", where.getBlockX());
        values.put("y", where.getBlockY());
        values.put("z", where.getBlockZ());
        values.put("world", world.getName());
        values.put("rate", rate);
        values.put("seconds", seconds);
        values.put("count", count);
        String text = null;
        String alertKey = "redstone_" + world.getName() + "_" + activity.key.getX() + "_" + activity.key.getZ();
        for (Player player : nearby) {
            if ((player.hasPermission("lagxpert.alerts.receive") || player.hasPermission("lagxpert.alerts.blocks"))
                    && AlertCooldownManager.canSendAlert(player, alertKey)) {
                if (text == null) {
                    text = MessageManager.getPrefix() + MessageManager.getOrDefault(messageKey, fallback, values);
                }
                player.sendMessage(text);
            }
        }
    }

    private static List<Player> playersNear(World world, Location where, int radius) {
        List<Player> result = new ArrayList<>();
        for (Player player : world.getPlayers()) {
            Location location = player.getLocation();
            double dx = location.getX() - where.getX();
            double dz = location.getZ() - where.getZ();
            if (dx * dx + dz * dz <= (double) radius * radius) {
                result.add(player);
            }
        }
        return result;
    }

    // ─── Queries ────────────────────────────────────────────────────────

    /** Redstone changes per second (at 20 TPS) in a chunk during its last window, 0 when quiet. */
    public static double getRecentChangesPerSecond(World world, int chunkX, int chunkZ) {
        Activity activity = CHUNKS.get(new ChunkKey(world.getUID(), chunkX, chunkZ));
        return activity == null || System.currentTimeMillis() - activity.windowStart > settings.windowMs * 2
                ? 0 : activity.lastRate;
    }

    /** Changes per second a chunk may cause while the server is under load. */
    public static double getChangeLimitPerSecond() {
        Policy current = policy;
        return current == null ? settings.maxChangesPerSecond : current.limit;
    }

    public static Map<String, Object> getStatistics() {
        int heldChunks = 0;
        int heldParts = 0;
        for (Activity activity : CHUNKS.values()) {
            Set<Integer> held = activity.held;
            if (held != null) {
                heldChunks++;
                heldParts += held.size();
            }
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("active_chunks", CHUNKS.size());
        stats.put("paused_chunks", heldChunks);
        stats.put("paused_parts", heldParts);
        stats.put("interventions", INTERVENTIONS.get());
        return stats;
    }

    // ─── Positions ──────────────────────────────────────────────────────

    /** Position inside its chunk in one number. */
    private static int pack(Block block) {
        return block.getY() << 8 | (block.getZ() & 15) << 4 | block.getX() & 15;
    }

    private static Block blockAt(Chunk chunk, int packed) {
        return chunk.getBlock(packed & 15, packed >> 8, packed >> 4 & 15);
    }
}
