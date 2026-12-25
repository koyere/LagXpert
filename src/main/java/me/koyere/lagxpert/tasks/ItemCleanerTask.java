package me.koyere.lagxpert.tasks;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.system.AbyssManager;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.system.RecentlyBrokenBlocksTracker;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.RegionizedSweeper;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Clears dropped items from the ground: a scheduled cycle with a warning, and the
 * on-demand runs used by commands and by the emergency response.
 *
 * A cycle first counts what could be removed. When that is not worth a cleanup,
 * nothing happens and nobody is bothered with a warning.
 */
public class ItemCleanerTask implements Runnable {

    /** A cycle that has not finished by then is considered lost and a new one may start. */
    private static final long CYCLE_TIMEOUT_MS = 120_000L;

    /** Normal drops wait two seconds at most; a longer delay is a display item of another plugin. */
    private static final int DISPLAY_PICKUP_DELAY = 6000;

    /** Start of the running cycle, or 0. Prevents overlapping cycles with a short interval. */
    private static final AtomicLong cycleStartedAt = new AtomicLong();

    // Added after 1.16.5.
    private static final Method UNLIMITED_LIFETIME = find(Item.class, "isUnlimitedLifetime");
    private static final Method WILL_AGE = find(Item.class, "willAge");
    private static final Method BUNDLE_HAS_ITEMS = find("org.bukkit.inventory.meta.BundleMeta", "hasItems");

    /** Outcome of a cleanup. All numbers are item stacks lying on the ground. */
    public static final class Result {
        private final int removed;
        private final int kept;

        private Result(int removed, int kept) {
            this.removed = removed;
            this.kept = kept;
        }

        public int getRemoved() { return removed; }

        /** Items left alone: excluded, valuable, recent, or owned by another plugin. */
        public int getKept() { return kept; }
    }

    // ─── Scheduled cycle ────────────────────────────────────────────────

    @Override
    public void run() {
        if (!ConfigManager.isItemCleanerModuleEnabled()) {
            return;
        }
        AbyssManager.purge();

        int warningSeconds = ConfigManager.isItemCleanerWarningEnabled()
                ? Math.max(0, ConfigManager.getItemCleanerWarningTimeSeconds()) : 0;
        long now = System.currentTimeMillis();
        long running = cycleStartedAt.get();
        if (running != 0 && now - running < CYCLE_TIMEOUT_MS + warningSeconds * 1000L
                || !cycleStartedAt.compareAndSet(running, now)) {
            return;
        }

        Rules rules = new Rules();
        RegionizedSweeper.sweep(configuredWorlds(), "item-count",
                chunk -> countRemovable(chunk, rules, warningSeconds * 20),
                result -> {
                    if (result.getTotal() < Math.max(1, ConfigManager.getItemCleanerMinItems())) {
                        cycleStartedAt.set(0);
                    } else if (warningSeconds == 0) {
                        cleanAndAnnounce();
                    } else {
                        broadcast(ConfigManager.getItemCleanerWarningMessage()
                                .replace("{seconds}", String.valueOf(warningSeconds)));
                        SchedulerWrapper.runTaskLater(ItemCleanerTask::cleanAndAnnounce, warningSeconds * 20L);
                    }
                });
    }

    private static void cleanAndAnnounce() {
        if (!ConfigManager.isItemCleanerModuleEnabled()) {
            cycleStartedAt.set(0);
            return;
        }
        long start = System.currentTimeMillis();
        clean(configuredWorlds(), result -> {
            cycleStartedAt.set(0);
            if (result.getRemoved() == 0) {
                return;
            }
            broadcast(ConfigManager.getItemCleanerCleanedMessage()
                    .replace("{count}", String.valueOf(result.getRemoved())));
            String trigger = EmergencyController.getInstance().getCurrentState()
                    == EmergencyController.ServerState.NORMAL ? "auto" : "emergency";
            ActionLogger.getInstance().log(ActionLogger.ActionType.ITEM_CLEARED_BULK, null, null,
                    "Automatic cleanup cycle", result.getRemoved(), trigger, true,
                    System.currentTimeMillis() - start);
        });
    }

