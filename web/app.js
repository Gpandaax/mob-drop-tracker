const API_BASE_URL = "https://mob-drop-tracker-api.pandaabear81.workers.dev";

const RARITY_ORDER = {
  COMMON: 0,
  UNCOMMON: 1,
  RARE: 2,
  EPIC: 3,
  LEGENDARY: 4,
};

const els = {
  summaryCounts: document.getElementById("summaryCounts"),
  filteredCounts: document.getElementById("filteredCounts"),
  sectionTitle: document.getElementById("sectionTitle"),
  sectionSubtitle: document.getElementById("sectionSubtitle"),
  searchInput: document.getElementById("searchInput"),
  typeFilter: document.getElementById("typeFilter"),
  rarityFilter: document.getElementById("rarityFilter"),
  floorContainer: document.getElementById("floorContainer"),
  toggleAllBtn: document.getElementById("toggleAllBtn"),
  refreshBtn: document.getElementById("refreshBtn"),
  footerMeta: document.getElementById("footerMeta"),
  footerStats: document.getElementById("footerStats"),
  countFloors: document.getElementById("countFloors"),
  countDungeons: document.getElementById("countDungeons"),
  countLabyrinths: document.getElementById("countLabyrinths"),
  customBanners: document.getElementById("customBanners"),
  themeToggleBtn: document.getElementById("themeToggleBtn"),
  colorSchemeMeta: document.getElementById("colorSchemeMeta"),
  openAddDropBtn: document.getElementById("openAddDropBtn"),
  addDropModal: document.getElementById("addDropModal"),
  closeAddDropBtn: document.getElementById("closeAddDropBtn"),
  cancelAddDropBtn: document.getElementById("cancelAddDropBtn"),
  addDropForm: document.getElementById("addDropForm"),
  subFloor: document.getElementById("subFloor"),
  subRarity: document.getElementById("subRarity"),
  subMob: document.getElementById("subMob"),
  subItem: document.getElementById("subItem"),
  subQty: document.getElementById("subQty"),
  subKills: document.getElementById("subKills"),
  subElite: document.getElementById("subElite"),
  subBoss: document.getElementById("subBoss"),
  subBossWrap: document.getElementById("subBossWrap"),
  subStats: document.getElementById("subStats"),
  subStatus: document.getElementById("subStatus"),
  submitAddDropBtn: document.getElementById("submitAddDropBtn"),
  mobSuggestions: document.getElementById("mobSuggestions"),
  itemSuggestions: document.getElementById("itemSuggestions"),
  tabBtns: Array.from(document.querySelectorAll(".tab-btn")),
};

const THEME_STORAGE_KEY = "saodrop_theme";

function applyTheme(theme) {
  const isDark = theme === "dark";
  document.documentElement.setAttribute("data-theme", isDark ? "dark" : "light");
  if (els.colorSchemeMeta) {
    els.colorSchemeMeta.setAttribute("content", isDark ? "dark" : "light");
  }
  if (els.themeToggleBtn) {
    els.themeToggleBtn.textContent = isDark ? "Light Mode" : "Dark Mode";
  }
}

applyTheme(localStorage.getItem(THEME_STORAGE_KEY) || "light");

let activeCategory = "floors";
let allCollapsed = false;
let compiledMobs = [];
let apiMeta = {};

async function loadData() {
  els.summaryCounts.textContent = "Loading...";
  try {
    const resp = await fetch(`${API_BASE_URL}/api/drops`, { cache: "no-store" });
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const data = await resp.json();
    apiMeta = data;
    compiledMobs = (data.mobs || []).map(prepareMob);
    renderBanners(data.banners || []);
    updateHeaderMeta();
    populateSubmissionHelpers();
    render();
  } catch (err) {
    els.summaryCounts.textContent = "Unavailable";
    els.floorContainer.innerHTML = `<div class="state-box">Could not load drop data (${escapeHtml(err.message)}).</div>`;
  }
}

