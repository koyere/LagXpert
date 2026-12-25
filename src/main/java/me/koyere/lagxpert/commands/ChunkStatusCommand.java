package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.List;

/** /chunkstatus: what the player's chunk contains and how much room its limits leave. */
public class ChunkStatusCommand implements CommandExecutor, TabCompleter {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("lagxpert.chunkstatus")) {
            sender.sendMessage(MessageManager.prefixed("general.no-permission"));
        } else if (sender instanceof Player) {
            InspectCommand.inspectHere((Player) sender);
        } else {
            sender.sendMessage(MessageManager.prefixed("inspect.how-to-console"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return Collections.emptyList();
    }
}
