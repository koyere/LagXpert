package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.system.AbyssManager;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.List;

/**
 * /abyss: gives players back their recently cleared items.
 * All feedback about the recovery itself comes from {@link AbyssManager}.
 */
public class AbyssCommand implements TabExecutor {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(MessageManager.getPrefixedMessage("general.players-only"));
            return true;
        }
        if (!sender.hasPermission("lagxpert.abyss")) {
            sender.sendMessage(MessageManager.getPrefixedMessage("general.no-permission"));
            return true;
        }
        AbyssManager.tryRecover((Player) sender);
        return true;
    }

    /** No arguments. Without this the client would suggest player names. */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return Collections.emptyList();
    }
}
