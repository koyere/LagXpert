package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.system.ChunkInspector;
import me.koyere.lagxpert.system.ChunkInspector.ChunkContents;
import me.koyere.lagxpert.system.ChunkInspector.Metric;
import me.koyere.lagxpert.utils.ChunkUtils;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import me.koyere.lagxpert.utils.ServerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Map;

/** Shows what a chunk contains, and takes an admin there. Used by several commands and the GUI. */
public final class InspectCommand {

    /** Used blocks or mobs from this share of the limit on are shown in yellow. */
    private static final double NEAR_LIMIT = 0.8;
    private static final int MAX_CHUNK_COORDINATE = 30_000_000 >> 4;

    private InspectCommand() {
    }

    /** /lagxpert inspect [chunkX chunkZ [world]]; without coordinates the player's own chunk. */
    public static void execute(CommandSender sender, String[] args) {
        Player player = sender instanceof Player ? (Player) sender : null;
        if (args.length == 0 && player != null) {
            inspectHere(player);
            return;
        }
        Integer x = args.length < 2 ? null : parse(args[0]);
        Integer z = args.length < 2 ? null : parse(args[1]);
        if (x == null || z == null) {
            ClickableText.send(sender, MessageManager.prefixed("inspect.how-to"));
            return;
        }
        World world = args.length > 2 ? findWorld(sender, args[2])
                : player != null ? player.getWorld() : Bukkit.getWorlds().get(0);
        if (world != null) {
            withLoadedChunk(sender, world, x, z, chunk -> show(sender, ChunkInspector.inspect(chunk, true)));
        }
    }

