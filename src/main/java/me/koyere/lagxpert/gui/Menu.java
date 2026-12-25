package me.koyere.lagxpert.gui;

import me.koyere.lagxpert.utils.BedrockUI;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One screen of the interface.
 *
 * Every button does one thing on any click, because Bedrock players only have a tap.
 * Screens use at most four rows and plain items, which Geyser shows correctly.
 * The items can never be taken: {@link GUIManager} cancels everything that happens
 * while a menu is open.
 */
public abstract class Menu implements InventoryHolder {

    /** Clicks closer together than this are ignored (double clicks, touch bounce). */
    private static final long CLICK_INTERVAL_MS = 150;
    private static final int LINE_LENGTH = 42;

    protected final Player player;
    private final Menu parent;
    private final Inventory inventory;
    private final Map<Integer, Runnable> buttons = new HashMap<>();
    private long lastClick;

    protected Menu(Player player, Menu parent, int rows, String title) {
        this.player = player;
        this.parent = parent;
        this.inventory = Bukkit.createInventory(this, Math.max(1, Math.min(6, rows)) * 9, title);
    }

    /** Places the buttons. Called on the player's thread. */
    protected abstract void draw();

    /** Checked when opening and again on every click. */
    protected abstract boolean isAllowed();

    @Override
    public final Inventory getInventory() {
        return inventory;
    }

    /** Redraws the open screen in place, without closing it. */
    protected final void refresh() {
        buttons.clear();
        inventory.clear();
        draw();
        if (parent != null) {
            button(inventory.getSize() - 9, Material.ARROW, MessageManager.get("gui.back"), null,
                    () -> GUIManager.getInstance().open(parent));
        }
        button(inventory.getSize() - 1, Material.OAK_DOOR, MessageManager.get("gui.close"), null,
                player::closeInventory);
        BedrockUI.adapt(inventory, player);
    }

    /** Runs the button in this slot. */
    final void click(int slot) {
        Runnable action = buttons.get(slot);
        long now = System.currentTimeMillis();
        if (action == null || now - lastClick < CLICK_INTERVAL_MS) {
            return;
        }
        lastClick = now;
        action.run();
    }

    // ─── Items ──────────────────────────────────────────────────────────

    /** An item that does nothing when clicked. */
    protected final void label(int slot, Material material, String name, List<String> lore) {
        button(slot, material, name, lore, null);
    }

    protected final void button(int slot, Material material, String name, List<String> lore, Runnable action) {
        if (slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name.startsWith(String.valueOf(ChatColor.COLOR_CHAR)) ? name : ChatColor.WHITE + name);
            if (lore != null) {
                meta.setLore(wrap(lore));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        inventory.setItem(slot, item);
        if (action != null) {
            buttons.put(slot, action);
        }
    }

    protected static List<String> lines(String... lines) {
        List<String> list = new ArrayList<>();
        for (String line : lines) {
            if (line != null && !line.isEmpty()) {
                list.add(line);
            }
        }
        return list;
    }

    /** Breaks long lines, because neither edition wraps tooltips. */
    private static List<String> wrap(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            StringBuilder current = new StringBuilder();
            String colors = ChatColor.GRAY.toString();
            for (String word : line.split(" ")) {
                int length = ChatColor.stripColor(current + word).length();
                if (length > LINE_LENGTH && ChatColor.stripColor(current.toString()).length() > 0) {
                    out.add(current.toString());
                    String last = ChatColor.getLastColors(current.toString());
                    colors = last.isEmpty() ? colors : last;
                    current = new StringBuilder(colors);
                } else if (current.length() == 0) {
                    current.append(colors);
                } else {
                    current.append(' ');
                }
                current.append(word);
            }
            out.add(current.toString());
        }
        return out;
    }
}
