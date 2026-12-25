package me.koyere.lagxpert.system;

import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.MessageType;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.util.Vector;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limits movement that makes the server load chunks faster than it can: Elytra
 * flight, by default only while the server is struggling, and optionally Riptide.
 *
 * Speed is measured twice a second for players who are gliding and for nobody
 * else, so there is no listener on player movement.
 */
public class AbilityLimiter implements Listener {

    private static final String BYPASS = "lagxpert.bypass.abilities";
    private static final long CHECK_TICKS = 10L;

    /** Faster than this per tick is a teleport, not flight. */
    private static final double TELEPORT_SPEED = 20.0;
    private static final double LAGGING_REGION_TPS = 18.0;
    private static final long NOTICE_INTERVAL_MS = 30_000L;
    private static final int BLOCKED_RIPTIDE_COOLDOWN_TICKS = 200;

    private volatile boolean enabled;
    private volatile double elytraSpeedLimit;
    private volatile boolean elytraOnlyWhenLagging;
    private volatile int riptideCooldownTicks;
    private volatile boolean disableRiptide;
    private volatile Set<String> disabledWorlds = Collections.emptySet();

    private final Map<UUID, GlideWatch> gliding = new ConcurrentHashMap<>();

    public AbilityLimiter() {
        reloadConfig();
    }

    public synchronized void reloadConfig() {
        FileConfiguration config = YamlFiles.load("abilities.yml");

        elytraSpeedLimit = config.getDouble("elytra.speed-limit", 1.8);
        elytraOnlyWhenLagging = config.getBoolean("elytra.only-when-lagging", true);
        riptideCooldownTicks = (int) Math.min(72_000L, config.getLong("trident.riptide-cooldown", 0) / 50L);
        disableRiptide = config.getBoolean("trident.disable-riptide", false);

        Set<String> worlds = new HashSet<>();
        for (String world : config.getStringList("disabled-worlds")) {
            worlds.add(world.toLowerCase(Locale.ROOT));
        }
        disabledWorlds = worlds;
        enabled = config.getBoolean("enabled", true);
    }

    private boolean appliesTo(Player player) {
        World world = player.getWorld();
        return enabled && !disabledWorlds.contains(world.getName().toLowerCase(Locale.ROOT))
                && !player.hasPermission(BYPASS);
    }

    // ─── Elytra ─────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        Entity entity = event.getEntity();
        if (event.isGliding() && entity instanceof Player) {
            watch((Player) entity);
        }
    }

    /** Players who log in while gliding do not trigger the event above. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (event.getPlayer().isGliding()) {
            watch(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        gliding.remove(event.getPlayer().getUniqueId());
    }

    private void watch(Player player) {
        if (enabled && elytraSpeedLimit > 0) {
            GlideWatch watch = new GlideWatch(player);
            gliding.put(player.getUniqueId(), watch); // An older watch sees this and ends.
            watch.scheduleNext();
        }
    }

    /** Follows one flight. Every run happens on the thread that owns the player. */
    private final class GlideWatch implements Runnable {
        private final Player player;
        private Location last;
        private long lastNanos;
        private int tooFast;
        private long lastNotice;

        GlideWatch(Player player) {
            this.player = player;
            remember(player.getLocation(), System.nanoTime());
        }

        void scheduleNext() {
            SchedulerWrapper.runTaskForEntityLater(player, this, CHECK_TICKS);
        }

        private void remember(Location location, long nanos) {
            last = location;
            lastNanos = nanos;
        }

        @Override
        public void run() {
            UUID id = player.getUniqueId();
            if (gliding.get(id) != this) {
                return;
            }
            if (!player.isOnline() || !player.isGliding() || !enabled || elytraSpeedLimit <= 0) {
                gliding.remove(id, this);
                return;
            }
            Location now = player.getLocation();
            long nanos = System.nanoTime();
            if (last.getWorld() == now.getWorld()) {
                check(now, nanos);
            }
            remember(now, nanos);
            scheduleNext();
        }

        /**
         * Clients move 20 times a second even when the server does not, so speed is
         * measured against real time. Two fast samples in a row are needed, because a
         * connection hiccup delivers many moves at once.
         */
        private void check(Location now, long nanos) {
            double clientTicks = (nanos - lastNanos) / 50_000_000.0;
            double dx = now.getX() - last.getX();
            double dz = now.getZ() - last.getZ();
            double speed = Math.sqrt(dx * dx + dz * dz) / Math.max(1.0, clientTicks);
            double limit = elytraSpeedLimit;

            if (speed <= limit || speed > TELEPORT_SPEED) {
                tooFast = 0;
                return;
            }
            if (++tooFast < 2 || !appliesTo(player) || elytraOnlyWhenLagging && !isLagging(now)) {
                return;
            }
            double scale = limit / (speed * Math.max(1.0, clientTicks));
            player.setVelocity(new Vector(dx * scale, player.getVelocity().getY(), dz * scale));

            long time = System.currentTimeMillis();
            if (time - lastNotice > NOTICE_INTERVAL_MS) {
                lastNotice = time;
                MessageManager.sendMessage(player, MessageManager.getOrDefault("abilities.elytra-limited",
                        "&eElytra speed is limited so the server can keep up.", null), MessageType.ACTIONBAR);
                logBlocked(player, String.format(Locale.ROOT, "Elytra speed limited: %.2f to %.2f blocks per tick",
                        speed, limit));
            }
        }
    }

    private static boolean isLagging(Location location) {
        if (EmergencyController.getInstance().getCurrentState() != EmergencyController.ServerState.NORMAL) {
            return true;
        }
        double regionTps = ServerCompat.getRegionTps(location);
        return regionTps >= 0 && regionTps < LAGGING_REGION_TPS;
    }

    // ─── Riptide ────────────────────────────────────────────────────────

    /**
     * The cooldown uses the item cooldown of the game itself: the client shows it
     * and refuses to charge the trident, so nobody is thrown back in mid-air.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onRiptide(PlayerRiptideEvent event) {
        Player player = event.getPlayer();
        if (!disableRiptide && riptideCooldownTicks <= 0 || !appliesTo(player)) {
            return;
        }
        if (!disableRiptide) {
            player.setCooldown(Material.TRIDENT, riptideCooldownTicks);
            return;
        }

        // Newer servers can cancel the launch; everywhere the client has already started it.
        Event generic = event;
        if (generic instanceof Cancellable) {
            ((Cancellable) generic).setCancelled(true);
        }
        player.setCooldown(Material.TRIDENT, Math.max(BLOCKED_RIPTIDE_COOLDOWN_TICKS, riptideCooldownTicks));
        SchedulerWrapper.runTaskForEntity(player, () -> player.setVelocity(new Vector(0, 0, 0)));
        MessageManager.sendMessage(player, MessageManager.getOrDefault("abilities.riptide-disabled",
                "&cRiptide is disabled on this server.", null), MessageType.ACTIONBAR);
        logBlocked(player, "Riptide launch of " + player.getName() + " stopped");
    }

    private static void logBlocked(Player player, String detail) {
        ActionLogger.getInstance().log(ActionLogger.ActionType.ABILITY_BLOCKED,
                player.getWorld().getName(), null, detail, 1, "auto", true, 0);
    }
}
