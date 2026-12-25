package me.koyere.lagxpert.gui;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.commands.OptimizeAction;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.ChunkInspector;
import me.koyere.lagxpert.system.ProfileManager;
import me.koyere.lagxpert.system.ServerHealth;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The settings menu: health, actions, modules, limits and timers.
 *
 * Every change is written to its YAML file at once, comments included, and applied
 * with a reload. A setting whose key does not exist in the file gets no button.
 */
public class ConfigGUI extends Menu {

    static final String PERMISSION = "lagxpert.gui";

    public ConfigGUI(Player player) {
        super(player, null, 3, MessageManager.get("gui.title"));
    }

    private static boolean has(Player player, String permission) {
        return player.hasPermission(permission) || player.hasPermission("lagxpert.admin");
    }

    private static String text(String key, Object... values) {
        return MessageManager.format("gui." + key, values);
    }

    @Override
    protected boolean isAllowed() {
        return has(player, PERMISSION);
    }

    @Override
    protected void draw() {
        ServerHealth health = ServerHealth.now();
        label(4, icon(health), health.getHeadline(), lines(health.getNumbers()));

        entry(10, Material.COMPASS, "diagnose", () -> GUIManager.getInstance().openDiagnosticsGUI(player, false));
        entry(11, Material.BLAZE_POWDER, "optimize", () -> show(new Confirm(player, this, "optimize",
                "lagxpert.admin.optimize", () -> OptimizeAction.execute(player))));
        entry(12, Material.BOOKSHELF, "profiles", () -> show(new Profiles(player, this)));
        entry(14, Material.LEVER, "modules", () -> show(new Modules(player, this)));
        entry(15, Material.HOPPER, "limits", () -> show(new Limits(player, this)));
        entry(16, Material.CLOCK, "timers", () -> show(new Timers(player, this)));
        entry(22, Material.REPEATER, "reload", () -> {
            if (!has(player, "lagxpert.gui.admin")) {
                player.sendMessage(MessageManager.prefixed("general.no-permission"));
                return;
            }
            reload(ok -> refresh());
        });
    }

    static Material icon(ServerHealth health) {
        switch (health.getLevel()) {
            case HEALTHY: return Material.LIME_CONCRETE;
            case BUSY: return Material.YELLOW_CONCRETE;
            case STRUGGLING: return Material.RED_CONCRETE;
            default: return Material.GRAY_CONCRETE;
        }
    }

    private void entry(int slot, Material material, String key, Runnable action) {
        button(slot, material, text(key + ".name"), MessageManager.getList("gui." + key + ".info"), action);
    }

    private static void show(Menu menu) {
        GUIManager.getInstance().open(menu);
    }

    // ─── Saving ─────────────────────────────────────────────────────────

    /** Writes one value, reloads and reports back on the player's thread. */
    private static void save(Player player, String file, String path, Object value, Consumer<Boolean> then) {
        if (!YamlFiles.update(file, Collections.singletonMap(path, value))) {
            player.sendMessage(MessageManager.prefixed("gui.save-failed", "file", file));
            then.accept(false);
            return;
        }
        ActionLogger.getInstance().log(ActionLogger.ActionType.CONFIG_CHANGED, "server", "",
                file + ": " + path + " = " + value, 1, player.getName(), true, 0);
        reload(player, then);
    }

    private void reload(Consumer<Boolean> then) {
        reload(player, then);
    }

    private static void reload(Player player, Consumer<Boolean> then) {
        SchedulerWrapper.runTask(() -> {
            List<String> failures = new ArrayList<>(LagXpert.getInstance().reloadAllConfigurations());
            YamlFiles.getBrokenFiles().forEach((name, reason) -> failures.add(name + " (" + reason + ")"));
            SchedulerWrapper.executeForEntity(player, () -> {
                player.sendMessage(failures.isEmpty() ? MessageManager.prefixed("general.config-reloaded")
                        : MessageManager.prefixed("general.reload-problems", "problems", String.join(", ", failures)));
                then.accept(failures.isEmpty());
            });
        });
    }

    // ─── Confirmation ───────────────────────────────────────────────────

    /** Asks before something that removes entities or changes many settings. */
    static final class Confirm extends Menu {
        private final String key;
        private final String permission;
        private final Runnable action;
        private final String name;
        private final List<String> info;

        Confirm(Player player, Menu parent, String key, String permission, Runnable action) {
            this(player, parent, key, permission, action, text(key + ".name"),
                    MessageManager.getList("gui." + key + ".info"));
        }

        Confirm(Player player, Menu parent, String key, String permission, Runnable action,
                String name, List<String> info) {
            super(player, parent, 3, text("confirm.title"));
            this.key = key;
            this.permission = permission;
            this.action = action;
            this.name = name;
            this.info = info;
        }

