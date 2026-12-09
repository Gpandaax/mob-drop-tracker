const MAX_BODY_BYTES = 512 * 1024;
const MAX_CLIENT_BATCH = 100;
const MAX_ADMIN_IMPORT_BATCH = 500;
const CACHE_TTL_SECONDS = 60;
const RATE_LIMIT_WINDOW_MS = 60_000;
const INGEST_RATE_LIMIT_PER_MIN = 30;
const PING_RATE_LIMIT_PER_MIN = 60;
const EVENT_ID_PATTERN = /^[a-zA-Z0-9_-]{8,64}$/;
const ipRateBuckets = new Map();

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization",
};

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    try {
      if (request.method === "GET" && (path === "/" || path === "/version.json")) {
        return handleGetVersion(request, env);
      }
      if (request.method === "GET" && path === "/api/drops") {
        return handleGetDrops(request, env);
      }
      if (request.method === "GET" && path === "/api/health") {
        return jsonResponse({ ok: true, service: "mob-drop-tracker-api" }, 200);
      }
      if (request.method === "POST" && path === "/api/ping") {
        if (isRateLimited(request, "ping", PING_RATE_LIMIT_PER_MIN)) {
          return jsonResponse({ error: "Too many requests" }, 429);
        }
        return handleViewerPing(request, env);
      }
      if (request.method === "POST" && path === "/api/submit-drop") {
        if (isRateLimited(request, "submit", 20)) {
          return jsonResponse({ error: "Rate limit exceeded — please wait a moment." }, 429);
        }
        return handleWebSubmitDrop(request, env, ctx);
      }
      if (request.method === "POST" && (path === "/" || path === "/ingest")) {
        if (isRateLimited(request, "ingest", INGEST_RATE_LIMIT_PER_MIN)) {
          return jsonResponse({ error: "Rate limit exceeded" }, 429);
        }
        return handleIngest(request, env, ctx, false);
      }
      if (request.method === "GET" && path === "/admin/state") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminState(env);
      }
      if (request.method === "POST" && path === "/admin/banners") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminBanners(request, env, ctx);
      }
      if (request.method === "POST" && path === "/admin/import") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleIngest(request, env, ctx, true);
      }
      if (request.method === "POST" && path === "/admin/rebuild") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminRebuild(request, env, ctx);
      }
      if (request.method === "POST" && path === "/admin/config") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminConfig(request, env, ctx);
      }
      if (request.method === "POST" && path === "/admin/delete-drop") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminDeleteDrop(request, env, ctx);
      }
      if (request.method === "POST" && path === "/admin/delete-mob") {
        if (!(await isAuthorizedAdmin(request, env))) {
          return jsonResponse({ error: "Unauthorized" }, 401);
        }
        return handleAdminDeleteMob(request, env, ctx);
      }

      return jsonResponse({ error: "Not found" }, 404);
    } catch (err) {
      console.error("Worker error:", err);
      return jsonResponse({ error: "Internal server error" }, 500);
    }
  },
};

async function handleGetVersion(request, env) {
  const cached = await matchCache(request.url, "/version.json");
  if (cached) return cached;

  const cfg = await loadAppConfig(env.DB);
  const mcVersion = cfg.mcVersion || "26.2";
  const latestVersion = cfg.latestVersion || "1.7.13";
  const minVersion = cfg.minVersion || "";
  const homepage = cfg.homepage || "https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker";
  const fileUrl = cfg.fileUrl || homepage;
  const changelog = cfg.changelog || "Latest release on CurseForge";

  const payload = {
    homepage,
    promos: {
      [`${mcVersion}-latest`]: latestVersion,
      [`${mcVersion}-recommended`]: latestVersion,
    },
    minVersion,
    fileUrl,
    [mcVersion]: {
      [latestVersion]: changelog,
    },
  };

  const resp = jsonResponse(payload, 200, {
    "Cache-Control": `public, max-age=${CACHE_TTL_SECONDS}`,
  });
  await putCache(request.url, "/version.json", resp.clone());
  return resp;
}

