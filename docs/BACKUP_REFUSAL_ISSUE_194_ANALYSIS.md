# Issue #194 — API 34 LocalTransport loses the prior dataset after agent refusal

Status: root-cause analysis and remediation split. Issue #194, #186 and #12 stay open.
Base: `origin/main` `994b13fc`. The read-only reference branch is `origin/feat/186-quota-aware-backup`
(`6ef4e6c0`, draft PR #188). That branch was inspected with `git log`/`git show` only; it was not
merged or checked out. The full device evidence and the private evidence hashes are in that
branch's `docs/ANDROID_BACKUP_RETENTION_INVESTIGATION.md`. This document summarizes them and
does not repeat them.

## Conclusion

1. **This is a platform transaction property, not a DualDex save bug.** On AOSP API 34, the
   framework opens the transport transaction for a package before the agent can refuse. If the
   agent then refuses, LocalTransport has no way to roll back. It deletes the package's single
   archive, the previous good dataset. A failure after emission has started can instead be
   reported as success and commit a truncated replacement.
2. **No production fix on `origin/main` is warranted or possible from the app side.** `origin/main`
   ships no custom `BackupAgent`, so the refusing agent behind #194 exists only on
   `feat/186-quota-aware-backup`. Local saves are never mutated by any backup outcome.
3. **The remediation belongs stacked on `feat/186-quota-aware-backup`.** The agent design must
   assume that a refusal or a failure in `onFullBackup` can destroy the last cloud copy. It must
   either avoid refusing or report that the cloud copy is lost. It must never claim the previous
   copy was retained.

## AOSP API 34 control flow (pinned to `android-14.0.0_r75`)

Source links are in the investigation document on the feature branch. In order:

1. `PerformFullTransportBackupTask.run` calls `transport.performFullBackup(pkg, socket, flags)`
   first. Only then does `SinglePackageBackupRunner` start the agent. The transport transaction
   exists before DualDex code runs.
2. Preflight (`SinglePackageBackupPreflight.preflightFullBackup`) calls
   `BackupAgent.doMeasureFullBackup`. That method runs `onFullBackup` against a measuring
   `FullBackupDataOutput`. If `onFullBackup` throws an `IOException`, `doMeasureFullBackup`
   wraps and rethrows it. Its `finally` block still reports `measureOutput.getSize()` through
   `opCompleteForUser`, so an agent that refuses before emitting anything reports **0 bytes**.
   It does not report a failure code.
3. `transport.checkFullBackupSize(size)` runs next. LocalTransport rejects `size <= 0` with
   `TRANSPORT_PACKAGE_REJECTED` (-1002), and sizes above the 25 MiB `FULL_BACKUP_SIZE_QUOTA`
   with `TRANSPORT_QUOTA_EXCEEDED` (-1005). On a quota rejection the framework calls the agent's
   `onQuotaExceeded(size, quota)`. That callback is a notification only.
4. Any non-OK package status leads to `transport.cancelFullBackup()`. LocalTransport's
   implementation looks up the tarball path for the target package, tears down the transaction,
   and **deletes the file if it exists**, with the comment "we can't roll back". This happens even
   when the current attempt never opened a replacement. LocalTransport keeps one archive per
   package under the constant `CURRENT_SET_TOKEN` (`1`), with no version history. Deleting that
   file deletes dataset A.
5. When preflight passes, the first `sendBackupData` opens `new FileOutputStream(tarball)`. This
   truncates the previous archive in place. If `onFullBackup` throws during the streaming pass,
   `BackupAgent.doFullBackup` still writes end-of-data and completes the operation with result 0
   in its `finally` block. `FullBackupEngine` then reports success, and `finishBackup` commits
   the truncated archive.
6. The public `BackupTransport.cancelFullBackup` contract says to roll back "if possible". It does
   not promise to keep the previous version. GMS (`com.google.android.gms/.backup.BackupTransportService`)
   is an independent transport, and its retention behavior is **unknown**. The authorized
   real-GMS run on the branch could not recover the baseline on a fresh target, so it never
   reached either failure experiment.

The device controls on API 34 (`emulator`, LocalTransport, fake encryption flag 1, quota
26,214,400) match this control flow exactly:

| Control | Outcome |
| --- | --- |
| C: valid A, then refusal before any file is emitted | Package -1002, aggregate Success, **tarball deleted immediately**, restore is empty |
| D: valid A, then an injected failure after part of the archive is emitted | Package Success, **truncated archive committed**, staged restore validation isolates it |
| A, E, B: restore reads, force-stop, successful replacement | Dataset unchanged by reads; replaced (not versioned) by B |

## Mapping to DualDex

### `origin/main` (shipping)

- `app/src/main/AndroidManifest.xml` sets `allowBackup="true"`,
  `dataExtractionRules="@xml/data_extraction_rules"` and `fullBackupContent="@xml/backup_rules"`.
  It sets **no `android:backupAgent`**. Android's default `FullBackupAgent` emits the XML
  allowlist described in `docs/ANDROID_BACKUP_POLICY.md`, and DualDex code never refuses.
- The only path on `main` that leads to the same loss is a measured size of 0. For example, a
  device where none of the allowlisted save files exist yet would hit `checkFullBackupSize`
  rejection and `cancelFullBackup`. That follows from the same control flow but was not run
  separately. It cannot touch on-device saves.
- The concrete risk on `main` is quota. `docs/ANDROID_BACKUP_POLICY.md` records the Thor dataset at
  4.53× the 25 MiB quota, so on that device cloud backup is rejected at preflight, and on
  LocalTransport the previous archive is deleted. This is the documented best-effort limit of
  Auto Backup. Explicit export (`SaveStateManager.exportAllSavesBackup`) is the supported
  protection.
- Local save safety does not depend on any backup outcome. `AtomicSaveFile` (temp file, fsync,
  verified `.bak` rotation, recovery) and the `SaveStateManager` battery, import and export paths
  are separate from the backup transaction. The tests listed below show that refused, quota-rejected
  and partial backups leave every local file byte-identical.

### `origin/feat/186-quota-aware-backup` (dormant candidate)

- `app/src/main/java/com/dualdex/emulator/backup/QuotaAwareBackupAgent.kt`, `onFullBackup`: the
  `REFUSAL` route (`throw IOException("Transport not verified")`), the selector refusal inside
  `emitCloudSnapshot` (`"Essential save coverage unavailable"`), and the catch-all
  `throw IOException("Backup refused or incomplete", failure)`. Each one is exactly the step-2
  refusal above. On LocalTransport each one deletes the previous archive.
- `onQuotaExceeded` sets `BackupStatusStore.Status.REFUSED_OR_INCOMPLETE`. This is correct as a
  status. The platform's documented quota rollback must not be extended to cover the other
  refusals.
- `CloudSnapshotArchive.build` builds and validates the whole archive (`manifest.bin`, completion
  marker) **before** `emit`. This narrows Control D to I/O failures during streaming. Restore-side
  validation in `StagedRestoreStore` isolates a truncated archive instead of committing it.
- The production manifest on the branch still registers no agent. Only the `backupAcceptance`
  flavor registers `com.dualdex.acceptance.ObservedBackupAgent` (`testOnly`, opt-in through
  `./ci.sh backup-acceptance`).

## What this change adds on `origin/main`

`app/src/test/java/com/dualdex/emulator/SaveSafetyFaultInjectionTest.kt` is a pure-JVM JUnit 4
suite. It has no Robolectric and relies only on `unitTests.isReturnDefaultValues` for
`android.util.Log`. It covers the following:

- **#194 semantics (host model):** a `LocalTransportModel` and `runFullBackup` model follow the
  r75 control flow above. They pin these facts:
  - refusal before emission → -1002 and the prior dataset is deleted;
  - returning empty instead of throwing does not help;
  - quota rejection → `onQuotaExceeded` is a notification only and the prior dataset is deleted;
  - failure after preflight → reported OK with an incomplete replacement;
  - success replaces the dataset and keeps no history;
  - **local saves are byte-identical in every case**.
- **Staged-restore rule:** an interrupted, truncated, digest-mismatched or missing restore payload,
  or a failed commit, never touches the canonical `battery.sav` or `.bak`. Only a verified payload
  is committed, through `AtomicSaveFile.copyFromStaging`, and the replaced local save stays in
  `.bak`.
- **Independent export:** a failed `exportAllSavesBackup` stream leaves an earlier archive and all
  local saves intact, and removes its staged temp file.
- It also covers atomic `.sav` commits, `.sav.bak` recovery, refusal of invalid imports, isolation
  across ROM switches, and the RetroAchievements Hardcore gates.

The audit found no save-safety defect on `origin/main`. One observation: after a core
`loadVerifiedRom` failure, `RomSessionManager.executeSwitch` clears
`SaveStateManager.activeIdentity` only after `globalSaveLock` is released. A stale callback that
runs in that window targets an unloaded core. `libretro_host_flush_save_ram`,
`libretro_host_load_save_ram` and the state calls in `native/src/libretro_host.c` all return
false when `!g_is_game_loaded`, so the operation fails closed and no save is written. No change
was made. That file also belongs to another track.

## Remediation plan (stacked on `feat/186-quota-aware-backup`)

1. **Status semantics.** Any refusal or exception in `onFullBackup` must record "cloud copy may
   be lost". It must not record "previous backup kept". Map `REFUSED_OR_INCOMPLETE` to
   user-visible text that says no cloud protection can be assumed and points to explicit export.
2. **Avoid refusing when a known-good payload exists.** Persist the last validated cloud snapshot
   (`cloud_backup/dualdex-snapshot-v1.zip` plus its completion marker) atomically after a
   successful build. When the current build fails or the inventory is incomplete, emit that last
   good snapshot instead of throwing. Throw only when no validated snapshot exists. This turns
   retention into an application guarantee that no longer depends on the transport. It needs the
   owner's versioned-recovery decision: owner decision 4 in `ANDROID_CLOUD_BACKUP_DESIGN.md`.
3. **Make partial emission detectable.** Keep build-then-emit. On restore, always require the
   completion marker and the manifest digest before staging, as `StagedRestoreStore` does
   today. Add a regression test that a truncated archive emitted through
   `FullBackupDataOutput` never reaches `RESTORE_PENDING`.
4. **API 34 acceptance (`./ci.sh backup-acceptance`, disposable AVD only).** Each control needs a
   fresh, independently restored baseline A with all 8 path/SHA-256 pairs.
   - Control C, refusal before emission: pass only if A is still fully restorable, **or** the app
     status records the loss and nothing claims protection.
   - Control D, injected failure after emission starts: pass only if restore yields A or rejects
     the archive without staging entries. A committed partial archive must never become a
     reviewable restore.
   - With remediation 2 in place, Control C must restore A's hashes unchanged.
   - Repeat on API 29/30 before activation, and record each one separately. Real-GMS retention
     stays **BLOCKED** until fresh-target key recovery works.
5. **Gates that do not change.** PR #188 stays draft. The agent stays unregistered in production
   manifests. The six owner decisions stay pending. Nothing in this analysis authorizes account
   use, `bmgr init`/wipe, or destructive tests on real save data.
