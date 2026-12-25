package me.koyere.lagxpert.utils;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chat lines with commands written as [/command]. Java players can click them; the
 * console and Bedrock players read the same line as plain text.
 */
public final class ClickableText {

    private static final Pattern COMMAND = Pattern.compile("\\[(/[^\\]]+)\\]");

    /** These change something, so a click only writes them into the chat box. */
    private static final Pattern NEEDS_CONFIRMATION =
            Pattern.compile("<|/lagxpert (optimize|profile \\S|emergency \\S|reload)|/clearitems");

    private ClickableText() {
    }

    public static void send(CommandSender receiver, String line) {
        Matcher matcher = COMMAND.matcher(line);
        if (!(receiver instanceof Player) || !matcher.find()
                || BedrockPlayerUtils.isBedrockPlayer((Player) receiver)) {
            receiver.sendMessage(plain(line));
            return;
        }
        List<BaseComponent> parts = new ArrayList<>();
        int end = 0;
        String colors = "";
        do {
            String before = colors + line.substring(end, matcher.start());
            Collections.addAll(parts, TextComponent.fromLegacyText(before));
            colors = ChatColor.getLastColors(before);
            String command = matcher.group(1);
            ClickEvent click = new ClickEvent(NEEDS_CONFIRMATION.matcher(command).find()
                    ? ClickEvent.Action.SUGGEST_COMMAND : ClickEvent.Action.RUN_COMMAND, command);
            for (BaseComponent part : TextComponent.fromLegacyText(ChatColor.AQUA + "[" + command + "]")) {
                part.setClickEvent(click);
                parts.add(part);
            }
            end = matcher.end();
        } while (matcher.find());
        Collections.addAll(parts, TextComponent.fromLegacyText(colors + line.substring(end)));
        ((Player) receiver).spigot().sendMessage(parts.toArray(new BaseComponent[0]));
    }

    /** The line without brackets, for places that cannot be clicked. */
    public static String plain(String line) {
        Matcher matcher = COMMAND.matcher(line);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String colors = ChatColor.getLastColors(line.substring(0, matcher.start()));
            matcher.appendReplacement(result, Matcher.quoteReplacement(ChatColor.AQUA + matcher.group(1)
                    + (colors.isEmpty() ? ChatColor.RESET.toString() : colors)));
        }
        return matcher.appendTail(result).toString();
    }
}