async function handleGetDrops(request, env) {
  const cached = await matchCache(request.url, "/api/drops");
  if (cached) return cached;

  const [mobsRes, dropsRes, cfg] = await Promise.all([
    env.DB.prepare(
      `SELECT floor_name, mob_name, floor_number, mob_id, elite, boss, kills, seen_count, last_seen_at
       FROM mob_stats
       ORDER BY floor_number ASC, floor_name ASC, mob_name ASC`
    ).all(),
    env.DB.prepare(
      `SELECT floor_name, mob_name, item_name, floor_number, mob_id, elite, item_id,
              rarity, stack_or_durability, stats_text, min_qty, max_qty, total_quantity, drop_events
       FROM drop_stats
       ORDER BY drop_events DESC, total_quantity DESC, item_name ASC`
    ).all(),
    loadAppConfig(env.DB),
  ]);

  const mobMap = new Map();
  let totalKills = 0;
  let totalDropItems = 0;
  let lastUpdatedAt = "";

  for (const row of mobsRes.results || []) {
    const key = mobKey(row.floor_name, row.mob_name);
    totalKills += Number(row.kills) || 0;
    if (row.last_seen_at && row.last_seen_at > lastUpdatedAt) {
      lastUpdatedAt = row.last_seen_at;
    }
    mobMap.set(key, {
      floorNumber: Number(row.floor_number) || 9999,
      floorName: row.floor_name,
      mobName: row.mob_name,
      mobId: row.mob_id || "",
      elite: row.elite === 1,
      boss: row.boss === 1 || isKnownBossName(row.mob_name),
      kills: Number(row.kills) || 0,
      seenCount: Number(row.seen_count) || 0,
      lastSeenAt: row.last_seen_at || "",
      drops: [],
    });
  }

  for (const row of dropsRes.results || []) {
    const key = mobKey(row.floor_name, row.mob_name);
    let mob = mobMap.get(key);
    if (!mob) {
      mob = {
        floorNumber: Number(row.floor_number) || 9999,
        floorName: row.floor_name,
        mobName: row.mob_name,
        mobId: row.mob_id || "",
        elite: row.elite === 1,
        boss: isKnownBossName(row.mob_name),
        kills: 0,
        seenCount: 0,
        lastSeenAt: "",
        drops: [],
      };
      mobMap.set(key, mob);
    }
    const qty = Number(row.total_quantity) || 0;
    const dropEvents = Number(row.drop_events) || 0;
    totalDropItems += qty;
    mob.drops.push({
      itemName: row.item_name,
      itemId: row.item_id || "",
      rarity: row.rarity || "",
      stackOrDurability: row.stack_or_durability || "",
      statsText: row.stats_text || "",
      minQty: Number(row.min_qty) || 1,
      maxQty: Number(row.max_qty) || 1,
      totalQuantity: qty,
      dropEvents,
    });
  }

  const mobs = Array.from(mobMap.values());
  const banners = parseBannersJson(cfg.bannersJson).filter((b) => b.enabled !== false);
  const payload = {
    updatedAt: lastUpdatedAt || new Date().toISOString(),
    latestVersion: cfg.latestVersion || "1.7.13",
    minVersion: cfg.minVersion || "",
    curseforgeUrl: cfg.homepage || "https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker",
    banners,
    totals: {
      uniqueMobs: mobs.length,
      kills: totalKills,
      dropItems: totalDropItems,
    },
    mobs,
  };

  const resp = jsonResponse(payload, 200, {
    "Cache-Control": `public, max-age=${CACHE_TTL_SECONDS}`,
  });
  await putCache(request.url, "/api/drops", resp.clone());
  return resp;
}

async function handleIngest(request, env, ctx, isAdminImport) {
  const body = await readJsonBody(request, MAX_BODY_BYTES);
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return jsonResponse({ error: "Expected JSON object body" }, 400);
  }

  const modVersion = cleanText(body.modVersion, 32);
  if (!isAdminImport) {
    const cfg = await loadAppConfig(env.DB);
    const minVersion = cfg.minVersion || "";
    if (isComparableVersion(minVersion)) {
      if (!isComparableVersion(modVersion) || compareVersions(modVersion, minVersion) < 0) {
        return jsonResponse(
          { error: `Update required (v${minVersion}+) on CurseForge before syncing.` },
          403
        );
      }
    }
  }

  const rawEvents = body.events;
  if (!Array.isArray(rawEvents)) {
    return jsonResponse({ error: "Missing events array" }, 400);
  }
  if (rawEvents.length === 0) {
    return jsonResponse({ ok: true, received: 0, inserted: 0 }, 200);
  }
  const maxBatch = isAdminImport ? MAX_ADMIN_IMPORT_BATCH : MAX_CLIENT_BATCH;
  if (rawEvents.length > maxBatch) {
    return jsonResponse({ error: `Batch exceeds maximum of ${maxBatch} events` }, 400);
  }

  const translationCache = new Map();
  const normalized = [];
  for (let i = 0; i < rawEvents.length; i++) {
    const item = await normalizeEvent(rawEvents[i], modVersion, env, translationCache);
    if (!item.ok) {
      return jsonResponse({ error: `Invalid event at index ${i}: ${item.error}` }, 400);
    }
    normalized.push(item.event);
  }

  const insertStmt = env.DB.prepare(
    `INSERT INTO events (
       event_id, timestamp, event_type, floor_number, floor_name,
       mob_name, mob_id, elite, boss, item_name, item_id,
       quantity, source, rarity, stack_or_durability, stats_text,
       stats_hash, mod_version
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(event_id) DO NOTHING`
  );

  const insertBatch = normalized.map((ev) =>
    insertStmt.bind(
      ev.eventId,
      ev.timestamp,
      ev.eventType,
      ev.floorNumber,
      ev.floorName,
      ev.mobName,
      ev.mobId,
      ev.elite,
      ev.boss,
      ev.itemName,
      ev.itemId,
      ev.quantity,
      ev.source,
      ev.rarity,
      ev.stackOrDurability,
      ev.statsText,
      ev.statsHash,
      ev.modVersion
    )
  );

  const insertResults = await env.DB.batch(insertBatch);
  const newEvents = [];
  for (let i = 0; i < insertResults.length; i++) {
    if ((insertResults[i]?.meta?.changes || 0) > 0) {
      newEvents.push(normalized[i]);
    }
  }

  if (newEvents.length > 0) {
    await applyRollups(env.DB, newEvents);
    ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));
  }

  return jsonResponse(
    {
      ok: true,
      received: normalized.length,
      inserted: newEvents.length,
      duplicates: normalized.length - newEvents.length,
    },
    200
  );
}