function prepareMob(mob) {
  const mergedMap = new Map();

  for (const rawDrop of mob.drops || []) {
    const key = String(rawDrop.itemName || "").trim().toLowerCase();
    if (!key) continue;

    let entry = mergedMap.get(key);
    const minQ = Number(rawDrop.minQty) || 1;
    const maxQ = Number(rawDrop.maxQty) || minQ;
    const dropEvents = Number(rawDrop.dropEvents) || 0;
    const totalQty = Number(rawDrop.totalQuantity) || 0;
    const rarity = normalizeRarity(rawDrop.rarity);
    const cleanStats = cleanDisplayStats(rawDrop.statsText || "");

    if (!entry) {
      entry = {
        itemName: rawDrop.itemName,
        rarity,
        stackOrDurability: rawDrop.stackOrDurability || "",
        minQty: minQ,
        maxQty: maxQ,
        dropEvents,
        totalQuantity: totalQty,
        statsVariants: [],
      };
      mergedMap.set(key, entry);
    } else {
      if (rarityRank(rarity) > rarityRank(entry.rarity)) {
        entry.rarity = rarity;
      }
      if (!entry.stackOrDurability && rawDrop.stackOrDurability) {
        entry.stackOrDurability = rawDrop.stackOrDurability;
      } else if (
        rawDrop.stackOrDurability &&
        /^Durability:/i.test(rawDrop.stackOrDurability) &&
        !/^Durability:/i.test(entry.stackOrDurability)
      ) {
        entry.stackOrDurability = rawDrop.stackOrDurability;
      }
      entry.minQty = Math.min(entry.minQty, minQ);
      entry.maxQty = Math.max(entry.maxQty, maxQ);
      entry.dropEvents += dropEvents;
      entry.totalQuantity += totalQty;
    }

    if (cleanStats && !entry.statsVariants.includes(cleanStats)) {
      entry.statsVariants.push(cleanStats);
    }
  }

  const drops = Array.from(mergedMap.values()).map((d) => {
    const combinedStats = d.statsVariants.join("\n");
    const itemType = classifyItemType(d.itemName, d.stackOrDurability, combinedStats);
    const level = extractLevel(combinedStats);
    const expandable = shouldAllowExpand(itemType, d.rarity, d.statsVariants);
    return {
      ...d,
      itemType,
      level,
      expandable,
    };
  });

  drops.sort(
    (a, b) =>
      rarityRank(a.rarity) - rarityRank(b.rarity) ||
      b.dropEvents - a.dropEvents ||
      a.itemName.localeCompare(b.itemName)
  );

  return {
    ...mob,
    category: classifyFloorCategory(mob.floorName),
    drops,
  };
}

function classifyFloorCategory(floorName) {
  const f = String(floorName || "").toLowerCase();
  if (f.includes("labyrinth")) return "labyrinths";
  if (f.includes("dungeon") || f.includes("cave")) return "field_dungeons";
  return "floors";
}

function classifyItemType(itemName, stackDur, statsText) {
  const s = `${statsText}\n${stackDur}`.toLowerCase();
  const name = String(itemName || "").toLowerCase();

  if (
    /\b(dagger|sword|greatsword|rapier|katana|spear|lance|halberd|axe|battleaxe|bow|crossbow|wand|staff|mace|hammer|club|scimitar|knife|weapon|attack damage)\b/i.test(s) ||
    /\bwhen in main hand\b/i.test(s)
  ) {
    return "Weapon";
  }
  if (
    /\b(helmet|chestplate|leggings|boots|cuirass|greaves|gauntlets|armour|armor|shield|defence:|defense:)\b/i.test(s) &&
    !/\bwhen worn on the (neck|finger|wrist|back|waist)\b/i.test(s)
  ) {
    return "Armour";
  }
  if (
    /\b(when worn on the|ring|neck|necklace|amulet|charm|talisman|earring|bracelet|pendant|belt|accessory|mantle|cloak)\b/i.test(
      `${name}\n${s}`
    ) &&
    (/\brequires lv\b/i.test(s) || /\bwhen worn\b/i.test(s) || /\baccessory\b/i.test(s))
  ) {
    return "Accessory";
  }
  if (
    /\b(potion|elixir|crystal|consumable|edible|hunger|saturation|restores|heals|eat|drink)\b/i.test(s) ||
    /\b(meat|haunch|steak|porkchop|beef|mutton|chicken|bread|stew|soup|apple|berry|potato|mushroom|potion|elixir|crystal)\b/i.test(name)
  ) {
    return "Consumable";
  }
  return "Material";
}

