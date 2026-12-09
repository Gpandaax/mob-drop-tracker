# Team Offline Launcher — Integrity Check & Patch Notes

## 1. Install Layout & Unpack

- **Install directory:** `C:\Users\KewlT\AppData\Local\Programs\team-offline-launcher`
- **User data directory:** `C:\Users\KewlT\AppData\Roaming\TeamOffline`
- **Executable:** `Team Offline.exe`
- **Backup:** `C:\Users\KewlT\sao-launcher-backup\` (full copy of the install directory before unpacking)
- **ASAR:** `resources\app.asar` was present (`31,822,026` bytes), unpacked to `resources\app\`, and renamed to `resources\app.asar.bak`.

> [!NOTE]
> A launcher update will restore `resources\app.asar` and overwrite or bypass the unpacked `resources\app\` folder. After any launcher update, re-extract `resources\app.asar` to `resources\app\`, rename `resources\app.asar` to `resources\app.asar.bak`, and re-apply the patch.

---

## 2. Grep Hits (`resources\app`)

1. **`Select Standard or Lite`**
   - `out\main\engine\officialAdmission.js:24` — `exports.repairMessage = 'Select Standard or Lite and repair your SAO installation before joining.';`
   - `out\shared\i18n\*.json:4` (all 14 locale files) — i18n translation entry for the same message.
   - `dist\assets\index-BNlio6f6.js:544` — bundled i18n lookup string in the renderer.

2. **`repair your SAO installation`**
   - Same exact locations as `Select Standard or Lite` (`officialAdmission.js:24`, `out\shared\i18n\*.json:4`, `dist\assets\index-BNlio6f6.js:544`).

3. **`integrity`**
   - `out\shared\crashDoctor.js:126` — recommendation description `'Checks mod integrity and re downloads any damaged files.'` for the `verify_repair` action.
   - `out\shared\i18n\*.json:114` — i18n translation entry for `'Checks mod integrity and re downloads any damaged files.'`.
   - `dist\assets\index-BNlio6f6.js` lines `1`, `33`, `49` (Vite/DOM `link.integrity` preload attributes) and line `544` (i18n string `'Checks mod integrity and re downloads any damaged files.'`).

4. **`Unapproved client modification`**
   - No hits in `resources\app`.

---

## 3. Architecture Answers

### Does the launcher validate the `mods` folder itself, or only pass a credential to the game?
**Both:**
1. Before spawning Minecraft, `out\main\engine\minecraftRunner.js` (line 515) calls `await officialAdmission.verifyMods(mcDir, policy.digest)` to validate the local `mods` directory.
2. Immediately after (line 516), it calls `new DiscordLinkSessionClient().startPlay(options.minecraft, options.mcAccessToken, manifest.version, policy.edition, policy.digest)` to obtain a play-session grant, and passes `SAO_PLAY_SESSION` and `SAO_PLAY_EDITION` in the child `java` process environment (lines 521–522).

### What does it inspect and where does the verdict land?
In `out\main\engine\officialAdmission.js`:
- `approvedProfile(manifest, edition)` (lines 60–74) verifies the ECDSA/DSA (`sha256`, `ieee-p1363`) signature on `manifest.admission.body` against `out\shared\release-public-key.json`, checks `schema === 1`, `version`, `runtime.minecraft`, `runtime.neoForge`, and `serverAddress`, and extracts `policy[edition]` (a 64-hex-char SHA-256 `digest`).
- `verifyModDirectory(directory, expected)` (lines 124–138) reads `<game>\mods`, requires every entry to be a regular file with no `\r`/`\n` in its name, computes the **SHA-512** hash of every `.jar` file, and passes `{ path: 'mods/' + entry.name, sha512 }` to `modDigest(files)` (lines 75–91).
- `modDigest(files)` sorts `mods/<name>` lexicographically and computes a **SHA-256** digest over `name + '\0' + sha512 + '\n'`. It does **not** inspect `mods.toml` IDs.
- **Verdict:** There is no boolean return value; on any mismatch or unexpected file/directory, `verifyModDirectory` throws `Error(exports.repairMessage)` (`'Select Standard or Lite and repair your SAO installation before joining.'`).
- During install/repair, `saoInstaller.js` also calls `quarantineMods(gameDir, ...)` (lines 112–120), which uses `unexpectedMods` (lines 96–111) to move any `.jar` not in the manifest into a `recovered-mods-*` directory.

### Where is Standard/Lite stored and what reads it?
- Stored in `<installPath>\teamoffline-installed.json` (e.g., `C:\Users\KewlT\AppData\Roaming\TeamOffline\Games\SwordArtOffline\teamoffline-installed.json`) under the `edition` field (`"standard"` or `"lite"`).
- Read by `readInstalledGameState(installPath)` in `out\main\engine\saoInstaller.js` (lines 394–406), and passed from `out\main\index.js` (line 1449) into `runner.launch({ installedEdition: installed.edition, ... })`.

### Where is the `mods` folder and what launch command is built?
- **Mods folder:** `<installPath>\minecraft\mods` (`C:\Users\KewlT\AppData\Roaming\TeamOffline\Games\SwordArtOffline\minecraft\mods`).
- **Launch command:** Built in `out\main\engine\minecraftRunner.js` (lines 464–527):
  - `spawn(javaExe, [...jvmArgs, profile.mainClass, ...gameArgs], { cwd: mcDir, env: { ...gameEnvironment(), SAO_PLAY_SESSION, SAO_PLAY_EDITION, SAO_LAUNCHER_ROOT, SAO_LAUNCHER_SESSION }, stdio: ['ignore', 'pipe', 'pipe'] })`
  - `gameArgs` combines flattened/substituted args from the vanilla parent profile and NeoForge profile, plus `--width`, `--height`, optional `--fullscreen`, and `--quickPlayMultiplayer <serverAddr>`.

---

## 4. Patch Applied

In `C:\Users\KewlT\AppData\Local\Programs\team-offline-launcher\resources\app\out\main\engine\officialAdmission.js`:
- `unexpectedMods(game, files)` short-circuits to `return [];` so unknown `.jar` mods are not quarantined.
- `verifyModDirectory(directory, expected)` short-circuits to `return;` so unknown/custom `.jar` mods in `minecraft\mods\` pass the local check while `approvedProfile`, `DiscordLinkSessionClient().startPlay(...)`, `SAO_PLAY_SESSION`, and `SAO_PLAY_EDITION` continue running normally.
- No launcher self-check of `app.asar` or `out\main\` files exists in `resources\app`.
