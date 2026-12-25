package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.monitoring.TPSMonitor;
import me.koyere.lagxpert.system.ChunkInspector.ChunkContents;
import me.koyere.lagxpert.system.ChunkInspector.Metric;
import me.koyere.lagxpert.utils.ChunkBlockCounter;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Finds out what is slowing the server down and what the owner can do about it.
 *
 * Entities and block entities of all loaded chunks are counted on the threads that
 * own them, spread over several ticks. Pistons, observers and TNT need the blocks of
 * a chunk, so they are only counted in the busiest ones, from snapshots and off the
 * main thread. The counts and the live measurements are then turned into findings.
 */
public final class LagDiagnosticsEngine {

    /** A report is reused for this long unless a new scan is requested. */
    private static final long REPORT_LIFETIME_MS = 30_000L;
    /** After this time a scan that never answered is given up, so a new one can start. */
    private static final long SCAN_TIMEOUT_MS = 120_000L;
    private static final int BLOCK_SCAN_CHUNKS = 40;
    private static final int KEPT_CHUNKS = 200;
    private static final double INTERESTING_LOAD = 0.75;

    private static LagDiagnosticsEngine instance;

    private volatile DiagnosticsReport lastReport;
    private final List<Consumer<DiagnosticsReport>> waiting = new ArrayList<>();
    private Scan running;

    public enum Severity { INFO, WARNING, CRITICAL }

    /** One conclusion: what it is, what it means, where, and what to do. */
    public static final class Finding {
        private final String id;
        private final Severity severity;
        private final Map<String, Object> values;
        private final List<ChunkContents> places;

        private Finding(String id, Severity severity, Map<String, Object> values, List<ChunkContents> places) {
            this.id = id;
            this.severity = severity;
            this.values = values;
            this.places = places;
        }

        public String getId() { return id; }
        public Severity getSeverity() { return severity; }
        public String getTitle() { return MessageManager.getFormatted("diagnose." + id + ".title", values); }
        public String getMeaning() { return MessageManager.getFormatted("diagnose." + id + ".meaning", values); }

        /** What to do, best option first. Commands are written as [/command]. */
        public List<String> getAdvice() {
            return MessageManager.getListOrDefault("diagnose." + id + ".advice", null, values);
        }

        /** The chunks this is about, worst first. May be empty. */
        public List<ChunkContents> getPlaces() { return places; }
    }

    public static final class DiagnosticsReport {
        private final long createdAt = System.currentTimeMillis();
        private final ServerHealth health;
        private final long durationMs;
        private final int chunks;
        private final int players;
        private final int entities;
        private final int mobs;
        private final int items;
        private final Map<String, int[]> worlds;
        private final List<ChunkContents> hotspots;
        private final List<Finding> findings;

        private DiagnosticsReport(Scan scan, ServerHealth health, List<ChunkContents> hotspots,
                                  List<Finding> findings) {
            this.health = health;
            this.durationMs = createdAt - scan.startedAt;
            this.chunks = scan.chunks.get();
            this.players = Bukkit.getOnlinePlayers().size();
            this.entities = scan.entities.get();
            this.mobs = scan.mobs.get();
            this.items = scan.items.get();
            this.worlds = new TreeMap<>(scan.worldTotals);
            this.hotspots = Collections.unmodifiableList(hotspots);
            this.findings = Collections.unmodifiableList(findings);
        }

        public ServerHealth getHealth() { return health; }
        public long getAgeSeconds() { return (System.currentTimeMillis() - createdAt) / 1000; }
        public long getDurationMs() { return durationMs; }
        public int getChunks() { return chunks; }
        public int getPlayers() { return players; }
        public int getEntities() { return entities; }
        public int getMobs() { return mobs; }
        public int getItems() { return items; }

        /** World name to {chunks, entities}. */
        public Map<String, int[]> getWorlds() { return worlds; }

        /** The busiest chunks, worst first. */
        public List<ChunkContents> getHotspots() { return hotspots; }

        /** Most important first. */
        public List<Finding> getFindings() { return findings; }
    }

