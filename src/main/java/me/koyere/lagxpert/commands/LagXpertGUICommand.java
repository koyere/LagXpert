package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.gui.GUIManager;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** /lagxpertgui opens the settings menu, /lagxpertgui diagnostics the diagnosis. */
public class LagXpertGUICommand implements CommandExecutor, TabCompleter {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].toLowerCase(java.util.Locale.ROOT).startsWith("diagnos")
                && sender instanceof Player) {
            GUIManager.getInstance().openDiagnosticsGUI((Player) sender, false);
        } else {
            open(sender);
        }
        return true;
    }

    static void open(CommandSender sender) {
        if (sender instanceof Player) {
            GUIManager.getInstance().openConfigGUI((Player) sender);
        } else {
            ClickableText.send(sender, MessageManager.prefixed("gui.console"));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 ? LagXpertCommand.matching(args[0], Arrays.asList("open", "diagnostics"))
                : Collections.emptyList();
    }
}
