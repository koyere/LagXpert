package me.koyere.lagxpert.utils;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * Adjusts a finished menu for Bedrock players.
 *
 * The menus already use only blocks and items that Geyser shows correctly. What is
 * left are long tooltips, which the Bedrock client cuts off at the edge of the screen.
 */
public final class BedrockUI {

    private static final int MAX_LORE_LINES = 10;

    private BedrockUI() {
    }

    /** Does nothing for Java players. */
    public static void adapt(Inventory inventory, Player player) {
        if (!BedrockPlayerUtils.isBedrockPlayer(player)) {
            return;
        }
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.getType() == Material.AIR) {
                continue;
            }
            ItemMeta meta = item.getItemMeta();
            List<String> lore = meta == null ? null : meta.getLore();
            if (lore != null && lore.size() > MAX_LORE_LINES) {
                List<String> shorter = new ArrayList<>(lore.subList(0, MAX_LORE_LINES - 1));
                shorter.add(MessageManager.color("&8..."));
                meta.setLore(shorter);
                item.setItemMeta(meta);
                inventory.setItem(slot, item);
            }
        }
    }
}