    private static final class Scan {
        final long startedAt = System.currentTimeMillis();
        final AtomicInteger chunks = new AtomicInteger();
        final AtomicInteger entities = new AtomicInteger();
        final AtomicInteger mobs = new AtomicInteger();
        final AtomicInteger items = new AtomicInteger();
        final AtomicInteger villagers = new AtomicInteger();
        final AtomicInteger hoppers = new AtomicInteger();
        final Map<String, int[]> worldTotals = new ConcurrentHashMap<>();
        final Queue<ChunkContents> busy = new ConcurrentLinkedQueue<>();
    }

    private LagDiagnosticsEngine() {
    }

    public static synchronized LagDiagnosticsEngine getInstance() {
        if (instance == null) {
            instance = new LagDiagnosticsEngine();
        }
        return instance;
    }

    /** The last report, however old, or null. */
    public DiagnosticsReport getLastReport() {
        return lastReport;
    }

    public void invalidateCache() {
        lastReport = null;
    }

    /**
     * Delivers a report on the global thread. A recent one is reused unless force is
     * set, and requests made during a scan share its result.
     */
    public void requestReport(boolean force, Consumer<DiagnosticsReport> callback) {
        DiagnosticsReport recent = lastReport;
        if (!force && recent != null && recent.getAgeSeconds() * 1000 < REPORT_LIFETIME_MS) {
            SchedulerWrapper.runTask(() -> callback.accept(recent));
            return;
        }
        Scan scan;
        synchronized (this) {
            waiting.add(callback);
            if (running != null && System.currentTimeMillis() - running.startedAt < SCAN_TIMEOUT_MS) {
                return;
            }
            scan = new Scan();
            running = scan;
        }
        SchedulerWrapper.runTask(() -> start(scan));
    }

    private void start(Scan scan) {
        List<World> worlds = new ArrayList<>(Bukkit.getWorlds());
        Map<World, Map<Metric, Integer>> limits = new HashMap<>();
        worlds.forEach(world -> limits.put(world, ChunkInspector.limitsOf(world)));

        RegionizedSweeper.sweep(worlds, "diagnose", chunk -> {
            ChunkContents contents = ChunkInspector.inspect(chunk, false, limits.get(chunk.getWorld()));
            record(scan, contents);
            if (load(contents) >= INTERESTING_LOAD || ChunkInspector.hasCountedMachines(chunk)) {
                scan.busy.add(contents);
            }
            return 1;
        }, result -> countBlocks(scan));
    }

    private static void record(Scan scan, ChunkContents contents) {
        scan.chunks.incrementAndGet();
        scan.entities.addAndGet(contents.getEntities());
        scan.mobs.addAndGet(contents.getCount(Metric.MOBS));
        scan.items.addAndGet(contents.getItems());
        scan.villagers.addAndGet(contents.getVillagers());
        scan.hoppers.addAndGet(contents.getCount(Metric.HOPPERS));
        scan.worldTotals.merge(contents.getWorld(), new int[]{1, contents.getEntities()},
                (a, b) -> new int[]{a[0] + b[0], a[1] + b[1]});
    }

    /** Relative weight of a chunk: 1 is about one limit fully used. */
    private static double load(ChunkContents contents) {
        double load = contents.getItems() / 100.0 + contents.getVillagers() / 20.0
                + contents.getRedstoneRate() / Math.max(1, RedstoneCircuitTracker.getChangeLimitPerSecond());
        for (Map.Entry<Metric, int[]> entry : contents.getPresent().entrySet()) {
            int limit = entry.getValue()[1];
            // Without a limit, compare with a value that is clearly high.
            double used = entry.getValue()[0] / (double) (limit > 0 ? limit : 50);
            Metric metric = entry.getKey();
            load += used * (metric == Metric.MOBS ? 1.5 : metric == Metric.HOPPERS ? 1.0 : 0.3);
        }
        return load;
    }

