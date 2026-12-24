# Quota-Aware Android Cloud Backup Design

Status: **implemented and registered in the manifest; host-tested only.** No Android transport, real or local, has run this agent. The device gates below are open. Restored saves are imported at startup when nothing local is in the way, and otherwise from Settings.

## Implementation

Code is in `com.dualdex.backup`:

| Class | Role |
| --- | --- |
| `DualDexBackupAgent` | Android callbacks only. |
| `DualDexBackupPolicy` | Transport routing, snapshot lifecycle, restore routing. No Android types. |
| `QuotaBackupSelection` | Path grammar, quota budget, priority packing. |
| `CloudBackupInventory` | Lists eligible files; throws on symlinks or unreadable folders. |
| `CloudBackupSnapshotCodec` | Builds and verifies the archive. |
| `CloudBackupRestoreStager` | Quarantine, `CloudRestorePlan`, import and conflict choices. |
| `CloudBackupRestoreCoordinator` | The app's only way in: startup import, Settings actions, recorded counts. |
| `CloudRestoreUiModel` | Text and button flags for the Settings card. No Android types. |
| `CloudBackupStatus` | Last outcome for Copy Diagnostics: fixed names and numbers only. |

**Backup.** Device transfer calls `super.onFullBackup`, the platform walk used before the agent existed. Encrypted cloud backup lists and copies saves under `SaveStateManager.globalSaveLock`, writes a temp file, syncs it, re-verifies it, renames it, releases the lock, streams that one file, and deletes it. A transport with neither flag gets nothing.

**Archive.** A ZIP of uncompressed entries, then `manifest.json` (format, magic, schema version, and per entry: path, kind, tier, ROM SHA-256, size, SHA-256, modified time), then `manifest.sha256`. The digest detects damage and truncation. It is not a signature, because no key survives a reinstall. Verification rejects compressed, duplicate, unlisted, missing or oversized entries, any path outside the fixed grammar, and any manifest that is not byte-for-byte canonical.

**Priority.** Battery saves and metadata go in together or the backup is refused. Nuzlocke runs and the legacy-assignment file follow, then resume, quick and slot states, newest first. States that do not fit are skipped.

**Restore.** `CloudRestorePlan` marks each ROM's saves, and each Nuzlocke run, `SAFE_TO_IMPORT_NEW`, `CONFLICT_LOCAL_EXISTS` or `REJECTED_INVALID`. Every step re-verifies the manifest and each entry's SHA-256, refuses symlinks and paths outside app storage, and holds `SaveStateManager.globalSaveLock`. Nothing is changed when the stored schema is newer than the app.

- **Startup.** `MainActivity` starts `importNonConflictingOnStartup` on an IO coroutine once per session, before the library scan. A ROM load waits for it, so a new blank save cannot turn a restored one into a conflict. It imports only snapshot units marked `SAFE_TO_IMPORT_NEW`, does nothing while a ROM is loaded, and rescans the library if it imported anything.
- **Settings > Android Backup.** Shows the last backup and restore outcome. When something is staged it also offers **Import New Saves**, **Replace Conflicting Saves** and **Discard Staged Restore**; the last two ask first. Replace applies only to the games named in the dialog. The local battery save stays in `battery.sav.bak` (a Nuzlocke run in `.json.bak`), replacing any older `.bak`. Local states are never overwritten, and a restored state for the same slot is dropped. The loaded ROM is skipped.
- **Device-transfer files** held because the ROM already had saves appear as conflicts in the same card. They have no manifest, so startup never imports them. Files the import cannot use, such as recovery copies and legacy saves, stay until discarded.
- **Cleanup.** Staging is deleted once nothing in it is left to decide. A damaged snapshot, or one with only invalid units left, is kept as `rejected.zip` until discarded and never replaces an earlier good one.

**Changes from the design below**

- One bad record (invalid metadata, an oversized save, a save folder that is not a ROM hash) is left out and counted instead of refusing the whole backup. #194 showed that a refusal can delete the previous cloud copy, so refusing would put every other ROM at risk.
- Legacy and recovery saves are never in the cloud snapshot, so the portable legacy bindings were dropped. The legacy-assignment file is included as evidence but never imported: its keys hash the old device's absolute paths.
- Ordinary device-transfer files are still restored in place when nothing local exists, rather than staged. This keeps the shipped behavior. ROMs with local saves are protected.
- States marked `.no_autoload` are left out, because the marker is not transferred and the state would become eligible for auto-resume.
- Saves staged from a restore but not yet imported are carried into the next cloud snapshot, which would otherwise replace the only cloud copy of them.
- Restore problems are recorded, not thrown. In AOSP `android-14.0.0_r75`, `PerformUnifiedRestoreTask` clears the app's data after a failed restore, and `FullRestoreEngine` skips its usual clear beforehand when the app has its own agent.

