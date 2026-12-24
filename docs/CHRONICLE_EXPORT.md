# Battle Chronicle and Run Summary Export

DualDex keeps a log of the battles in a Nuzlocke run and can export the run as Markdown or JSON. Open it from **Party → Nuzlocke → Log → Export Run Summary**. Code: `app/src/main/java/com/dualdex/chronicle/`.

## What is recorded

`CompanionViewModel` passes each verified live-memory poll to `LiveBattleChronicleFeed`, which builds a `VersionedBattleSnapshot` for `BattleChronicleRecorder`. Recording happens only while Nuzlocke tracking is on and the ROM's battle layout is verified (`battleStateReadVerified`). Otherwise the log stays empty.

- **In memory only.** The battle log is lost when the app process ends. Encounters and the graveyard are persisted separately, as before.
- **Fresh start.** Resetting the run or loading a different game clears the log. A reset, save-state load or lost connection only ends the running battle, as `INTERRUPTED`.
- **Unknown stays unknown.** Turn numbers need a verified battle-menu reader and a battle seen from its beginning; otherwise `turn` is `null`. The battle type is `UNKNOWN` where the game has no verified wild/trainer flag.
- **`INTERRUPTED` also means "not observed".** For example, a wild battle that ends with a full party could be an escape or a catch sent to the PC.
- **Doubles** are recorded only where both battlers of a side can be read (Heart & Soul), without stat stages.
- **Champion** is the player's own choice in the dialog. No supported game has a verified Hall of Fame signal.

## Spoiler-safety contract

The event types have no field for moves, held items, abilities, IVs, EVs, natures, trainer IDs or personality values, so these cannot be exported. In addition:

- Only battlers on the field are recorded. A foe's unseen team members are ignored.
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

All text passes `ChronicleTextSanitizer`: control, bidi and zero-width characters are removed and line breaks become spaces. Markdown output also escapes `\ | * _ [ ] < > # ~ &` and backticks. The same report always produces the same bytes.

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

**Save dialog.** The app exports through Android's document picker. `ChronicleExportTransfer` lives on the retained session, so rotating the device while the picker is open does not lose the export. If the process dies, the user is asked to export again.

**Directory writer.** `ChronicleFileWriter.writeAtomically` replaces a file in a directory atomically. No screen uses it yet. It works relative to an open directory handle, never follows symlinks, refuses targets with other hard links, and syncs before renaming. The temp file stays open until after commit or cleanup, so its inode cannot be reused and a matching `fileKey()` proves the file is still ours. A file that someone else put in its place is neither committed nor deleted. Filesystems that cannot support these checks are refused.
