package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * Keeps every loaded chunk at or below its mob limit.
 *
 * Mobs that come back by themselves are removed first. Farm animals only when the
 * owner allows it, and anything that belongs to a player or plugin never. A chunk
 * over its limit is trimmed a few mobs per tick until it fits.
 */
public class SmartMobManager {

    private static final SmartMobManager INSTANCE = new SmartMobManager();

    private static final String LIMIT_PERMISSION = "lagxpert.limits.mobs.";
    private static final String BYPASS_PERMISSION = "lagxpert.bypass.mobs";

    /** Reading every permission of a player is slow, and spawns ask many times per second. */
    private static final long PLAYER_LIMIT_CACHE_MS = 5_000L;

    /** A sweep that has not finished after this long is considered lost. */
    private static final long SWEEP_STALE_MS = 600_000L;

    private final AtomicInteger totalMobsRemoved = new AtomicInteger();
    private final AtomicInteger protectedMobsSkipped = new AtomicInteger();

    /** Chunk -> time until which it is left alone. */
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final Set<String> activeChunks = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PlayerLimit> playerLimits = new ConcurrentHashMap<>();

    private final AtomicLong sweepStartedAt = new AtomicLong();
    private volatile BukkitTask scanTask;

    private SmartMobManager() {
    }

    public static SmartMobManager getInstance() {
        return INSTANCE;
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    /** Starts the periodic scan, or restarts it with the current settings. */
    public void startManagement() {
        stopManagement();
        if (!isEnabled()) {
            return;
        }
        int interval = ConfigManager.getMobScanIntervalTicks();
        scanTask = SchedulerWrapper.runTaskTimer(this::scheduledSweep, 100L, interval);
    }

    public void stopManagement() {
        BukkitTask task = scanTask;
        scanTask = null;
        if (task != null) {
            task.cancel();
        }
        sweepStartedAt.set(0L);
    }

    private static boolean isEnabled() {
        return ConfigManager.isMobsModuleEnabled() && ConfigManager.isAutoMobRemovalEnabled();
    }

    // ─── Sweeps ─────────────────────────────────────────────────────────

    private void scheduledSweep() {
        long now = System.currentTimeMillis();
        long startedAt = sweepStartedAt.get();
        if (!isEnabled() || (startedAt != 0L && now - startedAt < SWEEP_STALE_MS)) {
            return;
        }
        sweepStartedAt.set(now);
        sweepAll(false, removed -> {
            sweepStartedAt.set(0L);
            forgetExpired();
            if (removed > 0 && ConfigManager.isDebugEnabled()) {
                LagXpert.getInstance().getLogger().info("Removed " + removed + " excess mobs.");
            }
        });
    }

    /**
     * Trims every loaded chunk now, ignoring the per-chunk cooldown.
     *
     * @param onComplete receives the number of mobs really removed, on the global thread
     */
    public void sweep(IntConsumer onComplete) {
        if (!isEnabled()) {
            if (onComplete != null) {
                onComplete.accept(0);
            }
            return;
        }
        sweepAll(true, onComplete);
    }

    private void sweepAll(boolean ignoreCooldown, IntConsumer onComplete) {
        List<World> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (isWorldEnabled(world) && ConfigManager.getMaxMobsPerChunk(world) > 0) {
                worlds.add(world);
            }
        }
        Tally tally = new Tally(onComplete);
        RegionizedSweeper.sweep(worlds, "mob-limits",
                chunk -> trimChunk(chunk, ignoreCooldown, tally),
                result -> tally.finish(0));
    }

    private void forgetExpired() {
        long now = System.currentTimeMillis();
        cooldowns.values().removeIf(until -> until <= now);
        playerLimits.values().removeIf(limit -> limit.expiresAt <= now);
    }

