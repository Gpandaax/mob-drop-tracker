# Mob Drop Tracker — Bug Fix Log (Shipped in v1.7.15)

## 1. Fix Cross-Mob Drop Mislabeling (Shipped in v1.7.15)
- Fixed `onPlaySound` so shatter/death sounds never kill still-alive neighboring engaged mobs; prioritized dying/missing engaged mobs -> `pendingDespawnKills` -> dying unengaged mobs, and cached recent death sounds (`1500ms`) for `onEntityLeaveLevel` confirmation.
- Aligned `collectAmbiguousInventoryCandidates` and `pendingDespawnKills` retention with the full `inventoryDropAttributionWindowMs` (`8000ms`), latched `ambiguousOverlap` instead of closing only `matched` on ambiguous drops, required exact normalized identity in `isSameMobType`, prioritized past kills over future kills (`INVENTORY_SETTLE_MS = 500ms`, `PRE_KILL_INVENTORY_BUFFER_MS = 1000ms`), and blocked future kills from stealing late drops from earlier kills.
- Queued unengaged combat-range despawns into `pendingDespawnKills`, used full `killEngagementTimeoutMs` for engaged despawns, added close-range (`<=8` blocks) uncredited death ambiguity barriers, checked chest/interact suppression before promoting pending despawns, added `NameKey` fallback for world-pickup subtraction, validated hologram ownership (`isHologramOwnedByMob`), and fixed HUD `Last:` mob label via `DropStats.getLastDropMobName()`.

## 2. Harden Player-Tamed Pet & NPC Filtering (Shipped in v1.7.15)
- Latched `npcOrPet = true` on `MobSnapshot` so pets/NPCs remain filtered even if their hologram despawns before `onEntityLeaveLevel`.
- Checked `living.getPassengers()` directly inside `isNpcOrPlayerPet` and `resolveMobElite`, validated nearby hologram ownership, and expanded `PET_TAG_PATTERN`.

## 3. Release / Admin Reminder
- Keep `K` / `/mdt` toggle working normally for players.
- Once **v1.7.15** is uploaded to CurseForge, update `latestVersion` (and `minVersion` if you want to block older versions from sending misattributed rows) in the Cloudflare `/admin` panel.
