package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Applies the presets of profiles.yml to the real configuration files.
 *
 * The replaced values are stored in {@code data/active-profile.yml} before anything
 * is written, so "revert" and temporary profiles also work after a restart. A setting
 * the owner changes by hand while a profile is active is never overwritten by revert.
 */
public class ProfileManager {

    public static final String PERMISSION = "lagxpert.admin.profile";

    private static final String STATE_FILE = "data/active-profile.yml";
    private static final int MAX_MINUTES = 7 * 24 * 60;

    /** Keys usable in a profile, and the file and path each one stands for. */
    private static final Map<String, Target> TARGETS = new LinkedHashMap<>();

    static {
        target("limits.mobs-per-chunk", "mobs.yml", "limits.mobs-per-chunk");
        for (String block : new String[]{"hoppers", "chests", "furnaces", "blast_furnaces", "smokers", "barrels",
                "droppers", "dispensers", "shulker_boxes", "tnt", "pistons", "observers"}) {
            target("limits." + block + "-per-chunk", "storage.yml", "limits." + block + "-per-chunk");
        }
        target("item-cleaner.interval-ticks", "itemcleaner.yml", "item-cleaner.interval-ticks");
        target("chunks.unload-inactivity-minutes", "chunks.yml",
                "chunk-management.auto-unload.inactivity-threshold-minutes");
        target("chunks.preload-enabled", "chunks.yml", "chunk-management.preload.enabled");
        target("chunks.preload-radius", "chunks.yml", "chunk-management.preload.preload-radius");
        target("mobs.ai-optimizer-enabled", "mobs.yml", "ai-optimizer.enabled");
        target("mobs.ai-distance-threshold", "mobs.yml", "ai-optimizer.distance-optimization.distance-threshold");
        target("adaptive-thresholds.enabled", "config.yml", "adaptive-thresholds.enabled");
        target("entity-cleanup.max-entities-per-chunk", "entitycleanup.yml",
                "entity-cleanup.advanced.max-entities-per-chunk");
    }

    private static void target(String key, String file, String path) {
        TARGETS.put(key, new Target(file, path));
    }

    private static final class Target {
        final String file;
        final String path;

        Target(String file, String path) {
            this.file = file;
            this.path = path;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Target && ((Target) other).file.equals(file) && ((Target) other).path.equals(path);
        }

        @Override
        public int hashCode() {
            return file.hashCode() * 31 + path.hashCode();
        }
    }

    /** A value replaced by the active profile. A null original means the key was absent. */
    private static final class Replaced {
        final Object original;
        final Object applied;

        Replaced(Object original, Object applied) {
            this.original = original;
            this.applied = applied;
        }
    }

    /** What happened, with a text for the person who asked. */
    public static final class ApplyResult {
        private final boolean success;
        private final String message;

        private ApplyResult(boolean success, String key, Object... values) {
            this.success = success;
            this.message = MessageManager.format("profile." + key, values);
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
    }

    private static ProfileManager instance;

    private final File folder;
    private final Map<String, ConfigurationSection> profiles = Collections.synchronizedMap(new TreeMap<>());
    private final Map<Target, Replaced> replaced = new LinkedHashMap<>();

    private volatile String activeProfile;
    private volatile String appliedBy = "";
    private volatile long activeSince;
    private volatile long revertAt;
    private volatile int defaultMinutes;
    private BukkitTask revertTask;

    ProfileManager(File folder) {
        this.folder = folder;
        loadState();
    }

    public static synchronized ProfileManager getInstance() {
        if (instance == null) {
            instance = new ProfileManager(LagXpert.getInstance().getDataFolder());
            instance.loadConfig();
        }
        return instance;
    }

    // ─── Loading ────────────────────────────────────────────────────────

    /** Reads profiles.yml. The active profile and its timer are not affected. */
    public synchronized void loadConfig() {
        readProfiles(YamlFiles.load("profiles.yml"));
        scheduleRevert();
    }

    void readProfiles(YamlConfiguration config) {
        profiles.clear();
        ConfigurationSection section = config.getConfigurationSection("profiles");
        if (section != null) {
            for (String name : section.getKeys(false)) {
                ConfigurationSection profile = section.getConfigurationSection(name);
                if (profile != null) {
                    profiles.put(name.toLowerCase(Locale.ROOT), profile);
                }
            }
        }
        defaultMinutes = Math.max(0, config.getInt("safety.auto-revert-minutes", 0));
    }

