package me.koyere.lagxpert.config;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Brings the configuration of an older version up to date.
 *
 * Every file is rebuilt from the bundled, commented one with the owner's own values
 * put back in:
 * <ul>
 *   <li>a value the owner changed is kept;</li>
 *   <li>a value still at the old default follows the new default;</li>
 *   <li>an option that no longer exists is dropped and listed in the report;</li>
 *   <li>anything LagXpert never shipped (an extra profile, for example) is kept.</li>
 * </ul>
 * The previous files are copied to {@code backups/} first. A file with a syntax error
 * is left alone and migrated on the first start after it has been repaired.
 */
public class ConfigMigrator {

    /** Raise together with config-version in config.yml whenever a key or default changes. */
    static final String CURRENT_VERSION = "2.8";

    /** Defaults of earlier releases, to tell them apart from values set by the owner. */
    private static final String LEGACY_DEFAULTS = "legacy-defaults.yml";

    private static final String CONFIG = "config.yml";
    private static final String VERSION_KEY = "config-version";
    private static final String PENDING_FILE = "data/pending-migration.yml";

    static final List<String> FILES = Collections.unmodifiableList(Arrays.asList(
            CONFIG, "mobs.yml", "storage.yml", "redstone.yml", "alerts.yml", "task.yml", "messages.yml",
            "itemcleaner.yml", "entitycleanup.yml", "monitoring.yml", "chunks.yml",
            "emergency-controller.yml", "profiles.yml", "explosions.yml", "vehicles.yml",
            "abilities.yml", "console-filter.yml"));

    /**
     * Sections whose entries belong to the owner. An entry that is missing there was
     * deleted on purpose and is not added again.
     */
    private static final Map<String, List<String>> OWNER_SECTIONS = new HashMap<>();

    static {
        OWNER_SECTIONS.put("itemcleaner.yml", Collections.singletonList(
                "item-cleaner.broken-block-tracking.custom-grace-periods"));
        OWNER_SECTIONS.put("profiles.yml", Collections.singletonList("profiles"));
    }

    /** Options that got another name in the same file: file, old path, new path. */
    private static final String[][] RENAMED = {
            {"itemcleaner.yml", "abyss.messages.recover-fail-full-inv", "abyss.messages.inventory-full"}
    };

    /** Options that moved: old file and path, new file and path. */
    private static final String[][] MOVED = {
            {"chunks.yml", "chunk-management.world-settings.enabled", CONFIG, "per-world-settings.enabled"}
    };

    // ─── Entry point ────────────────────────────────────────────────────

    /** Called once on startup, after missing files have been created. */
    public static void migrateConfigurations() {
        File folder = LagXpert.getInstance().getDataFolder();
        try {
            migrate(folder);
        } catch (Exception e) {
            YamlFiles.logger().severe("The configuration could not be updated: " + e.getMessage()
                    + ". Your files were kept as they are; LagXpert uses defaults for new options.");
        }
    }