    /**
     * Trims one chunk now, for commands and other tasks. Large excesses continue
     * over the next ticks.
     *
     * @return mobs removed during this call; 0 when the caller is on another
     *         region's thread and the work had to be scheduled
     */
    public int processChunkImmediately(Chunk chunk) {
        if (!isEnabled() || !isWorldEnabled(chunk.getWorld())) {
            return 0;
        }
        if (!SchedulerWrapper.isOwned(chunk.getWorld(), chunk.getX(), chunk.getZ())) {
            SchedulerWrapper.runTaskForChunk(chunk, () -> trimIfLoaded(chunk, true));
            return 0;
        }
        return trimChunk(chunk, true, new Tally(null));
    }

    /** Asks for a trim next tick unless the chunk was handled recently. Cheap enough for events. */
    public void requestTrim(Chunk chunk) {
        if (isEnabled() && isWorldEnabled(chunk.getWorld()) && !isCoolingDown(chunkKey(chunk))) {
            SchedulerWrapper.runTaskForChunk(chunk, () -> trimIfLoaded(chunk, false));
        }
    }

    private void trimIfLoaded(Chunk chunk, boolean ignoreCooldown) {
        if (chunk.isLoaded()) {
            trimChunk(chunk, ignoreCooldown, new Tally(null));
        }
    }

    private boolean isCoolingDown(String key) {
        Long until = cooldowns.get(key);
        return until != null && System.currentTimeMillis() < until;
    }

    // ─── Trimming one chunk ─────────────────────────────────────────────

    private int trimChunk(Chunk chunk, boolean ignoreCooldown, Tally tally) {
        Entity[] entities = EntityProtection.loadedEntities(chunk);
        if (entities.length == 0) {
            return 0;
        }

        List<Mob> mobs = new ArrayList<>(entities.length);
        List<Player> players = new ArrayList<>(2);
        for (Entity entity : entities) {
            if (entity instanceof Mob) {
                mobs.add((Mob) entity);
            } else if (entity instanceof Player) {
                players.add((Player) entity);
            }
        }

        int limit = resolveLimit(chunk.getWorld(), players);
        if (limit <= 0 || mobs.size() <= limit) {
            return 0;
        }

        String key = chunkKey(chunk);
        if ((!ignoreCooldown && isCoolingDown(key)) || !activeChunks.add(key)) {
            return 0;
        }

        Trim trim;
        try {
            cooldowns.put(key, System.currentTimeMillis() + ConfigManager.getMobChunkCooldownSeconds() * 1000L);
            trim = new Trim(chunk, key, selectVictims(mobs, mobs.size() - limit), mobs.size(), limit, players, tally);
        } catch (RuntimeException e) {
            activeChunks.remove(key);
            throw e;
        }
        if (trim.victims.isEmpty()) {
            activeChunks.remove(key);
            return 0;
        }
        tally.start();
        return removeBatch(trim);
    }

    private List<Mob> selectVictims(List<Mob> mobs, int excess) {
        Set<String> protectedTypes = new HashSet<>();
        for (String type : ConfigManager.getProtectedMobTypes()) {
            protectedTypes.add(type.toUpperCase(Locale.ROOT));
        }
        boolean farmAnimals = ConfigManager.shouldRemoveFarmAnimals();

        List<Mob> expendable = new ArrayList<>();
        List<Mob> passive = new ArrayList<>();
        for (Mob mob : mobs) {
            EntityProtection.Kind kind = EntityProtection.kindOf(mob);
            if (kind == EntityProtection.Kind.PRECIOUS
                    || (kind == EntityProtection.Kind.PASSIVE && !farmAnimals)
                    || protectedTypes.contains(mob.getType().name())
                    || isProtected(mob)) {
                continue;
            }
            (kind == EntityProtection.Kind.EXPENDABLE ? expendable : passive).add(mob);
        }
        protectedMobsSkipped.addAndGet(mobs.size() - expendable.size() - passive.size());

        // The ones that have been piling up the longest go first.
        Comparator<Mob> oldestFirst = Comparator.comparingInt(Mob::getTicksLived).reversed();
        expendable.sort(oldestFirst);
        passive.sort(oldestFirst);
        expendable.addAll(passive);
        return expendable.size() <= excess ? expendable : new ArrayList<>(expendable.subList(0, excess));
    }

