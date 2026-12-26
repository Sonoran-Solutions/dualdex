# Battle Chronicle and Run Summary Export

DualDex keeps a log of the battles in a Nuzlocke run and can export the run as Markdown or JSON. Open it from **Party → Nuzlocke → Log → Export Run Summary**. Code: `app/src/main/java/com/dualdex/chronicle/`.

## What is recorded

`CompanionViewModel` passes each verified live-memory poll to `LiveBattleChronicleFeed`, which builds a `VersionedBattleSnapshot` for `BattleChronicleRecorder`. Recording happens only while Nuzlocke tracking is on and the ROM's battle layout is verified (`battleStateReadVerified`). Otherwise the log stays empty. Only values read on that same poll count: after a failed read the value is skipped, even while the screen still shows the last known one. This also applies to encounters and the graveyard. The squad comes from the latest poll; if that could not read the party, `squad` is empty and `survivalPercent` is `null`.

- **In memory only.** The battle log is lost when the app process ends. Encounters and the graveyard are persisted separately, as before.
- **Fresh start.** Resetting the run or loading a different game clears the log. A reset, save-state load, lost connection, return to the title screen or switching tracking off only ends the running battle, as `INTERRUPTED`. No game has a verified title-screen flag; DualDex assumes it when there is no battle and the party has been empty for several reads in a row.
- **Unknown stays unknown.** Turn numbers need a verified battle-menu reader and a battle seen from its beginning; otherwise `turn` is `null`. The battle type comes only from the game's battle-type flags or the number of battlers on the field, never from the size of the foe's team. It is `UNKNOWN` where no verified wild/trainer flag exists.
- **`INTERRUPTED` also means "not observed".** For example, a wild battle that ends with a full party could be an escape or a catch sent to the PC. The same applies when the next battle starts, even if only one poll has seen it, before the party could be read again.
- **Doubles** are recorded only where both battlers of a side can be read (Heart & Soul), without stat stages for either side.
- **Champion** is the player's own choice in the dialog. No supported game has a verified Hall of Fame signal.

## Spoiler-safety contract

The event types have no field for moves, held items, abilities, IVs, EVs, natures, trainer IDs or personality values, so these cannot be exported. In addition:

- Only battlers on the field are recorded. A foe's unseen team members are ignored, and their number does not affect any part of the export.
- **Foe HP is a percentage** (`maxHp` is always `100`). The game only shows a bar, and exact HP would reveal the HP IV and EVs. Player HP is exact.
- Only values that were actually observed count. Inferred, stale and conflicting values are ignored.
- The ROM appears as its profile name and the first 8 hex digits of its SHA-256, never as a path.

One limit: species come from the party data, so a foe disguised by Illusion is logged as what it really is.

## Bounds

| Limit | Value | When exceeded |
|---|---|---|
| Battles | 50 | Oldest dropped, counted in `truncatedBattles` |
| Events per battle | 200 | Oldest after `BattleStarted` dropped, counted in `truncatedEvents` |
| Text field | 64 code points | Shortened with `…` |
| Export | 512 KiB of UTF-8 | Markdown is cut at a line with a notice; JSON leaves out the oldest battles and counts them |

All text passes `ChronicleTextSanitizer`: control characters, all Unicode format characters (bidi, zero-width, joiners) and other invisible fillers are removed, and line breaks become spaces. Markdown output also escapes `\ | * _ [ ] < > # ~ &` and backticks. Viewers turn web and e-mail addresses into links even when they are escaped, so Markdown output replaces the character such a link needs with its full-width form: `https：//`, `www．`, `＠`. JSON keeps the original characters. The same report always produces the same bytes.

## JSON schema v1

Every key is required and no others are allowed. Nullable values are marked `?`.

| Object | Keys, in order |
|---|---|
| root | `schemaVersion` (1), `run`, `encounterSummary`, `encounters[]`, `squad[]`, `graveyard[]`, `survival`, `truncatedBattles`, `battles[]` |
| `run` | `title`, `romFingerprint`?, `status` (`IN_PROGRESS`, `CHAMPION`, `WIPED`), `dupesClause`, `levelCap`?, `badgeCount`? |
| `encounterSummary` | counts for `CAUGHT`, `MISSED`, `DUPES_SKIPPED`, `PENDING`, `MET` |
| `encounters[]` | `areaName`, `species`, `level`, `outcome`, `recordedAtMs` |
| `squad[]` | `nickname`, `species`, `level`, `currentHp`, `maxHp`, `status` |
| `graveyard[]` | `order`, `nickname`, `species`, `level`, `areaName`, `fallenAtMs` |
| `survival` | `totalLosses`, `survivalPercent`? |
| `battles[]` | `battleNumber`, `startedAtMs`, `endedAtMs`?, `truncatedEvents`, `events[]` |

Every event has a `type`. All but `BattleEnded` have `turn`?.

| `type` | Other keys |
|---|---|
| `BattleStarted` | `kind`, `areaName`?, `playerLeads[]`, `foeLeads[]` (`species`, `level`), `weather`?, `terrain`? |
| `DamageDelta` | `side`, `species`, `hpBefore`, `hpAfter`, `maxHp`, `percentDelta` (positive is healing), `knockedOut` |
| `SwitchEvent` | `side`, `outgoing`, `incoming` |
| `StatusChanged` | `side`, `species`, `previous`, `current` |
| `FieldConditionChanged` | `condition` (`WEATHER`, `TERRAIN`, `TRICK_ROOM`), `previous`?, `current` |
| `StatStageChanged` | `side`, `species`, `stat`, `oldStage`, `newStage` (-6 to 6) |
| `FaintEvent` | `side`, `species`, `level` |
| `BattleEnded` | `outcome` (`VICTORY`, `DEFEAT`, `FLED`, `CAUGHT`, `INTERRUPTED`), `totalTurns`? |

`parseChronicleJson` accepts only this format. It rejects input over 512 KiB, nesting deeper than 16, any deviation from RFC 8259, duplicate or unknown keys, unsanitized text, out-of-range numbers, and totals that do not match the lists.

## Writing files

**Save dialog.** The app exports through Android's document picker. `ChronicleExportTransfer` lives on the retained session, so rotating the device while the picker is open does not lose the export. Only one export can run at a time; another request is refused until the first has been written completely, has failed or was cancelled. If the process dies, the user is asked to export again.

**Directory writer.** `ChronicleFileWriter.writeAtomically` replaces a file in a directory atomically. No screen uses it yet. It is meant only for directories that DualDex alone controls, such as its private storage.

- All changes, including the final directory sync, go through one open directory handle. Symlinks are never followed, and targets with other hard links are refused.
- The temp file has a random name, is created exclusively and stays open until after commit or cleanup. If its name points to another file when checked, that file is neither committed nor deleted.
- Filesystems that cannot support these checks are refused.

These checks catch accidents and stale files. They do **not** protect a shared directory against a hostile process that can write to it, for example one running under the same user ID. Java offers no `fstat`, so the file key is read from the directory entry right after creation, not from the open descriptor. POSIX has no atomic "verify and rename" or "verify and unlink", so a file swapped in between a check and the next step would not be noticed.
