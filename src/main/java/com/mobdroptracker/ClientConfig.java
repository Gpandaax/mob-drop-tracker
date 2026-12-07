package com.mobdroptracker;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client-side configuration options for Mob Drop Tracker.
 */
public final class ClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue DEFAULT_ENABLED = BUILDER
            .comment("Whether drop tracking starts enabled when the game launches.")
            .define("defaultEnabled", true);

    public static final ModConfigSpec.BooleanValue SHOW_HUD = BUILDER
            .comment("Whether to display the compact status HUD at the top-center of the screen.")
            .define("showHud", true);

    public static final ModConfigSpec.BooleanValue TRACK_WORLD_DROPS = BUILDER
            .comment("Whether to record item entities that spawn near mobs you kill (disabled by default for Sword Art Offline since mob drops go directly to inventory).")
            .define("trackWorldDrops", false);

    public static final ModConfigSpec.BooleanValue TRACK_INVENTORY_DROPS = BUILDER
            .comment("Whether to record items added directly into your inventory shortly after a kill.")
            .define("trackInventoryDrops", true);

    public static final ModConfigSpec.BooleanValue TRACK_SEEN_MOBS = BUILDER
            .comment("Debug feature: whether to record newly encountered mob species and their floors as SEEN events without requiring a kill.")
            .define("trackSeenMobs", false);

    public static final ModConfigSpec.BooleanValue TRACK_NON_HOSTILE_MOBS = BUILDER
            .comment("Whether to track non-hostile/passive mobs (vanilla animals, fish, squid, bats, untamed horses, and SAO equivalents).")
            .define("trackNonHostileMobs", true);

    public static final ModConfigSpec.IntValue KILL_ENGAGEMENT_TIMEOUT_MS = BUILDER
            .comment("How long (ms) after attacking a mob its death still counts as your kill.")
            .defineInRange("killEngagementTimeoutMs", 15000, 1000, 120000);

    public static final ModConfigSpec.IntValue DROP_ATTRIBUTION_WINDOW_MS = BUILDER
            .comment("How long (ms) after a mob dies nearby ground drops are linked to it.")
            .defineInRange("dropAttributionWindowMs", 10000, 500, 120000);

    public static final ModConfigSpec.IntValue INVENTORY_DROP_ATTRIBUTION_WINDOW_MS = BUILDER
            .comment("How long (ms) after a mob dies direct inventory drops can still be linked to it.")
            .defineInRange("inventoryDropAttributionWindowMs", 8000, 500, 30000);

    public static final ModConfigSpec.DoubleValue WORLD_DROP_RADIUS = BUILDER
            .comment("Maximum distance in blocks from a killed mob to match a ground item drop.")
            .defineInRange("worldDropRadius", 10.0, 1.0, 20.0);

    public static final ModConfigSpec.ConfigValue<String> OUTPUT_SUBFOLDER = BUILDER
            .comment("Subfolder inside the Minecraft game directory where Excel (.xlsx), CSV, and TXT logs are saved.")
            .define("outputSubfolder", "mob_drop_logs");

    public static final ModConfigSpec.BooleanValue EXPORT_EXCEL_XLSX = BUILDER
            .comment("Whether to automatically update the Microsoft Excel (.xlsx) workbook in real time on every kill and drop.")
            .define("exportExcelXlsx", true);

    public static final ModConfigSpec.ConfigValue<String> GOOGLE_SHEET_SECRET = BUILDER
            .comment("Optional shared secret token sent to Google Apps Script (must match MDT_SECRET in Script Properties). Set via /mdt gsheet secret <token>.")
            .define("googleSheetSecret", "");

    public static final ModConfigSpec.IntValue GOOGLE_SHEET_MIN_INTERVAL_MS = BUILDER
            .comment("Minimum milliseconds between Google Sheets live pushes (batches rapid kills cleanly).")
            .defineInRange("googleSheetMinIntervalMs", 4000, 500, 60000);

    public static final ModConfigSpec.BooleanValue DEBUG_LOGGING = BUILDER
            .comment("Print detailed kill and drop detection messages to client chat for troubleshooting.")
            .define("debugLogging", false);

    public static final ModConfigSpec SPEC = BUILDER.build();

    private ClientConfig() {
    }
}