async function applyRollups(db, newEvents) {
  const mobAgg = new Map();
  const dropAgg = new Map();

  for (const ev of newEvents) {
    const mKey = mobKey(ev.floorName, ev.mobName);
    let m = mobAgg.get(mKey);
    if (!m) {
      m = {
        floorNumber: ev.floorNumber,
        floorName: ev.floorName,
        mobName: ev.mobName,
        mobId: ev.mobId,
        elite: ev.elite,
        boss: ev.boss,
        kills: 0,
        seenCount: 0,
        lastSeenAt: ev.timestamp,
      };
      mobAgg.set(mKey, m);
    }
    if (ev.floorNumber < m.floorNumber) m.floorNumber = ev.floorNumber;
    if (!m.mobId && ev.mobId) m.mobId = ev.mobId;
    if (ev.elite) m.elite = 1;
    if (ev.boss) m.boss = 1;
    if (ev.timestamp > m.lastSeenAt) m.lastSeenAt = ev.timestamp;

    if (ev.eventType === "KILL") {
      m.kills += 1;
    } else if (ev.eventType === "SEEN") {
      m.seenCount += 1;
    } else if (ev.eventType === "DROP") {
      const dKey = `${mKey}|${ev.itemName}|${ev.statsHash}`;
      let d = dropAgg.get(dKey);
      if (!d) {
        d = {
          floorNumber: ev.floorNumber,
          floorName: ev.floorName,
          mobName: ev.mobName,
          mobId: ev.mobId,
          elite: ev.elite,
          itemName: ev.itemName,
          itemId: ev.itemId,
          rarity: ev.rarity,
          stackOrDurability: ev.stackOrDurability,
          statsText: ev.statsText,
          statsHash: ev.statsHash,
          minQty: ev.quantity,
          maxQty: ev.quantity,
          totalQuantity: 0,
          dropEvents: 0,
        };
        dropAgg.set(dKey, d);
      }
      if (!d.itemId && ev.itemId) d.itemId = ev.itemId;
      if (!d.rarity && ev.rarity) d.rarity = ev.rarity;
      if (!d.stackOrDurability && ev.stackOrDurability) d.stackOrDurability = ev.stackOrDurability;
      if (!d.statsText && ev.statsText) d.statsText = ev.statsText;
      if (ev.quantity < d.minQty) d.minQty = ev.quantity;
      if (ev.quantity > d.maxQty) d.maxQty = ev.quantity;
      d.totalQuantity += ev.quantity;
      d.dropEvents += 1;
    }
  }

  const mobStmt = db.prepare(
    `INSERT INTO mob_stats (
       floor_name, mob_name, floor_number, mob_id, elite, boss, kills, seen_count, last_seen_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(floor_name, mob_name) DO UPDATE SET
       floor_number = MIN(mob_stats.floor_number, excluded.floor_number),
       mob_id = COALESCE(NULLIF(mob_stats.mob_id, ''), excluded.mob_id),
       elite = MAX(mob_stats.elite, excluded.elite),
       boss = MAX(mob_stats.boss, excluded.boss),
       kills = mob_stats.kills + excluded.kills,
       seen_count = mob_stats.seen_count + excluded.seen_count,
       last_seen_at = CASE
         WHEN excluded.last_seen_at > mob_stats.last_seen_at THEN excluded.last_seen_at
         ELSE mob_stats.last_seen_at
       END`
  );

  const dropStmt = db.prepare(
    `INSERT INTO drop_stats (
       floor_name, mob_name, item_name, stats_hash,
       floor_number, mob_id, elite, item_id, rarity, stack_or_durability, stats_text,
       min_qty, max_qty, total_quantity, drop_events
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(floor_name, mob_name, item_name, stats_hash) DO UPDATE SET
       floor_number = MIN(drop_stats.floor_number, excluded.floor_number),
       mob_id = COALESCE(NULLIF(drop_stats.mob_id, ''), excluded.mob_id),
       elite = MAX(drop_stats.elite, excluded.elite),
       item_id = COALESCE(NULLIF(drop_stats.item_id, ''), excluded.item_id),
       rarity = COALESCE(NULLIF(drop_stats.rarity, ''), excluded.rarity),
       stack_or_durability = COALESCE(NULLIF(drop_stats.stack_or_durability, ''), excluded.stack_or_durability),
       stats_text = COALESCE(NULLIF(drop_stats.stats_text, ''), excluded.stats_text),
       min_qty = MIN(drop_stats.min_qty, excluded.min_qty),
       max_qty = MAX(drop_stats.max_qty, excluded.max_qty),
       total_quantity = drop_stats.total_quantity + excluded.total_quantity,
       drop_events = drop_stats.drop_events + excluded.drop_events`
  );

  const stmts = [];
  for (const m of mobAgg.values()) {
    stmts.push(
      mobStmt.bind(
        m.floorName,
        m.mobName,
        m.floorNumber,
        m.mobId,
        m.elite,
        m.boss || 0,
        m.kills,
        m.seenCount,
        m.lastSeenAt
      )
    );
  }
  for (const d of dropAgg.values()) {
    stmts.push(
      dropStmt.bind(
        d.floorName,
        d.mobName,
        d.itemName,
        d.statsHash,
        d.floorNumber,
        d.mobId,
        d.elite,
        d.itemId,
        d.rarity,
        d.stackOrDurability,
        d.statsText,
        d.minQty,
        d.maxQty,
        d.totalQuantity,
        d.dropEvents
      )
    );
  }

  for (let i = 0; i < stmts.length; i += 100) {
    await db.batch(stmts.slice(i, i + 100));
  }
}

