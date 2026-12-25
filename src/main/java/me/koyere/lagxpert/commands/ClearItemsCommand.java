package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.tasks.ItemCleanerTask;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * /clearitems [all | world]: clears dropped items now.
 *
 * Without arguments, or with "all", the worlds configured in itemcleaner.yml are
 * cleaned. Naming a world cleans that one even if it is not in the list.
 */
public class ClearItemsCommand implements TabExecutor {

    private static final String PERMISSION = "lagxpert.clearitems";
    private static final String PERMISSION_ALL = PERMISSION + ".all";
    private static final String PERMISSION_WORLD = PERMISSION + ".world";

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // World names may contain spaces.
        String target = args.length == 0 ? "all" : String.join(" ", args);
        World world = target.equalsIgnoreCase("all") ? null : findWorld(target);
        boolean everywhere = target.equalsIgnoreCase("all");

        if (!sender.hasPermission(PERMISSION)
                || !sender.hasPermission(everywhere ? PERMISSION_ALL : PERMISSION_WORLD)) {
            sender.sendMessage(MessageManager.getPrefixedMessage("general.no-permission"));
            return true;
        }
        if (!everywhere && world == null) {
            sender.sendMessage(MessageManager.getPrefixedMessage("clearitems.world-not-found")
                    .replace("{world}", target));
            sender.sendMessage(MessageManager.getPrefixedMessage("clearitems.usage"));
            return true;
        }

        // The cleanup is spread over several ticks; the numbers follow when it is done.
        ItemCleanerTask.runManualCleanup(sender.getName(),
                everywhere ? null : Collections.singletonList(world),
                result -> report(sender, result, everywhere ? MessageManager.get("clearitems.all-worlds") : world.getName(), world));
        return true;
    }

    private static World findWorld(String name) {
        World exact = Bukkit.getWorld(name);
        if (exact != null) {
            return exact;
        }
        for (World world : Bukkit.getWorlds()) {
            if (world.getName().equalsIgnoreCase(name)) {
                return world;
            }
        }
        return null;
    }

    private static void report(CommandSender sender, ItemCleanerTask.Result result, String scope, World world) {
        String removed = String.valueOf(result.getRemoved());
        sender.sendMessage(MessageManager.getPrefixedMessage(
                result.getRemoved() == 0 ? "clearitems.nothing" : "clearitems.removed-sender")
                .replace("{count}", removed)
                .replace("{world_or_all}", scope));
        if (result.getKept() > 0) {
            sender.sendMessage(MessageManager.getPrefix() + MessageManager.getOrDefault("clearitems.kept",
                    "&7{count} item(s) were left alone: just dropped, excluded, valuable or protected.",
                    Collections.singletonMap("count", result.getKept())));
        }
        if (result.getRemoved() == 0) {
            return;
        }
        String broadcast = MessageManager.getPrefixedMessage("clearitems.broadcast")
                .replace("{count}", removed)
                .replace("{world_or_all}", scope)
                .replace("{player}", sender.getName());
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.equals(sender) && (world == null || world.equals(player.getWorld()))) {
                player.sendMessage(broadcast);
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1 || !sender.hasPermission(PERMISSION)) {
            return Collections.emptyList();
        }
        List<String> options = new ArrayList<>();
        if (sender.hasPermission(PERMISSION_ALL)) {
            options.add("all");
        }
        if (sender.hasPermission(PERMISSION_WORLD)) {
            for (World world : Bukkit.getWorlds()) {
                options.add(world.getName());
            }
        }
        String typed = args[0].toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(typed));
        return options;
    }
}