    /** Cheap checks first: this runs for every mob of an overcrowded chunk. */
    private static boolean isProtected(Mob mob) {
        return EntityProtection.isKeptByGame(mob)
                || EntityProtection.isRidingOrRidden(mob)
                || (ConfigManager.shouldProtectNamedMobs() && EntityProtection.isNamed(mob))
                || (ConfigManager.shouldProtectTamedMobs() && EntityProtection.isTamed(mob))
                || (ConfigManager.shouldProtectLeashedMobs() && EntityProtection.isLeashed(mob))
                || EntityProtection.isStaged(mob)
                || (ConfigManager.shouldProtectPluginMobs() && EntityProtection.hasForeignData(mob))
                || (ConfigManager.shouldProtectEquippedMobs() && EntityProtection.hasValuableGear(mob));
    }

    /** Removes the next few mobs and continues next tick until the list is done. */
    private int removeBatch(Trim trim) {
        boolean firstBatch = trim.next == 0;
        int end = Math.min(trim.next + ConfigManager.getMobRemovalsPerTick(), trim.victims.size());
        int removedNow = 0;
        boolean continues = false;
        try {
            while (trim.next < end) {
                Mob mob = trim.victims.get(trim.next++);
                // Between batches a mob may have moved to another region, been tamed or named.
                if (!firstBatch && (!SchedulerWrapper.isOwned(mob) || isProtected(mob))) {
                    continue;
                }
                if (mob.isValid()) {
                    mob.remove();
                    removedNow++;
                }
            }
            if (trim.next < trim.victims.size()) {
                continues = !SchedulerWrapper.runTaskForRegionLater(trim.world, trim.chunkX, trim.chunkZ,
                        () -> removeBatch(trim), 1L).isCancelled();
            }
        } finally {
            trim.removed += removedNow;
            totalMobsRemoved.addAndGet(removedNow);
            if (!continues) {
                finish(trim);
            }
        }
        return removedNow;
    }

    private void finish(Trim trim) {
        activeChunks.remove(trim.key);
        trim.tally.finish(trim.removed);
        if (trim.removed == 0) {
            return;
        }
        boolean strained = EmergencyController.getInstance().getCurrentState()
                != EmergencyController.ServerState.NORMAL;
        ActionLogger.getInstance().log(ActionLogger.ActionType.MOB_REMOVED_BULK,
                trim.world.getName(), trim.key,
                trim.removed + " surplus mobs removed at " + ((trim.chunkX << 4) + 8) + " " + ((trim.chunkZ << 4) + 8)
                        + " in " + trim.world.getName() + " (" + trim.original + " in the chunk, limit " + trim.limit + ")",
                trim.removed, strained ? "emergency" : "auto", true, 0);
        if (ConfigManager.shouldNotifyMobRemoval()) {
            notifyPlayers(trim);
        }
    }

    private static void notifyPlayers(Trim trim) {
        String permission = ConfigManager.getMobRemovalNotificationPermission();
        String message = null;
        for (Player player : trim.players) {
            if (permission != null && !permission.isEmpty() && !player.hasPermission(permission)) {
                continue;
            }
            if (message == null) {
                message = MessageManager.color(ConfigManager.getMobRemovalNotificationMessage()
                        .replace("{removed}", String.valueOf(trim.removed))
                        .replace("{original}", String.valueOf(trim.original))
                        .replace("{limit}", String.valueOf(trim.limit))
                        .replace("{remaining}", String.valueOf(trim.original - trim.removed)));
            }
            player.sendMessage(message);
        }
    }

    // ─── Limits ─────────────────────────────────────────────────────────

    /**
     * The mob limit in force for a chunk right now, or 0 when there is none.
     *
     * A player in the chunk with the bypass permission lifts it, and a
     * 'lagxpert.limits.mobs.N' permission replaces it. Otherwise it is the
     * configured limit, tightened while the server is under load.
     */
    public int resolveLimit(World world, Collection<Player> playersInChunk) {
        if (ConfigManager.getMaxMobsPerChunk(world) <= 0) {
            return 0;
        }
        int personalLimit = 0;
        for (Player player : playersInChunk) {
            PlayerLimit limit = limitOf(player);
            if (limit.bypass) {
                return 0;
            }
            personalLimit = Math.max(personalLimit, limit.mobs);
        }
        return personalLimit > 0
                ? personalLimit : AdaptiveThresholdEngine.getInstance().getEffectiveMobLimit(world);
    }

