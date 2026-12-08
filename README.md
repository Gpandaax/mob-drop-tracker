# Mob Drop Tracker

A client-side Minecraft **26.2** / NeoForge (**26.2.0.90+**) mod for **Sword Art Offline** that tracks mob kills, ground drops, and direct-to-inventory drops, contributing anonymized drop data directly to the community drop-rate database at **[saodrop.pages.dev](https://saodrop.pages.dev)**.

![Mob Drop Tracker Logo](curseforge_logo.png)

## Features

- **Real-time Kill & Drop Tracking:** Tracks engaged kills and attributes both ground item spawns (optional) and direct-to-inventory drops (default for Sword Art Offline), including item rarity, durability/stack info, and tooltip stats.
- **English Data Normalization:** Resolves recorded mob names, item names, and item tooltips in `en_us` via [`EnglishTextResolver`](src/main/java/com/mobdroptracker/EnglishTextResolver.java) without changing your in-game language.
- **Web-Only Telemetry (Zero Local Drop Files):** Does not create spreadsheets or drop logs on your PC — events batch in memory and sync directly to the Cloudflare Workers + D1 backend.
- **In-Game HUD & Commands:**
  - Keybind `K` (default) toggles tracking; HUD toggle is unbound by default.
  - `/mdt` / `/mdt toggle` / `/mdt on` / `/mdt off` — toggle tracking
  - `/mdt hud` — toggle the top-center status HUD
  - `/mdt status` — show version, tracking state, and session counts
  - `/mdt sync` — manually flush any unsent events now
  - `/mdt reset` — reset current session counters
  - `/mdt seen [on|off]` — toggle debug tracking of newly seen mob species
  - `/mdt debug` — toggle detailed chat debug logging

## Privacy & Security Transparency

This repository is structured so players can inspect every line of code before installing:

- **Client-only (`Dist.CLIENT`):** Requires no server-side installation.
- **No player identity or personal data collected:** Player names are never logged or transmitted (`playerName` is always `""` in [`DropStats.java`](src/main/java/com/mobdroptracker/DropStats.java)). No chat messages, IP-harvesting scripts, hardware IDs, or Minecraft account/session tokens are accessed or sent.
- **No local file clutter:** Only uses NeoForge's standard client config (`config/mobdroptracker-client.toml`).
- **Minimal network activity:** Only communicates with the Cloudflare Workers + D1 API (`https://mob-drop-tracker-api.pandaabear81.workers.dev`) to upload anonymized `{ eventId, timestamp, eventType, floorNumber, floorName, mobName, mobId, elite, itemName, itemId, quantity, source, rarity, stackOrDurability, statsText }` events and check for updates on [CurseForge](https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker).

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
