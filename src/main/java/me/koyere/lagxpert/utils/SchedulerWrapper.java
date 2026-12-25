package me.koyere.lagxpert.utils;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * The only place in the plugin that talks to a scheduler.
 *
 * On Spigot and Paper everything maps to the ordinary Bukkit scheduler. On Folia
 * and its forks the Bukkit scheduler throws, and work must be handed to the
 * thread that owns the data: the global region for server-wide state, a region
 * for blocks and chunk contents, or an entity's own scheduler for that entity.
 *
 * Folia's API cannot be a compile-time dependency because its class files need a
 * newer Java than this plugin targets, so the methods are looked up reflectively,
 * once, on the public interfaces. If that lookup fails the plugin must not start:
 * there is no working fallback on such a server.
 */
public final class SchedulerWrapper {

    private static Object globalScheduler;
    private static Object regionScheduler;
    private static Object asyncScheduler;

    private static Method globalRun;
    private static Method globalRunDelayed;
    private static Method globalRunFixed;
    private static Method globalCancel;
    private static Method regionRun;
    private static Method regionRunDelayed;
    private static Method regionRunFixed;
    private static Method asyncRunNow;
    private static Method asyncRunDelayed;
    private static Method asyncRunFixed;
    private static Method asyncCancel;
    private static Method entityGetScheduler;
    private static Method entityRun;
    private static Method entityRunDelayed;
    private static Method ownsChunk;
    private static Method ownsEntity;
    private static Method taskCancel;
    private static Method teleportAsync;

    private static boolean foliaInitialized = false;

    private SchedulerWrapper() {
    }

