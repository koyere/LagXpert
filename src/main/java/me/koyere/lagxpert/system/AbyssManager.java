package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The abyss: cleared items are kept for a while so their owner can take them back.
 *
 * Items live in memory and are written to disk only when the server stops
 * normally; the files are read and deleted on the next start. That keeps cleanups
 * free of disk access and makes duplication impossible after a crash: a crash
 * takes the world, the player files and the abyss back together, whereas a file
 * written during play would hand out items that are also back on the ground.
 *
 * Every change to a player's queue happens inside an atomic map operation, so
 * several Folia regions can add items while the owner is recovering them.
 */
public final class AbyssManager {

    /** Items of someone who left are still accepted for this long. */
    private static final long LEFT_PLAYER_MS = 15 * 60_000L;

    private static final class Entry {
        final long timestamp;
        final String world;
        final ItemStack item;

        Entry(long timestamp, String world, ItemStack item) {
            this.timestamp = timestamp;
            this.world = world;
            this.item = item;
        }

        boolean isExpired(long now) {
            return now - timestamp > retentionMs;
        }
    }

    private static final Map<UUID, Deque<Entry>> stored = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> recentlyLeft = new ConcurrentHashMap<>();

    private static volatile boolean enabled;
    private static volatile long retentionMs = 300_000L;
    private static volatile int maxItemsPerPlayer = 30;
    private static boolean loaded;

    private AbyssManager() {
    }

    // ─── Lifecycle ──────────────────────────────────────────────────────

    /** Applies the settings. The first call also restores what the last shutdown saved. */
    public static synchronized void loadConfig() {
        enabled = ConfigManager.isAbyssEnabled();
        retentionMs = ConfigManager.getAbyssRetentionSeconds() * 1000L;
        maxItemsPerPlayer = Math.max(1, ConfigManager.getAbyssMaxItemsPerPlayer());
        if (enabled && !loaded) {
            loaded = true;
            loadFiles();
        }
    }

    /** Saves items that can still be recovered. Must be called when the plugin is disabled. */
    public static synchronized void shutdown() {
        purge();
        File folder = folder();
        for (UUID owner : new ArrayList<>(stored.keySet())) {
            Deque<Entry> entries = stored.remove(owner);
            if (entries != null && !entries.isEmpty()) {
                saveFile(new File(folder, owner + ".yml"), entries);
            }
        }
        recentlyLeft.clear();
        loaded = false;
    }

    private static File folder() {
        return new File(LagXpert.getInstance().getDataFolder(), "data" + File.separator + "abyss");
    }

