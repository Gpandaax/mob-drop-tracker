package com.mobdroptracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Persists compiled mob/drop/item-stat data and exports real-time Excel (.xlsx), Google Sheets, CSV, and TXT files.
 */
public final class DropExporter {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String UTF8_BOM = "\uFEFF";
    private static final String NL = System.lineSeparator();
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String RAW_CSV_HEADER = UTF8_BOM + "EventID,Timestamp,Player,Floor,Mob Name,Item Name,Quantity,Source,Elite" + NL;
    private static final String AMBIGUOUS_CSV_HEADER = UTF8_BOM + "Timestamp,Floor,Candidate Mobs,Item Name,Item ID,Quantity,Source,Rarity,Stack/Durability,Item Stats" + NL;

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MobDropTracker-Exporter");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicReference<DropStats.StatsSnapshot> PENDING_SUMMARY = new AtomicReference<>();
    private static volatile boolean warnedXlsxLocked = false;

    private DropExporter() {
    }

    public static Path getOutputDirectory() {
        String configured = ClientConfig.OUTPUT_SUBFOLDER.get();
        String folder = (configured == null || configured.isBlank()) ? "mob_drop_logs" : configured.trim();
        return FMLPaths.GAMEDIR.get().resolve(folder);
    }

    public static void loadSavedState(DropStats stats) {
        Path stateFile = getOutputDirectory().resolve("mob_drops_state.json");
        if (!Files.exists(stateFile)) {
            return;
        }
        try {
            String json = Files.readString(stateFile, StandardCharsets.UTF_8);
            DropStats.StatsSnapshot loaded = GSON.fromJson(json, DropStats.StatsSnapshot.class);
            if (loaded != null) {
                stats.loadFromSnapshot(loaded);
                LOGGER.info("Loaded compiled mob drop state: {} kills, {} items, {} unsent events",
                        stats.getTotalKills(), stats.getTotalDropItems(), stats.getUnsentCount());
                if (stats.hasUnsentEvents()) {
                    GoogleSheetsSync.schedulePush(stats);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Could not load existing mob drop state from {}", stateFile, e);
        }
    }

    public static void saveStateOnly(DropStats stats) {
        DropStats.StatsSnapshot snapshot = stats.createSnapshot();
        IO_EXECUTOR.submit(() -> {
            try {
                Path dir = getOutputDirectory();
                Files.createDirectories(dir);
                writeAtomicString(dir.resolve("mob_drops_state.json"), GSON.toJson(snapshot));
            } catch (IOException e) {
                LOGGER.warn("Failed to persist synced state", e);
            }
        });
    }

    public static void appendKillAndExport(DropStats.RawEvent event, double x, double y, double z, DropStats stats) {
        DropStats.StatsSnapshot snapshot = stats.createSnapshot();
        PENDING_SUMMARY.set(snapshot);
        GoogleSheetsSync.schedulePush(stats);
        IO_EXECUTOR.submit(() -> {
            Path dir = getOutputDirectory();
            String txtLine = String.format(Locale.ROOT,
                    "[%s] KILL | %s | Mob: %s | Elite: %s | Pos: %.1f, %.1f, %.1f%s",
                    event.timestamp(), event.floorName(), event.mobName(),
                    event.elite(), x, y, z, NL);
            appendText(dir.resolve("mob_drops_log.txt"), txtLine);

            String csvLine = csvRow(event.eventId(), event.timestamp(), "",
                    event.floorName(), event.mobName(), "", "0", "COMBAT",
                    Boolean.toString(event.elite())) + NL;
            appendRawCsv(dir.resolve("mob_drops_raw.csv"), csvLine);

            drainLatestSummary(dir);
        });
    }

    public static void appendSeenAndExport(DropStats.RawEvent event, double x, double y, double z, DropStats stats) {
        if (event == null) {
            return;
        }
        DropStats.StatsSnapshot snapshot = stats.createSnapshot();
        GoogleSheetsSync.schedulePush(stats);
        IO_EXECUTOR.submit(() -> {
            Path dir = getOutputDirectory();
            String txtLine = String.format(Locale.ROOT,
                    "[%s] SEEN | %s | Mob: %s | Elite: %s | Pos: %.1f, %.1f, %.1f%s",
                    event.timestamp(), event.floorName(), event.mobName(),
                    event.elite(), x, y, z, NL);
            appendText(dir.resolve("mob_drops_log.txt"), txtLine);

            String csvLine = csvRow(event.eventId(), event.timestamp(), "",
                    event.floorName(), event.mobName(), "", "0", "SEEN",
                    Boolean.toString(event.elite())) + NL;
            appendRawCsv(dir.resolve("mob_drops_raw.csv"), csvLine);

            try {
                Files.createDirectories(dir);
                writeAtomicString(dir.resolve("mob_drops_state.json"), GSON.toJson(snapshot));
            } catch (IOException e) {
                LOGGER.warn("Failed to persist seen mob state", e);
            }
        });
    }

    public static void appendDropAndExport(DropStats.RawEvent event, DropStats stats) {
        if (event == null) {
            return;
        }
        DropStats.StatsSnapshot snapshot = stats.createSnapshot();
        PENDING_SUMMARY.set(snapshot);
        GoogleSheetsSync.schedulePush(stats);
        IO_EXECUTOR.submit(() -> {
            Path dir = getOutputDirectory();
            String txtLine = String.format(Locale.ROOT,
                    "[%s] DROP | %s | Mob: %s | Elite: %s | Item: %s x%d | Source: %s%s",
                    event.timestamp(), event.floorName(), event.mobName(),
                    event.elite(), event.itemName(), event.quantity(), event.source(), NL);
            appendText(dir.resolve("mob_drops_log.txt"), txtLine);

            String csvLine = csvRow(event.eventId(), event.timestamp(), "",
                    event.floorName(), event.mobName(), event.itemName(),
                    Integer.toString(event.quantity()), event.source(),
                    Boolean.toString(event.elite())) + NL;
            appendRawCsv(dir.resolve("mob_drops_raw.csv"), csvLine);

            drainLatestSummary(dir);
        });
    }

    public static void appendAmbiguousDrop(String floorName, List<String> candidateMobs,
                                           DropStats.ItemInfo info, int quantity, String source) {
        if (info == null || quantity <= 0) {
            return;
        }
        String ts = LocalDateTime.now().format(TS_FORMAT);
        String safeFloor = (floorName == null || floorName.isBlank()) ? "Unknown Floor" : floorName;
        String candidates = (candidateMobs == null || candidateMobs.isEmpty())
                ? "Unknown"
                : String.join(", ", candidateMobs);
        String itemName = info.displayName() == null ? "" : info.displayName();
        String itemId = info.itemId() == null ? "" : info.itemId();
        String rarity = info.rarity() == null ? "" : info.rarity();
        String stackDur = info.stackOrDurability() == null ? "" : info.stackOrDurability();
        String statsText = info.statsText() == null ? "" : info.statsText();
        String safeSource = (source == null || source.isBlank()) ? "INVENTORY" : source;

        IO_EXECUTOR.submit(() -> {
            Path dir = getOutputDirectory();
            StringBuilder txt = new StringBuilder();
            txt.append(String.format(Locale.ROOT,
                    "[%s] AMBIGUOUS | %s | Candidates: %s | Item: %s x%d | Source: %s",
                    ts, safeFloor, candidates, itemName, quantity, safeSource));
            if (!rarity.isBlank()) {
                txt.append(" | Rarity: ").append(rarity);
            }
            if (!stackDur.isBlank()) {
                txt.append(" | ").append(stackDur);
            }
            txt.append(NL);
            if (!statsText.isBlank()) {
                for (String line : statsText.split("\\r?\\n")) {
                    if (!line.isBlank()) {
                        txt.append("    ").append(line.trim()).append(NL);
                    }
                }
            }
            appendText(dir.resolve("ambiguous_drops.txt"), txt.toString());

            String flatStats = statsText.replaceAll("\\r?\\n", " | ");
            String csvLine = csvRow(ts, safeFloor, candidates, itemName, itemId,
                    Integer.toString(quantity), safeSource, rarity, stackDur, flatStats) + NL;
            appendCsvWithHeader(dir.resolve("ambiguous_drops.csv"), AMBIGUOUS_CSV_HEADER, csvLine);
        });
    }

    public static void writeSummaries(DropStats stats) {
        DropStats.StatsSnapshot snapshot = stats.createSnapshot();
        PENDING_SUMMARY.set(null);
        writeAllSummaryFormats(getOutputDirectory(), snapshot);
        GoogleSheetsSync.schedulePush(stats);
    }

    private static void drainLatestSummary(Path dir) {
        DropStats.StatsSnapshot latest = PENDING_SUMMARY.getAndSet(null);
        if (latest != null) {
            writeAllSummaryFormats(dir, latest);
        }
    }

    private static void writeAllSummaryFormats(Path dir, DropStats.StatsSnapshot snapshot) {
        try {
            Files.createDirectories(dir);
            writeAtomicString(dir.resolve("mob_drops_state.json"), GSON.toJson(snapshot));
            writeSummaryTxt(dir.resolve("mob_drops_summary.txt"), snapshot);
            writeSummaryCsv(dir.resolve("mob_drops_summary.csv"), snapshot);
            if (ClientConfig.EXPORT_EXCEL_XLSX.get()) {
                writeXlsxSafe(dir, snapshot);
            }
        } catch (IOException e) {
            LOGGER.error("Failed to write mob drop summaries to {}", dir, e);
        }
    }

    private static void writeXlsxSafe(Path dir, DropStats.StatsSnapshot snapshot) {
        Path primary = dir.resolve("mob_drops.xlsx");
        Path temp = dir.resolve("mob_drops.xlsx.tmp");
        try {
            XlsxWriter.writeWorkbook(temp, snapshot);
            Files.move(temp, primary, StandardCopyOption.REPLACE_EXISTING);
            warnedXlsxLocked = false;
        } catch (IOException primaryEx) {
            if (!warnedXlsxLocked) {
                warnedXlsxLocked = true;
                LOGGER.warn("Could not overwrite {} (likely open in Excel); writing mob_drops_live.xlsx instead until closed.", primary);
            }
            try {
                Path fallback = dir.resolve("mob_drops_live.xlsx");
                if (Files.exists(temp)) {
                    Files.move(temp, fallback, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    XlsxWriter.writeWorkbook(fallback, snapshot);
                }
            } catch (IOException fallbackEx) {
                LOGGER.error("Failed to write fallback Excel workbook", fallbackEx);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private static void writeSummaryTxt(Path file, DropStats.StatsSnapshot stats) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("============================================================").append(NL);
        sb.append("Mob Drop Tracker - Compiled Drop Table (Sorted by Floor)").append(NL);
        sb.append("Started         : ").append(stats.sessionStartedAt()).append(NL);
        sb.append("Last Updated    : ").append(stats.lastUpdatedAt()).append(NL);
        sb.append("Unique Mobs     : ").append(stats.mobs().size()).append(NL);
        sb.append("Total Kills     : ").append(stats.totalKills()).append(NL);
        sb.append("Total Items     : ").append(stats.totalDropItems()).append(NL);
        sb.append("============================================================").append(NL).append(NL);

        if (stats.mobs().isEmpty()) {
            sb.append("No mob kills or drops recorded yet.").append(NL);
        } else {
            String currentFloor = null;
            for (DropStats.MobSnapshot mob : stats.mobs()) {
                if (!mob.floorName().equals(currentFloor)) {
                    currentFloor = mob.floorName();
                    sb.append("=== ").append(currentFloor).append(" ===").append(NL);
                }
                sb.append(String.format(Locale.ROOT, "[%s] - Kills: %d%s",
                        mob.mobName(), mob.kills(), NL));
                if (mob.drops().isEmpty()) {
                    sb.append("  (No drops recorded yet)").append(NL);
                } else {
                    for (DropStats.ItemDropSnapshot drop : mob.drops()) {
                        double rate = mob.kills() > 0 ? (drop.dropEvents() * 100.0 / mob.kills()) : 0.0;
                        sb.append(String.format(Locale.ROOT,
                                "  - %s | Total Qty: %d | Drops: %d (%.1f%%)",
                                drop.itemName(), drop.totalQuantity(), drop.dropEvents(), rate));
                        if (drop.rarity() != null && !drop.rarity().isBlank()) {
                            sb.append(" | Rarity: ").append(drop.rarity());
                        }
                        if (drop.stackOrDurability() != null && !drop.stackOrDurability().isBlank()) {
                            sb.append(" | ").append(drop.stackOrDurability());
                        }
                        sb.append(NL);

                        if (drop.statsText() != null && !drop.statsText().isBlank()) {
                            for (String line : drop.statsText().split("\\r?\\n")) {
                                if (!line.isBlank()) {
                                    sb.append("      ").append(line.trim()).append(NL);
                                }
                            }
                        }
                    }
                }
                sb.append(NL);
            }
        }

        writeAtomicString(file, sb.toString());
    }

    private static void writeSummaryCsv(Path file, DropStats.StatsSnapshot stats) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(UTF8_BOM);
        sb.append("Floor,Mob Name,Kills,Unique Drops,Total Items,Compiled Drops Summary,Item Stats & Info").append(NL);

        for (DropStats.MobSnapshot mob : stats.mobs()) {
            int totalQty = 0;
            StringBuilder dropSummary = new StringBuilder();
            StringBuilder statsSummary = new StringBuilder();

            for (DropStats.ItemDropSnapshot drop : mob.drops()) {
                totalQty += drop.totalQuantity();
                double rate = mob.kills() > 0 ? (drop.dropEvents() * 100.0 / mob.kills()) : 0.0;
                if (!dropSummary.isEmpty()) {
                    dropSummary.append("; ");
                }
                dropSummary.append(String.format(Locale.ROOT, "%s x%d (%.1f%%)",
                        drop.itemName(), drop.totalQuantity(), rate));

                if (drop.statsText() != null && !drop.statsText().isBlank()) {
                    if (!statsSummary.isEmpty()) {
                        statsSummary.append(" || ");
                    }
                    statsSummary.append(drop.itemName()).append(": ")
                            .append(drop.statsText().replaceAll("\\r?\\n", " | "));
                }
            }

            sb.append(csvRow(
                    mob.floorName(),
                    mob.mobName(),
                    Integer.toString(mob.kills()),
                    Integer.toString(mob.drops().size()),
                    Integer.toString(totalQty),
                    dropSummary.isEmpty() ? "(no drops)" : dropSummary.toString(),
                    statsSummary.toString()
            )).append(NL);
        }

        writeAtomicString(file, sb.toString());
    }

    private static void writeAtomicString(Path target, String content) throws IOException {
        Path temp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveEx) {
            Files.writeString(target, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void appendText(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.error("Failed to append to {}", file, e);
        }
    }

    private static void appendRawCsv(Path file, String row) {
        appendCsvWithHeader(file, RAW_CSV_HEADER, row);
    }

    private static void appendCsvWithHeader(Path file, String header, String row) {
        try {
            Files.createDirectories(file.getParent());
            boolean needsHeader = !Files.exists(file) || Files.size(file) == 0;
            if (needsHeader) {
                Files.writeString(file, header, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            Files.writeString(file, row, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.error("Failed to append CSV row to {}", file, e);
        }
    }

    private static String csvRow(String... columns) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < columns.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escapeCsv(columns[i]));
        }
        return sb.toString();
    }

    private static String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r");
        if (!needsQuotes) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
