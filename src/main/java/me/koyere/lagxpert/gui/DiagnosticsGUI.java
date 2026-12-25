package me.koyere.lagxpert.gui;

import me.koyere.lagxpert.commands.DiagnoseAction;
import me.koyere.lagxpert.commands.InspectCommand;
import me.koyere.lagxpert.commands.OptimizeAction;
import me.koyere.lagxpert.system.ChunkInspector;
import me.koyere.lagxpert.system.ChunkInspector.ChunkContents;
import me.koyere.lagxpert.system.ChunkInspector.Metric;
import me.koyere.lagxpert.system.LagDiagnosticsEngine.DiagnosticsReport;
import me.koyere.lagxpert.system.LagDiagnosticsEngine.Finding;
import me.koyere.lagxpert.system.SmartMobManager;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The diagnosis as a menu: findings, the chunks behind them, and what can be done there. */
public class DiagnosticsGUI extends Menu {

    private static final int FIRST_SLOT = 9;
    private static final int MAX_FINDINGS = 18;

    private final DiagnosticsReport report;

    public DiagnosticsGUI(Player player, Menu parent, DiagnosticsReport report) {
        super(player, parent, 4, text("title"));
        this.report = report;
    }

    private static String text(String key, Object... values) {
        return MessageManager.format("gui.diagnosis." + key, values);
    }

    private static boolean has(Player player, String permission) {
        return player.hasPermission(permission) || player.hasPermission("lagxpert.admin");
    }

    static boolean isAllowed(Player player) {
        return has(player, "lagxpert.admin.diagnostics");
    }

    @Override
    protected boolean isAllowed() {
        return isAllowed(player);
    }

    @Override
    protected void draw() {
        label(4, ConfigGUI.icon(report.getHealth()), report.getHealth().getHeadline(),
                lines(report.getHealth().getNumbers(), DiagnoseAction.summary(report)));

        int slot = FIRST_SLOT;
        for (Finding finding : report.getFindings()) {
            if (slot >= FIRST_SLOT + MAX_FINDINGS) {
                break;
            }
            List<String> lore = lines(finding.getMeaning());
            for (String advice : finding.getAdvice()) {
                lore.add(ChatColor.YELLOW + "> " + ClickableText.plain(ChatColor.GRAY + advice));
            }
            boolean hasPlaces = !finding.getPlaces().isEmpty();
            lore.add(text(hasPlaces ? "tap-for-places" : "tap-for-chat"));
            button(slot++, icon(finding), finding.getTitle(), lore, hasPlaces
                    ? () -> GUIManager.getInstance().open(new Places(player, this, finding.getPlaces(), 0))
                    : () -> {
                        player.closeInventory();
                        DiagnoseAction.printFinding(player, finding, 1);
                    });
        }

        button(29, Material.COMPASS, text("rescan"), null, () -> {
            player.closeInventory();
            GUIManager.getInstance().openDiagnosticsGUI(player, true);
        });
        if (!report.getHotspots().isEmpty()) {
            button(30, Material.MAP, text("busiest-chunks"), null,
                    () -> GUIManager.getInstance().open(new Places(player, this, report.getHotspots(), 0)));
        }
        if (has(player, "lagxpert.admin.optimize")) {
            button(32, Material.BLAZE_POWDER, MessageManager.get("gui.optimize.name"),
                    MessageManager.getList("gui.optimize.info"), () -> GUIManager.getInstance().open(
                            new ConfigGUI.Confirm(player, this, "optimize", "lagxpert.admin.optimize",
                                    () -> OptimizeAction.execute(player))));
        }
        button(33, Material.PAPER, text("to-chat"), null, () -> {
            player.closeInventory();
            DiagnoseAction.print(player, report);
        });
    }

    private static Material icon(Finding finding) {
        switch (finding.getSeverity()) {
            case CRITICAL: return Material.RED_CONCRETE;
            case WARNING: return Material.YELLOW_CONCRETE;
            default: return Material.LIGHT_BLUE_CONCRETE;
        }
    }

    // ─── Chunks ─────────────────────────────────────────────────────────

    private static List<String> contentLines(ChunkContents contents) {
        List<String> lore = new ArrayList<>();
        contents.getPresent().forEach((metric, values) -> lore.add(InspectCommand.line(metric, values, contents)));
        if (contents.getItems() > 0) {
            lore.add(MessageManager.format("inspect.items", "count", contents.getItems()));
        }
        return lore;
    }