    private static void saveFile(File file, Deque<Entry> entries) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Entry entry : entries) {
            Map<String, Object> data = new HashMap<>();
            data.put("timestamp", entry.timestamp);
            data.put("world", entry.world);
            data.put("item", entry.item);
            list.add(data);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("items", list);
        try {
            yaml.save(file);
        } catch (IOException | RuntimeException e) {
            LagXpert.getInstance().getLogger().warning(
                    "Could not save the abyss items in " + file.getName() + ": " + e.getMessage());
        }
    }

    private static void loadFiles() {
        File[] files = folder().listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (File file : files) {
            List<Entry> entries = Collections.emptyList();
            UUID owner = null;
            try {
                owner = UUID.fromString(file.getName().substring(0, file.getName().length() - 4));
                if (now - file.lastModified() <= retentionMs) {
                    entries = readFile(file, now);
                }
            } catch (IllegalArgumentException e) {
                continue; // Not one of our files.
            }
            // Items are only accepted once the file is gone, otherwise they could be loaded twice.
            if (!file.delete()) {
                LagXpert.getInstance().getLogger().warning("Could not delete " + file.getPath()
                        + "; the abyss items in it were ignored.");
            } else if (!entries.isEmpty()) {
                stored.put(owner, new ArrayDeque<>(entries));
            }
        }
    }

    /** Also reads files of version 2.7 and older, where an item was stored as a plain map. */
    @SuppressWarnings("unchecked")
    private static List<Entry> readFile(File file, long now) {
        List<Entry> entries = new ArrayList<>();
        for (Map<?, ?> data : YamlConfiguration.loadConfiguration(file).getMapList("items")) {
            try {
                Object raw = data.get("item");
                ItemStack item = raw instanceof ItemStack
                        ? (ItemStack) raw : ItemStack.deserialize((Map<String, Object>) raw);
                Object world = data.get("world");
                Entry entry = new Entry(((Number) data.get("timestamp")).longValue(),
                        world == null ? null : world.toString(), item);
                if (!entry.isExpired(now) && !item.getType().isAir()) {
                    entries.add(entry);
                }
            } catch (RuntimeException e) {
                LagXpert.getInstance().getLogger().warning(
                        "Skipped an unreadable abyss item in " + file.getName() + ": " + e.getMessage());
            }
        }
        return entries;
    }

    // ─── Storing ────────────────────────────────────────────────────────

    /**
     * Stores a cleared item for its owner. The entity must already be removed from
     * the world, so the item never exists twice.
     *
     * @return false when the item is not kept: abyss off, or the owner is not a player
     */
    public static boolean add(UUID owner, ItemStack item, String world) {
        if (!enabled || owner == null || item == null || item.getType().isAir() || !isPlayer(owner)) {
            return false;
        }
        Entry entry = new Entry(System.currentTimeMillis(), world, item.clone());
        stored.compute(owner, (id, entries) -> {
            Deque<Entry> queue = entries == null ? new ArrayDeque<>() : entries;
            queue.addLast(entry);
            while (queue.size() > maxItemsPerPlayer) {
                queue.removeFirst();
            }
            return queue;
        });
        AbyssTracker.itemAddedToAbyss(1);
        return true;
    }

    /** Villagers and other mobs can also be the thrower of an item. */
    private static boolean isPlayer(UUID id) {
        return Bukkit.getPlayer(id) != null || recentlyLeft.containsKey(id);
    }

    public static void playerLeft(UUID id) {
        if (enabled) {
            recentlyLeft.put(id, System.currentTimeMillis());
        }
    }

    /** Drops expired items. Called at the start of every cleanup cycle. */
    public static void purge() {
        long now = System.currentTimeMillis();
        for (UUID owner : stored.keySet()) {
            stored.computeIfPresent(owner, (id, entries) -> {
                entries.removeIf(entry -> entry.isExpired(now));
                return entries.isEmpty() ? null : entries;
            });
        }
        recentlyLeft.values().removeIf(left -> now - left > LEFT_PLAYER_MS);
    }

    // ─── Recovering ─────────────────────────────────────────────────────

    /**
     * Gives a player their stored items. Must run on the thread that owns the player.
     * What does not fit in the inventory stays in the abyss with its original time.
     */
    public static void tryRecover(Player player) {
        if (!enabled) {
            player.sendMessage(MessageManager.getPrefix()
                    + MessageManager.getOrDefault("abyss.disabled", "&cItem recovery is turned off on this server.", null));
            return;
        }
        if (player.isDead()) {
            return; // Items given to a dead player are lost.
        }

        // Taking the whole queue in one step means a second command finds nothing.
        Deque<Entry> queue = stored.remove(player.getUniqueId());
        List<Entry> entries = queue == null ? Collections.emptyList() : new ArrayList<>(queue);
        List<Entry> keep = new ArrayList<>();
        long now = System.currentTimeMillis();
        boolean sameWorldOnly = ConfigManager.isAbyssSameWorldOnly();
        String world = player.getWorld().getName();
        int recovered = 0;
        int noSpace = 0;
        int otherWorld = 0;

        int index = 0;
        try {
            for (; index < entries.size(); index++) {
                Entry entry = entries.get(index);
                if (entry.isExpired(now)) {
                    continue;
                }
                if (sameWorldOnly && entry.world != null && !entry.world.equals(world)) {
                    keep.add(entry);
                    otherWorld++;
                    continue;
                }
                int amount = entry.item.getAmount();
                int left = 0;
                for (ItemStack rest : player.getInventory().addItem(entry.item.clone()).values()) {
                    left += rest.getAmount();
                }
                if (left > 0) {
                    ItemStack rest = entry.item.clone();
                    rest.setAmount(left);
                    keep.add(new Entry(entry.timestamp, entry.world, rest));
                    noSpace++;
                }
                if (left < amount) {
                    recovered++;
                }
            }
        } finally {
            // After an unexpected error the entries that were not reached are kept.
            for (int i = index + 1; i < entries.size(); i++) {
                keep.add(entries.get(i));
            }
            putBack(player.getUniqueId(), keep);
        }

        AbyssTracker.itemRecoveredFromAbyss(recovered);
        if (recovered > 0) {
            send(player, ConfigManager.getAbyssRecoverMessage(), "{count}", recovered);
        }
        if (noSpace > 0) {
            send(player, ConfigManager.getAbyssInventoryFullMessage(), "{count}", noSpace);
        }
        if (otherWorld > 0) {
            player.sendMessage(MessageManager.getOrDefault("abyss.other-world",
                    "&7{count} more item(s) can only be recovered in the world where they were dropped.",
                    Collections.singletonMap("count", otherWorld)));
        }
        if (recovered == 0 && noSpace == 0 && otherWorld == 0) {
            send(player, ConfigManager.getAbyssEmptyMessage(), "{count}", 0);
        }
    }

    /** Items cleared while the owner was recovering are newer, so the old ones go first. */
    private static void putBack(UUID owner, List<Entry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        stored.merge(owner, new ArrayDeque<>(entries), (newer, older) -> {
            older.addAll(newer);
            while (older.size() > maxItemsPerPlayer) {
                older.removeFirst();
            }
            return older;
        });
    }

    /** Tells online owners that some of the items just cleared are theirs. */
    public static void notifyOwners(Map<UUID, Integer> savedPerOwner) {
        String message = ConfigManager.getAbyssSavedMessage();
        if (message.isEmpty()) {
            return;
        }
        long seconds = retentionMs / 1000L;
        String time = seconds >= 120 ? (seconds / 60) + " min" : seconds + " s";
        for (Map.Entry<UUID, Integer> saved : savedPerOwner.entrySet()) {
            Player player = Bukkit.getPlayer(saved.getKey());
            if (player != null) {
                send(player, message.replace("{time}", time), "{count}", saved.getValue());
            }
        }
    }

    private static void send(Player player, String message, String placeholder, int value) {
        if (message != null && !message.isEmpty()) {
            player.sendMessage(MessageManager.color(message.replace(placeholder, String.valueOf(value))));
        }
    }
}