    static void migrate(File folder) throws IOException {
        YamlConfiguration config;
        try {
            config = parseFile(new File(folder, CONFIG));
        } catch (InvalidConfigurationException e) {
            YamlFiles.reportBroken(CONFIG, e);
            return; // The version is unknown until the file is repaired.
        }

        String version = config.getString(VERSION_KEY, "2.0");
        File pendingFile = new File(folder, PENDING_FILE);
        List<String> files = new ArrayList<>();
        String from;
        if (compareVersions(version, CURRENT_VERSION) < 0) {
            files.addAll(FILES);
            from = version;
        } else if (pendingFile.exists()) {
            YamlConfiguration pending = YamlConfiguration.loadConfiguration(pendingFile);
            files.addAll(pending.getStringList("files"));
            from = pending.getString("from", version);
            if (!anyRepaired(folder, files)) {
                return;
            }
        } else {
            return;
        }

        File backup = backup(folder, from);
        YamlConfiguration shipped = YamlFiles.bundled(LEGACY_DEFAULTS);
        List<String> report = new ArrayList<>();
        List<String> stillBroken = new ArrayList<>();
        Map<String, YamlConfiguration> before = new HashMap<>();
        int kept = 0;

        for (String name : files) {
            File file = new File(folder, name);
            String bundled = YamlFiles.bundledText(name);
            if (!file.exists() || bundled == null) {
                continue;
            }
            try {
                String text = YamlFiles.read(file);
                before.put(name, YamlFiles.parse(text));
                Merge merge = merge(name, bundled, text, legacyDefaults(shipped, name, from));
                if (!merge.text.equals(text)) {
                    YamlFiles.write(file, merge.text);
                }
                kept += merge.kept.size();
                merge.describe(name, report);
            } catch (InvalidConfigurationException e) {
                YamlFiles.reportBroken(name, e);
                stillBroken.add(name);
            } catch (IOException e) {
                YamlFiles.logger().severe("Could not update " + name + ": " + e.getMessage());
                stillBroken.add(name);
            }
        }

        if (files.contains(CONFIG)) {
            moveOptions(folder, before, report);
            migrateWorldFiles(folder, before.get("chunks.yml"), shipped, report);
            WorldConfigManager.saveDefaultFiles(folder);
        }
        savePending(pendingFile, from, stillBroken);

        report.add(0, "Configuration updated from " + from + " to " + CURRENT_VERSION
                + ". The files in this folder are your previous ones.");
        YamlFiles.write(new File(backup, "CHANGES.txt"), String.join("\n", report) + "\n");

        YamlFiles.logger().info("Configuration updated from " + from + " to " + CURRENT_VERSION + ". "
                + kept + " setting(s) you had changed were kept.");
        YamlFiles.logger().info("Backup and list of changes: " + folder.getName() + "/backups/" + backup.getName());
        if (new File(folder, "lagshield.yml").exists()) {
            YamlFiles.logger().info("lagshield.yml is no longer used and can be deleted; see emergency-controller.yml.");
        }
    }

    private static boolean anyRepaired(File folder, List<String> files) throws IOException {
        boolean repaired = false;
        for (String name : files) {
            try {
                parseFile(new File(folder, name));
                repaired = true;
            } catch (InvalidConfigurationException e) {
                YamlFiles.reportBroken(name, e);
            }
        }
        return repaired;
    }

    // ─── Merging ────────────────────────────────────────────────────────

    /** Result of rebuilding one file. */
    static final class Merge {
        String text;
        final Map<String, Object> kept = new LinkedHashMap<>();
        final List<String> upgraded = new ArrayList<>();
        final List<String> added = new ArrayList<>();
        final List<String> dropped = new ArrayList<>();

        void describe(String name, List<String> report) {
            if (kept.isEmpty() && upgraded.isEmpty() && added.isEmpty() && dropped.isEmpty()) {
                return;
            }
            report.add("");
            report.add(name);
            kept.forEach((path, value) -> report.add("  kept yours:   " + path + " = " + value));
            upgraded.forEach(line -> report.add("  new default:  " + line));
            added.forEach(line -> report.add("  new option:   " + line));
            dropped.forEach(line -> report.add("  removed:      " + line));
        }
    }

    static Merge merge(String name, String bundledText, String userText, Map<String, Object> legacy)
            throws InvalidConfigurationException {
        YamlConfiguration bundled = YamlFiles.parse(bundledText);
        YamlConfiguration user = YamlFiles.parse(userText);
        Map<String, Object> defaults = YamlFiles.flatten(bundled);
        Map<String, Object> mine = YamlFiles.flatten(user);
        Map<String, Object> changes = new LinkedHashMap<>();
        Merge result = new Merge();

        for (Map.Entry<String, Object> entry : mine.entrySet()) {
            String path = entry.getKey();
            Object value = entry.getValue();
            Object old = legacy.get(path);
            boolean untouched = old != null && YamlFiles.same(value, old);

            // A message that used to be one line and now has a long and a short form.
            String target = bundled.isConfigurationSection(path) && defaults.containsKey(path + ".full")
                    ? path + ".full" : currentName(name, path);

            if (path.equals(VERSION_KEY)) {
                continue;
            }
            if (defaults.containsKey(target)) {
                Object current = defaults.get(target);
                if (YamlFiles.same(value, current)) {
                    continue;
                }
                if (untouched) {
                    result.upgraded.add(path + ": " + value + " -> " + current);
                } else if (current instanceof List != value instanceof List) {
                    result.dropped.add(path + " = " + value + " (this option now has another format)");
                } else {
                    changes.put(target, value);
                    result.kept.put(target, value);
                }
            } else if ((legacy.containsKey(path) && (untouched || !isOwnEntry(name, path)))
                    || conflicts(bundled, defaults, path)) {
                result.dropped.add(path + (untouched ? "" : " = " + value + " (you had changed this)"));
            } else {
                changes.put(path, value);
                result.kept.put(path, value);
            }
        }

        for (String section : OWNER_SECTIONS.getOrDefault(name, Collections.emptyList())) {
            ConfigurationSection own = user.getConfigurationSection(section);
            ConfigurationSection shipped = bundled.getConfigurationSection(section);
            if (own != null && shipped != null) {
                for (String entry : shipped.getKeys(false)) {
                    if (!own.contains(entry)) {
                        changes.put(section + "." + entry, null);
                    }
                }
            }
        }
        for (String path : defaults.keySet()) {
            if (!mine.containsKey(path) && !removed(changes, path)
                    && !(path.endsWith(".full") && mine.containsKey(path.substring(0, path.length() - 5)))) {
                result.added.add(path + " = " + defaults.get(path));
            }
        }
        result.text = YamlFiles.edit(bundledText, changes);
        return result;
    }