async function handleAdminRebuild(request, env, ctx) {
  await env.DB.batch([
    env.DB.prepare(`DELETE FROM mob_stats`),
    env.DB.prepare(`DELETE FROM drop_stats`),
  ]);

  const rowsRes = await env.DB.prepare(
    `SELECT event_id, timestamp, event_type, floor_number, floor_name,
            mob_name, mob_id, elite, boss, item_name, item_id, quantity,
            source, rarity, stack_or_durability, stats_text, mod_version
     FROM events`
  ).all();

  const normalized = [];
  for (const r of rowsRes.results || []) {
    const cleanStats = stripVolatileStats(r.stats_text);
    const statsHash = cleanStats ? await sha256Short(cleanStats) : "";
    const floorNumber = resolveFloorNumber(r.floor_name, r.floor_number);
    const mobName = normalizeMobName(r.mob_name);
    const elite = /^(elite|sun-gilded)\s+/i.test(mobName) ? 1 : 0;
    const boss = r.boss === 1 || isKnownBossName(mobName) ? 1 : 0;

    normalized.push({
      eventId: r.event_id,
      timestamp: r.timestamp,
      eventType: r.event_type,
      floorNumber,
      floorName: r.floor_name || "Unknown Floor",
      mobName,
      mobId: r.mob_id || "",
      elite,
      boss,
      itemName: r.item_name || "",
      itemId: r.item_id || "",
      quantity: Number(r.quantity) || 0,
      source: r.source || "",
      rarity: r.rarity || "",
      stackOrDurability: r.stack_or_durability || "",
      statsText: cleanStats,
      statsHash,
      modVersion: r.mod_version || "",
    });
  }

  await applyRollups(env.DB, normalized);
  ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));
  return jsonResponse({ ok: true, rebuilt: true, eventsProcessed: normalized.length }, 200);
}

async function handleAdminState(env) {
  const cutoff = Math.floor(Date.now() / 1000) - 90;
  const [cfg, countRes, recentRes, viewersRes] = await Promise.all([
    loadAppConfig(env.DB),
    env.DB.prepare(`SELECT COUNT(*) as total_events, MAX(created_at) as latest_ingest_utc FROM events`).first(),
    env.DB.prepare(
      `SELECT event_type, floor_name, mob_name, item_name, quantity, mod_version, created_at
       FROM events
       ORDER BY created_at DESC
       LIMIT 15`
    ).all(),
    env.DB.prepare(`SELECT COUNT(*) as active_viewers FROM active_viewers WHERE last_seen_epoch >= ?`).bind(cutoff).first(),
  ]);
  return jsonResponse({
    ok: true,
    banners: parseBannersJson(cfg.bannersJson),
    config: {
      latestVersion: cfg.latestVersion || "1.7.13",
      minVersion: cfg.minVersion || "",
      fileUrl: cfg.fileUrl || "",
      homepage: cfg.homepage || "https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker",
      mcVersion: cfg.mcVersion || "26.2",
      changelog: cfg.changelog || "",
    },
    activity: {
      activeViewers: Number(viewersRes?.active_viewers) || 0,
      totalEvents: Number(countRes?.total_events) || 0,
      latestIngestUtc: countRes?.latest_ingest_utc || "",
      recentEvents: recentRes?.results || [],
    },
  });
}

