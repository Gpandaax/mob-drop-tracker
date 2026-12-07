# Mob Drop Tracker

A client-side Minecraft **26.2** / NeoForge (**26.2.0.90+**) mod for **Sword Art Offline** that tracks mob kills, ground drops, and direct-to-inventory drops, exporting local spreadsheets/logs and contributing anonymized drop data to the community drop-rate database.

![Mob Drop Tracker Logo](curseforge_logo.png)

## Features

- **Real-time Kill & Drop Tracking:** Tracks engaged kills and attributes both ground item spawns (optional) and direct-to-inventory drops (default for Sword Art Offline), including item rarity, durability/stack info, and tooltip stats.
- **English Data Normalization:** Resolves recorded mob names, item names, and item tooltips in `en_us` via [`EnglishTextResolver`](src/main/java/com/mobdroptracker/EnglishTextResolver.java) without changing your in-game language.
- **Local Exports:** Automatically writes live reports inside `<minecraft_dir>/mob_drop_logs/` (configurable via `outputSubfolder`):
  - `mob_drops.xlsx` (sorted by floor)
  - `mob_drops_summary.csv` & `mob_drops_summary.txt`
  - `mob_drops_raw.csv` & `mob_drops_log.txt`
  - `mob_drops_state.json`
  - `ambiguous_drops.txt` & `ambiguous_drops.csv`
- **In-Game HUD & Commands:**
  - Keybind `K` (default) toggles tracking; HUD toggle is unbound by default.
  - `/mdt` / `/mdt toggle` / `/mdt on` / `/mdt off` — toggle tracking
  - `/mdt hud` — toggle the top-center status HUD
  - `/mdt status` — show version, tracking state, counts, and output folder
  - `/mdt export` — force export summary files now
  - `/mdt reset` — reset current session counters (preserves append logs)
  - `/mdt seen [on|off]` — toggle debug tracking of newly seen mob species
  - `/mdt debug` — toggle detailed chat debug logging

## Privacy & Security Transparency

This repository is public so players can inspect every line of code before installing:

- **Client-only (`Dist.CLIENT`):** Requires no server-side installation.
- **No player identity or personal data collected:** Player names are never logged or transmitted (`playerName` is always `""` in [`DropStats.java`](src/main/java/com/mobdroptracker/DropStats.java)). No chat messages, IP-harvesting scripts, hardware IDs, or Minecraft account/session tokens are accessed or sent.
- **Sandboxed local file I/O:** Only reads/writes its NeoForge config (`config/mobdroptracker-client.toml`) and files inside your configured output subfolder (`mob_drop_logs/` by default).
- **Minimal network activity:** Only communicates with the mod's telemetry/update endpoint (currently migrating from Google Apps Script to Cloudflare Workers + D1) to upload anonymized `{ eventId, timestamp, eventType, floorNumber, floorName, mobName, mobId, elite, itemName, itemId, quantity, source, rarity, stackOrDurability, statsText }` events and check for updates on [CurseForge](https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker).

## Building From Source

Requirements: **Java 25** (matching Minecraft 26.2).

```bash
# Linux / macOS
./gradlew build

# Windows
.\gradlew.bat build
```

The compiled mod JAR is output to `build/libs/mobdroptracker-<version>.jar`.

## License

This mod's source code is licensed under the [MIT License](LICENSE). NeoForge MDK template files remain under [TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt).