    private static String currentName(String file, String path) {
        for (String[] rename : RENAMED) {
            if (rename[0].equals(file) && rename[1].equals(path)) {
                return rename[2];
            }
        }
        return path;
    }

    /** True for a direct entry of a list-like section that belongs to the owner. */
    private static boolean isOwnEntry(String file, String path) {
        int dot = path.lastIndexOf('.');
        return dot > 0 && OWNER_SECTIONS.getOrDefault(file, Collections.emptyList())
                .contains(path.substring(0, dot));
    }

    private static boolean removed(Map<String, Object> changes, String path) {
        for (Map.Entry<String, Object> change : changes.entrySet()) {
            if (change.getValue() == null && (path + ".").startsWith(change.getKey() + ".")) {
                return true;
            }
        }
        return false;
    }

    /** True when the path cannot exist next to the bundled layout. */
    private static boolean conflicts(YamlConfiguration bundled, Map<String, Object> defaults, String path) {
        if (bundled.isConfigurationSection(path)) {
            return true;
        }
        for (int dot = path.lastIndexOf('.'); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
            if (defaults.containsKey(path.substring(0, dot))) {
                return true;
            }
        }
        return false;
    }

    /** What a file contained when it was shipped with the given version. */
    static Map<String, Object> legacyDefaults(YamlConfiguration all, String name, String version) {
        String key = name.replace(".yml", "");
        Map<String, Object> values = new HashMap<>();
        addSection(values, all.getConfigurationSection("v2_7." + key));
        if (compareVersions(version, "2.7") < 0) {
            addSection(values, all.getConfigurationSection("v2_6." + key));
        }
        return values;
    }

    private static void addSection(Map<String, Object> values, ConfigurationSection section) {
        if (section != null) {
            values.putAll(YamlFiles.flatten(section));
        }
    }

    private static void moveOptions(File folder, Map<String, YamlConfiguration> before, List<String> report)
            throws IOException {
        for (String[] move : MOVED) {
            YamlConfiguration source = before.get(move[0]);
            if (source == null || !source.contains(move[1])) {
                continue;
            }
            Object value = source.get(move[1]);
            YamlConfiguration target = YamlFiles.bundled(move[2]);
            if (!target.contains(move[3]) || YamlFiles.same(value, target.get(move[3]))) {
                continue;
            }
            File file = new File(folder, move[2]);
            try {
                YamlFiles.write(file, YamlFiles.edit(YamlFiles.read(file),
                        Collections.singletonMap(move[3], value)));
                report.add("");
                report.add(move[0] + ": " + move[1] + " is now " + move[3] + " in " + move[2]
                        + "; your value (" + value + ") was moved there.");
            } catch (InvalidConfigurationException e) {
                YamlFiles.reportBroken(move[2], e);
            }
        }
    }

    // ─── Per-world files ────────────────────────────────────────────────

