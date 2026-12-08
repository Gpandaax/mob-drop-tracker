#!/usr/bin/env node
import fs from "node:fs";
import crypto from "node:crypto";

/**
 * One-time importer for migrating existing Google Sheet CSV exports (or mob_drops_state.json)
 * into the Cloudflare D1 database via POST /admin/import.
 *
 * Usage:
 *   set ADMIN_TOKEN=... (or store ADMIN_TOKEN=... in backend/.dev.vars)
 *   node backend/import-sheet.mjs <path-to-csv-or-json> <worker-base-url>
 */

const [, , filePath, workerUrlArg] = process.argv;
if (!filePath || !workerUrlArg) {
  console.error("Usage: node backend/import-sheet.mjs <path-to-exported.csv|mob_drops_state.json> <https://your-worker.workers.dev>");
  process.exit(1);
}

const workerUrl = workerUrlArg.replace(/\/+$/, "");
const adminToken = loadAdminToken();
if (!adminToken) {
  console.error("Missing ADMIN_TOKEN environment variable (or backend/.dev.vars ADMIN_TOKEN=...).");
  process.exit(1);
}

const raw = fs.readFileSync(filePath, "utf8").replace(/^\uFEFF/, "");
let events = [];

if (filePath.toLowerCase().endsWith(".json")) {
  events = parseStateJson(JSON.parse(raw));
} else {
  events = parseCsvEvents(raw);
}

console.log(`Parsed ${events.length} event(s) from ${filePath}`);
if (events.length === 0) {
  process.exit(0);
}

const CHUNK = 500;
let totalInserted = 0;
let totalDuplicates = 0;

