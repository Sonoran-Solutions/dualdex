# DualDex Privacy Policy

DualDex is an open-source, MIT-licensed Android Game Boy Advance emulator and Pokémon companion developed by Sonoran Solutions. This policy describes exactly what data DualDex stores on your device and when it makes network connections, matching the current implementation on `main`.

## 1. Zero Telemetry, Analytics, or Ads

DualDex contains **no analytics SDKs, no advertising SDKs, no automatic crash-reporting uploads, and no tracking or advertising identifiers**. DualDex does not collect, store on external servers, or sell gameplay data, ROM lists, save data, or device identifiers.

## 2. On-Device ROMs, Saves, and Local Storage

- **No bundled game files:** DualDex does not bundle ROMs, BIOS files, or copyrighted game assets. You supply your own legally obtained `.gba` ROMs.
- **Local storage:** ROM caches, SHA-256-keyed battery saves (`.sav`), save states, thumbnails, Nuzlocke logs, and app preferences are stored locally in app-private storage on your device.
- **User-selected folders (SAF):** If you explicitly grant access to an external folder for ROMs, Save Storage mirroring, Save Sharing with other emulators, or ZIP backup export (`Export / Backup All Saves`), DualDex accesses only the Storage Access Framework (SAF) documents/folders you choose.
- **Android Backup & Device Transfer:** Device-to-device transfer copies three app-private save directories—`filesDir/saves_v2/`, `filesDir/saves/`, and `filesDir/saves_fallback/` (canonical battery saves, save states, thumbnails, per-ROM identity/profile metadata, and `.bak` recovery copies)—plus `sharedpref/dualdex_legacy_catalog.xml` (migration integrity metadata). Android cloud backup runs only when the transport is encrypted, and sends one compact snapshot (within Android's 25 MB quota) of battery saves, per-ROM metadata, Nuzlocke run records, that same catalog, and recent save states that fit. ROM caches, credentials, cover-art/scan caches, and ordinary preferences are excluded from both; see [Android Backup Policy](ANDROID_BACKUP_POLICY.md).

## 3. Networking Behavior

All core emulation, live companion memory reading, and damage calculations (`QuickJS-NG` + `@smogon/calc`) run locally on-device with no network connection required. Release builds run an automatic GitHub Releases update check when the initial **Library** tab attaches; all other network features below are explicit and opt-in:

1. **RetroAchievements (strictly opt-in):**
   - DualDex communicates with `https://retroachievements.org` only after you explicitly sign in under **More → Achievements** (`RetroAchievementsService` / `RaHttp`, with HTTP redirects disabled).
   - Your password is used only for the initial HTTPS sign-in request and is never persisted to disk (the UI clears the password input field and mutable byte buffers after sign-in).
   - Only your username and the returned session token are saved locally in app-private `dualdex_retroachievements_account` preferences (excluded from Android backup and device-transfer allowlists).
   - While signed in, DualDex sends the active ROM's MD5 hash and, when a matching achievement set is active, unlock/leaderboard/rich-presence updates. Signing out deletes the stored username and token and cancels pending requests. See [RetroAchievements](RETROACHIEVEMENTS.md).

2. **GitHub Releases Update Checker (`AppUpdater`):**
   - In **release builds**, attaching the initial **Library** tab automatically sends an `HTTPS GET` request to `https://api.github.com/repos/Sonoran-Solutions/dualdex/releases?per_page=20` (sending `User-Agent: DualDex/<versionName>`) to check whether a newer non-draft, non-prerelease GitHub release with an `.apk` asset exists. Once a check completes, `AppUpdater` suppresses further automatic checks for that process; if the Library view detaches before the response arrives, `autoChecked` is cleared so reopening Library can send another automatic request.
   - In **debug builds**, update checks run only when you manually tap **Check for Updates**.
   - Downloading an APK happens only if you tap **Download & install** in the update prompt.

3. **Optional SteamGridDB Cover Art (`CoverArt`):**
   - Only if you manually enter your own SteamGridDB API key in Library game options and request cover-art fetching does DualDex query `https://www.steamgriddb.com/api/v2/`—transmitting your API key and a search query derived from the matched profile name or, when blank, your custom display name or ROM filename stem—and download the selected artwork image into local `filesDir/covers/`. Your API key is stored locally in `dualdex_library` preferences and excluded from Android backups.

4. **Documentation Tab (`DocsScreenView`) & External Links:**
   - When no online `docsUrl` is active on the current profile (or no ROM is loaded), DualDex renders its built-in offline reference locally (`OfflineGuideContent`) with zero network traffic.
   - When an active ROM profile specifies an HTTPS `docsUrl`, the **Docs** tab loads that documentation host in a hardened WebView (JavaScript disabled, DOM storage disabled, `file://` and `content://` access disabled, mixed content blocked, and read-only `GET`/`HEAD` requests restricted to that same documentation host).
   - Tapping cross-host links, **Browser** in Docs, or **Report a Bug** / **Compatibility Guide** / **Privacy Policy** in **More → Settings** opens the `https://` URL in your device's system browser via `Intent.ACTION_VIEW`.

## 4. Diagnostics (`Copy Diagnostics`)

Tapping **Copy Diagnostics** in **More → Settings** copies a sanitized Markdown summary (DualDex version/build, mGBA core provenance, Android/device/display summary, safe ROM header/profile title, ROM SHA-256, compatibility state, and companion capability flags) to your **local Android clipboard only**.

- Nothing is uploaded automatically; sharing diagnostics (such as pasting into a GitHub bug report) is completely under your control.
- Diagnostics intentionally exclude ROM file bytes, filesystem paths, SAF URIs, save contents, credentials, and Pokémon nicknames.
