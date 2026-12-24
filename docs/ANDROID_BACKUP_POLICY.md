# Android Backup and Device-Transfer Policy

DualDex uses an explicit Android backup allowlist. The allowlist preserves app-private saves and migration recovery data while leaving ROM bytes, credentials, debug data, caches, and ordinary preferences out of automatic transfer. Device transfer follows `app/src/main/res/xml/data_extraction_rules.xml` on Android 12+ and `app/src/main/res/xml/backup_rules.xml` on Android 11 and earlier. Cloud backup is narrower: `DualDexBackupAgent` sends one compact snapshot instead of the allowlisted folders.

**Release status.** `DualDexBackupAgent` is registered in `AndroidManifest.xml` with no runtime switch, so every build of this revision uses it. It is host-tested only. Auto Backup and device transfer must both be verified on real disposable devices before a production release ships it; see the [open gates](ANDROID_CLOUD_BACKUP_DESIGN.md#open-gates).

## What each transport gets

| | Device transfer | Encrypted cloud backup | Unencrypted cloud backup |
| --- | --- | --- | --- |
| `battery.sav`, `metadata.json` per ROM | Yes | Every valid one, or the backup is refused. `metadata.json` is included even for a game that has no save yet. An empty, oversized or invalid record is left out and counted | No |
| Nuzlocke runs (`filesDir/nuzlocke/<sha256>.json`) | No (not in the XML allowlist) | Valid ones, while they fit after the saves above. Valid means complete, with every field of the expected type; others are left out and counted | No |
| `dualdex_legacy_catalog.xml` | Yes | If it holds only hash-to-hash assignments and fits | No |
| Quick save, auto-resume, slots 1–10 | Yes | Newest first, while they fit. States this device would not resume at boot because of `.no_autoload` or `resume_barrier` are left out and counted | No |
| `.bak` copies, pre-import copies, undo state, thumbnails, resume markers | Yes | No | No |
| `saves/` and `saves_fallback/` legacy files | Yes | **No** | No |
| Leftover `<file>.tmp` inside the save folders after an interrupted write | Possibly: the XML rules cover whole folders | No | No |
| ROMs, other preferences, RetroAchievements token, logs, `save_staging/` and other temporary files | No | No | No |

A legacy save that was never assigned to a ROM therefore has no cloud copy. Assign it to its ROM, or use device transfer; `Export / Backup All Saves` covers `saves_v2/` only.

For device transfer the agent calls the platform's own `BackupAgent.onFullBackup`, which reads the XML rules, so those rules are live. For cloud the XML `<cloud-backup>` and `clientSideEncryption` entries are only the fallback policy if the agent is ever removed. The agent enforces the encryption requirement itself, because the platform check lives in the code path it replaces. See [ANDROID_CLOUD_BACKUP_DESIGN.md](ANDROID_CLOUD_BACKUP_DESIGN.md) for the snapshot format, budget and restore steps.

## Storage inventory

| App-owned storage | Purpose and classification | Device-transfer policy, and XML fallback for cloud |
| --- | --- | --- |
| `filesDir/saves_v2/<sha256>/` | Essential canonical battery saves, states, thumbnails, identity/profile metadata, and `.bak` recovery copies. User data; identity is portable because the directory key is the ROM SHA-256. Not a ROM payload. | Included in both policies. |
| `filesDir/saves/` | Recoverable legacy `.sav` and `.state` files, including original and migrated copies. | Included in both policies. |
| `filesDir/saves_fallback/` | Recoverable legacy and old-identity migration backups. | Included in both policies. |
| `sharedpref/dualdex_legacy_catalog.xml` | Source-path-to-ROM-hash assignments used to prevent a legacy save from being silently assigned to another ROM. This is migration integrity metadata, not a convenience setting or credential. | Included as one exact SharedPreferences file. |
| `filesDir/save_staging/` | Temporary save transactions, import candidates, and rollback staging. | Excluded because it is outside the allowlist. |
| `filesDir/rom_cache/` | Cached ROMs named by hash (`.gba`) and incoming ROM copies (`incoming_*.tmp`). Copyrighted ROM payloads and temporary copies. | Excluded because it is outside the allowlist. |
| `filesDir/frontend_roms/` | ROM copies received from front-end launchers when the source cannot be read directly. Copyrighted ROM payloads. | Excluded because it is outside the allowlist. |
| `filesDir/library_scan_cache.json` | Regenerable ROM scan metadata. | Excluded. |
| `filesDir/nuzlocke/` | Per-ROM Nuzlocke run records. User data. | Outside the XML allowlist; packed into the cloud snapshot when valid and when they fit. |
| `filesDir/cloud_backup/` | The snapshot while a cloud backup is running; deleted afterwards. | Only the agent sends it. |
| `filesDir/cloud_restore_staging/` | Restored data waiting for import or a choice in Settings. | Excluded. Cloud saves not yet imported, for ROMs with no local save, are carried into the next cloud snapshot. Device-transfer files are not, because nothing verified them. |
| `filesDir/cloud_backup_status.json` | Last backup and restore outcome: fixed event names and numbers. | Excluded. |
| `filesDir/covers/` | Regenerable cover-art cache. | Excluded. |
| `filesDir/hns-coverage/log.json` (debug build) | Debug calculator observations. | Excluded. |
| `sharedpref/dualdex_settings.xml` | Controller, display, resume, folder URI, last-played URI, and other local settings. Retired Gemini key/model names are removed when settings initialize. | Excluded, including any legacy Gemini values still present before initialization. |
| `sharedpref/dualdex_library.xml` | Library preferences and the SteamGridDB API key; also contains folder URIs, custom names, and per-ROM flags. The key is sensitive; the rest is convenience/device-specific state. | Excluded in full. The key is never transferred by Android backup. |
| `sharedpref/dualdex_cheats.xml` | Local cheat preferences. | Excluded. |
| `cacheDir/` | Temporary updater APKs, debug exports, and other downloads/exports. | Android excludes cache directories from Auto Backup; no cache path is allowlisted. |
| User-selected SAF folders | Optional save mirror/export and ROM locations outside app-private storage. Their contents are not app-private backup inputs; the selected URIs and grants are in excluded preferences. | Existing external files are not changed. Users may need to reselect folders and regrant access on a new device. |

The three save directories contain the existing save architecture's data: `battery.sav`, save states and resume markers, per-ROM `metadata.json`, thumbnails, and prior-good `.bak` files. `SaveStateManager` writes transaction staging under the separate `save_staging` directory. `AtomicSaveFile` may also leave a same-directory `<target>.tmp` after an abrupt interruption; because the allowlisted save roots are directory-level rules and ROM identities are dynamic, Android's XML cannot exclude those individual names without unsupported wildcards. Normal successful writes remove the temporary file, and interrupted-write recovery handles it on later access. Changes that put non-save or ROM content inside an allowlisted save root require a policy review.

All other app files, databases, ordinary preferences, device-protected storage, and app external-files paths are not implicitly included. An include rule changes Android's behavior to include only the named paths; these rules do not depend on a denylist staying complete.

## Android version behavior

- Android 12+ uses `dataExtractionRules`. Cloud backup and device-to-device transfer have separate, matching allowlists; omitting one mode's section would leave that mode at Android's default behavior. Cloud backup is disabled when the transport cannot provide encryption. Device transfer remains eligible because it is a separate local transfer mode.
- Android 11 and earlier use `fullBackupContent`. Since the app's minimum Android version is API 28, the legacy rules use `requireFlags` to gate cloud includes on `clientSideEncryption` and provide separate `deviceToDeviceTransfer` includes. These are alternative entries for each allowlisted path, so a local transfer remains eligible without the cloud-encryption flag.
- `android:allowBackup` remains `true`; the XML allowlists define the data boundary. Android documents that `allowBackup="false"` does not disable device-to-device transfer consistently on every manufacturer.
- DualDex does not configure cross-platform transfer. It has no iOS companion target or platform-specific transfer identity; adding one would require its own explicit rules and review.

Android Auto Backup is best-effort. The platform documents a 25 MB per-app cloud quota, stores only the latest cloud backup, and runs backups only when device/account settings and runtime conditions permit. Large save states or legacy recovery copies can exceed that quota, and a device may never complete a backup. Keep independent save exports; automatic backup is not a replacement for an explicit export. See the [Android Auto Backup guide](https://developer.android.com/identity/data/autobackup) and [backup best practices](https://developer.android.com/privacy-and-security/risks/backup-best-practices).

### Thor cloud-quota measurement (2026-10-12)

The preserved pre-update Thor manifest contains 65 files matched by the current allowlist, totaling **118,773,282 bytes (113.271 MiB)**. That is **4.53× a 25 MiB quota**, so this dataset is over quota and Android Auto Backup will not write it to cloud storage. This is an observed size for the Thor dataset, not a guarantee about other installations.

| Eligible category | Files | Bytes | MiB |
| --- | ---: | ---: | ---: |
| Primary battery saves and essential metadata | 13 | 919,695 | 0.877 |
| Save states and resume markers | 18 | 9,512,064 | 9.071 |
| Thumbnails | 3 | 17,153 | 0.016 |
| Recovery copies, including fallback and prior-generation saves | 31 | 108,324,370 | 103.306 |
| **Total** | **65** | **118,773,282** | **113.271** |

The primary battery/metadata set fits under the quota on this device, but XML cannot select those filenames across arbitrary ROM-hash directories. That is why cloud backup now uses the agent's compact snapshot. A host test rebuilds this category layout with synthetic files: all battery saves, metadata and states fit the default budget, the recovery copies are left out, and with a 2 MiB quota the battery saves still pack. The real dataset has not been run through the agent. Measurement used the protected pre-update per-file manifest (`ed63e0aed3502afd6b5f39da84a671a4bb7f7338e7cd368f8e1a7691f3c9a929`); that manifest stays outside the repository with the device backup because it contains user-data paths and hashes.

If the valid battery saves and metadata alone exceed the budget (80% of the reported quota, at most 20 MiB, less 256 KiB) or the 4,096-entry limit, the agent refuses rather than drop some ROMs silently. An invalid record, such as a zero-byte `battery.sav`, does not cause a refusal: it is left out, and the outcome is recorded as partial with that ROM counted as unprotected. A refused or failed backup can delete the previous cloud copy ([issue #194 analysis](BACKUP_REFUSAL_ISSUE_194_ANALYSIS.md)). Copy Diagnostics reports the last outcome; explicit export remains the dependable backup.

## Restore behavior and limits

**Cloud snapshot.** Restored snapshots go to `filesDir/cloud_restore_staging/` and are fully verified there, contents included. One that fails is set aside and never displaces an earlier pending one; a good one takes over the undecided saves of the earlier one. At the next app start, saves for ROMs with no local save are imported automatically. If a ROM already has a local save, that save is kept and the restored one waits in **Settings > Android Backup**, where you can replace the local save (it is kept as a `.bak` file) or discard the restored data. If the local save may be damaged and its `.bak` looks more complete, the `.bak` stays and the local save is kept as a `battery.pre-import-*.sav` copy. Restored data that is only save states is added to free slots and leaves the battery save unchanged. The replace dialog names every game affected and where its copy came from; the discard dialog names every staged copy, including two copies of the same game. Either choice is refused if any affected file changed in the meantime, or if any staged or affected local file cannot be read or is a link. This is host-tested only; no Android transport has delivered a snapshot to it yet.

**Device transfer, and cloud backups made before the agent existed.** Files are restored in place as before. Android does not clear app data before restoring an app that has its own backup agent, so a ROM that already has local saves keeps them, and its restored files are held in `cloud_restore_staging/device_tree/`. The same Settings card offers to replace the local save with them; they are never imported automatically, never added to a cloud backup, and their save states never auto-resume. A second transfer of the same file never overwrites the first: the newest can be imported, and the earlier one is kept until discarded.

Restore does not require the original ROM to be present: save files and metadata remain in the restored hash-keyed directory. DualDex loads a battery save only after a ROM is selected and computes that ROM's SHA-256. Selecting the same bytes resolves to the same identity; ROMs with similar names but different bytes have separate directories. If the ROM is absent, the save remains stored but cannot be loaded yet. Legacy candidates remain available for explicit review/migration; the included catalog preserves assignments when present.

On load, the existing save code recovers interrupted atomic writes, rejects missing/empty or wrong-size states, and honors the resume barrier and battery-save timestamp so an older resume state cannot roll back a newer battery save. The native core can still reject an otherwise size-valid state; no restore engine or cross-version state compatibility is promised. Existing fail-closed save switching, save identity, import/export, and migration behavior are unchanged by this policy.

### AYN Thor validation (2026-10-12)

Safe update checks were run on an AYN Thor running Android 13. The installed `com.dualdex` app was `0.9.0-dev` (versionCode 1); its signer matched the candidate debug APK. An in-place `adb install -r` succeeded without clearing app data. Before installing, the app-private save, state, recovery, staging, and legacy-catalog data (83 files) and the installed APK were copied to permission-restricted local storage, with per-file SHA-256 digests recorded. All 83 private-data digests matched immediately after the update.

After loading the existing ROM, all 17 battery/legacy `.sav` files and all 30 `.state` files remained byte-identical. The app refreshed two active-ROM metadata files during normal startup (`mirrorStatus`, generation, and `updatedAt`); both remained present and valid. Logs confirmed the existing battery save and `auto_resume.state` loaded under the same per-ROM identity. The game rendered, the companion presentation appeared on the second display, and its Team tab showed live party data. The installed APK's manifest and both extracted rule resources contained the expected allowlists.

The app-selected SAF mirror was also found (5 `.sav`, 7 `.state`, and 1 metadata file) and copied to protected local storage. Its device-side modification times predate the app update, but a separate pre-install digest baseline was not recorded for this external folder. Cloud backup restore and device-to-device restore remain **NOT_RUN**, and this validation predates `DualDexBackupAgent`; XML, host tests, and a same-device update do not verify Android transport behavior. Keep issue #12 open until those restores are exercised in a disposable device/profile. Do not use an owner's only save data for a destructive restore experiment.

## Assistant retirement

Issue #12 originally also requested Gemini credential storage, model selection, and Assistant network disclosure. The Assistant was removed from the app in PR #182; those requirements are retired and are not rebuilt here. The only applicable issue #12 scope is Android backup and device-transfer policy.
