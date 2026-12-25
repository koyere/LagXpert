package me.koyere.lagxpert.system;

import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wither;
import org.bukkit.entity.WitherSkull;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keeps very large blasts from freezing the server. It only ever weakens an
 * explosion; anything within the configured limits behaves as in vanilla.
 */
public class ExplosionController implements Listener {

    /** Primed TNT of a chunk is counted at most this often, however many explode. */
    private static final long RECOUNT_NANOS = 250_000_000L;
    private static final long FORGET_NANOS = 5_000_000_000L;
    private static final int PRUNE_AT = 256;

    private volatile boolean enabled;
    private volatile boolean preventChainReaction;
    private volatile int maxPrimedTntPerChunk;
    private volatile float maxYield;
    private volatile Set<String> disabledWorlds = Collections.emptySet();

    private volatile float maxTntRadius;
    private volatile float maxCreeperRadius;
    private volatile float maxCrystalRadius;
    private volatile float maxFireballRadius;
    private volatile float maxWitherRadius;
    private volatile float maxOtherRadius;

    /** World to chunk key to count. A chunk's entry is only used by the thread that owns it. */
    private final Map<UUID, Map<Long, TntCount>> tntCounts = new ConcurrentHashMap<>();

    private final Summary capped = new Summary(ActionLogger.ActionType.EXPLOSION_LIMITED);
    private final Summary chainsStopped = new Summary(ActionLogger.ActionType.EXPLOSION_LIMITED);
    private final Summary fizzled = new Summary(ActionLogger.ActionType.EXPLOSION_BLOCKED);

    public ExplosionController() {
        reloadConfig();
    }

    public synchronized void reloadConfig() {
        FileConfiguration config = YamlFiles.load("explosions.yml");

        preventChainReaction = config.getBoolean("settings.prevent-chain-reaction", true);
        maxPrimedTntPerChunk = Math.max(1, config.getInt("settings.max-primed-tnt-per-chunk", 400));
        maxYield = config.getBoolean("settings.disable-explosion-drops", false) ? 0.0f
                : (float) Math.max(0.0, Math.min(1.0, config.getDouble("settings.drop-chance", 1.0)));

        maxTntRadius = radius(config, "tnt", 8.0);
        maxCreeperRadius = radius(config, "creeper", 6.0);
        maxCrystalRadius = radius(config, "crystal", 8.0);
        maxFireballRadius = radius(config, "fireball", 8.0);
        maxWitherRadius = radius(config, "wither", 10.0);
        maxOtherRadius = radius(config, "other", 12.0);

        Set<String> worlds = new HashSet<>();
        for (String world : config.getStringList("disabled-worlds")) {
            worlds.add(world.toLowerCase(Locale.ROOT));
        }
        disabledWorlds = worlds;
        enabled = config.getBoolean("enabled", true);
    }

    private static float radius(FileConfiguration config, String key, double fallback) {
        return (float) Math.max(0.0, config.getDouble("radius-limits." + key, fallback));
    }

    // ─── Before the blast ───────────────────────────────────────────────

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExplosionPrime(ExplosionPrimeEvent event) {
        Entity entity = event.getEntity();
        if (!isActiveIn(entity.getWorld())) {
            return;
        }

        if (preventChainReaction && entity instanceof TNTPrimed) {
            TntCount tnt = primedTnt(entity.getLocation());
            // Far over the limit the blast itself would freeze the server: the excess burns out.
            if (tnt.count > maxPrimedTntPerChunk * 2L) {
                tnt.count--;
                event.setCancelled(true);
                fizzled.add(entity.getLocation(), "Primed TNT burned out without exploding");
                return;
            }
        }

        float limit = limitFor(entity);
        if (event.getRadius() > limit) {
            event.setRadius(limit);
            capped.add(entity.getLocation(), "Explosions reduced to the configured radius");
        }
    }