function shouldAllowExpand(itemType, rarity, variants) {
  if (!variants || variants.length === 0) return false;
  if (itemType === "Weapon" || itemType === "Armour" || itemType === "Accessory") return true;
  if (rarity !== "Common") return true;
  const joined = variants.join("\n");
  return /\b(Requires LV|When worn|When in Main Hand|Attack Damage|Defence:|Enchant slots)\b/i.test(joined);
}

function cleanDisplayStats(statsText) {
  if (!statsText) return "";
  const lines = String(statsText)
    .replace(/\r\n/g, "\n")
    .split("\n")
    .map((l) => l.trim())
    .filter((line) => {
      if (!line) return false;
      if (/^Post office:/i.test(line)) return false;
      if (/^Fresh\s*·/i.test(line)) return false;
      if (/^item\.[a-z0-9_.]+\.lore$/i.test(line)) return false;
      return true;
    });
  return lines.join("\n");
}

function extractLevel(statsText) {
  const m = String(statsText || "").match(/Requires\s+LV\s+(\d+)/i);
  return m ? m[1] : "";
}

function normalizeRarity(r) {
  const up = String(r || "COMMON").trim().toUpperCase();
  if (up === "UNCOMMON") return "Uncommon";
  if (up === "RARE") return "Rare";
  if (up === "EPIC") return "Epic";
  if (up === "LEGENDARY") return "Legendary";
  return "Common";
}

function rarityRank(r) {
  return RARITY_ORDER[String(r || "COMMON").toUpperCase()] ?? 0;
}

function renderBanners(banners) {
  if (!els.customBanners) return;
  const active = (banners || []).filter((b) => b && b.enabled !== false && (b.title || b.body));
  if (active.length === 0) {
    els.customBanners.innerHTML = "";
    return;
  }

  els.customBanners.innerHTML = active
    .map((b) => {
      const style = ["urgent", "warning", "announcement", "info"].includes(b.style) ? b.style : "info";
      const effect = ["none", "sparkle", "flash", "glow", "rainbow"].includes(b.effect) ? b.effect : "none";
      const sparkleLeft = effect === "sparkle" ? '<span class="sparkle-glint" aria-hidden="true">&#10022;</span> ' : "";
      const sparkleRight = effect === "sparkle" ? ' <span class="sparkle-glint delay" aria-hidden="true">&#10022;</span>' : "";
      const tag = b.badge ? `<span class="banner-tag">${escapeHtml(b.badge)}</span>` : "";
      const title = b.title ? `<span class="banner-title">${sparkleLeft}${escapeHtml(b.title)}${sparkleRight}</span>` : "";
      const head = tag || title ? `<div class="banner-head">${tag}${title}</div>` : "";

      let bodyHtml = "";
      if (b.body) {
        if (style === "urgent") {
          const lines = String(b.body)
            .split(/\r?\n/)
            .map((l) => l.trim())
            .filter(Boolean);
          if (lines.length > 1) {
            const listItems = lines.map((l) => `<li>${escapeHtml(l.replace(/^[-*•]\s*/, ""))}</li>`).join("");
            bodyHtml = `<div class="banner-notes"><ul>${listItems}</ul></div>`;
          } else {
            bodyHtml = `<div class="banner-notes">${escapeHtml(lines[0] || b.body)}</div>`;
          }
        } else if (style === "announcement") {
          bodyHtml = `<div class="banner-body">${sparkleLeft}${escapeHtml(b.body)}${sparkleRight}</div>`;
        } else {
          bodyHtml = `<div class="banner-body-text">${escapeHtml(b.body)}</div>`;
        }
      }

      const effectClass = effect !== "none" ? ` banner-effect-${effect}` : "";
      return `<div class="banner-box banner-${style}${effectClass}">${head}${bodyHtml}</div>`;
    })
    .join("");
}