for (let i = 0; i < events.length; i += CHUNK) {
  const batch = events.slice(i, i + CHUNK);
  const resp = await fetch(`${workerUrl}/admin/import`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${adminToken}`,
    },
    body: JSON.stringify({ modVersion: "import", events: batch }),
  });
  const json = await resp.json().catch(() => ({}));
  if (!resp.ok || !json.ok) {
    console.error(`Import failed at batch ${i}: HTTP ${resp.status}`, json);
    process.exit(1);
  }
  totalInserted += json.inserted || 0;
  totalDuplicates += json.duplicates || 0;
  console.log(`Batch ${Math.floor(i / CHUNK) + 1}: inserted=${json.inserted}, duplicates=${json.duplicates}`);
}

console.log(`Done! Total inserted=${totalInserted}, duplicates skipped=${totalDuplicates}`);

function loadAdminToken() {
  if (process.env.ADMIN_TOKEN) return process.env.ADMIN_TOKEN.trim();
  for (const candidate of ["backend/.dev.vars", ".dev.vars"]) {
    if (fs.existsSync(candidate)) {
      const lines = fs.readFileSync(candidate, "utf8").replace(/^\uFEFF/, "").split(/\r?\n/);
      for (const line of lines) {
        const m = line.match(/^ADMIN_TOKEN\s*=\s*(.+)$/);
        if (m) return m[1].trim().replace(/^["']|["']$/g, "");
      }
    }
  }
  return "";
}

function parseStateJson(snap) {
  const out = [];
  if (Array.isArray(snap.unsentEvents)) {
    out.push(...snap.unsentEvents);
  }
  if (Array.isArray(snap.mobs)) {
    for (const mob of snap.mobs) {
      const kills = Number(mob.kills || 0);
      for (let k = 0; k < kills; k++) {
        out.push({
          eventId: stableId(`json-kill|${mob.floorNumber}|${mob.floorName}|${mob.mobName}|${mob.mobId}|${k}`),
          timestamp: snap.lastUpdatedAt || "",
          eventType: "KILL",
          floorNumber: mob.floorNumber ?? 9999,
          floorName: mob.floorName || "Unknown Floor",
          mobName: mob.mobName,
          mobId: mob.mobId || "",
          elite: false,
          source: "IMPORT",
        });
      }
      for (const d of mob.drops || []) {
        const dropEvents = Number(d.dropEvents || 1);
        const totalQty = Number(d.totalQuantity || 0);
        if (totalQty <= 0) continue;
        // Preserve exact total quantity & drop event count when importing compiled JSON
        const base = Math.floor(totalQty / dropEvents);
        let rem = totalQty % dropEvents;
        for (let idx = 0; idx < dropEvents; idx++) {
          const qty = base + (rem-- > 0 ? 1 : 0);
          if (qty <= 0) continue;
          out.push({
            eventId: stableId(`json-drop|${mob.floorNumber}|${mob.mobName}|${d.itemName}|${d.itemId}|${d.statsText}|${idx}`),
            timestamp: snap.lastUpdatedAt || "",
            eventType: "DROP",
            floorNumber: mob.floorNumber ?? 9999,
            floorName: mob.floorName || "Unknown Floor",
            mobName: mob.mobName,
            mobId: mob.mobId || "",
            elite: false,
            itemName: d.itemName,
            itemId: d.itemId || "",
            quantity: qty,
            source: "IMPORT",
            rarity: d.rarity || "",
            stackOrDurability: d.stackOrDurability || "",
            statsText: d.statsText || "",
          });
        }
      }
    }
  }
  return out;
}

function parseCsvEvents(csvText) {
  const rows = parseCsv(csvText);
  if (rows.length < 2) return [];
  const headers = rows[0].map((h) => h.trim().toLowerCase().replace(/[^a-z0-9]+/g, ""));

  const col = (...names) => {
    for (const n of names) {
      const idx = headers.indexOf(n);
      if (idx !== -1) return idx;
    }
    return -1;
  };

  const iEventId = col("eventid", "id");
  const iTs = col("timestamp", "time", "date");
  const iType = col("eventtype", "type");
  const iFloorNum = col("floornumber", "floornum");
  const iFloorName = col("floorname", "floor");
  const iMobName = col("mobname", "mob");
  const iMobId = col("mobid");
  const iElite = col("elite", "iselite");
  const iItemName = col("itemname", "item");
  const iItemId = col("itemid");
  const iQty = col("quantity", "qty", "count");
  const iSource = col("source");
  const iRarity = col("rarity");
  const iStack = col("stackordurability", "stackdurability", "durability", "stack");
  const iStats = col("statstext", "itemstats", "stats");

  const events = [];
  for (let r = 1; r < rows.length; r++) {
    const row = rows[r];
    if (row.every((c) => !c.trim())) continue;

    const get = (idx) => (idx >= 0 && idx < row.length ? row[idx].trim() : "");
    const mobName = get(iMobName);
    if (!mobName) continue;

    const floorName = get(iFloorName) || "Unknown Floor";
    let floorNumber = Number.parseInt(get(iFloorNum), 10);
    if (!Number.isFinite(floorNumber)) {
      const m = floorName.match(/floor\s*(\d+)/i);
      floorNumber = m ? Number.parseInt(m[1], 10) : 9999;
    }

    const itemName = get(iItemName);
    let eventType = get(iType).toUpperCase();
    const source = get(iSource);
    if (!eventType) {
      if (itemName) eventType = "DROP";
      else if (source.toUpperCase() === "SEEN") eventType = "SEEN";
      else eventType = "KILL";
    }

    const quantity = eventType === "DROP" ? Math.max(1, Number.parseInt(get(iQty), 10) || 1) : 0;
    const rawId = get(iEventId);
    const eventId = rawId || stableId(`csv|${r}|${row.join("|")}`);
    const eliteVal = get(iElite).toLowerCase();

    events.push({
      eventId,
      timestamp: get(iTs),
      eventType,
      floorNumber,
      floorName,
      mobName,
      mobId: get(iMobId),
      elite: eliteVal === "true" || eliteVal === "1" || eliteVal === "yes",
      itemName,
      itemId: get(iItemId),
      quantity,
      source: source || (eventType === "KILL" ? "COMBAT" : "INVENTORY"),
      rarity: get(iRarity),
      stackOrDurability: get(iStack),
      statsText: get(iStats),
    });
  }
  return events;
}

function stableId(seed) {
  return "imp-" + crypto.createHash("sha256").update(seed).digest("hex").slice(0, 28);
}

function parseCsv(text) {
  const rows = [];
  let row = [];
  let cell = "";
  let inQuotes = false;

  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          cell += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        cell += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === ",") {
      row.push(cell);
      cell = "";
    } else if (ch === "\r") {
      if (text[i + 1] === "\n") i++;
      row.push(cell);
      rows.push(row);
      row = [];
      cell = "";
    } else if (ch === "\n") {
      row.push(cell);
      rows.push(row);
      row = [];
      cell = "";
    } else {
      cell += ch;
    }
  }
  if (cell.length > 0 || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }
  return rows;
}