        @Override
        protected boolean isAllowed() {
            return has(player, permission);
        }

        @Override
        protected void draw() {
            label(4, key.equals("optimize") ? Material.BLAZE_POWDER : Material.PAPER, name, info);
            button(13, Material.LIME_CONCRETE, text("confirm.accept"), null, () -> {
                player.closeInventory();
                action.run();
            });
        }
    }

    // ─── Modules ────────────────────────────────────────────────────────

    private static final class Modules extends Menu {

        Modules(Player player, Menu parent) {
            super(player, parent, 4, text("modules.name"));
        }

        @Override
        protected boolean isAllowed() {
            return has(player, "lagxpert.gui.advanced");
        }

        @Override
        protected void draw() {
            YamlConfiguration config = YamlFiles.load("config.yml");
            ConfigurationSection modules = YamlFiles.bundled("config.yml").getConfigurationSection("modules");
            int slot = 9;
            for (String module : modules == null ? Collections.<String>emptySet() : modules.getKeys(false)) {
                String path = "modules." + module;
                boolean on = config.getBoolean(path, modules.getBoolean(module));
                List<String> lore = new ArrayList<>(MessageManager.getList("gui.module-info." + module));
                lore.add(text(on ? "module-on" : "module-off"));
                String name = MessageManager.getOrDefault("gui.module-names." + module, module.replace('-', ' '), null);
                button(slot++, on ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                        (on ? ChatColor.GREEN : ChatColor.RED) + ChatColor.stripColor(name), lore,
                        () -> save(player, "config.yml", path, !on, ok -> refresh()));
            }
        }
    }

    // ─── Numbers ────────────────────────────────────────────────────────

    /** A number in a YAML file, shown in a readable unit. */
    private static final class NumberSetting {
        final String key;
        final String file;
        final String path;
        final Material icon;
        final int min;
        final int max;
        final int step;
        final int factor;
        final String unit;

        /** @param factor how many of the file's units make one displayed unit */
        NumberSetting(String key, String file, String path, Material icon, int min, int max, int step,
                      int factor, String unit) {
            this.key = key;
            this.file = file;
            this.path = path;
            this.icon = icon;
            this.min = min;
            this.max = max;
            this.step = step;
            this.factor = factor;
            this.unit = unit;
        }

        String name() {
            return MessageManager.getOrDefault("gui.settings." + key + ".name", key, null);
        }

        List<String> info() {
            return MessageManager.getList("gui.settings." + key + ".info");
        }

        /** Null when the file does not know this setting. */
        Integer read() {
            Object value = YamlFiles.load(file).get(path);
            return value instanceof Number ? (int) Math.round(((Number) value).doubleValue() / factor) : null;
        }

        String show(int value) {
            return value + (unit.isEmpty() ? "" : " " + text("units." + unit));
        }
    }

    private static final List<NumberSetting> TIMERS = java.util.Arrays.asList(
            new NumberSetting("item-cleaner-interval", "itemcleaner.yml", "item-cleaner.interval-ticks",
                    Material.CLOCK, 1, 180, 1, 1200, "minutes"),
            new NumberSetting("item-cleaner-warning", "itemcleaner.yml", "item-cleaner.warning.time-seconds",
                    Material.BELL, 0, 120, 5, 1, "seconds"),
            new NumberSetting("entity-cleanup-interval", "entitycleanup.yml", "entity-cleanup.interval-ticks",
                    Material.CLOCK, 1, 180, 1, 1200, "minutes"),
            new NumberSetting("max-entities", "entitycleanup.yml",
                    "entity-cleanup.advanced.max-entities-per-chunk", Material.BONE, 0, 2000, 10, 1, ""),
            new NumberSetting("chunk-unload", "chunks.yml",
                    "chunk-management.auto-unload.inactivity-threshold-minutes", Material.GRASS_BLOCK,
                    1, 240, 1, 1, "minutes"),
            new NumberSetting("chunk-scan-interval", "task.yml", "task.scan-interval-ticks",
                    Material.CLOCK, 5, 3600, 5, 20, "seconds"),
            new NumberSetting("alert-cooldown", "alerts.yml", "alert-cooldown.default-seconds",
                    Material.BELL, 0, 600, 5, 1, "seconds"));

    private static void numberButton(Menu menu, Player player, int slot, NumberSetting setting,
                                     String name, List<String> info, Material icon) {
        Integer value = setting.read();
        if (value == null) {
            return;
        }
        List<String> lore = new ArrayList<>(info);
        lore.add(text(setting.min == 0 && value <= 0 ? "value-unlimited" : "value", "value", setting.show(value)));
        lore.add(text("tap-to-change"));
        menu.button(slot, icon, name, lore, () -> show(new NumberEditor(player, menu, setting, name, info, value)));
    }