    /** Second pass: pistons, observers and TNT of the busiest chunks. */
    private void countBlocks(Scan scan) {
        List<ChunkContents> busiest = sorted(scan.busy);
        List<ChunkContents> targets = busiest.subList(0, Math.min(BLOCK_SCAN_CHUNKS, busiest.size()));
        if (targets.isEmpty()) {
            finish(scan, busiest);
            return;
        }
        AtomicInteger remaining = new AtomicInteger(targets.size());
        Runnable done = () -> {
            if (remaining.decrementAndGet() == 0) {
                SchedulerWrapper.runTask(() -> finish(scan, sorted(busiest)));
            }
        };
        for (ChunkContents contents : new ArrayList<>(targets)) {
            World world = Bukkit.getWorld(contents.getWorld());
            if (world == null) {
                done.run();
                continue;
            }
            SchedulerWrapper.runTaskForRegion(world, contents.getX(), contents.getZ(), () -> {
                if (!world.isChunkLoaded(contents.getX(), contents.getZ())) {
                    done.run();
                    return;
                }
                ChunkSnapshot snapshot = world.getChunkAt(contents.getX(), contents.getZ())
                        .getChunkSnapshot(false, false, false);
                int min = world.getMinHeight();
                int max = world.getMaxHeight();
                SchedulerWrapper.runTaskAsynchronously(() -> {
                    try {
                        Map<Material, Integer> blocks = ChunkBlockCounter.countInSnapshot(snapshot, min, max);
                        contents.add(Metric.PISTONS, blocks.getOrDefault(Material.PISTON, 0)
                                + blocks.getOrDefault(Material.STICKY_PISTON, 0));
                        contents.add(Metric.OBSERVERS, blocks.getOrDefault(Material.OBSERVER, 0));
                        contents.add(Metric.TNT, blocks.getOrDefault(Material.TNT, 0));
                    } finally {
                        done.run();
                    }
                });
            });
        }
    }

    private static List<ChunkContents> sorted(Iterable<ChunkContents> chunks) {
        Map<ChunkContents, Double> loads = new HashMap<>();
        chunks.forEach(chunk -> loads.put(chunk, load(chunk)));
        List<ChunkContents> result = new ArrayList<>(loads.keySet());
        result.sort(Comparator.comparing((ChunkContents chunk) -> loads.get(chunk)).reversed());
        return result.size() > KEPT_CHUNKS ? new ArrayList<>(result.subList(0, KEPT_CHUNKS)) : result;
    }

    private void finish(Scan scan, List<ChunkContents> hotspots) {
        DiagnosticsReport report;
        List<Consumer<DiagnosticsReport>> callbacks;
        ServerHealth health = ServerHealth.now();
        List<Finding> findings = new Analysis(scan, health, hotspots).run();
        report = new DiagnosticsReport(scan, health, hotspots, findings);
        synchronized (this) {
            if (running != scan) {
                return; // Timed out and replaced by a newer scan.
            }
            running = null;
            lastReport = report;
            callbacks = new ArrayList<>(waiting);
            waiting.clear();
        }
        for (Consumer<DiagnosticsReport> callback : callbacks) {
            try {
                callback.accept(report);
            } catch (RuntimeException e) {
                LagXpert.getInstance().getLogger().log(Level.WARNING, "Could not show the diagnosis", e);
            }
        }
    }

    // ─── From numbers to conclusions ────────────────────────────────────

    private static final class Analysis {

        private static final int MANY_ITEMS = 1500;
        private static final int MANY_VILLAGERS = 200;
        private static final int MANY_HOPPERS = 1500;
        private static final int MANY_ENTITIES = 4000;
        private static final long HOUR = 3_600_000L;

        private final Scan scan;
        private final ServerHealth health;
        private final List<ChunkContents> hotspots;
        private final boolean slow;
        /** Something found is big enough to be the reason for slow ticks. */
        private boolean explained;
        private final List<Finding> findings = new ArrayList<>();

        Analysis(Scan scan, ServerHealth health, List<ChunkContents> hotspots) {
            this.scan = scan;
            this.health = health;
            this.hotspots = hotspots;
            this.slow = health.getLevel() == ServerHealth.Level.STRUGGLING
                    || health.getCause().equals("ticks");
        }

        List<Finding> run() {
            if (!ServerHealth.isMeasured()) {
                add("monitoring-off", Severity.WARNING, none());
            }
            memory();
            overLimit("mob-chunks", Metric.MOBS);
            overLimit("hopper-chunks", Metric.HOPPERS);
            spreadEntities();
            items();
            chunks();
            redstone();
            otherLimits();
            freezes();
            unexplained();
            if (findings.isEmpty()) {
                add("nothing", Severity.INFO, none());
            }
            findings.sort(Comparator.comparing(Finding::getSeverity).reversed());
            return findings;
        }