### Open gates

1. **Disposable-device QA (hardware pending)** on Android 9–11 and 12+: cloud backup and restore on an encrypted transport, device transfer in both directions, `onQuotaExceeded`, behavior after a refusal, and the startup import and Settings card on a real restore. Never use an owner's only saves.
2. **Previous-copy retention** (#194) on real Google transport is unknown.

The startup import settles owner decision 1 below for ROMs with no local save: they are imported without asking. Replacing a local save always asks.

The rest of this document is the original design record. Where it differs, the list above wins.

## Problem and current contract

PR #185 (`13d215271df4b58138c708c972a74409289d6bb0`) is merged. The allowlist in [ANDROID_BACKUP_POLICY.md](ANDROID_BACKUP_POLICY.md), `backup_rules.xml`, and `data_extraction_rules.xml` deliberately includes canonical saves, legacy/fallback recovery data, and the exact legacy-assignment preference. It excludes ROM caches, ordinary preferences and secrets, debug output, staging, and unrelated files. Android 12+ already has separate cloud and device-transfer sections; Android 9–11 expresses the split with `clientSideEncryption` and `deviceToDeviceTransfer` require-flags. Preserve the complete current device-transfer set.

The Thor aggregate measured 118,773,282 bytes: essential battery saves and metadata 919,695; states/resume markers 9,512,064; thumbnails 17,153; recovery copies 108,324,370. The measured set is 4.53 times a 25 MiB quota. The source manifest is private and must remain outside the repository. While 919,695 bytes is comfortably below the proposed cloud payload limit, its aggregate alone does not prove that every ROM identity, valid canonical save, and required metadata record was enumerated. Thor selector coverage is therefore **NOT_RUN**; no individual-file simulation is claimed.

Android Auto Backup is best-effort and its cloud quota can vary by transport. XML paths have no wildcard support, so XML cannot pick `battery.sav` from arbitrary SHA-256 directory names. Android 12+ explicitly separates `<cloud-backup>` from `<device-transfer>`, allowing cloud exclusions while retaining local transfer. See the [Auto Backup guide](https://developer.android.com/identity/data/autobackup), [BackupAgent API](https://developer.android.com/reference/android/app/backup/BackupAgent), and [FullBackupDataOutput API](https://developer.android.com/reference/android/app/backup/FullBackupDataOutput).

## Architecture comparison

| Approach | Correctness and security | Complexity / migration | Device transfer and testability |
| --- | --- | --- | --- |
| A. Custom `BackupAgent` selects files directly | Can inspect transport flags and reported quota, enumerate dynamic ROM directories, and stream an allowlisted manifest. Must implement stable reads, restore staging, and all fail-closed checks. | Medium-high. Changes manifest wiring and replaces default selection behavior. Callback lifecycle is restricted; API 28–34 supports full backup and transport flags. Set `android:fullBackupOnly="true"` to keep file-based Auto Backup semantics. XML must not be treated as a second selector once the custom agent owns `onFullBackup()`. | Best separation: cloud path selects compact payload; D2D path submits the existing complete roots. Pure selector and archive codec can be host-tested; actual Android transport still needs disposable-device validation. `onQuotaExceeded()` reports an aborted operation and quota, it is not a retry hook. |
| B. Dedicated compact cloud snapshot | A versioned archive with an explicit manifest, hashes, and exact ROM SHA-256 destinations gives a bounded, inspectable unit. Atomic temp-build then rename means a partial archive is never eligible. A custom agent is still needed to choose this snapshot for cloud but bypass it for D2D. | Medium-high. Adds archive, integrity, stale-source, staging, and cleanup rules. Building on every save write adds disk churn; building only in the backup callback avoids that, but requires agent-controlled selection. | Preserves D2D when agent sends the existing full roots for that transport. Snapshot format and selector are straightforward to test without Android. Restore can stage the entire archive before offering import. |
| C. Separate XML policy only | Android 12+ can exclude state/recovery roots from cloud while retaining them for D2D, but paths cannot select dynamic `battery.sav` files inside `saves_v2/<sha256>/`. Including all of `saves_v2/` remains potentially over quota. Android 9–11 rules lack the same named cloud/D2D sections and conditional include flags cannot express arbitrary per-file selection. | Low initial code, high correctness ceiling: cannot guarantee bounded essential coverage without rearranging canonical data or adding staging/restore behavior. Changing save layout raises migration risk. | D2D remains simple and broad. Cloud is unbounded or omits canonical saves. XML-only behavior is easy to inspect but cannot implement the requested priority policy. |

### Recommendation

Use a **custom file-based `BackupAgent` that constructs one temporary compact snapshot for cloud, and streams the unchanged PR #185 allowlist for device-to-device transfer**. This is A's transport dispatch with B's atomic snapshot as its cloud payload. Keep the selector/codec as pure Kotlin and separate from production save execution. Do not persist a continuously refreshed snapshot; build it during the backup callback from a stable captured file set, verify source stamps again before finalizing, write a completion marker only after hashes and manifest validate, then atomically rename the temporary archive. Delete stale temporary work on the next run. Never modify canonical or historical files.

The manifest should be a bounded versioned JSON or binary header followed by ZIP entries stored without compression (save data is already compact/unpredictable). Each entry records exact lowercase 64-hex ROM SHA-256, category, normalized archive-relative destination, byte size, and SHA-256 content digest. Bound entry count, manifest bytes, path length, total uncompressed bytes, and archive bytes. Reject unknown versions, duplicate destinations, duplicate metadata, unsafe paths, mismatched identity directories, bad hashes, and truncated archives. Never include ROM payloads, ordinary preferences, API keys, logs, or arbitrary files.

For cloud, use `FullBackupDataOutput.getQuota()` when available (API 26+) and a conservative maximum of 20 MiB or 80% of the reported quota, whichever is smaller, less a fixed 256 KiB container/manifest reserve. This leaves room below the documented nominal 25 MB quota and for transport accounting. If no trustworthy positive quota is available, use the 20 MiB cap. If the net payload allowance is non-positive, refuse. `onQuotaExceeded()` only reports that the operation was halted/rolled back; a later attempt can adapt to its reported quota. It must not mark protection successful.

## Deterministic backup priority and outcome

Inventory discovery must be independent of metadata validity. Walk each allowlisted save root and record every observed `.sav` and `.state`; derive canonical identities from valid 64-hex directory names under `saves_v2/` even when `metadata.json` is absent, malformed, or unreadable. A failed directory listing, permission error, malformed identity directory containing save files, or interrupted scan sets `inventoryComplete=false` and forces refusal. Metadata validates identity but never decides whether a save exists. For each discovered identity choose exactly one valid canonical `battery.sav`; only if it is absent/invalid may a recovery battery save with an explicit verified assignment substitute. Require the matching identity metadata in the same essential bundle. Every observed save must be selected, listed as excluded/unprotected with a reason, or listed under `unassignableSourcePaths`; no empty identity set or missing metadata can turn an incomplete inventory into success. Unknown legacy saves are unassignable, never guessed by filename/title.

`LegacySaveCatalog.getSourceKey()` hashes the lowercased absolute canonical file path, so the existing `assigned_*` preferences are not a portable assignment format across devices or Android user profiles. A cloud snapshot may include a legacy save only when its source device can verify the current assignment; encode a portable binding of archive-relative entry path + content SHA-256 + exact ROM SHA-256 + canonical destination filename in the snapshot manifest. Restore validates that binding against the staged entry and imports it under `saves_v2/<rom-sha256>/`; do not restore old absolute-path catalog keys as portable authority. If a legacy assignment is unavailable or fails the content/path check, classify the source as unassignable and refuse essential coverage rather than infer ownership.

1. **Tier 1, essential:** one current canonical battery save per known valid ROM identity plus identity metadata. A verified recovery save can cover an identity with no valid canonical file; preserve the source classification and hash.
2. **Tier 2, recovery:** verified legacy battery saves or additional recovery material not needed for Tier 1. Include only after all Tier 1 identities fit.
3. **Tier 3, convenience:** resume/quick/manual states, thumbnails, and further generations, after Tiers 1 and 2.

Selection is deterministic: validate a complete inventory, reject duplicate source records and any normalized source path claimed by different ROM identities, group essential files by full SHA-256, sort identities lexicographically, and test the complete essential set as one unit. A `saves_v2/<hash>/` state or thumbnail must declare that same hash; recovery and legacy entries require a verified assignment. If discovery is incomplete, a save is unassignable, any identity lacks an unambiguous essential save/metadata pair, or the full essential set exceeds the budget, return **REFUSAL**, select no payload, and report all identities that remain unprotected plus unassignable paths. Do not choose a newest global subset that silently leaves one ROM without its only save. If all essentials fit, include optional files in tier then identity then normalized-path order while each complete file fits; skip oversized optional records and continue to later candidates. Return SUCCESS only if all eligible records fit, PARTIAL if every essential is covered but optional records were excluded, and REFUSAL if complete essential coverage cannot be achieved. Report exact selected bytes, budget, inventory completeness, covered/unprotected identities, unassignable paths, and exclusion reasons. Never delete local history to fit.

The original host-only prototype implemented these contracts over synthetic metadata; its budget, routing and packing rules now live in [QuotaBackupSelection.kt](../app/src/main/java/com/dualdex/backup/QuotaBackupSelection.kt). Production archive construction must hash each source's bytes while selecting/copying and compare the copied digest, byte count, and captured mtime against the selected record. The serialized manifest is hashed exactly; the completion marker stores that manifest SHA-256 and a digest of the sorted `(entry path, content SHA-256)` set. Before emission, reread and validate the completed archive, manifest digest, marker binding, and every entry digest. A same-size/same-mtime content change, absent marker, mismatch, malformed manifest, or interrupted temp build makes the snapshot unusable. Only then atomically rename the archive into its backup-visible path.

## Restore contract

The agent must override API 28–34's `onRestoreFile(ParcelFileDescriptor, size, destination, type, mode, mtime)`: Android's default implementation writes directly to the supplied destination. Route the exact new archive path `cloud_backup/dualdex-snapshot-v1.zip` to a private pending-import file, never to canonical storage. Route ordinary allowlisted save-tree and legacy-catalog paths into restore-session staging as well; do not call the default writer for them before the restore set has been checked. Unknown paths are rejected. At `onRestoreFinished()`, validate archive bounds, format version, complete marker, every entry path, expected directory/hash relationship, file length and SHA-256, metadata identity, and the full set before exposing an import. Path traversal, links, duplicate destinations, malformed metadata, mismatched hashes, and truncation reject the staged set. Do not overwrite or delete a valid canonical save during backup preparation or restore validation.

After cloud snapshot validation, show a user-reviewed import list keyed by full ROM SHA-256 and title hint. A fresh install can retain staged saves before a ROM is configured; selecting the exact same ROM bytes resolves to that identity. Same title with different bytes stays separate; different titles with identical bytes use the same identity. Before import, compare the staged record with the current canonical save. If a newer valid local save exists, require explicit user choice and retain both until the choice is committed. Never silently replace newer valid data. Write accepted content through the existing save integrity/atomic transaction utilities into a new staging target, recheck digest, then commit atomically. Interrupted import leaves canonical files intact and pending content retryable.

For ordinary full-file restore paths (the existing PR #185 tree format), stage the complete file set and validate the paths before committing. With no collision, commit the files to the same destinations and preserve D2D restore contents; if a target contains newer valid local save data, retain both and require a user choice. This also safely handles pre-agent cloud backups that contain ordinary save paths. API 28–34's restore callback has no transport flags, so old direct-path cloud data cannot be distinguished from a D2D file tree; path-based dispatch alone must not guess. Applying the same staging/conflict rule to both modes is an intentional restore safety change. The newer cloud archive has a distinct path and always goes through pending import.

Corrupt or unsupported archives are rejected without changing existing saves. Missing optional states are normal. Legacy content is imported only when its exact verified assignment metadata is present; otherwise present it as unassigned and do not associate it. Save states remain version-sensitive: verify compatibility with the current emulator core before offering load, and treat state rejection as non-destructive. Do not automatically restore or load an incompatible state.

## Android-version and transfer contract

| Encryption flag | D2D flag | Backup dispatch | Restore dispatch on API 28–34 |
| --- | --- | --- | --- |
| absent | absent | Refuse; emit no save payload. | Unknown format/path is rejected; no assumption about transport. |
| present | absent | Cloud: emit only the bounded `cloud_backup/dualdex-snapshot-v1.zip`. | Exact archive path is staged as pending cloud import. |
| absent | present | D2D: emit the complete PR #185 roots and legacy catalog without the cloud cap. | Ordinary save-tree entries are staged, validated, then committed to their original destinations; conflicts with newer local saves require review. |
| present | present | Treat D2D as the route because that flag identifies a local transfer; encryption is an independent property. Emit the complete D2D set, not the cloud snapshot. | Restore callback flags are unavailable on API 28–34. The archive path identifies new cloud format; ordinary save paths use the staged full-tree path above. |

The table applies to Android 9–11 (API 28–30) and 12+ (API 31–34); the policy differs only in the platform's XML configuration (`requireFlags` versus `<cloud-backup>` / `<device-transfer>`). `FullBackupDataOutput` transport flags are available from API 28 and quota from API 26. API 36.1 adds `FullRestoreDataInput` with restore transport flags, but it is outside this app's supported API range. For supported releases, restore routing uses the dedicated archive path and validated full-tree format, not an assumed restore transport. Keep `disableIfNoEncryptionCapabilities="true"` for Android 12+ cloud backup and do not rely on XML as a second selector after custom-agent ownership is configured.

If flags identify neither route, refuse and emit no save payload. No cross-platform/iOS transfer is in scope. Before rollout, verify custom-agent/XML behavior and both transports on API 28–30 and 31–34 disposable profiles. The design spike did not change the XML or manifest; the implementation registers the agent and leaves the XML rules unchanged.

## Failure handling and security assumptions

- Source files are private app data but can change while a game is running. Capture path/length/mtime/content SHA-256, open with no-follow semantics where available, copy to private temp files while hashing copied bytes, compare the copied digest with the selected digest, reread the source digest/stamp, and abort on any mismatch. A future implementation should coordinate only with a read-safe save snapshot boundary; do not hold the emulator save lock across slow transport I/O.
- The backup callback can run when the app UI and content providers are unavailable. The agent must use only direct file APIs and small pure Kotlin code; no activity, database/provider initialization, network call, user prompt, or app-level singleton.
- The archive is untrusted on restore. Enforce size/count limits before extraction, use allowlisted destinations, reject symlinks and traversal, and stage on the same filesystem for atomic commit.
- ROM identity is exact SHA-256; display names never establish ownership. No ROM bytes are enumerated or serialized.
- Do not claim protection until a successful backup is observed by the platform. Refusal/partial outcomes should be surfaced through safe diagnostic state without logging paths, hashes, save bytes, credentials, or game content.
- Cloud snapshot restore always remains staged for user-reviewed import. Ordinary full-tree restore paths are staged then committed to their original paths only after validation; conflicts with newer valid local saves remain pending user choice. The API 28–34 callback cannot tell whether an old direct-path dataset came from cloud or D2D, so both legacy full-tree modes use the same conflict-safe commit contract.

## Validation plan and current results

Synthetic selector tests cover one/multiple ROMs; orphaned canonical saves; incomplete inventory; same-title/different-hash identity; large optional state and >100 MB recovery; missing canonical with verified recovery; unassigned legacy; cross-ROM recovery claims; misattributed states; duplicate/bad metadata; traversal and ROM-payload rejection; essential over-quota; exact-budget and one-byte-over; transport dispatch for all four flag combinations; restore path routing; budget reserve; portable assignment across changed app-data roots; stable input-order results; content changes preserving size/mtime; marker/manifest/content binding; and refusal when full coverage is impossible. The fixtures contain metadata only, not ROM or save contents.

The Thor aggregate implies the essential category total (919,695 bytes) is below 20 MiB, but the protected per-file manifest is not present in the repository and no individual-file coverage test was run. **Thor selector simulation: NOT_RUN.** Issue #12's latest comment records that safe same-signer update checks passed and cloud restore/D2D restore remain NOT_RUN on disposable profiles. This task does not repeat device operations.

Before implementation, validate archive construction/restore using synthetic files and injected interruption/mutation; run the selector tests; inspect APK manifest and rules; then run exact-head CI. Before enabling the feature, test actual cloud quota callbacks and cloud/D2D selection/restoration on disposable Android 9–11 and 12+ devices/profiles. Never test destructive restore using the owner's only save data.

## Owner decisions before production

1. Confirm that a cloud restore must always stage and request confirmation, including a fresh install, or define a less interactive first-install policy.
2. Choose the user-visible location for incomplete/refused backup status; background callbacks cannot prompt directly.
3. Confirm whether a verified legacy save with no canonical file counts as essential coverage (recommended: yes, but label it recovery-derived).
4. Confirm whether a cloud backup refusal should retain the previous successful cloud version (platform rollback is documented on quota excess, but deliberate agent refusal needs transport validation).
5. Approve the 20 MiB/80%-of-reported-quota budget and archive reserve after measurements on supported transports.
6. Approve staging ordinary full-tree restores before commit on API 28–34; these restore callbacks lack transport flags, so old cloud and D2D full-file datasets cannot be distinguished by transport alone. The recommended contract preserves destinations and commits unchanged data when there is no conflict, while requiring a choice for newer local saves.

## Follow-up implementation issue

Implementation follow-up: [issue #186](https://github.com/Sonoran-Solutions/dualdex/issues/186), linked to #12. It covers the production agent, bounded archive, staged import, and disposable transport validation. Keep #12 open for the remaining device-to-device/cloud restore checks. Do not treat cloud backup as a working user feature until the open gates above are closed.
