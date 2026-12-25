package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.gui.GUIManager;
import me.koyere.lagxpert.system.ActionLogger;
import me.koyere.lagxpert.system.AdaptiveThresholdEngine;
import me.koyere.lagxpert.system.EmergencyController;
import me.koyere.lagxpert.system.EmergencyResponseCoordinator;
import me.koyere.lagxpert.system.PerformanceHistory;
import me.koyere.lagxpert.system.ProfileManager;
import me.koyere.lagxpert.system.ServerHealth;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** /lagxpert and its subcommands. Everything except teleporting also works from the console. */
public class LagXpertCommand implements CommandExecutor, TabCompleter {

    /** Subcommand to the permission it needs, in the order of the help. */
    private static final Map<String, String> SUBCOMMANDS = new LinkedHashMap<>();

    static {
        SUBCOMMANDS.put("status", "lagxpert.admin.status");
        SUBCOMMANDS.put("diagnose", "lagxpert.admin.diagnostics");
        SUBCOMMANDS.put("optimize", "lagxpert.admin.optimize");
        SUBCOMMANDS.put("inspect", "lagxpert.admin.inspect");
        SUBCOMMANDS.put("tps", "lagxpert.tps");
        SUBCOMMANDS.put("profile", ProfileManager.PERMISSION);
        SUBCOMMANDS.put("gui", "lagxpert.gui");
        SUBCOMMANDS.put("emergency", "lagxpert.admin.emergency");
        SUBCOMMANDS.put("reload", "lagxpert.admin.reload");
        SUBCOMMANDS.put("tp", "lagxpert.admin.diagnostics.teleport");
        SUBCOMMANDS.put("help", "lagxpert.use");
    }

    /** Help entries: section, message key under help.commands, permission. */
    private static final String[][] HELP = {
            {"understand", "status", "lagxpert.admin.status"},
            {"understand", "diagnose", "lagxpert.admin.diagnostics"},
            {"understand", "inspect", "lagxpert.admin.inspect"},
            {"understand", "chunkstatus", "lagxpert.chunkstatus"},
            {"understand", "tps", "lagxpert.tps"},
            {"act", "optimize", "lagxpert.admin.optimize"},
            {"act", "clearitems", "lagxpert.clearitems"},
            {"act", "abyss", "lagxpert.abyss"},
            {"configure", "profile", ProfileManager.PERMISSION},
            {"configure", "gui", "lagxpert.gui"},
            {"configure", "emergency", "lagxpert.admin.emergency"},
            {"configure", "reload", "lagxpert.admin.reload"},
    };

    private static boolean has(CommandSender sender, String permission) {
        return sender.hasPermission(permission) || sender.hasPermission("lagxpert.admin");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            home(sender);
            return true;
        }
        String name = args[0].toLowerCase(Locale.ROOT);
        String permission = SUBCOMMANDS.get(name);
        if (permission == null) {
            ClickableText.send(sender, MessageManager.prefixed("general.unknown-subcommand", "subcommand", args[0]));
            return true;
        }
        if (!has(sender, permission)) {
            sender.sendMessage(MessageManager.prefixed("general.no-permission"));
            return true;
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (name) {
            case "status": status(sender); break;
            case "diagnose": diagnose(sender, rest); break;
            case "optimize": OptimizeAction.execute(sender); break;
            case "inspect": InspectCommand.execute(sender, rest); break;
            case "tps": TPSCommand.show(sender, rest); break;
            case "profile": profile(sender, rest); break;
            case "gui": LagXpertGUICommand.open(sender); break;
            case "emergency": emergency(sender, rest); break;
            case "reload": reload(sender); break;
            case "tp": InspectCommand.executeTeleport(sender, rest); break;
            default: help(sender); break;
        }
        return true;
    }

    // ─── Home and help ──────────────────────────────────────────────────