        private void memory() {
            if (health.getMemory() >= ConfigManager.getMemoryWarningThreshold()) {
                explained = true;
                add("memory", health.getMemory() >= ConfigManager.getMemoryCriticalThreshold()
                                ? Severity.CRITICAL : Severity.WARNING, none(),
                        "memory", Math.round(health.getMemory()),
                        "max", Runtime.getRuntime().maxMemory() / (1024 * 1024));
            }
        }

        private void overLimit(String id, Metric metric) {
            List<ChunkContents> over = new ArrayList<>();
            int surplus = 0;
            for (ChunkContents chunk : hotspots) {
                if (chunk.isOver(metric)) {
                    over.add(chunk);
                    surplus += chunk.getCount(metric) - chunk.getLimit(metric);
                }
            }
            if (over.isEmpty()) {
                return;
            }
            over.sort(Comparator.comparingInt((ChunkContents chunk) -> chunk.getCount(metric)).reversed());
            ChunkContents worst = over.get(0);
            boolean heavy = surplus >= 100 || worst.getCount(metric) >= 3 * worst.getLimit(metric);
            explained |= heavy;
            add(id, slow && heavy ? Severity.CRITICAL : Severity.WARNING, over,
                    "chunks", over.size(), "surplus", surplus, "worst", worst.getCount(metric),
                    "limit", worst.getLimit(metric), "types", worst.describeMobs(3),
                    "share", percent(worst.getCount(metric),
                            metric == Metric.MOBS ? scan.mobs.get() : scan.hoppers.get()));
        }

        /** Many entities without a single bad chunk: no hotspot, a general problem. */
        private void spreadEntities() {
            int mobs = scan.mobs.get();
            explained |= mobs >= MANY_ENTITIES;
            if (mobs >= MANY_ENTITIES || (slow && mobs >= MANY_ENTITIES / 4 && !has("mob-chunks"))) {
                add("many-mobs", slow ? Severity.WARNING : Severity.INFO, none(), "mobs", mobs,
                        "players", Bukkit.getOnlinePlayers().size());
            }
            if (scan.villagers.get() >= MANY_VILLAGERS) {
                List<ChunkContents> places = top(Comparator.comparingInt(ChunkContents::getVillagers));
                places.removeIf(chunk -> chunk.getVillagers() < 5);
                add("villagers", slow ? Severity.WARNING : Severity.INFO, places, "count", scan.villagers.get());
            }
            if (scan.hoppers.get() >= MANY_HOPPERS && !has("hopper-chunks")) {
                List<ChunkContents> places = top(Comparator.comparingInt(chunk -> chunk.getCount(Metric.HOPPERS)));
                add("many-hoppers", slow ? Severity.WARNING : Severity.INFO, places, "count", scan.hoppers.get());
            }
        }

        private void items() {
            if (scan.items.get() >= MANY_ITEMS) {
                List<ChunkContents> places = top(Comparator.comparingInt(ChunkContents::getItems));
                places.removeIf(chunk -> chunk.getItems() < 50);
                add(ConfigManager.isItemCleanerModuleEnabled() ? "items" : "items-cleaner-off",
                        slow ? Severity.WARNING : Severity.INFO, places, "count", scan.items.get());
            }
        }

        private void chunks() {
            int loaded = scan.chunks.get();
            int players = Bukkit.getOnlinePlayers().size();
            int side = 2 * Bukkit.getViewDistance() + 5;
            int expected = players * side * side;
            int warnAt = ConfigManager.getMaxLoadedChunksWarning();
            // Spawn chunks and portals keep some chunks loaded on every server.
            int normal = expected + 1500 * Bukkit.getWorlds().size();
            if (loaded > normal && loaded > 3000) {
                explained = true;
                add("chunks-without-players", slow || health.getCause().equals("memory")
                                ? Severity.WARNING : Severity.INFO, none(),
                        "chunks", loaded, "players", players, "expected", expected);
            } else if ((warnAt > 0 && loaded > warnAt) || (slow && loaded > 5000)) {
                explained = true;
                add("many-chunks", slow ? Severity.WARNING : Severity.INFO, none(), "chunks", loaded,
                        "players", players, "view", Bukkit.getViewDistance());
            }
        }