    private float limitFor(Entity entity) {
        if (entity instanceof TNTPrimed) {
            return maxTntRadius;
        }
        if (entity instanceof Creeper) {
            // A charged creeper explodes with twice the radius.
            return ((Creeper) entity).isPowered() ? maxCreeperRadius * 2 : maxCreeperRadius;
        }
        if (entity instanceof EnderCrystal) {
            return maxCrystalRadius;
        }
        if (entity instanceof Wither || entity instanceof WitherSkull) {
            return maxWitherRadius;
        }
        return entity instanceof Fireball ? maxFireballRadius : maxOtherRadius;
    }

    // ─── Block damage ───────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (isActiveIn(event.getLocation().getWorld())) {
            if (event.getYield() > maxYield) {
                event.setYield(maxYield);
            }
            stopChain(event.getLocation(), event.blockList());
        }
    }

    /** Beds, respawn anchors and explosions created by plugins. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (isActiveIn(event.getBlock().getWorld())) {
            if (event.getYield() > maxYield) {
                event.setYield(maxYield);
            }
            stopChain(event.getBlock().getLocation(), event.blockList());
        }
    }

    /**
     * While a chunk holds too much primed TNT, explosions leave TNT blocks intact
     * instead of igniting them. Nothing is lost: the blocks can be lit again later.
     */
    private void stopChain(Location location, List<Block> blocks) {
        if (!preventChainReaction || blocks.isEmpty()
                || primedTnt(location).count <= maxPrimedTntPerChunk) {
            return;
        }
        if (blocks.removeIf(block -> block.getType() == Material.TNT)) {
            chainsStopped.add(location, "Explosions kept from igniting more TNT");
        }
    }

    // ─── Counting ───────────────────────────────────────────────────────

    private static final class TntCount {
        private int count;
        private volatile long countedAt;
    }

    /** Must run on the thread that owns the location. */
    private TntCount primedTnt(Location location) {
        World world = location.getWorld();
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;
        Map<Long, TntCount> chunks = tntCounts.computeIfAbsent(world.getUID(), id -> new ConcurrentHashMap<>());
        long now = System.nanoTime();

        TntCount known = chunks.get(key(chunkX, chunkZ));
        if (known != null && now - known.countedAt < RECOUNT_NANOS) {
            return known;
        }
        if (known == null) {
            if (chunks.size() >= PRUNE_AT) {
                chunks.values().removeIf(old -> now - old.countedAt > FORGET_NANOS);
            }
            known = new TntCount();
        }
        int count = 0;
        if (world.isChunkLoaded(chunkX, chunkZ)) {
            for (Entity entity : world.getChunkAt(chunkX, chunkZ).getEntities()) {
                if (entity instanceof TNTPrimed) {
                    count++;
                }
            }
        }
        known.count = count;
        known.countedAt = now;
        chunks.put(key(chunkX, chunkZ), known);
        return known;
    }

    private static long key(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }

    /** Counts events and writes them as one action log entry instead of one each. */
    private static final class Summary {
        private static final long COLLECT_TICKS = 100L;

        private final ActionLogger.ActionType type;
        private final AtomicInteger pending = new AtomicInteger();

        Summary(ActionLogger.ActionType type) {
            this.type = type;
        }

        void add(Location location, String what) {
            if (pending.getAndIncrement() > 0) {
                return; // Already waiting to be written.
            }
            String world = location.getWorld().getName();
            String chunk = world + "_" + (location.getBlockX() >> 4) + "_" + (location.getBlockZ() >> 4);
            SchedulerWrapper.runTaskLater(() -> {
                int count = pending.getAndSet(0);
                ActionLogger.getInstance().log(type, world, chunk, what + ": " + count, count, "auto", true, 0);
            }, COLLECT_TICKS);
        }
    }

    private boolean isActiveIn(World world) {
        return enabled && !disabledWorlds.contains(world.getName().toLowerCase(Locale.ROOT));
    }
}
