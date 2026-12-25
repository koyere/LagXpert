package me.koyere.lagxpert.listeners;

import me.koyere.lagxpert.system.AlertCooldownManager;
import me.koyere.lagxpert.system.AlertPipeline;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.UUID;

/** Forgets per-player data when a player leaves, so it does not pile up. */
public class PlayerQuitListener implements Listener {

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        AlertCooldownManager.clearCooldownsForPlayer(id);
        AlertPipeline.getInstance().clearCooldowns(id);
    }
}