    /**
     * Until 2.7 templates were written to config/worlds but overrides were read from
     * worlds. Files that had an effect move to config/worlds; generated files that
     * nobody edited are replaced by the commented examples, so no world changes its
     * behaviour because of the update.
     */
    private static void migrateWorldFiles(File folder, YamlConfiguration oldChunks, YamlConfiguration shipped,
                                          List<String> report) throws IOException {
        boolean wasActive = oldChunks != null
                && oldChunks.getBoolean("chunk-management.world-settings.enabled", false);
        File target = new File(folder, WorldConfigManager.FOLDER);
        File[] current = target.listFiles((dir, name) -> name.endsWith(".yml"));
        if (current != null) {
            for (File file : current) {
                if (isGeneratedWorldFile(file, shipped)) {
                    Files.delete(file.toPath()); // The commented example takes its place.
                }
            }
        }

        File legacyFolder = new File(folder, "worlds");
        File[] legacy = legacyFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (legacy == null) {
            return;
        }
        Files.createDirectories(target.toPath());
        for (File file : legacy) {
            File destination = new File(target, file.getName());
            boolean generated = isGeneratedWorldFile(file, shipped);
            if (generated && (!wasActive || destination.exists())) {
                Files.delete(file.toPath());
                continue;
            }
            if (destination.exists()) {
                Files.move(destination.toPath(), new File(target, file.getName() + ".unused").toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
                report.add("config/worlds/" + file.getName() + " never had an effect in earlier versions; it was "
                        + "renamed to " + file.getName() + ".unused and replaced by worlds/" + file.getName() + ".");
            }
            Files.move(file.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            report.add("worlds/" + file.getName() + " was moved to config/worlds/" + file.getName() + ".");
        }
        String[] left = legacyFolder.list();
        if (left != null && left.length == 0) {
            Files.delete(legacyFolder.toPath());
        }
    }

    /** True for a per-world file that 2.7 or older generated and nobody changed. */
    static boolean isGeneratedWorldFile(File file, YamlConfiguration all) {
        Map<String, Object> values;
        try {
            values = YamlFiles.flatten(parseFile(file));
        } catch (InvalidConfigurationException | IOException e) {
            return false;
        }
        values.keySet().removeIf(key -> key.startsWith("#"));
        if (values.isEmpty()) {
            return true;
        }
        for (String template : new String[]{"worlds.nether", "worlds.the_end"}) {
            ConfigurationSection section = all.getConfigurationSection(template);
            if (section == null) {
                continue;
            }
            Map<String, Object> generated = YamlFiles.flatten(section);
            boolean equal = generated.keySet().equals(values.keySet());
            for (Map.Entry<String, Object> entry : generated.entrySet()) {
                equal = equal && YamlFiles.same(entry.getValue(), values.get(entry.getKey()));
            }
            if (equal) {
                return true;
            }
        }
        return false;
    }

    // ─── Files ──────────────────────────────────────────────────────────

    private static YamlConfiguration parseFile(File file) throws InvalidConfigurationException, IOException {
        return file.exists() ? YamlFiles.parse(YamlFiles.read(file)) : new YamlConfiguration();
    }

    private static File backup(File folder, String version) throws IOException {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date());
        File backup = new File(folder, "backups/config-" + version.replaceAll("[^0-9A-Za-z.]", "_") + "_" + stamp);
        copyYamlFiles(folder, backup);
        copyYamlFiles(new File(folder, "worlds"), new File(backup, "worlds"));
        copyYamlFiles(new File(folder, WorldConfigManager.FOLDER), new File(backup, WorldConfigManager.FOLDER));
        return backup;
    }

    private static void copyYamlFiles(File from, File to) throws IOException {
        File[] files = from.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) {
            return;
        }
        Files.createDirectories(to.toPath());
        for (File file : files) {
            Files.copy(file.toPath(), new File(to, file.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void savePending(File file, String from, List<String> files) throws IOException {
        if (files.isEmpty()) {
            Files.deleteIfExists(file.toPath());
            return;
        }
        YamlConfiguration pending = new YamlConfiguration();
        pending.set("from", from);
        pending.set("files", files);
        YamlFiles.write(file, pending.saveToString());
    }

    static int compareVersions(String a, String b) {
        String[] first = a.split("\\.");
        String[] second = b.split("\\.");
        for (int i = 0; i < Math.max(first.length, second.length); i++) {
            int difference = Integer.compare(part(first, i), part(second, i));
            if (difference != 0) {
                return difference;
            }
        }
        return 0;
    }

    private static int part(String[] parts, int index) {
        if (index >= parts.length) {
            return 0;
        }
        String digits = parts[index].replaceAll("[^0-9]", "");
        return digits.isEmpty() || digits.length() > 6 ? 0 : Integer.parseInt(digits);
    }
}
