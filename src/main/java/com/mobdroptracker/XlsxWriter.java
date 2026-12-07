package com.mobdroptracker;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Zero-dependency OOXML (.xlsx) workbook writer sorted low-to-high by floor, without raw Mob/Item IDs.
 */
public final class XlsxWriter {
    private XlsxWriter() {
    }

    public static void writeWorkbook(Path targetFile, DropStats.StatsSnapshot snapshot) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(targetFile)), StandardCharsets.UTF_8)) {
            writeEntry(zos, "[Content_Types].xml", buildContentTypesXml());
            writeEntry(zos, "_rels/.rels", buildRootRelsXml());
            writeEntry(zos, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml());
            writeEntry(zos, "xl/workbook.xml", buildWorkbookXml());
            writeEntry(zos, "xl/styles.xml", buildStylesXml());
            writeEntry(zos, "xl/worksheets/sheet1.xml", buildCompiledByMobSheetXml(snapshot));
            writeEntry(zos, "xl/worksheets/sheet2.xml", buildMobItemBreakdownSheetXml(snapshot));
            writeEntry(zos, "xl/worksheets/sheet3.xml", buildItemCatalogSheetXml(snapshot));
        }
    }

    private static void writeEntry(ZipOutputStream zos, String name, String xml) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static String buildContentTypesXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                  <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                  <Override PartName="/xl/worksheets/sheet3.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
                </Types>
                """;
    }

    private static String buildRootRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>
                """;
    }

    private static String buildWorkbookRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet3.xml"/>
                  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>
                """;
    }

    private static String buildWorkbookXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="Compiled by Mob" sheetId="1" r:id="rId1"/>
                    <sheet name="Drops and Item Stats" sheetId="2" r:id="rId2"/>
                    <sheet name="Item Catalog" sheetId="3" r:id="rId3"/>
                  </sheets>
                </workbook>
                """;
    }

    private static String buildStylesXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <fonts count="2">
                    <font><sz val="11"/><name val="Calibri"/></font>
                    <font><b/><sz val="11"/><name val="Calibri"/></font>
                  </fonts>
                  <fills count="3">
                    <fill><patternFill patternType="none"/></fill>
                    <fill><patternFill patternType="gray125"/></fill>
                    <fill><patternFill patternType="solid"><fgColor rgb="FFD9E1F2"/><bgColor indexed="64"/></patternFill></fill>
                  </fills>
                  <borders count="1">
                    <border><left/><right/><top/><bottom/><diagonal/></border>
                  </borders>
                  <cellStyleXfs count="1">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
                  </cellStyleXfs>
                  <cellXfs count="4">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top"/></xf>
                    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment vertical="center"/></xf>
                    <xf numFmtId="10" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyAlignment="1"><alignment vertical="top"/></xf>
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>
                  </cellXfs>
                </styleSheet>
                """;
    }

    /**
     * Sheet 1: One row per unique Floor + Mob, sorted low-to-high by floor.
     */
    private static String buildCompiledByMobSheetXml(DropStats.StatsSnapshot snapshot) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n");
        sb.append("  <cols>\n");
        sb.append("    <col min=\"1\" max=\"1\" width=\"15\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"2\" max=\"2\" width=\"28\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"3\" max=\"3\" width=\"10\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"4\" max=\"4\" width=\"13\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"5\" max=\"5\" width=\"13\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"6\" max=\"6\" width=\"60\" customWidth=\"1\"/>\n");
        sb.append("  </cols>\n");
        sb.append("  <sheetData>\n");

        int row = 1;
        sb.append("    <row r=\"1\">");
        appendStrCell(sb, "A1", "Floor", 1);
        appendStrCell(sb, "B1", "Mob Name", 1);
        appendStrCell(sb, "C1", "Kills", 1);
        appendStrCell(sb, "D1", "Unique Drops", 1);
        appendStrCell(sb, "E1", "Total Items", 1);
        appendStrCell(sb, "F1", "Compiled Drops (Qty & Drop Rate)", 1);
        sb.append("</row>\n");

        for (DropStats.MobSnapshot mob : snapshot.mobs()) {
            row++;
            int totalQty = 0;
            List<DropStats.ItemDropSnapshot> drops = mob.drops();
            StringBuilder dropSummary = new StringBuilder();
            for (DropStats.ItemDropSnapshot drop : drops) {
                totalQty += drop.totalQuantity();
                double rate = mob.kills() > 0 ? (drop.dropEvents() * 100.0 / mob.kills()) : 0.0;
                if (!dropSummary.isEmpty()) {
                    dropSummary.append('\n');
                }
                dropSummary.append(String.format(Locale.ROOT, "%s x%d (%d drops, %.1f%%)",
                        drop.itemName(), drop.totalQuantity(), drop.dropEvents(), rate));
            }
            if (dropSummary.isEmpty()) {
                dropSummary.append("(No drops recorded yet)");
            }

            sb.append("    <row r=\"").append(row).append("\">");
            appendStrCell(sb, "A" + row, mob.floorName(), 0);
            appendStrCell(sb, "B" + row, mob.mobName(), 0);
            appendNumCell(sb, "C" + row, mob.kills(), 0);
            appendNumCell(sb, "D" + row, drops.size(), 0);
            appendNumCell(sb, "E" + row, totalQty, 0);
            appendStrCell(sb, "F" + row, dropSummary.toString(), 3);
            sb.append("</row>\n");
        }

        sb.append("  </sheetData>\n");
        sb.append("  <autoFilter ref=\"A1:F").append(row).append("\"/>\n");
        sb.append("</worksheet>\n");
        return sb.toString();
    }

    /**
     * Sheet 2: Grouped Floor -> Mob -> Drop items with Item Stats & Info (no IDs).
     */
    private static String buildMobItemBreakdownSheetXml(DropStats.StatsSnapshot snapshot) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n");
        sb.append("  <cols>\n");
        sb.append("    <col min=\"1\" max=\"1\" width=\"15\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"2\" max=\"2\" width=\"28\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"3\" max=\"3\" width=\"11\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"4\" max=\"4\" width=\"28\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"5\" max=\"5\" width=\"12\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"6\" max=\"6\" width=\"12\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"7\" max=\"7\" width=\"12\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"8\" max=\"8\" width=\"13\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"9\" max=\"9\" width=\"18\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"10\" max=\"10\" width=\"56\" customWidth=\"1\"/>\n");
        sb.append("  </cols>\n");
        sb.append("  <sheetData>\n");

        int row = 1;
        sb.append("    <row r=\"1\">");
        appendStrCell(sb, "A1", "Floor", 1);
        appendStrCell(sb, "B1", "Mob Name", 1);
        appendStrCell(sb, "C1", "Mob Kills", 1);
        appendStrCell(sb, "D1", "Item Name", 1);
        appendStrCell(sb, "E1", "Total Qty", 1);
        appendStrCell(sb, "F1", "Drop Events", 1);
        appendStrCell(sb, "G1", "Drop Rate", 1);
        appendStrCell(sb, "H1", "Rarity", 1);
        appendStrCell(sb, "I1", "Stack / Durability", 1);
        appendStrCell(sb, "J1", "Item Stats & Info", 1);
        sb.append("</row>\n");

        for (DropStats.MobSnapshot mob : snapshot.mobs()) {
            List<DropStats.ItemDropSnapshot> drops = mob.drops();
            if (drops.isEmpty()) {
                row++;
                sb.append("    <row r=\"").append(row).append("\">");
                appendStrCell(sb, "A" + row, mob.floorName(), 0);
                appendStrCell(sb, "B" + row, mob.mobName(), 0);
                appendNumCell(sb, "C" + row, mob.kills(), 0);
                appendStrCell(sb, "D" + row, "(no drops)", 0);
                appendNumCell(sb, "E" + row, 0, 0);
                appendNumCell(sb, "F" + row, 0, 0);
                appendNumCell(sb, "G" + row, 0, 2);
                appendStrCell(sb, "H" + row, "", 0);
                appendStrCell(sb, "I" + row, "", 0);
                appendStrCell(sb, "J" + row, "", 3);
                sb.append("</row>\n");
            } else {
                int mobFirstRow = row + 1;
                for (int i = 0; i < drops.size(); i++) {
                    DropStats.ItemDropSnapshot drop = drops.get(i);
                    row++;
                    boolean isFirst = (i == 0);
                    double rateRatio = mob.kills() > 0 ? ((double) drop.dropEvents() / mob.kills()) : 0.0;
                    sb.append("    <row r=\"").append(row).append("\">");
                    appendStrCell(sb, "A" + row, isFirst ? mob.floorName() : "", 0);
                    appendStrCell(sb, "B" + row, isFirst ? mob.mobName() : "", 0);
                    if (isFirst) {
                        appendNumCell(sb, "C" + row, mob.kills(), 0);
                    } else {
                        appendStrCell(sb, "C" + row, "", 0);
                    }
                    appendStrCell(sb, "D" + row, drop.itemName(), 0);
                    appendNumCell(sb, "E" + row, drop.totalQuantity(), 0);
                    appendNumCell(sb, "F" + row, drop.dropEvents(), 0);
                    appendFormulaCell(sb, "G" + row,
                            String.format(Locale.ROOT, "IF(C%d&gt;0,F%d/C%d,0)", mobFirstRow, row, mobFirstRow),
                            String.format(Locale.ROOT, "%.6f", rateRatio), 2);
                    appendStrCell(sb, "H" + row, drop.rarity(), 0);
                    appendStrCell(sb, "I" + row, drop.stackOrDurability(), 0);
                    appendStrCell(sb, "J" + row, drop.statsText(), 3);
                    sb.append("</row>\n");
                }
            }
        }

        sb.append("  </sheetData>\n");
        sb.append("  <autoFilter ref=\"A1:J").append(row).append("\"/>\n");
        sb.append("</worksheet>\n");
        return sb.toString();
    }

    /**
     * Sheet 3: Compiled unique items sorted by earliest floor, without raw IDs.
     */
    private static String buildItemCatalogSheetXml(DropStats.StatsSnapshot snapshot) {
        final class CatalogItem {
            int earliestFloorNumber;
            String earliestFloorName;
            final String itemName;
            final String rarity;
            final String stackOrDurability;
            final String statsText;
            int totalQty;
            final List<String> sources = new ArrayList<>();

            CatalogItem(int floorNum, String floorName, DropStats.ItemDropSnapshot d) {
                this.earliestFloorNumber = floorNum;
                this.earliestFloorName = floorName;
                this.itemName = d.itemName();
                this.rarity = d.rarity();
                this.stackOrDurability = d.stackOrDurability();
                this.statsText = d.statsText();
            }
        }

        Map<String, CatalogItem> catalog = new LinkedHashMap<>();
        for (DropStats.MobSnapshot mob : snapshot.mobs()) {
            for (DropStats.ItemDropSnapshot drop : mob.drops()) {
                String key = drop.itemName() + "|" + drop.statsText();
                CatalogItem item = catalog.computeIfAbsent(key,
                        k -> new CatalogItem(mob.floorNumber(), mob.floorName(), drop));
                if (mob.floorNumber() < item.earliestFloorNumber) {
                    item.earliestFloorNumber = mob.floorNumber();
                    item.earliestFloorName = mob.floorName();
                }
                item.totalQty += drop.totalQuantity();
                item.sources.add(mob.floorName() + " - " + mob.mobName() + " (x" + drop.totalQuantity() + ")");
            }
        }

        List<CatalogItem> sorted = new ArrayList<>(catalog.values());
        sorted.sort(Comparator.comparingInt((CatalogItem c) -> c.earliestFloorNumber)
                .thenComparing(c -> c.itemName, String.CASE_INSENSITIVE_ORDER));

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n");
        sb.append("  <cols>\n");
        sb.append("    <col min=\"1\" max=\"1\" width=\"15\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"2\" max=\"2\" width=\"28\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"3\" max=\"3\" width=\"12\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"4\" max=\"4\" width=\"13\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"5\" max=\"5\" width=\"18\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"6\" max=\"6\" width=\"38\" customWidth=\"1\"/>\n");
        sb.append("    <col min=\"7\" max=\"7\" width=\"56\" customWidth=\"1\"/>\n");
        sb.append("  </cols>\n");
        sb.append("  <sheetData>\n");

        int row = 1;
        sb.append("    <row r=\"1\">");
        appendStrCell(sb, "A1", "Earliest Floor", 1);
        appendStrCell(sb, "B1", "Item Name", 1);
        appendStrCell(sb, "C1", "Total Qty", 1);
        appendStrCell(sb, "D1", "Rarity", 1);
        appendStrCell(sb, "E1", "Stack / Durability", 1);
        appendStrCell(sb, "F1", "Dropped By", 1);
        appendStrCell(sb, "G1", "Item Stats & Info", 1);
        sb.append("</row>\n");

        for (CatalogItem item : sorted) {
            row++;
            sb.append("    <row r=\"").append(row).append("\">");
            appendStrCell(sb, "A" + row, item.earliestFloorName, 0);
            appendStrCell(sb, "B" + row, item.itemName, 0);
            appendNumCell(sb, "C" + row, item.totalQty, 0);
            appendStrCell(sb, "D" + row, item.rarity, 0);
            appendStrCell(sb, "E" + row, item.stackOrDurability, 0);
            appendStrCell(sb, "F" + row, String.join("\n", item.sources), 3);
            appendStrCell(sb, "G" + row, item.statsText, 3);
            sb.append("</row>\n");
        }

        sb.append("  </sheetData>\n");
        sb.append("  <autoFilter ref=\"A1:G").append(row).append("\"/>\n");
        sb.append("</worksheet>\n");
        return sb.toString();
    }

    private static void appendStrCell(StringBuilder sb, String ref, String value, int styleIdx) {
        sb.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"");
        if (styleIdx > 0) {
            sb.append(" s=\"").append(styleIdx).append("\"");
        }
        sb.append("><is><t xml:space=\"preserve\">").append(escapeXml(value)).append("</t></is></c>");
    }

    private static void appendNumCell(StringBuilder sb, String ref, int value, int styleIdx) {
        sb.append("<c r=\"").append(ref).append("\"");
        if (styleIdx > 0) {
            sb.append(" s=\"").append(styleIdx).append("\"");
        }
        sb.append("><v>").append(value).append("</v></c>");
    }

    private static void appendFormulaCell(StringBuilder sb, String ref, String formulaXml, String cachedValue, int styleIdx) {
        sb.append("<c r=\"").append(ref).append("\" s=\"").append(styleIdx).append("\">")
                .append("<f>").append(formulaXml).append("</f>")
                .append("<v>").append(cachedValue).append("</v></c>");
    }

    private static String escapeXml(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                continue;
            }
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