        private void redstone() {
            double limit = Math.max(1, RedstoneCircuitTracker.getChangeLimitPerSecond());
            List<ChunkContents> busy = new ArrayList<>(hotspots);
            busy.removeIf(chunk -> chunk.getRedstoneRate() < limit * 0.75);
            if (!busy.isEmpty()) {
                busy.sort(Comparator.comparingDouble(ChunkContents::getRedstoneRate).reversed());
                double worst = busy.get(0).getRedstoneRate();
                explained |= worst >= limit;
                add("redstone-now", worst < limit ? Severity.INFO : slow ? Severity.CRITICAL : Severity.WARNING,
                        busy, "chunks", busy.size(), "rate", Math.round(worst));
                return;
            }
            int clocks = 0;
            Map<String, ChunkContents> places = new HashMap<>();
            for (ActionLogger.ActionRecord record
                    : ActionLogger.getInstance().getSince(System.currentTimeMillis() - HOUR)) {
                ActionLogger.ActionType type = record.getType();
                if (type == ActionLogger.ActionType.REDSTONE_DISABLED
                        || type == ActionLogger.ActionType.REDSTONE_CIRCUIT_BROKEN) {
                    clocks++;
                    for (ChunkContents chunk : hotspots) {
                        if ((chunk.getWorld() + "_" + chunk.getX() + "_" + chunk.getZ())
                                .equals(record.getChunkKey())) {
                            places.put(record.getChunkKey(), chunk);
                        }
                    }
                }
            }
            if (clocks > 0) {
                add("redstone", Severity.WARNING, new ArrayList<>(places.values()), "count", clocks);
            }
        }

        /** Storage and machine limits that are exceeded but rarely cost much time. */
        private void otherLimits() {
            List<ChunkContents> places = new ArrayList<>();
            Map<Metric, Integer> exceeded = new TreeMap<>();
            for (ChunkContents chunk : hotspots) {
                boolean any = false;
                for (Metric metric : Metric.values()) {
                    if (metric != Metric.MOBS && metric != Metric.HOPPERS && chunk.isOver(metric)) {
                        exceeded.merge(metric, 1, Integer::sum);
                        any = true;
                    }
                }
                if (any) {
                    places.add(chunk);
                }
            }
            if (!places.isEmpty()) {
                List<String> names = new ArrayList<>();
                exceeded.keySet().forEach(metric -> names.add(metric.getDisplayName()));
                add("other-limits", Severity.INFO, places, "chunks", places.size(),
                        "what", String.join(", ", names));
            }
        }

        private void freezes() {
            if (health.getFreezes() == 0) {
                return;
            }
            boolean memory = health.getMemoryFreezes() * 2 >= health.getFreezes();
            if (memory && has("memory")) {
                return;
            }
            add(memory ? "freezes-memory" : "freezes",
                    health.getFreezes() >= 3 ? Severity.WARNING : Severity.INFO, none(),
                    "count", health.getFreezes(), "cause", lastCause());
        }

        private String lastCause() {
            List<TPSMonitor.LagSpike> spikes =
                    TPSMonitor.getRecentLagSpikes();
            return spikes.isEmpty() ? "-" : spikes.get(spikes.size() - 1).getPossibleCause();
        }

        /** Ticks are slow and nothing above costs enough to be the reason. */
        private void unexplained() {
            if (!slow || explained) {
                return;
            }
            add("unexplained", Severity.CRITICAL, none(), "tps", ServerHealth.one(health.getTps()));
        }

        private List<ChunkContents> top(Comparator<ChunkContents> order) {
            List<ChunkContents> chunks = new ArrayList<>(hotspots);
            chunks.sort(order.reversed());
            return new ArrayList<>(chunks.subList(0, Math.min(10, chunks.size())));
        }

        private boolean has(String id) {
            return findings.stream().anyMatch(finding -> finding.id.equals(id));
        }

        private static List<ChunkContents> none() {
            return Collections.emptyList();
        }

        private static int percent(int part, int total) {
            return total <= 0 ? 0 : (int) Math.round(part * 100.0 / total);
        }

        private void add(String id, Severity severity, List<ChunkContents> places, Object... namesAndValues) {
            Map<String, Object> values = new HashMap<>();
            for (int i = 0; i + 1 < namesAndValues.length; i += 2) {
                values.put(String.valueOf(namesAndValues[i]), namesAndValues[i + 1]);
            }
            findings.add(new Finding(id, severity, values, places));
        }
    }
}