function updateHeaderMeta() {
  const totalDrops = compiledMobs.reduce((sum, m) => sum + m.drops.length, 0);
  els.summaryCounts.textContent = `${compiledMobs.length}m \u00b7 ${totalDrops}d`;

  const catFloors = { floors: new Set(), field_dungeons: new Set(), labyrinths: new Set() };
  for (const m of compiledMobs) {
    catFloors[m.category]?.add(m.floorName);
  }
  if (els.countFloors) els.countFloors.textContent = `(${catFloors.floors.size})`;
  if (els.countDungeons) els.countDungeons.textContent = `(${catFloors.field_dungeons.size})`;
  if (els.countLabyrinths) els.countLabyrinths.textContent = `(${catFloors.labyrinths.size})`;

  const totals = apiMeta.totals || {};
  const killsStr = Number(totals.kills || 0).toLocaleString();
  const itemsStr = Number(totals.dropItems || 0).toLocaleString();
  const latest = apiMeta.latestVersion ? `Mod v${apiMeta.latestVersion}` : "";
  const updated = apiMeta.updatedAt ? `Last event: ${formatUkTime(apiMeta.updatedAt)}` : "";
  els.footerMeta.textContent = [latest, updated].filter(Boolean).join(" \u2022 ");
  els.footerStats.textContent = `${killsStr} total kills \u2022 ${itemsStr} items logged`;
}

function getFilteredForCategory(category, q, typeVal, rarityVal) {
  const floorGroups = new Map();
  let matchedMobsCount = 0;
  let matchedDropsCount = 0;

  for (const mob of compiledMobs) {
    if (mob.category !== category) continue;

    const mobMatches =
      !q ||
      mob.mobName.toLowerCase().includes(q) ||
      mob.floorName.toLowerCase().includes(q);

    const visibleDrops = mob.drops.filter((d) => {
      if (typeVal && d.itemType !== typeVal) return false;
      if (rarityVal && d.rarity !== rarityVal) return false;
      if (!q || mobMatches) return true;
      return (
        d.itemName.toLowerCase().includes(q) ||
        d.statsVariants.some((s) => s.toLowerCase().includes(q))
      );
    });

    const hasFilters = Boolean(q || typeVal || rarityVal);
    if (hasFilters && visibleDrops.length === 0 && (!mobMatches || Boolean(typeVal || rarityVal))) {
      continue;
    }

    matchedMobsCount++;
    matchedDropsCount += visibleDrops.length;

    let group = floorGroups.get(mob.floorName);
    if (!group) {
      group = {
        floorName: mob.floorName,
        floorNumber: mob.floorNumber,
        categorySort: categoryOrder(mob.category),
        mobs: [],
        dropCount: 0,
      };
      floorGroups.set(mob.floorName, group);
    }
    group.mobs.push({ mob, drops: visibleDrops });
    group.dropCount += visibleDrops.length;
  }

  return { floorGroups, matchedMobsCount, matchedDropsCount };
}