    /** /lagxpert alone: how the server is doing and the few commands that matter. */
    private static void home(CommandSender sender) {
        sender.sendMessage(MessageManager.format("home.title",
                "version", LagXpert.getInstance().getDescription().getVersion()));
        if (has(sender, "lagxpert.tps")) {
            ServerHealth health = ServerHealth.now();
            ClickableText.send(sender, health.getHeadline());
            sender.sendMessage(health.getNumbers());
        }
        warnings(sender);
        for (String entry : new String[]{"diagnose", "optimize", "profile", "gui"}) {
            if (has(sender, SUBCOMMANDS.get(entry)) && (sender instanceof Player || !entry.equals("gui"))) {
                ClickableText.send(sender, MessageManager.get("home." + entry));
            }
        }
        if (!has(sender, "lagxpert.admin.diagnostics") && has(sender, "lagxpert.chunkstatus")) {
            ClickableText.send(sender, MessageManager.get("help.commands.chunkstatus"));
        }
        ClickableText.send(sender, MessageManager.get("home.help"));
    }

    /** Problems the owner should know about before anything else. */
    private static void warnings(CommandSender sender) {
        if (has(sender, "lagxpert.admin.status")) {
            YamlFiles.getBrokenFiles().forEach((file, problem) -> ClickableText.send(sender,
                    MessageManager.format("home.broken-file", "file", file, "problem", problem)));
        }
    }

    private static void help(CommandSender sender) {
        sender.sendMessage(MessageManager.get("help.title"));
        String section = "";
        for (String[] entry : HELP) {
            if (!has(sender, entry[2]) || (entry[1].equals("gui") && !(sender instanceof Player))) {
                continue;
            }
            if (!section.equals(entry[0])) {
                section = entry[0];
                sender.sendMessage(MessageManager.get("help.sections." + section));
            }
            ClickableText.send(sender, MessageManager.get("help.commands." + entry[1]));
        }
    }

    // ─── Status ─────────────────────────────────────────────────────────

    private static void status(CommandSender sender) {
        ServerHealth health = ServerHealth.now();
        sender.sendMessage(MessageManager.get("status.title"));
        ClickableText.send(sender, health.getHeadline());
        sender.sendMessage(health.getNumbers());
        warnings(sender);

        measures(sender);
        ProfileManager profiles = ProfileManager.getInstance();
        if (profiles.getActiveProfile() != null) {
            sender.sendMessage(activeProfile(profiles));
        }
        sender.sendMessage(MessageManager.format("status.modules",
                "modules", String.join(", ", LagXpert.getInstance().getActiveModules())));

        List<ActionLogger.ActionRecord> recent = ActionLogger.getInstance().getRecent(5);
        sender.sendMessage(MessageManager.get(recent.isEmpty() ? "status.no-actions" : "status.actions"));
        for (ActionLogger.ActionRecord record : recent) {
            String type = record.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            String detail = record.getDetail() == null || record.getDetail().isEmpty() ? type : record.getDetail();
            if (record.getCount() > 1 && !detail.contains(String.valueOf(record.getCount()))) {
                detail += " (" + record.getCount() + ")";
            }
            sender.sendMessage(MessageManager.format("status.action", "what", detail, "age", age(System.currentTimeMillis() - record.getTimestamp())));
        }

        PerformanceHistory history = PerformanceHistory.getInstance();
        int hour = history.getPeakLagHour();
        if (hour >= 0 && history.getSnapshotCount() > 24) {
            double tps = history.getAverageTpsForHour(hour);
            if (tps < 19.5) {
                sender.sendMessage(MessageManager.format("status.slowest-hour", "hour", hour,
                        "tps", String.format(Locale.ROOT, "%.1f", tps)));
            }
        }
        if (health.getLevel() != ServerHealth.Level.HEALTHY) {
            ClickableText.send(sender, MessageManager.get("status.next-step"));
        }
    }