    /** /lagxpert tp chunkX chunkZ world, normally clicked in a report. */
    public static void executeTeleport(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(MessageManager.prefixed("general.players-only"));
            return;
        }
        Integer x = args.length < 2 ? null : parse(args[0]);
        Integer z = args.length < 2 ? null : parse(args[1]);
        if (x == null || z == null) {
            ClickableText.send(sender, MessageManager.prefixed("teleport.usage"));
            return;
        }
        World world = args.length > 2 ? findWorld(sender, args[2]) : ((Player) sender).getWorld();
        if (world != null) {
            teleport((Player) sender, world, x, z);
        }
    }

    public static void inspectHere(Player player) {
        SchedulerWrapper.executeForEntity(player, () ->
                show(player, ChunkInspector.inspect(player.getLocation().getChunk(), true)));
    }

    private static Integer parse(String text) {
        try {
            int value = Integer.parseInt(text);
            return Math.abs(value) <= MAX_CHUNK_COORDINATE ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static World findWorld(CommandSender sender, String name) {
        World world = Bukkit.getWorld(name);
        if (world == null) {
            StringBuilder names = new StringBuilder();
            Bukkit.getWorlds().forEach(each -> names.append(names.length() == 0 ? "" : ", ").append(each.getName()));
            sender.sendMessage(MessageManager.prefixed("inspect.unknown-world", "world", name, "worlds", names));
        }
        return world;
    }

    /** Runs on the thread that owns the chunk, or tells the sender that it is not loaded. */
    private static void withLoadedChunk(CommandSender sender, World world, int x, int z,
                                        java.util.function.Consumer<Chunk> action) {
        SchedulerWrapper.executeForRegion(world, x, z, () -> {
            if (world.isChunkLoaded(x, z)) {
                action.accept(world.getChunkAt(x, z));
            } else {
                sender.sendMessage(MessageManager.prefixed("inspect.not-loaded",
                        "x", x, "z", z, "world", world.getName()));
            }
        });
    }

    // ─── Report ─────────────────────────────────────────────────────────

    public static void show(CommandSender receiver, ChunkContents contents) {
        receiver.sendMessage(MessageManager.format("inspect.title", place(contents)));
        Map<Metric, int[]> present = contents.getPresent();
        if (present.isEmpty()) {
            receiver.sendMessage(MessageManager.get("inspect.empty"));
        }
        boolean over = false;
        for (Map.Entry<Metric, int[]> entry : present.entrySet()) {
            receiver.sendMessage(line(entry.getKey(), entry.getValue(), contents));
            over |= contents.isOver(entry.getKey());
        }
        if (contents.getItems() > 0) {
            receiver.sendMessage(MessageManager.format("inspect.items", "count", contents.getItems()));
        }
        if (over) {
            receiver.sendMessage(MessageManager.get("inspect.over-limit"));
        }
    }

    /** "Hoppers: 9 / 8", coloured by how full the limit is. */
    public static String line(Metric metric, int[] usedAndLimit, ChunkContents contents) {
        int used = usedAndLimit[0];
        int limit = usedAndLimit[1];
        String key = limit <= 0 ? "no-limit" : used > limit ? "over" : used >= limit * NEAR_LIMIT ? "near" : "fine";
        String text = MessageManager.format("inspect.line-" + key,
                "name", metric.getDisplayName(), "used", used, "limit", limit);
        return metric == Metric.MOBS
                ? text + MessageManager.format("inspect.mob-types", "types", contents.describeMobs(3)) : text;
    }

    /** Placeholders that say where a chunk is: x and z are chunk, bx and bz block coordinates. */
    public static Object[] place(ChunkContents contents) {
        return new Object[]{"world", contents.getWorld(), "x", contents.getX(), "z", contents.getZ(),
                "bx", contents.getX() * 16 + 8, "bz", contents.getZ() * 16 + 8};
    }

    // ─── Teleport ───────────────────────────────────────────────────────

    public static void teleport(Player player, World world, int x, int z) {
        GameMode mode = player.getGameMode();
        withLoadedChunk(player, world, x, z, chunk -> {
            Location target = findSpot(chunk, mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR);
            if (target == null) {
                player.sendMessage(MessageManager.prefixed("teleport.no-safe-spot",
                        "world", world.getName(), "bx", x * 16 + 8, "bz", z * 16 + 8));
                return;
            }
            SchedulerWrapper.teleport(player, target);
            player.sendMessage(MessageManager.prefixed("teleport.done",
                    "world", world.getName(), "x", x, "z", z));
        });
    }

    /** A place to stand near the mobs or machines of the chunk, or null. */
    private static Location findSpot(Chunk chunk, boolean canFly) {
        int wantedY = heightOfContents(chunk);
        World world = chunk.getWorld();
        for (int distance = 0; distance <= 40; distance++) {
            for (int y : distance == 0 ? new int[]{wantedY} : new int[]{wantedY + distance, wantedY - distance}) {
                if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) {
                    continue;
                }
                for (int column = 0; column < 256; column++) {
                    Block feet = chunk.getBlock(column & 15, y, column >> 4);
                    if (isFree(feet) && isFree(feet.getRelative(0, 1, 0))
                            && feet.getRelative(0, -1, 0).getType().isSolid()) {
                        return feet.getLocation().add(0.5, 0, 0.5);
                    }
                }
            }
        }
        return canFly ? new Location(world, chunk.getX() * 16 + 8.5, wantedY + 1, chunk.getZ() * 16 + 8.5) : null;
    }

    private static boolean isFree(Block block) {
        String type = block.getType().name();
        return block.isPassable() && !block.isLiquid() && !type.contains("FIRE") && !type.endsWith("PORTAL")
                && !type.equals("SWEET_BERRY_BUSH") && !type.equals("POWDER_SNOW");
    }

    private static int heightOfContents(Chunk chunk) {
        for (Entity entity : ChunkUtils.getEntities(chunk)) {
            if (ChunkUtils.isMob(entity)) {
                return entity.getLocation().getBlockY();
            }
        }
        for (BlockState state : ServerCompat.getTileEntities(chunk)) {
            return state.getY() + 1;
        }
        return chunk.getWorld().getHighestBlockYAt(chunk.getX() * 16 + 8, chunk.getZ() * 16 + 8) + 1;
    }
}