    public boolean hasBypass(Player player) {
        return limitOf(player).bypass;
    }

    public void forgetPlayer(UUID playerId) {
        playerLimits.remove(playerId);
    }

    private PlayerLimit limitOf(Player player) {
        long now = System.currentTimeMillis();
        PlayerLimit cached = playerLimits.get(player.getUniqueId());
        if (cached != null && now < cached.expiresAt) {
            return cached;
        }
        int highest = 0;
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            String permission = info.getPermission();
            if (info.getValue() && permission.startsWith(LIMIT_PERMISSION)) {
                try {
                    highest = Math.max(highest, Integer.parseInt(permission.substring(LIMIT_PERMISSION.length())));
                } catch (NumberFormatException ignored) {
                    // Not a number, for example the wildcard.
                }
            }
        }
        PlayerLimit fresh = new PlayerLimit(player.hasPermission(BYPASS_PERMISSION), highest,
                now + PLAYER_LIMIT_CACHE_MS);
        playerLimits.put(player.getUniqueId(), fresh);
        return fresh;
    }

    private static boolean isWorldEnabled(World world) {
        for (String name : ConfigManager.getMobManagementEnabledWorlds()) {
            if (name.equalsIgnoreCase("all") || name.equalsIgnoreCase(world.getName())) {
                return true;
            }
        }
        return false;
    }

    private static String chunkKey(Chunk chunk) {
        return chunk.getWorld().getName() + "_" + chunk.getX() + "_" + chunk.getZ();
    }

    // ─── Statistics ─────────────────────────────────────────────────────

    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("total_mobs_removed", totalMobsRemoved.get());
        stats.put("protected_mobs_skipped", protectedMobsSkipped.get());
        stats.put("chunks_tracked", cooldowns.size());
        stats.put("active_chunk_tasks", activeChunks.size());
        return stats;
    }

    public void resetStatistics() {
        totalMobsRemoved.set(0);
        protectedMobsSkipped.set(0);
    }

    // ─── Data holders ───────────────────────────────────────────────────

    private static final class PlayerLimit {
        private final boolean bypass;
        private final int mobs;
        private final long expiresAt;

        PlayerLimit(boolean bypass, int mobs, long expiresAt) {
            this.bypass = bypass;
            this.mobs = mobs;
            this.expiresAt = expiresAt;
        }
    }

    /** One overcrowded chunk being brought back to its limit. Used by one thread at a time. */
    private static final class Trim {
        private final World world;
        private final int chunkX;
        private final int chunkZ;
        private final String key;
        private final List<Mob> victims;
        private final int original;
        private final int limit;
        private final List<Player> players;
        private final Tally tally;
        private int next;
        private int removed;

        Trim(Chunk chunk, String key, List<Mob> victims, int original, int limit, List<Player> players, Tally tally) {
            this.world = chunk.getWorld();
            this.chunkX = chunk.getX();
            this.chunkZ = chunk.getZ();
            this.key = key;
            this.victims = victims;
            this.original = original;
            this.limit = limit;
            this.players = players;
            this.tally = tally;
        }
    }

    /** Adds up removals that finish on different ticks and threads, then reports once. */
    private static final class Tally {
        private final AtomicInteger open = new AtomicInteger(1);
        private final AtomicInteger removed = new AtomicInteger();
        private final IntConsumer onComplete;

        Tally(IntConsumer onComplete) {
            this.onComplete = onComplete;
        }

        void start() {
            open.incrementAndGet();
        }

        void finish(int count) {
            removed.addAndGet(count);
            if (open.decrementAndGet() == 0 && onComplete != null) {
                SchedulerWrapper.runTask(() -> onComplete.accept(removed.get()));
            }
        }
    }
}