    private static final class Limits extends Menu {

        Limits(Player player, Menu parent) {
            super(player, parent, 4, text("limits.name"));
        }

        @Override
        protected boolean isAllowed() {
            return has(player, "lagxpert.gui.basic");
        }

        @Override
        protected void draw() {
            label(4, Material.PAPER, text("limits.name"), MessageManager.getList("gui.limits.help"));
            int slot = 9;
            for (ChunkInspector.Metric metric : ChunkInspector.Metric.values()) {
                NumberSetting setting = new NumberSetting(metric.name(), metric.getFile(), metric.getPath(),
                        metric.getIcon(), 0, 1000, 1, 1, "");
                numberButton(this, player, slot++, setting, metric.getDisplayName(),
                        Collections.emptyList(), metric.getIcon());
            }
        }
    }

    private static final class Timers extends Menu {

        Timers(Player player, Menu parent) {
            super(player, parent, 3, text("timers.name"));
        }

        @Override
        protected boolean isAllowed() {
            return has(player, "lagxpert.gui.advanced");
        }

        @Override
        protected void draw() {
            int slot = 9;
            for (NumberSetting setting : TIMERS) {
                numberButton(this, player, slot++, setting, setting.name(), setting.info(), setting.icon);
            }
        }
    }

    /** Minus and plus buttons around the value, and one button to save. */
    private static final class NumberEditor extends Menu {
        private final NumberSetting setting;
        private final String name;
        private final List<String> info;
        private final Menu parent;
        private final int saved;
        private int value;

        NumberEditor(Player player, Menu parent, NumberSetting setting, String name, List<String> info, int value) {
            super(player, parent, 3, ChatColor.stripColor(name));
            this.parent = parent;
            this.setting = setting;
            this.name = name;
            this.info = info;
            this.saved = value;
            this.value = value;
        }

        @Override
        protected boolean isAllowed() {
            return parent.isAllowed();
        }

        @Override
        protected void draw() {
            List<String> lore = new ArrayList<>(info);
            lore.add(text(setting.min == 0 && value <= 0 ? "value-unlimited" : "value", "value", setting.show(value)));
            lore.add(ChatColor.DARK_GRAY + setting.file);
            label(4, setting.icon, name, lore);

            step(10, -10 * setting.step);
            step(11, -setting.step);
            label(13, Material.PAPER, ChatColor.YELLOW + setting.show(value), lore);
            step(15, setting.step);
            step(16, 10 * setting.step);

            if (value != saved) {
                button(22, Material.LIME_CONCRETE,
                        text("save", "old", setting.show(saved), "new", setting.show(value)), null,
                        () -> save(player, setting.file, setting.path, value * setting.factor, ok -> show(parent)));
            }
        }

        private void step(int slot, int amount) {
            button(slot, amount < 0 ? Material.RED_CONCRETE : Material.GREEN_CONCRETE,
                    (amount < 0 ? ChatColor.RED : ChatColor.GREEN) + (amount < 0 ? "" : "+") + amount, null, () -> {
                        value = Math.max(setting.min, Math.min(setting.max, value + amount));
                        refresh();
                    });
        }
    }

    // ─── Profiles ───────────────────────────────────────────────────────

    private static final class Profiles extends Menu {

        Profiles(Player player, Menu parent) {
            super(player, parent, 3, text("profiles.name"));
        }

        @Override
        protected boolean isAllowed() {
            return has(player, ProfileManager.PERMISSION);
        }

        @Override
        protected void draw() {
            ProfileManager manager = ProfileManager.getInstance();
            String active = manager.getActiveProfile();
            int slot = 9;
            for (Map.Entry<String, String> profile : manager.getProfiles().entrySet()) {
                boolean current = profile.getKey().equals(active);
                List<String> info = lines(profile.getValue(), current ? text("profile-active") : "");
                button(slot++, current ? Material.LIME_CONCRETE : Material.BOOK, profile.getKey(), info,
                        current ? null : () -> show(new Confirm(player, this, "profile", ProfileManager.PERMISSION,
                                () -> manager.applyAndReport(player, profile.getKey(), 0),
                                profile.getKey(), info)));
            }
            if (active != null) {
                button(22, Material.ENDER_PEARL, text("profile-revert"),
                        MessageManager.getList("gui.profile-revert-info"), () -> show(new Confirm(player, this,
                                "profile", ProfileManager.PERMISSION, () -> manager.revertAndReport(player),
                                text("profile-revert"), MessageManager.getList("gui.profile-revert-info"))));
            }
        }
    }
}