    private void loadState() {
        File file = new File(folder, STATE_FILE);
        if (!file.exists()) {
            return;
        }
        try {
            YamlConfiguration state = YamlFiles.parse(YamlFiles.read(file));
            for (Map<?, ?> entry : state.getMapList("replaced")) {
                replaced.put(new Target(String.valueOf(entry.get("file")), String.valueOf(entry.get("path"))),
                        new Replaced(entry.get("original"), entry.get("applied")));
            }
            activeProfile = state.getString("profile");
            appliedBy = state.getString("applied-by", "");
            activeSince = state.getLong("since");
            revertAt = state.getLong("revert-at");
        } catch (InvalidConfigurationException | IOException e) {
            LagXpert.getInstance().getLogger().warning(STATE_FILE + " cannot be read (" + YamlFiles.describe(e)
                    + "); the last profile can no longer be reverted.");
        }
    }

    private static void saveState(File folder, String profile, String actor, long since, long revertAt,
                                  Map<Target, Replaced> replaced) throws IOException {
        File file = new File(folder, STATE_FILE);
        if (profile == null) {
            Files.deleteIfExists(file.toPath());
            return;
        }
        YamlConfiguration state = new YamlConfiguration();
        state.set("profile", profile);
        state.set("applied-by", actor);
        state.set("since", since);
        state.set("revert-at", revertAt);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<Target, Replaced> entry : replaced.entrySet()) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("file", entry.getKey().file);
            values.put("path", entry.getKey().path);
            if (entry.getValue().original != null) {
                values.put("original", entry.getValue().original);
            }
            values.put("applied", entry.getValue().applied);
            entries.add(values);
        }
        state.set("replaced", entries);
        YamlFiles.write(file, state.saveToString());
    }

    // ─── Applying ───────────────────────────────────────────────────────

    /** Applies a profile and tells the sender the result. 0 minutes = until reverted. */
    public void applyAndReport(CommandSender sender, String name, int minutes) {
        ApplyResult result = apply(name, sender.getName(), minutes);
        sender.sendMessage(MessageManager.getPrefix() + result.getMessage());
    }

    public void revertAndReport(CommandSender sender) {
        sender.sendMessage(MessageManager.getPrefix() + revert(sender.getName()).getMessage());
    }

    /** The configured default duration, for a command without minutes. */
    public int getDefaultMinutes() {
        return defaultMinutes;
    }

    /**
     * @param minutes undo automatically after this time; 0 keeps the profile until it
     *                is reverted or replaced
     */
    public ApplyResult apply(String name, String actor, int minutes) {
        ApplyResult result = write(name, actor, minutes);
        if (result.isSuccess()) {
            applied("Profile '" + activeProfile + "' applied", actor);
        }
        return result;
    }

    public ApplyResult revert(String actor) {
        String previous = activeProfile;
        ApplyResult result = undo();
        if (result.isSuccess()) {
            applied("Profile '" + previous + "' reverted", actor);
        }
        return result;
    }

    /** Makes the written values take effect and records the change. */
    private void applied(String what, String actor) {
        LagXpert.getInstance().getLogger().info(what + " by " + actor + ".");
        ActionLogger.getInstance().log(ActionLogger.ActionType.CONFIG_CHANGED, "server", "", what, 1, actor, true, 0);
        SchedulerWrapper.runTask(() -> LagXpert.getInstance().reloadAllConfigurations());
        synchronized (this) {
            scheduleRevert();
        }
    }

    synchronized ApplyResult write(String name, String actor, int minutes) {
        String key = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        ConfigurationSection profile = profiles.get(key);
        if (profile == null) {
            return new ApplyResult(false, "not-found", "name", name, "names", String.join(", ", getProfileNames()));
        }
        try {
            Map<String, YamlConfiguration> files = new HashMap<>();
            Map<Target, Object> wanted = readValues(profile, key);
            if (wanted.isEmpty()) {
                return new ApplyResult(false, "empty", "name", key);
            }
            Map<Target, Object> changes = new LinkedHashMap<>();
            Map<Target, Replaced> next = new LinkedHashMap<>();
            for (Map.Entry<Target, Replaced> entry : replaced.entrySet()) {
                if (!wanted.containsKey(entry.getKey()) && isUntouched(files, entry)) {
                    changes.put(entry.getKey(), entry.getValue().original);
                }
            }
            for (Map.Entry<Target, Object> entry : wanted.entrySet()) {
                Target target = entry.getKey();
                Replaced before = replaced.get(target);
                boolean fromProfile = before != null && isUntouched(files, target, before);
                Object original = fromProfile ? before.original : current(files, target);
                next.put(target, new Replaced(original, entry.getValue()));
                changes.put(target, entry.getValue());
            }

            long now = System.currentTimeMillis();
            long until = minutes > 0 ? now + Math.min(minutes, MAX_MINUTES) * 60_000L : 0L;
            saveState(folder, key, actor, now, until, merged(next));
            writeChanges(files, changes);
            saveState(folder, key, actor, now, until, next);

            replaced.clear();
            replaced.putAll(next);
            activeProfile = key;
            appliedBy = actor;
            activeSince = now;
            revertAt = until;
            return until > 0
                    ? new ApplyResult(true, "applied-temporarily", "name", key, "count", next.size(),
                            "minutes", Math.min(minutes, MAX_MINUTES))
                    : new ApplyResult(true, "applied", "name", key, "count", next.size());
        } catch (BrokenFileException e) {
            return new ApplyResult(false, "broken-file", "file", e.file, "problem", e.getMessage());
        } catch (IOException e) {
            return new ApplyResult(false, "not-saved", "problem", e.getMessage());
        }
    }

    /** While files are being written, both the old and the new entries must be known. */
    private Map<Target, Replaced> merged(Map<Target, Replaced> next) {
        Map<Target, Replaced> all = new LinkedHashMap<>(replaced);
        all.putAll(next);
        return all;
    }

    synchronized ApplyResult undo() {
        if (activeProfile == null) {
            return new ApplyResult(false, "none-active");
        }
        try {
            Map<String, YamlConfiguration> files = new HashMap<>();
            Map<Target, Object> changes = new LinkedHashMap<>();
            int kept = 0;
            for (Map.Entry<Target, Replaced> entry : replaced.entrySet()) {
                if (isUntouched(files, entry)) {
                    changes.put(entry.getKey(), entry.getValue().original);
                } else {
                    kept++;
                }
            }
            writeChanges(files, changes);
            saveState(folder, null, null, 0, 0, null);
            String previous = activeProfile;
            replaced.clear();
            activeProfile = null;
            appliedBy = "";
            activeSince = 0;
            revertAt = 0;
            return kept == 0
                    ? new ApplyResult(true, "reverted", "name", previous, "count", changes.size())
                    : new ApplyResult(true, "reverted-kept", "name", previous, "count", changes.size(), "kept", kept);
        } catch (BrokenFileException e) {
            return new ApplyResult(false, "broken-file", "file", e.file, "problem", e.getMessage());
        } catch (IOException e) {
            return new ApplyResult(false, "not-saved", "problem", e.getMessage());
        }
    }

    // ─── Files ──────────────────────────────────────────────────────────

    private static final class BrokenFileException extends IOException {
        private static final long serialVersionUID = 1L;
        final String file;

        BrokenFileException(String file, Exception cause) {
            super(YamlFiles.describe(cause), cause);
            this.file = file;
        }
    }

    private YamlConfiguration file(Map<String, YamlConfiguration> files, String name) throws IOException {
        YamlConfiguration config = files.get(name);
        if (config == null) {
            File file = new File(folder, name);
            try {
                config = file.exists() ? YamlFiles.parse(YamlFiles.read(file)) : YamlFiles.bundled(name);
            } catch (InvalidConfigurationException e) {
                throw new BrokenFileException(name, e);
            }
            files.put(name, config);
        }
        return config;
    }

    private Object current(Map<String, YamlConfiguration> files, Target target) throws IOException {
        return file(files, target.file).get(target.path);
    }

    private boolean isUntouched(Map<String, YamlConfiguration> files, Map.Entry<Target, Replaced> entry)
            throws IOException {
        return isUntouched(files, entry.getKey(), entry.getValue());
    }

    /** False when the owner has changed the value since the profile wrote it. */
    private boolean isUntouched(Map<String, YamlConfiguration> files, Target target, Replaced value)
            throws IOException {
        return YamlFiles.same(current(files, target), value.applied);
    }

    private void writeChanges(Map<String, YamlConfiguration> files, Map<Target, Object> changes) throws IOException {
        Map<String, Map<String, Object>> byFile = new LinkedHashMap<>();
        for (Map.Entry<Target, Object> change : changes.entrySet()) {
            file(files, change.getKey().file); // Every file must be readable before the first write.
            byFile.computeIfAbsent(change.getKey().file, name -> new LinkedHashMap<>())
                    .put(change.getKey().path, change.getValue());
        }
        for (Map.Entry<String, Map<String, Object>> entry : byFile.entrySet()) {
            File file = new File(folder, entry.getKey());
            try {
                String text = file.exists() ? YamlFiles.read(file) : YamlFiles.bundledText(entry.getKey());
                YamlFiles.write(file, YamlFiles.edit(text, entry.getValue()));
            } catch (InvalidConfigurationException e) {
                throw new BrokenFileException(entry.getKey(), e);
            }
        }
    }

    /** The settings of a profile. Unknown keys and wrong types are logged and skipped. */
    private Map<Target, Object> readValues(ConfigurationSection profile, String name) {
        Map<Target, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : YamlFiles.flatten(profile).entrySet()) {
            if (entry.getKey().equals("description")) {
                continue;
            }
            Target target = TARGETS.get(entry.getKey());
            Object expected = target == null ? null : YamlFiles.bundled(target.file).get(target.path);
            if (expected == null) {
                YamlFiles.logger().warning("profiles.yml: '" + entry.getKey() + "' in profile '" + name
                        + "' is not a known setting and was ignored.");
            } else if (expected instanceof Number != entry.getValue() instanceof Number
                    || expected instanceof Boolean != entry.getValue() instanceof Boolean) {
                YamlFiles.logger().warning("profiles.yml: '" + entry.getKey() + ": " + entry.getValue()
                        + "' in profile '" + name + "' should be "
                        + (expected instanceof Boolean ? "true or false" : "a number") + " and was ignored.");
            } else {
                values.put(target, entry.getValue());
            }
        }
        return values;
    }

    // ─── Temporary profiles ─────────────────────────────────────────────

    private void scheduleRevert() {
        shutdown();
        if (activeProfile == null || revertAt <= 0) {
            return;
        }
        long ticks = Math.max(20L, (revertAt - System.currentTimeMillis()) / 50L);
        revertTask = SchedulerWrapper.runTaskLater(() -> {
            if (activeProfile == null || revertAt <= 0) {
                return;
            }
            if (System.currentTimeMillis() < revertAt) {
                synchronized (this) {
                    scheduleRevert();
                }
                return;
            }
            ApplyResult result = revert("timer");
            if (!result.isSuccess()) {
                revertAt = 0; // Cannot succeed without help; do not try again every second.
                LagXpert.getInstance().getLogger().warning(
                        "The temporary profile could not be undone: " + result.getMessage());
            }
        }, ticks);
    }

    /** Stops the timer. The profile stays active and is reverted on time after a restart. */
    public synchronized void shutdown() {
        if (revertTask != null) {
            revertTask.cancel();
            revertTask = null;
        }
    }

    // ─── Information ────────────────────────────────────────────────────

    public List<String> getProfileNames() {
        synchronized (profiles) {
            return new ArrayList<>(profiles.keySet());
        }
    }

    /** Name to description, in the order they are shown. */
    public Map<String, String> getProfiles() {
        Map<String, String> result = new LinkedHashMap<>();
        synchronized (profiles) {
            profiles.forEach((name, profile) -> result.put(name, profile.getString("description", "")));
        }
        return result;
    }

    public String getActiveProfile() { return activeProfile; }
    public String getAppliedBy() { return appliedBy; }
    public long getActiveSince() { return activeSince; }

    /** Minutes until a temporary profile is undone, or 0. */
    public long getMinutesLeft() {
        return revertAt <= 0 ? 0 : Math.max(1, (revertAt - System.currentTimeMillis() + 59_999) / 60_000);
    }
}