function render() {
  const q = els.searchInput.value.trim().toLowerCase();
  const typeVal = els.typeFilter.value;
  const rarityVal = els.rarityFilter.value;

  const categoryTitles = {
    floors: ["FLOOR DROPS", "Overworld & Aincrad Floors"],
    field_dungeons: ["FIELD DUNGEONS", "Field Dungeons & Ore Caves"],
    labyrinths: ["LABYRINTHS", "Labyrinth Floors & Bosses"],
  };
  const [title, subtitle] = categoryTitles[activeCategory] || categoryTitles.floors;
  els.sectionTitle.textContent = title;
  els.sectionSubtitle.textContent = subtitle;

  const { floorGroups, matchedMobsCount, matchedDropsCount } = getFilteredForCategory(
    activeCategory,
    q,
    typeVal,
    rarityVal
  );

  if (activeCategory === "floors" && !q && !typeVal && !rarityVal) {
    for (let f = 1; f <= 100; f++) {
      const fName = `Floor ${f}`;
      if (!floorGroups.has(fName)) {
        floorGroups.set(fName, {
          floorName: fName,
          floorNumber: f,
          categorySort: 0,
          mobs: [],
          dropCount: 0,
        });
      }
    }
  }

  if (activeCategory === "labyrinths" && !q && !typeVal && !rarityVal) {
    for (let l = 1; l <= 16; l++) {
      const lName = `Labyrinth ${l}`;
      if (!floorGroups.has(lName)) {
        floorGroups.set(lName, {
          floorName: lName,
          floorNumber: l,
          categorySort: 2,
          mobs: [],
          dropCount: 0,
        });
      }
    }
  }

  els.filteredCounts.textContent = `${matchedMobsCount} mobs \u00b7 ${matchedDropsCount} drops`;

  const sortedFloors = Array.from(floorGroups.values()).sort(
    (a, b) =>
      a.categorySort - b.categorySort ||
      a.floorNumber - b.floorNumber ||
      a.floorName.localeCompare(b.floorName)
  );
  for (const g of sortedFloors) {
    g.mobs.sort(
      (a, b) =>
        mobTierRank(a.mob) - mobTierRank(b.mob) ||
        baseMobName(a.mob.mobName).localeCompare(baseMobName(b.mob.mobName)) ||
        a.mob.mobName.localeCompare(b.mob.mobName)
    );
  }

  if (sortedFloors.length === 0) {
    const otherLinks = ["floors", "field_dungeons", "labyrinths"]
      .filter((c) => c !== activeCategory)
      .map((c) => {
        const res = getFilteredForCategory(c, q, typeVal, rarityVal);
        return res.matchedMobsCount > 0
          ? `<button type="button" class="tab-switch-btn" data-switch-cat="${c}">${categoryTitles[c][0]} (${res.matchedMobsCount})</button>`
          : "";
      })
      .filter(Boolean)
      .join(" ");

    const hintHtml = otherLinks
      ? `<div style="margin-top:8px;">Found matches in: ${otherLinks}</div>`
      : "";
    els.floorContainer.innerHTML = `<div class="state-box">No mobs or drops matched in ${escapeHtml(title)}.${hintHtml}</div>`;
    return;
  }

  const hasFilters = Boolean(q || typeVal || rarityVal);
  els.floorContainer.innerHTML = sortedFloors.map((g) => renderFloorBlock(g, hasFilters)).join("");
}

function categoryOrder(cat) {
  if (cat === "floors") return 0;
  if (cat === "field_dungeons") return 1;
  return 2;
}

const FLOOR_PALETTE = [
  "#1d5ca8",
  "#166534",
  "#9a3412",
  "#0f766e",
  "#3f6212",
  "#7c2d12",
  "#3730a3",
  "#881337",
  "#b45309",
  "#0369a1",
  "#5b21b6",
  "#1e40af",
  "#065f46",
  "#6b21a8",
  "#334155",
];

function getFloorHeaderColor(group) {
  const name = String(group.floorName || "").toLowerCase();
  if (name.includes("labyrinth")) return "#5b21b6";
  if (name.includes("dungeon") || name.includes("cave")) return "#0f766e";
  const idx = Math.max(0, (Number(group.floorNumber) || 1) - 1) % FLOOR_PALETTE.length;
  return FLOOR_PALETTE[idx];
}

function renderFloorBlock(group, hasFilters = false) {
  const isEmpty = group.mobs.length === 0;
  const collapsedClass = allCollapsed || (isEmpty && !hasFilters) ? " collapsed" : "";
  const headerColor = getFloorHeaderColor(group);
  const bodyHtml = isEmpty
    ? `<div class="floor-empty">No drops recorded for ${escapeHtml(group.floorName)} yet — click "+ Add Drop" to contribute!</div>`
    : group.mobs.map(({ mob, drops }) => renderMobSection(mob, drops, !hasFilters)).join("");

  return `
    <section class="floor-block${collapsedClass}">
      <div class="floor-bar" style="--floor-bg:${headerColor}" role="button" tabindex="0">
        <span class="floor-bar-left">
          <span class="floor-caret">&#9660;</span>
          <span>${escapeHtml(group.floorName)}</span>
        </span>
        <span class="floor-bar-right">
          <span>${group.mobs.length} mobs &middot; ${group.dropCount} drops</span>
          <button type="button" class="floor-add-btn" data-add-floor="${escapeHtml(group.floorName)}">+ Add Drop</button>
        </span>
      </div>
      <div class="floor-body">
        ${bodyHtml}
      </div>
    </section>
  `;
}

function mobTierRank(mob) {
  if (mob.boss || isBossMob(mob)) return 2;
  if (mob.elite) return 1;
  return 0;
}

function isBossMob(mob) {
  return Boolean(mob.boss) || /\bIllfang\s+the\s+Kobold\s+Lord\b/i.test(mob.mobName || "");
}