    /** Sends a message to the players in the cleaned worlds. */
    private static void broadcast(String message) {
        if (message.isEmpty()) {
            return;
        }
        String colored = MessageManager.color(message);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isWorldEnabled(player.getWorld())) {
                player.sendMessage(colored);
            }
        }
    }

    // ─── On demand ──────────────────────────────────────────────────────

    /**
     * Clears items right now, without warning or broadcast.
     *
     * @param actorName  who asked for it, for the log
     * @param worlds     worlds to clean, or null for the worlds in itemcleaner.yml
     * @param onComplete receives the outcome on the main thread once every chunk was visited
     */
    public static void runManualCleanup(String actorName, List<World> worlds, Consumer<Result> onComplete) {
        long start = System.currentTimeMillis();
        clean(worlds == null ? configuredWorlds() : worlds, result -> {
            if (result.getRemoved() > 0) {
                LagXpert.getInstance().getLogger().info("Item cleanup by " + actorName + " removed "
                        + result.getRemoved() + " item(s).");
                ActionLogger.getInstance().log(ActionLogger.ActionType.MANUAL_CLEAR,
                        worlds != null && worlds.size() == 1 ? worlds.get(0).getName() : null, null,
                        "Item cleanup by " + actorName, result.getRemoved(), "player:" + actorName, true,
                        System.currentTimeMillis() - start);
            }
            if (onComplete != null) {
                onComplete.accept(result);
            }
        });
    }

    /** Clears the worlds configured in itemcleaner.yml. The total arrives on the main thread. */
    public static void runManualCleanupAllWorlds(Player actor, IntConsumer onComplete) {
        runManualCleanup(actor == null ? "CONSOLE" : actor.getName(), null, onlyRemoved(onComplete));
    }

    /** Clears one world, whether or not it is listed in itemcleaner.yml. */
    public static void runManualCleanupForWorld(Player actor, World world, IntConsumer onComplete) {
        runManualCleanup(actor == null ? "CONSOLE" : actor.getName(),
                world == null ? Collections.emptyList() : Collections.singletonList(world),
                onlyRemoved(onComplete));
    }

    /**
     * Clears the configured worlds during an emergency, without the countdown. The
     * caller is responsible for its own cooldown, messages and audit entry.
     */
    public static void runForcedCleanup(String reason, IntConsumer onComplete) {
        if (ConfigManager.isDebugEnabled()) {
            LagXpert.getInstance().getLogger().info("Forced item cleanup (" + reason + ").");
        }
        clean(configuredWorlds(), onlyRemoved(onComplete));
    }

    private static Consumer<Result> onlyRemoved(IntConsumer onComplete) {
        return result -> {
            if (onComplete != null) {
                onComplete.accept(result.getRemoved());
            }
        };
    }

    // ─── Sweeps ─────────────────────────────────────────────────────────

    private static void clean(List<World> worlds, Consumer<Result> onComplete) {
        Rules rules = new Rules();
        AtomicInteger kept = new AtomicInteger();
        Map<UUID, Integer> savedPerOwner = new ConcurrentHashMap<>();
        RegionizedSweeper.sweep(worlds, "item-cleanup",
                chunk -> cleanChunk(chunk, rules, kept, savedPerOwner),
                result -> {
                    AbyssManager.notifyOwners(savedPerOwner);
                    onComplete.accept(new Result(result.getTotal(), kept.get()));
                });
    }

    private static int countRemovable(Chunk chunk, Rules rules, int aheadTicks) {
        int count = 0;
        for (Entity entity : chunk.getEntities()) {
            if (entity instanceof Item && rules.canRemove((Item) entity, aheadTicks)) {
                count++;
            }
        }
        return count;
    }

    /** Runs on the thread that owns the chunk. */
    private static int cleanChunk(Chunk chunk, Rules rules, AtomicInteger kept, Map<UUID, Integer> savedPerOwner) {
        int removed = 0;
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Item)) {
                continue;
            }
            Item item = (Item) entity;
            if (!rules.canRemove(item, 0)) {
                kept.incrementAndGet();
                continue;
            }
            ItemStack stack = item.getItemStack().clone();
            UUID owner = RecentlyBrokenBlocksTracker.getOwner(item);
            // Removed first: the item is never in the world and in the abyss at once.
            item.remove();
            removed++;
            if (AbyssManager.add(owner, stack, chunk.getWorld().getName())) {
                savedPerOwner.merge(owner, 1, Integer::sum);
            }
        }
        return removed;
    }

    private static List<World> configuredWorlds() {
        List<World> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (isWorldEnabled(world)) {
                worlds.add(world);
            }
        }
        return worlds;
    }

    private static boolean isWorldEnabled(World world) {
        for (String name : ConfigManager.getItemCleanerEnabledWorlds()) {
            if (name.equalsIgnoreCase("all") || name.equalsIgnoreCase(world.getName())) {
                return true;
            }
        }
        return false;
    }

    // ─── What may be removed ────────────────────────────────────────────

    /** Settings of one sweep, read once so a reload cannot change them halfway. */
    private static final class Rules {
        private final Set<String> excluded = new HashSet<>();
        private final int minAgeTicks = Math.max(0, ConfigManager.getItemCleanerMinAgeSeconds()) * 20;
        private final boolean protectValuables = ConfigManager.isProtectValuableItems();

        Rules() {
            for (String name : ConfigManager.getItemCleanerExcludedItems()) {
                excluded.add(name.toUpperCase(Locale.ROOT));
            }
        }

        /** Cheap checks first; item meta is only read for the few stacks that have any. */
        boolean canRemove(Item item, int aheadTicks) {
            if (!item.isValid() || item.getTicksLived() + aheadTicks < minAgeTicks) {
                return false;
            }
            if (isDisplayItem(item) || RecentlyBrokenBlocksTracker.isProtected(item, aheadTicks)
                    || RecentlyBrokenBlocksTracker.hasForeignData(item)) {
                return false;
            }
            ItemStack stack = item.getItemStack();
            if (stack.getType().isAir() || excluded.contains(stack.getType().name())) {
                return false;
            }
            return !(protectValuables && stack.hasItemMeta() && isValuable(stack.getItemMeta()));
        }
    }

    /** Shop displays, holograms and other items that were put there on purpose. */
    private static boolean isDisplayItem(Item item) {
        return item.getPickupDelay() > DISPLAY_PICKUP_DELAY
                || item.getCustomName() != null
                || item.isCustomNameVisible()
                || item.isInvulnerable()
                || !item.hasGravity()
                || item.isInsideVehicle()
                || !item.getPassengers().isEmpty()
                || !item.getScoreboardTags().isEmpty()
                || Boolean.TRUE.equals(call(UNLIMITED_LIFETIME, item))
                || Boolean.FALSE.equals(call(WILL_AGE, item));
    }

    /** Named, described, enchanted or filled items, and items another plugin put data on. */
    private static boolean isValuable(ItemMeta meta) {
        return meta != null && (meta.hasDisplayName() || meta.hasLore() || meta.hasEnchants()
                || !meta.getPersistentDataContainer().isEmpty()
                || meta instanceof EnchantmentStorageMeta && ((EnchantmentStorageMeta) meta).hasStoredEnchants()
                || meta instanceof BlockStateMeta && ((BlockStateMeta) meta).hasBlockState()
                || BUNDLE_HAS_ITEMS != null && BUNDLE_HAS_ITEMS.getDeclaringClass().isInstance(meta)
                && Boolean.TRUE.equals(call(BUNDLE_HAS_ITEMS, meta)));
    }

    private static Method find(String owner, String name) {
        try {
            return find(Class.forName(owner), name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Method find(Class<?> owner, String name) {
        try {
            return owner.getMethod(name);
        } catch (NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private static Object call(Method method, Object target) {
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