async function handleWebSubmitDrop(request, env, ctx) {
  const body = await readJsonBody(request, 16 * 1024);
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return jsonResponse({ error: "Expected JSON object body" }, 400);
  }

  const floorName = cleanText(body.floorName, 80);
  if (!floorName) {
    return jsonResponse({ error: "Floor / area is required" }, 400);
  }
  let rawMobName = cleanText(body.mobName, 120);
  if (!rawMobName) {
    return jsonResponse({ error: "Mob name is required" }, 400);
  }
  const itemName = cleanText(body.itemName, 120);
  if (!itemName) {
    return jsonResponse({ error: "Item name is required" }, 400);
  }

  const allowedRarities = new Set(["COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY"]);
  const rarity = cleanText(body.rarity || "COMMON", 20).toUpperCase();
  if (!allowedRarities.has(rarity)) {
    return jsonResponse({ error: "Invalid rarity" }, 400);
  }

  const quantity = Number.parseInt(body.quantity, 10);
  if (!Number.isFinite(quantity) || quantity < 1 || quantity > 1000) {
    return jsonResponse({ error: "Quantity must be between 1 and 1000" }, 400);
  }

  let killsToAdd = Number.parseInt(body.killsToAdd ?? 1, 10);
  if (!Number.isFinite(killsToAdd)) killsToAdd = 1;
  killsToAdd = Math.max(0, Math.min(25, killsToAdd));

  const isElite = body.elite === true || body.elite === "true";
  const isBoss = body.boss === true || body.boss === "true" || isKnownBossName(rawMobName);
  if (isElite && !isBoss && !/^(elite|sun-gilded)\s+/i.test(rawMobName)) {
    rawMobName = `Elite ${rawMobName}`;
  }

  const nowTs = formatUtcTimestamp(new Date());
  const eventsToSave = [];

  for (let i = 0; i < killsToAdd; i++) {
    const item = await normalizeEvent(
      {
        eventId: `web-${crypto.randomUUID()}`,
        timestamp: nowTs,
        eventType: "KILL",
        floorName,
        mobName: rawMobName,
        elite: isElite,
        boss: isBoss,
        source: "WEB_SUBMIT",
      },
      "web",
      env,
      null
    );
    if (item.ok) eventsToSave.push(item.event);
  }

  const dropItem = await normalizeEvent(
    {
      eventId: `web-${crypto.randomUUID()}`,
      timestamp: nowTs,
      eventType: "DROP",
      floorName,
      mobName: rawMobName,
      elite: isElite,
      boss: isBoss,
      itemName,
      quantity,
      rarity,
      statsText: cleanMultilineText(body.statsText, 2000),
      source: "WEB_SUBMIT",
    },
    "web",
    env,
    null
  );

  if (!dropItem.ok) {
    return jsonResponse({ error: dropItem.error }, 400);
  }
  eventsToSave.push(dropItem.event);

  const insertStmt = env.DB.prepare(
    `INSERT INTO events (
       event_id, timestamp, event_type, floor_number, floor_name,
       mob_name, mob_id, elite, boss, item_name, item_id,
       quantity, source, rarity, stack_or_durability, stats_text,
       stats_hash, mod_version
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(event_id) DO NOTHING`
  );

  const batch = eventsToSave.map((ev) =>
    insertStmt.bind(
      ev.eventId,
      ev.timestamp,
      ev.eventType,
      ev.floorNumber,
      ev.floorName,
      ev.mobName,
      ev.mobId,
      ev.elite,
      ev.boss,
      ev.itemName,
      ev.itemId,
      ev.quantity,
      ev.source,
      ev.rarity,
      ev.stackOrDurability,
      ev.statsText,
      ev.statsHash,
      ev.modVersion
    )
  );

  await env.DB.batch(batch);
  await applyRollups(env.DB, eventsToSave);
  ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));

  return jsonResponse({
    ok: true,
    floorName: dropItem.event.floorName,
    mobName: dropItem.event.mobName,
    itemName: dropItem.event.itemName,
  });
}

async function handleViewerPing(request, env) {
  const body = await readJsonBody(request, 1024);
  const viewerId = cleanText(body?.viewerId, 48);
  if (!viewerId) {
    return jsonResponse({ ok: false }, 400);
  }
  const nowSec = Math.floor(Date.now() / 1000);
  const cutoff = nowSec - 90;
  await env.DB.batch([
    env.DB.prepare(
      `INSERT INTO active_viewers (viewer_id, last_seen_epoch) VALUES (?, ?)
       ON CONFLICT(viewer_id) DO UPDATE SET last_seen_epoch = excluded.last_seen_epoch`
    ).bind(viewerId, nowSec),
    env.DB.prepare(`DELETE FROM active_viewers WHERE last_seen_epoch < ?`).bind(cutoff),
  ]);
  return jsonResponse({ ok: true }, 200);
}

async function handleAdminDeleteDrop(request, env, ctx) {
  const body = await readJsonBody(request, 8 * 1024);
  const floorName = cleanText(body?.floorName, 80);
  const mobName = cleanText(body?.mobName, 120);
  const itemName = cleanText(body?.itemName, 120);
  if (!floorName || !mobName || !itemName) {
    return jsonResponse({ error: "floorName, mobName, and itemName are required" }, 400);
  }
  const res = await env.DB.batch([
    env.DB.prepare(
      `DELETE FROM events WHERE event_type = 'DROP' AND floor_name = ? AND mob_name = ? AND LOWER(item_name) = LOWER(?)`
    ).bind(floorName, mobName, itemName),
    env.DB.prepare(
      `DELETE FROM drop_stats WHERE floor_name = ? AND mob_name = ? AND LOWER(item_name) = LOWER(?)`
    ).bind(floorName, mobName, itemName),
  ]);
  ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));
  return jsonResponse({
    ok: true,
    deletedEvents: res[0]?.meta?.changes || 0,
    deletedRollups: res[1]?.meta?.changes || 0,
  });
}