    /** What is limited right now because the server is under load. */
    private static void measures(CommandSender sender) {
        EmergencyController controller = EmergencyController.getInstance();
        AdaptiveThresholdEngine limits = AdaptiveThresholdEngine.getInstance();
        List<String> measures = new ArrayList<>();
        if (limits.isCurrentlyThrottling()) {
            measures.add(MessageManager.format("status.measure.limits",
                    "mobs", Math.round(limits.getMobMultiplier() * 100),
                    "blocks", Math.round(limits.getStorageMultiplier() * 100)));
        }
        if (controller.shouldBlockNaturalSpawns()) {
            measures.add(MessageManager.get("status.measure.spawns"));
        }
        if (EmergencyResponseCoordinator.getInstance().isAiCurrentlyFrozen()) {
            measures.add(MessageManager.get("status.measure.ai"));
        }
        if (controller.shouldDisableRedstoneClocks()) {
            measures.add(MessageManager.get("status.measure.redstone"));
        }
        if (controller.isSimulationDistanceLowered()) {
            measures.add(MessageManager.format("status.measure.simulation",
                    "distance", controller.getSimulationDistanceCap()));
        }
        String state = controller.getCurrentState().name().toLowerCase(Locale.ROOT);
        if (controller.getCurrentState() != EmergencyController.ServerState.NORMAL) {
            sender.sendMessage(MessageManager.format("status.state", "state", state,
                    "age", age(controller.getTimeInCurrentStateMs())));
        }
        sender.sendMessage(MessageManager.get(measures.isEmpty() ? "status.no-measures" : "status.measures"));
        measures.forEach(sender::sendMessage);
    }