    /**
     * Resolves the regionised scheduler API. Called once during startup.
     *
     * @throws IllegalStateException if the server is regionised but its scheduler
     *                               API cannot be used
     */
    public static void initializeFoliaSchedulers() {
        if (!PlatformDetector.isFolia() || foliaInitialized) {
            return;
        }
        try {
            String pkg = "io.papermc.paper.threadedregions.scheduler.";
            Class<?> global = Class.forName(pkg + "GlobalRegionScheduler");
            Class<?> region = Class.forName(pkg + "RegionScheduler");
            Class<?> async = Class.forName(pkg + "AsyncScheduler");
            Class<?> entity = Class.forName(pkg + "EntityScheduler");
            Class<?> task = Class.forName(pkg + "ScheduledTask");

            globalScheduler = Bukkit.class.getMethod("getGlobalRegionScheduler").invoke(null);
            regionScheduler = Bukkit.class.getMethod("getRegionScheduler").invoke(null);
            asyncScheduler = Bukkit.class.getMethod("getAsyncScheduler").invoke(null);

            globalRun = global.getMethod("run", Plugin.class, Consumer.class);
            globalRunDelayed = global.getMethod("runDelayed", Plugin.class, Consumer.class, long.class);
            globalRunFixed = global.getMethod("runAtFixedRate", Plugin.class, Consumer.class, long.class, long.class);
            globalCancel = global.getMethod("cancelTasks", Plugin.class);

            regionRun = region.getMethod("run", Plugin.class, World.class, int.class, int.class, Consumer.class);
            regionRunDelayed = region.getMethod("runDelayed", Plugin.class, World.class, int.class, int.class,
                    Consumer.class, long.class);
            regionRunFixed = region.getMethod("runAtFixedRate", Plugin.class, World.class, int.class, int.class,
                    Consumer.class, long.class, long.class);

            asyncRunNow = async.getMethod("runNow", Plugin.class, Consumer.class);
            asyncRunDelayed = async.getMethod("runDelayed", Plugin.class, Consumer.class, long.class, TimeUnit.class);
            asyncRunFixed = async.getMethod("runAtFixedRate", Plugin.class, Consumer.class,
                    long.class, long.class, TimeUnit.class);
            asyncCancel = async.getMethod("cancelTasks", Plugin.class);

            entityGetScheduler = Entity.class.getMethod("getScheduler");
            entityRun = entity.getMethod("run", Plugin.class, Consumer.class, Runnable.class);
            entityRunDelayed = entity.getMethod("runDelayed", Plugin.class, Consumer.class, Runnable.class, long.class);

            ownsChunk = Bukkit.class.getMethod("isOwnedByCurrentRegion", World.class, int.class, int.class);
            ownsEntity = Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class);
            taskCancel = task.getMethod("cancel");
            teleportAsync = Entity.class.getMethod("teleportAsync", Location.class);

            foliaInitialized = true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "This server uses regionised threading but its scheduler API is not compatible: " + e, e);
        }
    }

    // ─── Server-wide work ───────────────────────────────────────────────

    /** Runs on the main thread, or on the global region thread on Folia. */
    public static BukkitTask runTask(Runnable task) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(globalRun, globalScheduler, plugin(), consumer(task)), true);
        }
        return Bukkit.getScheduler().runTask(plugin(), guarded(task));
    }

    /** Delayed variant of {@link #runTask(Runnable)}. */
    public static BukkitTask runTaskLater(Runnable task, long delayTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(globalRunDelayed, globalScheduler, plugin(), consumer(task), atLeastOne(delayTicks)), true);
        }
        return Bukkit.getScheduler().runTaskLater(plugin(), guarded(task), delayTicks);
    }

    /** Repeating variant of {@link #runTask(Runnable)}. A failing run never stops the timer. */
    public static BukkitTask runTaskTimer(Runnable task, long delayTicks, long periodTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(globalRunFixed, globalScheduler, plugin(), consumer(task),
                    atLeastOne(delayTicks), atLeastOne(periodTicks)), true);
        }
        return Bukkit.getScheduler().runTaskTimer(plugin(), guarded(task), delayTicks, atLeastOne(periodTicks));
    }

    // ─── Off-thread work (must not touch the world) ─────────────────────

    public static BukkitTask runTaskAsynchronously(Runnable task) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(asyncRunNow, asyncScheduler, plugin(), consumer(task)), false);
        }
        return Bukkit.getScheduler().runTaskAsynchronously(plugin(), guarded(task));
    }

    public static BukkitTask runTaskLaterAsynchronously(Runnable task, long delayTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(asyncRunDelayed, asyncScheduler, plugin(), consumer(task),
                    atLeastOne(delayTicks) * 50L, TimeUnit.MILLISECONDS), false);
        }
        return Bukkit.getScheduler().runTaskLaterAsynchronously(plugin(), guarded(task), delayTicks);
    }

    public static BukkitTask runTaskTimerAsynchronously(Runnable task, long delayTicks, long periodTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(asyncRunFixed, asyncScheduler, plugin(), consumer(task),
                    atLeastOne(delayTicks) * 50L, atLeastOne(periodTicks) * 50L, TimeUnit.MILLISECONDS), false);
        }
        return Bukkit.getScheduler().runTaskTimerAsynchronously(plugin(), guarded(task),
                delayTicks, atLeastOne(periodTicks));
    }

    // ─── Work on blocks and chunk contents ──────────────────────────────

    /** Runs next tick on the thread that owns the chunk. */
    public static BukkitTask runTaskForRegion(World world, int chunkX, int chunkZ, Runnable task) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(regionRun, regionScheduler, plugin(), world, chunkX, chunkZ, consumer(task)), true);
        }
        return runTask(task);
    }

    public static BukkitTask runTaskForRegionLater(World world, int chunkX, int chunkZ,
                                                   Runnable task, long delayTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(regionRunDelayed, regionScheduler, plugin(), world, chunkX, chunkZ,
                    consumer(task), atLeastOne(delayTicks)), true);
        }
        return runTaskLater(task, delayTicks);
    }

    public static BukkitTask runTaskForRegionTimer(World world, int chunkX, int chunkZ, Runnable task,
                                                   long delayTicks, long periodTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(regionRunFixed, regionScheduler, plugin(), world, chunkX, chunkZ,
                    consumer(task), atLeastOne(delayTicks), atLeastOne(periodTicks)), true);
        }
        return runTaskTimer(task, delayTicks, periodTicks);
    }

    public static BukkitTask runTaskForChunk(Chunk chunk, Runnable task) {
        return runTaskForRegion(chunk.getWorld(), chunk.getX(), chunk.getZ(), task);
    }

    /** Schedules by block location. Never loads the chunk. */
    public static BukkitTask runTaskForLocation(Location location, Runnable task) {
        return runTaskForRegion(location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4, task);
    }

    public static BukkitTask runTaskForLocationLater(Location location, Runnable task, long delayTicks) {
        return runTaskForRegionLater(location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4,
                task, delayTicks);
    }

    /** Runs immediately when the caller already owns the chunk, otherwise schedules it. */
    public static void executeForRegion(World world, int chunkX, int chunkZ, Runnable task) {
        if (isOwned(world, chunkX, chunkZ)) {
            guarded(task).run();
        } else {
            runTaskForRegion(world, chunkX, chunkZ, task);
        }
    }

    // ─── Work on one entity ─────────────────────────────────────────────

    /**
     * Runs next tick on the thread that owns the entity, following it if it moves
     * between regions. Does nothing if the entity is removed first.
     */
    public static BukkitTask runTaskForEntity(Entity entity, Runnable task) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(entityRun, call(entityGetScheduler, entity), plugin(), consumer(task), null), true);
        }
        return runTask(task);
    }

    public static BukkitTask runTaskForEntityLater(Entity entity, Runnable task, long delayTicks) {
        if (!canSchedule()) {
            return CANCELLED;
        }
        if (PlatformDetector.isFolia()) {
            return wrap(call(entityRunDelayed, call(entityGetScheduler, entity), plugin(),
                    consumer(task), null, atLeastOne(delayTicks)), true);
        }
        return runTaskLater(task, delayTicks);
    }

    /** Runs immediately when the caller already owns the entity, otherwise schedules it. */
    public static void executeForEntity(Entity entity, Runnable task) {
        if (isOwned(entity)) {
            guarded(task).run();
        } else {
            runTaskForEntity(entity, task);
        }
    }

    /** Teleports safely on every platform. Synchronous teleports throw on Folia. */
    public static void teleport(Player player, Location target) {
        if (PlatformDetector.isFolia()) {
            executeForEntity(player, () -> call(teleportAsync, player, target));
        } else {
            executeForEntity(player, () -> player.teleport(target));
        }
    }

    // ─── Ownership ──────────────────────────────────────────────────────

    /** True when the current thread may read and modify this chunk's contents. */
    public static boolean isOwned(World world, int chunkX, int chunkZ) {
        if (PlatformDetector.isFolia()) {
            return Boolean.TRUE.equals(call(ownsChunk, null, world, chunkX, chunkZ));
        }
        return Bukkit.isPrimaryThread();
    }

    /** True when the current thread may read and modify this entity. */
    public static boolean isOwned(Entity entity) {
        if (PlatformDetector.isFolia()) {
            return Boolean.TRUE.equals(call(ownsEntity, null, entity));
        }
        return Bukkit.isPrimaryThread();
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    /** Cancels every task of this plugin. Safe on all platforms, also during shutdown. */
    public static void cancelAllTasks() {
        if (PlatformDetector.isFolia()) {
            if (foliaInitialized) {
                // Region and entity tasks are dropped by the server once the plugin is disabled.
                call(globalCancel, globalScheduler, plugin());
                call(asyncCancel, asyncScheduler, plugin());
            }
            return;
        }
        Bukkit.getScheduler().cancelTasks(plugin());
    }

    public static String getSchedulerInfo() {
        return PlatformDetector.isFolia() ? "Regionised scheduler" : "Bukkit scheduler";
    }

    // ─── Internals ──────────────────────────────────────────────────────

    private static Plugin plugin() {
        return LagXpert.getInstance();
    }

    /** Schedulers reject tasks from a disabled plugin; treat that as "nothing to do". */
    private static boolean canSchedule() {
        Plugin plugin = plugin();
        return plugin != null && plugin.isEnabled();
    }

    /** Folia rejects delays and periods below one tick. */
    private static long atLeastOne(long ticks) {
        return Math.max(1L, ticks);
    }

    private static Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Exception | LinkageError e) {
                LagXpert.getInstance().getLogger().log(Level.WARNING, "A LagXpert task failed", e);
            }
        };
    }

    private static Consumer<Object> consumer(Runnable task) {
        Runnable safe = guarded(task);
        return ignored -> safe.run();
    }

    private static Object call(Method method, Object target, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            throw new IllegalStateException(method.getName() + " failed: " + cause, cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(method.getName() + " is not accessible", e);
        }
    }

    /** An entity scheduler returns null when the entity is already gone. */
    private static BukkitTask wrap(Object foliaTask, boolean sync) {
        return foliaTask == null ? CANCELLED : new FoliaTask(foliaTask, sync);
    }

    private static final BukkitTask CANCELLED = new BukkitTask() {
        @Override public int getTaskId() { return -1; }
        @Override public Plugin getOwner() { return LagXpert.getInstance(); }
        @Override public boolean isSync() { return true; }
        @Override public boolean isCancelled() { return true; }
        @Override public void cancel() { }
    };

    /** Presents a Folia task through the BukkitTask interface the plugin already uses. */
    private static final class FoliaTask implements BukkitTask {
        private final Object task;
        private final boolean sync;
        private volatile boolean cancelled;

        FoliaTask(Object task, boolean sync) {
            this.task = task;
            this.sync = sync;
        }

        @Override public int getTaskId() { return -1; }
        @Override public Plugin getOwner() { return LagXpert.getInstance(); }
        @Override public boolean isSync() { return sync; }
        @Override public boolean isCancelled() { return cancelled; }

        @Override
        public void cancel() {
            if (!cancelled) {
                cancelled = true;
                call(taskCancel, task);
            }
        }
    }
}