async function handleAdminDeleteMob(request, env, ctx) {
  const body = await readJsonBody(request, 8 * 1024);
  const floorName = cleanText(body?.floorName, 80);
  const mobName = cleanText(body?.mobName, 120);
  if (!floorName || !mobName) {
    return jsonResponse({ error: "floorName and mobName are required" }, 400);
  }
  const res = await env.DB.batch([
    env.DB.prepare(`DELETE FROM events WHERE floor_name = ? AND mob_name = ?`).bind(floorName, mobName),
    env.DB.prepare(`DELETE FROM drop_stats WHERE floor_name = ? AND mob_name = ?`).bind(floorName, mobName),
    env.DB.prepare(`DELETE FROM mob_stats WHERE floor_name = ? AND mob_name = ?`).bind(floorName, mobName),
  ]);
  ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));
  return jsonResponse({
    ok: true,
    deletedEvents: res[0]?.meta?.changes || 0,
  });
}

async function handleAdminBanners(request, env, ctx) {
  const body = await readJsonBody(request, 64 * 1024);
  if (!body || !Array.isArray(body.banners)) {
    return jsonResponse({ error: "Expected { banners: [...] }" }, 400);
  }
  if (body.banners.length > 10) {
    return jsonResponse({ error: "Maximum 10 banners allowed" }, 400);
  }
  const allowedStyles = new Set(["urgent", "warning", "announcement", "info"]);
  const allowedEffects = new Set(["none", "sparkle", "flash", "glow", "rainbow"]);
  const cleaned = body.banners.map((b) => ({
    id: cleanText(b?.id, 40) || crypto.randomUUID().slice(0, 8),
    enabled: b?.enabled !== false,
    style: allowedStyles.has(b?.style) ? b.style : "info",
    effect: allowedEffects.has(b?.effect) ? b.effect : "none",
    badge: cleanText(b?.badge, 48),
    title: cleanText(b?.title, 240),
    body: cleanMultilineText(b?.body, 1500),
  })).filter((b) => b.title || b.body);

  await env.DB.prepare(
    `INSERT INTO app_config (key, value) VALUES ('bannersJson', ?)
     ON CONFLICT(key) DO UPDATE SET value = excluded.value`
  ).bind(JSON.stringify(cleaned)).run();

  ctx.waitUntil(purgeCachePaths(request.url, ["/api/drops"]));
  return jsonResponse({ ok: true, count: cleaned.length, banners: cleaned }, 200);
}

function parseBannersJson(raw) {
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

async function handleAdminConfig(request, env, ctx) {
  const body = await readJsonBody(request, 16 * 1024);
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return jsonResponse({ error: "Expected JSON object" }, 400);
  }

  const allowed = ["homepage", "fileUrl", "latestVersion", "minVersion", "mcVersion", "changelog"];
  const stmts = [];
  const stmt = env.DB.prepare(
    `INSERT INTO app_config (key, value) VALUES (?, ?)
     ON CONFLICT(key) DO UPDATE SET value = excluded.value`
  );
  for (const k of allowed) {
    if (Object.prototype.hasOwnProperty.call(body, k) && body[k] !== undefined && body[k] !== null) {
      stmts.push(stmt.bind(k, cleanText(body[k], 512)));
    }
  }
  if (stmts.length === 0) {
    return jsonResponse({ error: "No valid config keys supplied" }, 400);
  }
  await env.DB.batch(stmts);
  ctx.waitUntil(purgeCachePaths(request.url, ["/version.json", "/"]));
  return jsonResponse({ ok: true, updated: stmts.length }, 200);
}

