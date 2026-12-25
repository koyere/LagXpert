package me.koyere.lagxpert.listeners;

import me.koyere.lagxpert.system.AbyssManager;
import me.koyere.lagxpert.system.RecentlyBrokenBlocksTracker;
import me.koyere.lagxpert.utils.ConfigManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;

/**
 * Marks items the cleaner has to leave alone: drops of blocks a player just broke
 * and drops of a player who died.
 */
public class ItemCleanerListener implements Listener {

    /** How far death drops can travel in the tick before they are marked. */
    private static final double DEATH_DROP_RADIUS = 4.0;
    private static final int FRESH_TICKS = 5;

    /** Fires with the actual item entities, including the contents of broken containers. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDrop(BlockDropItemEvent event) {
        if (!ConfigManager.isItemCleanerModuleEnabled() || event.getItems().isEmpty()) {
            return;
        }
        long grace = RecentlyBrokenBlocksTracker.getGracePeriodForMaterial(event.getBlockState().getType());
        UUID owner = event.getPlayer().getUniqueId();
        for (Item item : event.getItems()) {
            RecentlyBrokenBlocksTracker.mark(item, grace, owner);
        }
    }

    /**
     * The event only lists item stacks; the entities appear right after it. They are
     * marked one tick later, which costs one small lookup per death instead of a
     * listener on every item that spawns on the server.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!ConfigManager.isItemCleanerModuleEnabled() || event.getDrops().isEmpty()) {
            return;
        }
        UUID owner = event.getEntity().getUniqueId();
        Location location = event.getEntity().getLocation();
        SchedulerWrapper.runTaskForLocationLater(location, () -> {
            for (Entity entity : location.getWorld().getNearbyEntities(
                    location, DEATH_DROP_RADIUS, DEATH_DROP_RADIUS, DEATH_DROP_RADIUS,
                    e -> e instanceof Item && e.getTicksLived() <= FRESH_TICKS)) {
                Item item = (Item) entity;
                if (ConfigManager.isProtectDeathDrops()) {
                    RecentlyBrokenBlocksTracker.markPermanently(item, owner);
                } else {
                    RecentlyBrokenBlocksTracker.mark(item, 0L, owner);
                }
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemMerge(ItemMergeEvent event) {
        RecentlyBrokenBlocksTracker.inheritMark(event.getEntity(), event.getTarget());
    }

    /** Lets items of a player who just left still reach the abyss. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        AbyssManager.playerLeft(event.getPlayer().getUniqueId());
    }
}
