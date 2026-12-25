package me.koyere.lagxpert.listeners;

import me.koyere.lagxpert.system.RedstoneCircuitTracker;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;

/**
 * Feeds redstone changes to {@link RedstoneCircuitTracker} and keeps a component
 * off while the tracker is holding it. Registered only when the redstone module is on.
 */
public class RedstoneListener implements Listener {

    /** Runs last among the plugins that may still change the signal. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRedstoneChange(BlockRedstoneEvent event) {
        int oldCurrent = event.getOldCurrent();
        int newCurrent = event.getNewCurrent();
        if (oldCurrent != newCurrent
                && RedstoneCircuitTracker.handle(event.getBlock(), oldCurrent, newCurrent)) {
            event.setNewCurrent(oldCurrent);
        }
    }
}