async function normalizeEvent(raw, modVersion, env = null, translationCache = null) {
  if (!raw || typeof raw !== "object") {
    return { ok: false, error: "Event must be an object" };
  }
  const eventId = cleanText(raw.eventId, 64);
  if (!eventId || !EVENT_ID_PATTERN.test(eventId)) {
    return { ok: false, error: "Invalid or missing eventId" };
  }
  const eventType = cleanText(raw.eventType, 16).toUpperCase();
  if (!["KILL", "DROP", "SEEN"].includes(eventType)) {
    return { ok: false, error: "Invalid eventType" };
  }
  let rawMobName = cleanText(raw.mobName, 120);
  if (!rawMobName) {
    return { ok: false, error: "Missing mobName" };
  }
  if (env?.AI && looksNonEnglish(rawMobName)) {
    rawMobName = cleanText(await translateToEnglish(env.AI, rawMobName, translationCache), 120) || rawMobName;
  }
  const mobName = normalizeMobName(rawMobName);

  const floorName = cleanText(raw.floorName, 80) || "Unknown Floor";
  const floorNumber = resolveFloorNumber(floorName, raw.floorNumber);
  const mobId = cleanText(raw.mobId, 120);
  const elite =
    raw.elite === true ||
    raw.elite === 1 ||
    raw.elite === "true" ||
    /^(elite|sun-gilded)\s+/i.test(mobName)
      ? 1
      : 0;
  const boss =
    raw.boss === true || raw.boss === 1 || raw.boss === "true" || isKnownBossName(mobName)
      ? 1
      : 0;
  const timestamp = cleanText(raw.timestamp, 32) || formatUtcTimestamp(new Date());

  let itemName = cleanText(raw.itemName, 120);
  let itemId = cleanText(raw.itemId, 120);
  let quantity = Number.parseInt(raw.quantity, 10);
  if (!Number.isFinite(quantity)) quantity = 0;

  if (eventType === "DROP") {
    if (!itemName) {
      return { ok: false, error: "DROP event requires itemName" };
    }
    if (quantity <= 0 || quantity > 1000) {
      return { ok: false, error: "DROP quantity must be between 1 and 1000" };
    }
    if (env?.AI && looksNonEnglish(itemName)) {
      itemName = cleanText(await translateToEnglish(env.AI, itemName, translationCache), 120) || itemName;
    }
  } else {
    itemName = "";
    itemId = "";
    quantity = 0;
  }

  const source = cleanText(raw.source, 32);
  const rarity = eventType === "DROP" ? cleanText(raw.rarity, 40) : "";
  const stackOrDurability = eventType === "DROP" ? cleanText(raw.stackOrDurability, 80) : "";
  const rawStats = eventType === "DROP" ? cleanMultilineText(raw.statsText, 2000) : "";
  let statsText = stripVolatileStats(rawStats);
  if (eventType === "DROP" && env?.AI && statsText && looksNonEnglish(statsText)) {
    const translatedStats = await translateToEnglish(env.AI, statsText, translationCache);
    if (translatedStats) {
      statsText = stripVolatileStats(cleanMultilineText(translatedStats, 2000));
    }
  }
  const statsHash = statsText ? await sha256Short(statsText) : "";

  return {
    ok: true,
    event: {
      eventId,
      timestamp,
      eventType,
      floorNumber,
      floorName,
      mobName,
      mobId,
      elite,
      boss,
      itemName,
      itemId,
      quantity,
      source,
      rarity,
      stackOrDurability,
      statsText,
      statsHash,
      modVersion: cleanText(modVersion, 32),
    },
  };
}

const VARIANT_PREFIXES = new Set([
  "abyssal",
  "amber",
  "ashen",
  "bleached",
  "cinder",
  "crimson",
  "glacial",
  "gloom",
  "grave",
  "jade",
  "molten",
  "mossgrown",
  "pale",
  "royal",
  "russet",
  "sandy",
  "shadow",
  "spectral",
  "stormgrey",
  "sulphur",
  "tide-touched",
]);

function stripVariantPrefix(name) {
  const spaceIdx = name.indexOf(" ");
  if (spaceIdx <= 0) return name;
  const tok = name.slice(0, spaceIdx).toLowerCase();
  const rem = name.slice(spaceIdx + 1).trim();
  if (!rem || !VARIANT_PREFIXES.has(tok)) return name;
  if (tok === "cinder" && (rem.toLowerCase() === "raptor" || rem.toLowerCase().startsWith("raptor "))) {
    return name;
  }
  return rem;
}

function normalizeMobName(name) {
  const cleaned = String(name || "").trim().replace(/\s*\[Perfect\]\s*$/i, "");
  if (!cleaned) return "";
  if (/^Sanglier fr[eé]n[eé]tique/i.test(cleaned)) return "Frenzy Boar";
  if (/^Elite\s+/i.test(cleaned)) {
    return "Elite " + stripVariantPrefix(cleaned.replace(/^Elite\s+/i, "").trim());
  }
  if (/^Sun-gilded\s+/i.test(cleaned)) {
    return "Sun-gilded " + stripVariantPrefix(cleaned.replace(/^Sun-gilded\s+/i, "").trim());
  }
  return stripVariantPrefix(cleaned);
}

function isKnownBossName(name) {
  return /\b(?:Illfang\s+the\s+Kobold\s+Lord|Asterios|The\s+Gleam\s+Eyes|Fatal\s+Scythe|Skull\s+Reaper)\b/i.test(
    String(name || "")
  );
}

function resolveFloorNumber(floorName, rawFloorNumber) {
  let n = Number.parseInt(rawFloorNumber, 10);
  if (Number.isFinite(n) && n > 0 && n < 9999) {
    return Math.max(-100, Math.min(9999, n));
  }
  const m = String(floorName || "").match(/(\d+)/);
  if (m) {
    return Math.max(1, Math.min(9999, Number.parseInt(m[1], 10)));
  }
  return 9999;
}

function looksNonEnglish(text) {
  if (!text) return false;
  const stripped = String(text).replace(/[·—–’•]/g, "");
  if (/[^\x00-\x7F]/.test(stripped)) return true;
  return /\b(?:Niv\.|Emplacements|Sur le torse|Stufe|Erforderlich|Verteidigung|Nivel|Requerido|Defensa)\b/i.test(stripped);
}