function baseMobName(name) {
  return String(name || "")
    .replace(/^(?:Elite|Sun-gilded)\s+/i, "")
    .trim();
}

function renderMobSection(mob, drops, defaultCollapsed = true) {
  const isBoss = isBossMob(mob);
  const isSunGilded = /^Sun-gilded\s+/i.test(mob.mobName || "");
  const eliteLabel = isSunGilded ? "&#9733; SUN-GILDED" : "&#9733; ELITE";
  const badgeTag = isBoss
    ? `<span class="boss-tag">&#9813; FLOOR BOSS</span>`
    : mob.elite
      ? `<span class="elite-tag">${eliteLabel}</span>`
      : "";
  const killsText = mob.kills > 0 ? `${mob.kills.toLocaleString()} kills` : "0 kills";

  const body =
    drops.length === 0
      ? `<div class="mob-empty">(no drops recorded)</div>`
      : `<table class="drops-table">
          <tbody>
            ${drops.map((d, idx) => renderDropRows(d, mob.kills, `${mob.floorName}|${mob.mobName}|${idx}`)).join("")}
          </tbody>
        </table>`;

  const classes = ["mob-section"];
  if (isBoss) classes.push("is-boss");
  else if (mob.elite) classes.push("is-elite");
  if (defaultCollapsed) classes.push("collapsed");

  return `
    <div class="${classes.join(" ")}">
      <button type="button" class="mob-bar">
        <div class="mob-bar-left">
          <span class="mob-caret">&#9660;</span>
          ${badgeTag}
          <span class="mob-title">${escapeHtml(mob.mobName)}</span>
        </div>
        <div class="mob-bar-right">
          <span>${killsText}</span>
          <strong>${drops.length}</strong>
        </div>
      </button>
      <div class="mob-body">
        ${body}
      </div>
    </div>
  `;
}

function renderDropRows(drop, kills, rowId) {
  const raritySlug = drop.rarity.toLowerCase();
  const rowClass = `drop-row rarity-row-${raritySlug}${drop.expandable ? " expandable" : ""}`;
  const chevron = drop.expandable ? `<span class="expand-chevron">&#8250;</span>` : "";
  const lvTag = drop.level ? `<span class="item-lv">Lv. ${escapeHtml(drop.level)}</span>` : "";
  const qtyText =
    drop.minQty === drop.maxQty ? `${drop.minQty}x` : `${drop.minQty}-${drop.maxQty}x`;
  const rateText = formatRate(drop.dropEvents, kills);

  const mainRow = `
    <tr class="${rowClass}" data-row-id="${escapeHtml(rowId)}">
      <td class="col-item">
        <div class="item-cell">
          ${chevron}
          <span class="item-label">${escapeHtml(drop.itemName)}</span>
          ${lvTag}
        </div>
      </td>
      <td class="col-type">${escapeHtml(drop.itemType)}</td>
      <td class="col-rarity">
        <span class="rarity-pill pill-${raritySlug}">
          <span class="rarity-dot"></span>
          <span>${escapeHtml(drop.rarity)}</span>
          ${renderRaritySparkle(raritySlug)}
        </span>
      </td>
      <td class="col-qty">${qtyText}</td>
      <td class="col-rate">${rateText}</td>
    </tr>
  `;

  if (!drop.expandable) {
    return mainRow;
  }

  const metaLine = [drop.stackOrDurability, `${drop.dropEvents} drop(s) / ${drop.totalQuantity} total`]
    .filter(Boolean)
    .join(" \u2022 ");
  const primaryStats = pickPrimaryStats(drop.statsVariants);
  const variantsHtml = primaryStats
    ? `<div class="stats-variant">${escapeHtml(primaryStats)}</div>`
    : "";

  return `${mainRow}
    <tr class="stats-drawer" data-drawer-for="${escapeHtml(rowId)}">
      <td colspan="5">
        <div class="stats-box">
          <div class="stats-meta">${escapeHtml(metaLine)}</div>
          ${variantsHtml}
        </div>
      </td>
    </tr>
  `;
}

function pickPrimaryStats(variants) {
  if (!variants || variants.length === 0) return "";
  return variants.slice().sort((a, b) => b.length - a.length)[0];
}

