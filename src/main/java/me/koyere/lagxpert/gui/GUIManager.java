package me.koyere.lagxpert.gui;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.system.LagDiagnosticsEngine;
import me.koyere.lagxpert.utils.BedrockPlayerUtils;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Opens the menus and makes sure nothing can be taken out of or put into them. */
public final class GUIManager implements Listener {

    private static GUIManager instance;

    private final Map<UUID, Menu> open = new ConcurrentHashMap<>();

    private GUIManager() {
    }

    public static void initialize(LagXpert plugin) {
        if (instance == null) {
            instance = new GUIManager();
            plugin.getServer().getPluginManager().registerEvents(instance, plugin);
        }
    }

    public static boolean isInitialized() {
        return instance != null;
    }

    public static GUIManager getInstance() {
        return instance;
    }

    /** Closes every menu, so that no item stays behind when the plugin stops. */
    public static void shutdown() {
        if (instance == null) {
            return;
        }
        for (Menu menu : instance.open.values()) {
            try {
                // Clearing first: even if the player's thread cannot be reached, the
                // open window holds nothing that could be taken.
                menu.getInventory().clear();
                menu.player.closeInventory();
            } catch (RuntimeException e) {
                LagXpert.getInstance().getLogger().fine("Menu not closed: " + e.getMessage());
            }
        }
        instance.open.clear();
        instance = null;
    }

    // ─── Opening ────────────────────────────────────────────────────────

    /** The settings menu, or a message when the player may not use it. */
    public boolean openConfigGUI(Player player) {
        return open(new ConfigGUI(player));
    }

    /** The diagnosis; scans first when there is no recent one or a rescan is requested. */
    public void openDiagnosticsGUI(Player player, boolean rescan) {
        if (!DiagnosticsGUI.isAllowed(player)) {
            player.sendMessage(MessageManager.prefixed("general.no-permission"));
            return;
        }
        player.sendMessage(MessageManager.prefixed("diagnose.scanning"));
        LagDiagnosticsEngine.getInstance().requestReport(rescan, report ->
                SchedulerWrapper.executeForEntity(player, () -> open(new DiagnosticsGUI(player, null, report))));
    }

    /** Shows a menu on the player's own thread. Replaces the one that is open. */
    boolean open(Menu menu) {
        Player player = menu.player;
        if (!menu.isAllowed()) {
            player.sendMessage(MessageManager.prefixed("general.no-permission"));
            return false;
        }
        SchedulerWrapper.executeForEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            menu.refresh();
            open.put(player.getUniqueId(), menu);
            if (player.openInventory(menu.getInventory()) == null) {
                open.remove(player.getUniqueId(), menu); // Another plugin prevented it.
            }
        });
        return true;
    }

    boolean isShowing(Menu menu) {
        return open.get(menu.player.getUniqueId()) == menu;
    }

    // ─── Events ─────────────────────────────────────────────────────────

    /** The menu this inventory belongs to, or null. */
    private static Menu menuOf(Inventory inventory) {
        // Containers in the world have a location; asking them for a holder is slow.
        if (inventory == null || inventory.getLocation() != null) {
            return null;
        }
        InventoryHolder holder = inventory.getHolder();
        return holder instanceof Menu ? (Menu) holder : null;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        Menu menu = menuOf(event.getInventory());
        if (menu == null) {
            return;
        }
        // Also covers shift clicks, number keys, the off-hand key and double clicks
        // made in the player's own inventory below the menu.
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getRawSlot() >= menu.getInventory().getSize()
                || !event.getWhoClicked().getUniqueId().equals(menu.player.getUniqueId())) {
            return;
        }
        int slot = event.getRawSlot();
        // Windows must not be opened or closed from inside a click event.
        SchedulerWrapper.runTaskForEntity(menu.player, () -> {
            if (open.get(menu.player.getUniqueId()) != menu) {
                return;
            }
            if (menu.isAllowed()) {
                menu.click(slot);
            } else {
                menu.player.closeInventory();
                menu.player.sendMessage(MessageManager.prefixed("general.no-permission"));
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (menuOf(event.getInventory()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        Menu menu = menuOf(event.getInventory());
        if (menu != null) {
            open.remove(event.getPlayer().getUniqueId(), menu);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        open.remove(event.getPlayer().getUniqueId());
        BedrockPlayerUtils.removePlayerFromCache(event.getPlayer());
    }
}