async function translateToEnglish(ai, text, cache) {
  if (!text) return text;
  if (cache && cache.has(text)) return cache.get(text);
  try {
    const resp = await ai.run("@cf/meta/llama-3.2-3b-instruct", {
      messages: [
        {
          role: "system",
          content:
            "Translate the given Minecraft RPG mob name, item name, or item tooltip into natural English. Preserve line breaks and numbers. Output ONLY the English translation with no commentary or quotes.",
        },
        { role: "user", content: text },
      ],
      max_tokens: 512,
    });
    const out = typeof resp?.response === "string" ? resp.response.trim() : "";
    if (out) {
      if (cache) cache.set(text, out);
      return out;
    }
  } catch (err) {
    console.warn("Workers AI translation skipped:", err?.message || err);
  }
  return text;
}

function stripVolatileStats(statsText) {
  if (!statsText) return "";
  const lines = String(statsText)
    .replace(/\r\n/g, "\n")
    .split("\n")
    .map((l) => l.trim())
    .filter((line) => {
      if (!line) return false;
      if (/^Post office:/i.test(line)) return false;
      if (/^Fresh\s*·/i.test(line)) return false;
      if (/^Not discovered yet$/i.test(line)) return false;
      if (/^(?:item|saomod)\.[a-z0-9_.]+$/i.test(line)) return false;
      return true;
    });
  return lines.join("\n");
}

async function loadAppConfig(db) {
  const res = await db.prepare(`SELECT key, value FROM app_config`).all();
  const map = {};
  for (const row of res.results || []) {
    map[row.key] = row.value;
  }
  return map;
}

async function isAuthorizedAdmin(request, env) {
  const expected = env.ADMIN_TOKEN;
  if (!expected) return false;
  const auth = request.headers.get("Authorization") || "";
  if (!auth.startsWith("Bearer ")) return false;
  const provided = auth.slice(7);
  const enc = new TextEncoder();
  const a = await crypto.subtle.digest("SHA-256", enc.encode(provided));
  const b = await crypto.subtle.digest("SHA-256", enc.encode(expected));
  const va = new Uint8Array(a);
  const vb = new Uint8Array(b);
  let diff = 0;
  for (let i = 0; i < va.length; i++) {
    diff |= va[i] ^ vb[i];
  }
  return diff === 0;
}

async function readJsonBody(request, maxBytes) {
  const text = await request.text();
  if (text.length > maxBytes) {
    return null;
  }
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

async function matchCache(baseUrl, path) {
  try {
    const cache = caches.default;
    return await cache.match(new Request(new URL(path, baseUrl).toString(), { method: "GET" }));
  } catch {
    return null;
  }
}

async function putCache(baseUrl, path, response) {
  try {
    const cache = caches.default;
    await cache.put(new Request(new URL(path, baseUrl).toString(), { method: "GET" }), response);
  } catch {
  }
}

async function purgeCachePaths(baseUrl, paths) {
  try {
    const cache = caches.default;
    await Promise.all(
      paths.map((p) => cache.delete(new Request(new URL(p, baseUrl).toString(), { method: "GET" })))
    );
  } catch {
  }
}

function mobKey(floorName, mobName) {
  return `${floorName}|${mobName}`;
}

function cleanText(val, maxLen) {
  if (val === undefined || val === null) return "";
  return String(val).replace(/[\r\n\t]+/g, " ").trim().slice(0, maxLen);
}

function cleanMultilineText(val, maxLen) {
  if (val === undefined || val === null) return "";
  return String(val).replace(/\r\n/g, "\n").trim().slice(0, maxLen);
}

function formatUtcTimestamp(d) {
  const pad = (n) => String(n).padStart(2, "0");
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(
    d.getUTCHours()
  )}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}`;
}

async function sha256Short(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < 8; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

function isComparableVersion(version) {
  return typeof version === "string" && version.trim().length > 0 && /^\d/.test(version.trim());
}

function compareVersions(a, b) {
  const pa = parseNumericParts(a);
  const pb = parseNumericParts(b);
  const max = Math.max(pa.length, pb.length);
  for (let i = 0; i < max; i++) {
    const va = i < pa.length ? pa[i] : 0;
    const vb = i < pb.length ? pb[i] : 0;
    if (va !== vb) return va < vb ? -1 : 1;
  }
  return 0;
}

function parseNumericParts(version) {
  return String(version || "")
    .trim()
    .split(/[^0-9]+/)
    .filter(Boolean)
    .map((t) => Number.parseInt(t, 10))
    .filter(Number.isFinite);
}

function isRateLimited(request, scope, maxPerWindow) {
  const ip =
    request.headers.get("CF-Connecting-IP") ||
    request.headers.get("X-Forwarded-For") ||
    "unknown";
  const key = `${scope}:${ip}`;
  const now = Date.now();
  if (ipRateBuckets.size > 2000) {
    for (const [k, b] of ipRateBuckets) {
      if (now - b.windowStart > RATE_LIMIT_WINDOW_MS) {
        ipRateBuckets.delete(k);
      }
    }
  }
  let bucket = ipRateBuckets.get(key);
  if (!bucket || now - bucket.windowStart >= RATE_LIMIT_WINDOW_MS) {
    bucket = { windowStart: now, count: 1 };
    ipRateBuckets.set(key, bucket);
    return false;
  }
  bucket.count += 1;
  return bucket.count > maxPerWindow;
}

function jsonResponse(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=UTF-8",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}