function renderRaritySparkle(raritySlug) {
  if (raritySlug === "legendary") {
    return '<span class="sparkle-glint" aria-hidden="true">&#10022;</span><span class="sparkle-glint delay" aria-hidden="true">&#10022;</span>';
  }
  if (raritySlug === "epic" || raritySlug === "rare") {
    return '<span class="sparkle-glint" aria-hidden="true">&#10022;</span>';
  }
  return "";
}

function formatRate(dropEvents, kills) {
  if (!kills || kills <= 0) return "&mdash;";
  const pct = Math.min(100, (dropEvents * 100) / kills);
  if (pct >= 99.95) return "100%";
  const rounded = pct.toFixed(1);
  return `${rounded.endsWith(".0") ? rounded.slice(0, -2) : rounded}%`;
}

function formatUkTime(ts) {
  if (!ts) return "—";
  const s = String(ts).trim();
  const iso = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(s)
    ? s.replace(" ", "T") + "Z"
    : s;
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return s;
  return new Intl.DateTimeFormat("en-GB", {
    timeZone: "Europe/London",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
    timeZoneName: "short",
  }).format(d);
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

els.floorContainer.addEventListener("click", (e) => {
  const addBtn = e.target.closest(".floor-add-btn");
  if (addBtn) {
    e.stopPropagation();
    openAddDropModal(addBtn.getAttribute("data-add-floor") || "Floor 1");
    return;
  }

  const switchBtn = e.target.closest(".tab-switch-btn");
  if (switchBtn) {
    const nextCat = switchBtn.getAttribute("data-switch-cat");
    if (nextCat) {
      activeCategory = nextCat;
      els.tabBtns.forEach((b) =>
        b.classList.toggle("active", b.getAttribute("data-category") === nextCat)
      );
      render();
    }
    return;
  }

  const floorBtn = e.target.closest(".floor-bar");
  if (floorBtn) {
    floorBtn.closest(".floor-block")?.classList.toggle("collapsed");
    return;
  }

  const mobBtn = e.target.closest(".mob-bar");
  if (mobBtn) {
    mobBtn.closest(".mob-section")?.classList.toggle("collapsed");
    return;
  }

  const row = e.target.closest("tr.drop-row.expandable");
  if (row) {
    const id = row.getAttribute("data-row-id");
    const drawer = row.parentElement?.querySelector(`tr.stats-drawer[data-drawer-for="${CSS.escape(id)}"]`);
    row.classList.toggle("open");
    drawer?.classList.toggle("open");
  }
});

els.tabBtns.forEach((btn) => {
  btn.addEventListener("click", () => {
    els.tabBtns.forEach((b) => b.classList.remove("active"));
    btn.classList.add("active");
    activeCategory = btn.getAttribute("data-category") || "all";
    render();
  });
});

els.toggleAllBtn.addEventListener("click", () => {
  allCollapsed = !allCollapsed;
  els.toggleAllBtn.textContent = allCollapsed ? "Expand All" : "Collapse All";
  document.querySelectorAll(".floor-block").forEach((b) => {
    b.classList.toggle("collapsed", allCollapsed);
  });
});

[els.searchInput, els.typeFilter, els.rarityFilter].forEach((el) => {
  el.addEventListener("input", render);
  el.addEventListener("change", render);
});

els.refreshBtn.addEventListener("click", loadData);

if (els.themeToggleBtn) {
  els.themeToggleBtn.addEventListener("click", () => {
    const current = document.documentElement.getAttribute("data-theme") === "dark" ? "dark" : "light";
    const next = current === "dark" ? "light" : "dark";
    localStorage.setItem(THEME_STORAGE_KEY, next);
    applyTheme(next);
  });
}

function populateSubmissionHelpers() {
  if (!els.subFloor) return;
  const current = els.subFloor.value;
  const options = [];
  for (let i = 1; i <= 100; i++) options.push(`Floor ${i}`);
  for (let i = 1; i <= 10; i++) options.push(`Field Dungeon ${i}`);
  options.push("Ore Cave 6");
  for (let i = 1; i <= 100; i++) options.push(`Labyrinth ${i}`);
  for (const m of compiledMobs) {
    if (m.floorName && !options.includes(m.floorName)) options.push(m.floorName);
  }
  els.subFloor.innerHTML = options.map((o) => `<option value="${escapeHtml(o)}">${escapeHtml(o)}</option>`).join("");
  if (current && options.includes(current)) els.subFloor.value = current;

  const mobNames = Array.from(new Set(compiledMobs.map((m) => m.mobName))).sort();
  els.mobSuggestions.innerHTML = mobNames.map((n) => `<option value="${escapeHtml(n)}"></option>`).join("");

  const itemNames = Array.from(
    new Set(compiledMobs.flatMap((m) => (m.drops || []).map((d) => d.itemName)))
  ).sort();
  els.itemSuggestions.innerHTML = itemNames.map((n) => `<option value="${escapeHtml(n)}"></option>`).join("");
}

function syncBossCheckboxVisibility() {
  if (!els.subBossWrap || !els.subFloor) return;
  const isLab = /^Labyrinth\b/i.test(els.subFloor.value || "");
  els.subBossWrap.classList.toggle("hidden", !isLab);
  if (!isLab && els.subBoss) els.subBoss.checked = false;
}

function openAddDropModal(floorName) {
  if (!els.addDropModal) return;
  if (els.subFloor.options.length === 0) populateSubmissionHelpers();
  if (floorName) els.subFloor.value = floorName;
  syncBossCheckboxVisibility();
  els.subStatus.textContent = "";
  els.subStatus.className = "modal-status";
  els.addDropModal.classList.remove("hidden");
  els.subMob.focus();
}

els.subFloor?.addEventListener("change", syncBossCheckboxVisibility);

function closeAddDropModal() {
  els.addDropModal?.classList.add("hidden");
}

els.openAddDropBtn?.addEventListener("click", () => {
  const defaultFloor = activeCategory === "labyrinths" ? "Labyrinth 1" : activeCategory === "field_dungeons" ? "Field Dungeon 1" : "Floor 1";
  openAddDropModal(defaultFloor);
});
els.closeAddDropBtn?.addEventListener("click", closeAddDropModal);
els.cancelAddDropBtn?.addEventListener("click", closeAddDropModal);
els.addDropModal?.addEventListener("click", (e) => {
  if (e.target === els.addDropModal) closeAddDropModal();
});

els.addDropForm?.addEventListener("submit", async (e) => {
  e.preventDefault();
  els.submitAddDropBtn.disabled = true;
  els.subStatus.textContent = "Submitting...";
  els.subStatus.className = "modal-status";
  try {
    const resp = await fetch(`${API_BASE_URL}/api/submit-drop`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        floorName: els.subFloor.value,
        mobName: els.subMob.value.trim(),
        elite: els.subElite.checked,
        boss: Boolean(els.subBoss && !els.subBossWrap?.classList.contains("hidden") && els.subBoss.checked),
        itemName: els.subItem.value.trim(),
        rarity: els.subRarity.value,
        quantity: Number(els.subQty.value) || 1,
        killsToAdd: Number(els.subKills.value) || 0,
        statsText: els.subStats.value.trim(),
      }),
    });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok || !data.ok) {
      throw new Error(data.error || `HTTP ${resp.status}`);
    }
    els.subItem.value = "";
    els.subStats.value = "";
    els.subStatus.textContent = `Added to ${data.floorName} (${data.mobName})!`;
    els.subStatus.className = "modal-status ok";
    await loadData();
  } catch (err) {
    els.subStatus.textContent = `Error: ${err.message}`;
    els.subStatus.className = "modal-status err";
  } finally {
    els.submitAddDropBtn.disabled = false;
  }
});

const VIEWER_ID =
  sessionStorage.getItem("saodrop_viewer_id") ||
  (() => {
    const id = (crypto.randomUUID ? crypto.randomUUID() : Math.random().toString(36).slice(2) + Date.now()).slice(0, 24);
    sessionStorage.setItem("saodrop_viewer_id", id);
    return id;
  })();

function sendViewerPing() {
  if (document.visibilityState === "hidden") return;
  fetch(`${API_BASE_URL}/api/ping`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ viewerId: VIEWER_ID }),
    keepalive: true,
  }).catch(() => {});
}

sendViewerPing();
setInterval(sendViewerPing, 30000);
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") sendViewerPing();
});

loadData();