    private static String age(long millis) {
        long seconds = Math.max(0, millis / 1000);
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return seconds / 60 + "min";
        }
        return seconds < 172_800 ? seconds / 3600 + "h" : seconds / 86_400 + "d";
    }

    // ─── Actions ────────────────────────────────────────────────────────

    private static void diagnose(CommandSender sender, String[] args) {
        String option = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        boolean rescan = option.equals("refresh");
        if (sender instanceof Player && !option.equals("chat")) {
            GUIManager.getInstance().openDiagnosticsGUI((Player) sender, rescan);
        } else {
            DiagnoseAction.execute(sender, rescan);
        }
    }

    private static void emergency(CommandSender sender, String[] args) {
        EmergencyController controller = EmergencyController.getInstance();
        if (args.length > 0 && args[0].equalsIgnoreCase("force-normal")) {
            sender.sendMessage(MessageManager.prefixed(controller.forceNormal()
                    ? "alerts.messages.emergency-controller.force-normal" : "emergency.force-normal-disabled"));
            return;
        }
        if (!controller.isEnabled()) {
            sender.sendMessage(MessageManager.prefixed("emergency.disabled"));
            return;
        }
        sender.sendMessage(MessageManager.format("emergency.state." + controller.getCurrentState().name()
                .toLowerCase(Locale.ROOT), "age", age(controller.getTimeInCurrentStateMs())));
        measures(sender);
        if (controller.getCurrentState() != EmergencyController.ServerState.NORMAL) {
            ClickableText.send(sender, MessageManager.get("emergency.hint"));
        }
    }

    /** /lagxpert profile [list | revert | name [minutes]]. */
    private static void profile(CommandSender sender, String[] args) {
        ProfileManager manager = ProfileManager.getInstance();
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            sender.sendMessage(MessageManager.get("profile.title"));
            sender.sendMessage(manager.getActiveProfile() == null
                    ? MessageManager.get("profile.own-settings") : activeProfile(manager));
            manager.getProfiles().forEach((name, description) -> ClickableText.send(sender,
                    MessageManager.format("profile.entry", "name", name, "description", description)));
            ClickableText.send(sender, MessageManager.get("profile.how-to"));
            return;
        }
        if (args[0].equalsIgnoreCase("revert")) {
            manager.revertAndReport(sender);
            return;
        }
        int minutes = manager.getDefaultMinutes();
        if (args.length > 1) {
            try {
                minutes = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                minutes = -1;
            }
            if (minutes < 0) {
                sender.sendMessage(MessageManager.prefixed("profile.bad-minutes", "value", args[1]));
                return;
            }
        }
        manager.applyAndReport(sender, args[0], minutes);
    }

    private static String activeProfile(ProfileManager manager) {
        return MessageManager.format(manager.getMinutesLeft() > 0
                        ? "profile.active-temporarily" : "profile.active-permanently",
                "name", manager.getActiveProfile(), "by", manager.getAppliedBy(),
                "age", age(System.currentTimeMillis() - manager.getActiveSince()),
                "minutes", manager.getMinutesLeft());
    }

    private static void reload(CommandSender sender) {
        SchedulerWrapper.runTask(() -> {
            List<String> problems = new ArrayList<>(LagXpert.getInstance().reloadAllConfigurations());
            Map<String, String> broken = YamlFiles.getBrokenFiles();
            broken.forEach((file, problem) -> problems.add(file + " (" + problem + ")"));
            if (problems.isEmpty()) {
                sender.sendMessage(MessageManager.prefixed("general.config-reloaded"));
            } else {
                sender.sendMessage(MessageManager.prefixed("general.reload-problems",
                        "problems", String.join(", ", problems)));
            }
            ActionLogger.getInstance().log(ActionLogger.ActionType.MANUAL_RELOAD, "server", "",
                    "Configuration reloaded", 1, "player:" + sender.getName(), problems.isEmpty(), 0);
        });
    }

    // ─── Tab completion ─────────────────────────────────────────────────

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> names = new ArrayList<>();
            SUBCOMMANDS.forEach((name, permission) -> {
                if (has(sender, permission) && !name.equals("tp")) {
                    names.add(name);
                }
            });
            return matching(args[0], names);
        }
        String name = args[0].toLowerCase(Locale.ROOT);
        String permission = SUBCOMMANDS.get(name);
        if (permission == null || !has(sender, permission)) {
            return Collections.emptyList();
        }
        String current = args[args.length - 1];
        switch (name) {
            case "diagnose":
                return args.length == 2 ? matching(current, Arrays.asList("refresh", "chat")) : Collections.emptyList();
            case "emergency":
                return args.length == 2 ? matching(current, Collections.singletonList("force-normal"))
                        : Collections.emptyList();
            case "tps":
                return args.length == 2 ? matching(current, TPSCommand.SUBCOMMANDS) : Collections.emptyList();
            case "profile":
                if (args.length == 2) {
                    List<String> options = new ArrayList<>(ProfileManager.getInstance().getProfileNames());
                    options.add("list");
                    options.add("revert");
                    return matching(current, options);
                }
                return args.length == 3 && ProfileManager.getInstance().getProfileNames()
                        .contains(args[1].toLowerCase(Locale.ROOT))
                        ? matching(current, Arrays.asList("30", "60", "120")) : Collections.emptyList();
            case "inspect":
            case "tp":
                return position(sender, args.length - 1, current);
            default:
                return Collections.emptyList();
        }
    }

    /** Chunk x, chunk z and world, with the player's own position as suggestion. */
    private static List<String> position(CommandSender sender, int argument, String current) {
        if (argument == 3) {
            List<String> worlds = new ArrayList<>();
            for (World world : Bukkit.getWorlds()) {
                worlds.add(world.getName());
            }
            return matching(current, worlds);
        }
        if (argument > 3 || !(sender instanceof Player)) {
            return Collections.emptyList();
        }
        org.bukkit.Location location = ((Player) sender).getLocation();
        return matching(current, Collections.singletonList(String.valueOf(
                (argument == 1 ? location.getBlockX() : location.getBlockZ()) >> 4)));
    }

    static List<String> matching(String typed, Collection<String> options) {
        List<String> result = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(typed.toLowerCase(Locale.ROOT))) {
                result.add(option);
            }
        }
        return result;
    }
}