    /** The item that stands for what the chunk has most of, relative to the limits. */
    private static Material icon(ChunkContents contents) {
        Metric fullest = null;
        double most = 0;
        for (Metric metric : contents.getPresent().keySet()) {
            double used = contents.getCount(metric) / (double) Math.max(1, contents.getLimit(metric) > 0
                    ? contents.getLimit(metric) : 50);
            if (used > most) {
                most = used;
                fullest = metric;
            }
        }
        return fullest == null ? Material.GRASS_BLOCK : fullest.getIcon();
    }

    private static final class Places extends Menu {
        private static final int PER_PAGE = 27;

        private final List<ChunkContents> places;
        private int page;

        Places(Player player, Menu parent, List<ChunkContents> places, int page) {
            super(player, parent, 4, text("places-title"));
            this.places = places;
            this.page = page;
        }

        @Override
        protected boolean isAllowed() {
            return DiagnosticsGUI.isAllowed(player);
        }

        @Override
        protected void draw() {
            int pages = Math.max(1, (places.size() + PER_PAGE - 1) / PER_PAGE);
            int first = page * PER_PAGE;
            for (int i = first; i < Math.min(places.size(), first + PER_PAGE); i++) {
                ChunkContents place = places.get(i);
                button(i - first, icon(place), text("place", InspectCommand.place(place)), contentLines(place),
                        () -> GUIManager.getInstance().open(new Detail(player, this, place)));
            }
            if (page > 0) {
                button(30, Material.ARROW, text("previous-page", "page", page, "pages", pages), null, () -> turn(-1));
            }
            if (page + 1 < pages) {
                button(32, Material.ARROW, text("next-page", "page", page + 2, "pages", pages), null, () -> turn(1));
            }
        }

        private void turn(int by) {
            page += by;
            refresh();
        }
    }

    /** One chunk: contents as of the last count, and the actions for it. */
    private static final class Detail extends Menu {
        private ChunkContents contents;

        Detail(Player player, Menu parent, ChunkContents contents) {
            super(player, parent, 3, text("chunk-title", InspectCommand.place(contents)));
            this.contents = contents;
        }

        @Override
        protected boolean isAllowed() {
            return DiagnosticsGUI.isAllowed(player);
        }

        @Override
        protected void draw() {
            label(4, icon(contents), text("place", InspectCommand.place(contents)), contentLines(contents));
            World world = Bukkit.getWorld(contents.getWorld());
            if (world == null) {
                return;
            }
            if (has(player, "lagxpert.admin.diagnostics.teleport")) {
                button(11, Material.ENDER_PEARL, text("teleport"), null, () -> {
                    player.closeInventory();
                    InspectCommand.teleport(player, world, contents.getX(), contents.getZ());
                });
            }
            button(13, Material.COMPASS, text("recount"), null, () -> recount(world, 0));
            if (contents.isOver(Metric.MOBS) && has(player, "lagxpert.admin.optimize")) {
                button(15, Material.BLAZE_POWDER, text("trim"), MessageManager.getList("gui.diagnosis.trim-info"),
                        () -> onChunk(world, chunk -> {
                            int removed = SmartMobManager.getInstance().processChunkImmediately(chunk);
                            player.sendMessage(MessageManager.prefixed(removed > 0
                                    ? "gui.diagnosis.trimmed" : "gui.diagnosis.trimmed-none", "count", removed));
                            recount(world, 5);
                        }));
            }
        }

        private void onChunk(World world, Consumer<org.bukkit.Chunk> action) {
            SchedulerWrapper.executeForRegion(world, contents.getX(), contents.getZ(), () -> {
                if (world.isChunkLoaded(contents.getX(), contents.getZ())) {
                    action.accept(world.getChunkAt(contents.getX(), contents.getZ()));
                } else {
                    player.sendMessage(MessageManager.prefixed("inspect.not-loaded",
                            "x", contents.getX(), "z", contents.getZ(), "world", world.getName()));
                }
            });
        }

        /** Counts again and redraws. Removed mobs only disappear after some ticks. */
        private void recount(World world, long delay) {
            SchedulerWrapper.runTaskForRegionLater(world, contents.getX(), contents.getZ(), () ->
                    onChunk(world, chunk -> {
                        ChunkContents fresh = ChunkInspector.inspect(chunk, true);
                        SchedulerWrapper.executeForEntity(player, () -> {
                            contents = fresh;
                            if (GUIManager.getInstance().isShowing(this)) {
                                refresh();
                            }
                        });
                    }), Math.max(1, delay));
        }
    }
}
