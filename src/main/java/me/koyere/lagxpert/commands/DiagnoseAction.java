package me.koyere.lagxpert.commands;

import me.koyere.lagxpert.system.ChunkInspector.ChunkContents;
import me.koyere.lagxpert.system.LagDiagnosticsEngine;
import me.koyere.lagxpert.system.LagDiagnosticsEngine.DiagnosticsReport;
import me.koyere.lagxpert.system.LagDiagnosticsEngine.Finding;
import me.koyere.lagxpert.utils.ClickableText;
import me.koyere.lagxpert.utils.MessageManager;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.Locale;

/** /lagxpert diagnose as text, for the console and for players who prefer the chat. */
public final class DiagnoseAction {

    private static final int PLACES_PER_FINDING = 3;

    private DiagnoseAction() {
    }

    public static void execute(CommandSender sender, boolean rescan) {
        sender.sendMessage(MessageManager.prefixed("diagnose.scanning"));
        LagDiagnosticsEngine.getInstance().requestReport(rescan, report -> print(sender, report));
    }

    public static void print(CommandSender receiver, DiagnosticsReport report) {
        receiver.sendMessage(MessageManager.get("diagnose.header"));
        receiver.sendMessage(report.getHealth().getHeadline());
        receiver.sendMessage(report.getHealth().getNumbers());
        receiver.sendMessage(summary(report));
        int number = 1;
        for (Finding finding : report.getFindings()) {
            receiver.sendMessage("");
            printFinding(receiver, finding, number++);
        }
        receiver.sendMessage("");
    }

    public static String summary(DiagnosticsReport report) {
        return MessageManager.format("diagnose.summary", "chunks", report.getChunks(),
                "mobs", report.getMobs(), "items", report.getItems(), "players", report.getPlayers());
    }

    public static void printFinding(CommandSender receiver, Finding finding, int number) {
        receiver.sendMessage(MessageManager.format("diagnose.finding-" + severity(finding),
                "number", number, "title", finding.getTitle()));
        receiver.sendMessage(MessageManager.format("diagnose.finding-meaning", "text", finding.getMeaning()));
        List<ChunkContents> places = finding.getPlaces();
        for (ChunkContents place : places.subList(0, Math.min(PLACES_PER_FINDING, places.size()))) {
            ClickableText.send(receiver, MessageManager.format("diagnose.place", with(InspectCommand.place(place),
                    "contents", describe(place))));
        }
        if (places.size() > PLACES_PER_FINDING) {
            receiver.sendMessage(MessageManager.format("diagnose.more-places",
                    "count", places.size() - PLACES_PER_FINDING));
        }
        for (String advice : finding.getAdvice()) {
            ClickableText.send(receiver, MessageManager.format("diagnose.advice-line", "text", advice));
        }
    }

    static String severity(Finding finding) {
        return finding.getSeverity().name().toLowerCase(Locale.ROOT);
    }

    /** "45 mobs, 12 hoppers, 80 items on the ground". */
    public static String describe(ChunkContents place) {
        StringBuilder text = new StringBuilder();
        place.getPresent().forEach((metric, values) -> text.append(text.length() == 0 ? "" : ", ")
                .append(values[0]).append(' ').append(metric.getDisplayName().toLowerCase(Locale.ROOT)));
        if (place.getItems() > 0) {
            text.append(text.length() == 0 ? "" : ", ")
                    .append(MessageManager.format("diagnose.place-items", "count", place.getItems()));
        }
        if (place.getRedstoneRate() >= 1) {
            text.append(text.length() == 0 ? "" : ", ").append(MessageManager.format("diagnose.place-redstone",
                    "rate", Math.round(place.getRedstoneRate())));
        }
        return text.toString();
    }

    private static Object[] with(Object[] values, Object... more) {
        Object[] all = java.util.Arrays.copyOf(values, values.length + more.length);
        System.arraycopy(more, 0, all, values.length, more.length);
        return all;
    }
}
