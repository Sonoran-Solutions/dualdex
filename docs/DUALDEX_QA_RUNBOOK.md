# DualDex Device QA Checklist

A short pass for checking a build on real hardware. Each row is one action and what you should see.

This list does not replace a release gate. For Thor acceptance, the soak, `adb` capture and the full adaptive matrix, use [QA_SOAK_RUNBOOK.md](QA_SOAK_RUNBOOK.md).

## Before you start

1. Back up your saves by following [QA_SOAK_RUNBOOK.md §1](QA_SOAK_RUNBOOK.md#1-pre-install-save-safety--environment-prep). Do not uninstall to get past a signing mismatch; that deletes app-private saves.
2. Use ROMs you own and a save you can afford to lose.
3. Open **More → Diagnostics**, tap **Copy Sanitized Bug Report**, and keep the text with your results. It records the build and device.
4. Record each row as **PASS**, **FAIL**, **BLOCKED** or **NOT_RUN**. A row you skipped is NOT_RUN, not PASS.

**Stop and report at once** if you see save loss, a crash, input stuck after unplugging a controller, or a locked assist working in Hardcore.

## 1. Every device

| ID | Do this | Expect |
|---|---|---|
| ALL-1 | Open a verified GBA ROM | Game runs with sound; Party shows your real party |
| ALL-2 | Save in-game, close DualDex, reopen and Continue | The save is there |
| ALL-3 | Open an unverified ROM | Game runs; the companion claims no live data |
| ALL-4 | After ALL-3, reopen an exact supported FireRed or Emerald build and load an in-game save. In the Pokédex, try All, Caught, Seen, Unseen, then a type | Counts match the list. With Spoilers set to Hide, unseen species stay masked, never appear under a type, and a type that only unseen species have is not offered |
| ALL-5 | With the same game and save as ALL-4, open the Bag and search for an item in another pocket | Pocket counts update and the result points to the right pocket |
| ALL-6 | More → Diagnostics → Copy Sanitized Bug Report, paste into a note. Repeat with Settings → Copy Diagnostics | No file paths, `content://` links, usernames, tokens or email addresses in either |
| ALL-7 | Open a ROM from inside DualDex, not from an external frontend (there, the second Back sends DualDex to the background). With the game running and the companion on a second display or docked, expand More → Diagnostics, then press Back twice | The first Back closes Diagnostics; only the second asks about leaving the game |

## 2. Phone

| ID | Do this | Expect |
|---|---|---|
| PH-1 | Play in portrait | Game, battle strip and touch controls all fit; nothing is cut off |
| PH-2 | Rotate to landscape and back during a battle | Game continues without a restart |
| PH-3 | Open and close the companion sheet | Play pauses and resumes if Auto-Pause on Modal Overlay is on |
| PH-4 | Hold a direction, tap A, then connect a controller | Both touches register; touch controls hide when the controller is used |

## 3. Foldable

| ID | Do this | Expect |
|---|---|---|
| FO-1 | Start on the cover screen, then unfold | Same game continues; layout changes to a rail or stack |
| FO-2 | Half-fold like a book | Game and companion split at the crease; no control sits on it |
| FO-3 | Half-fold like a laptop | Game on the top half |
| FO-4 | Fold and unfold 10 times during play | No restart, no lost input, no audio dropout that stays |

## 4. Dual-screen handheld (AYN Thor, AYANEO Pocket DS)

| ID | Do this | Expect |
|---|---|---|
| DS-1 | Launch DualDex | Game on the main screen, companion on the second |
| DS-2 | Use the companion while holding a direction | The game keeps receiving the held input |
| DS-3 | Sleep and wake the device | Both screens return. If the companion does not, **Restore Companion** brings it back |
| DS-4 | Press L2 and R2 | They do what Settings → Controls says |

Thor results count toward acceptance only when recorded through [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md).

## 5. HDMI, USB-C and DeX

| ID | Do this | Expect |
|---|---|---|
| EX-1 | Connect a monitor with External Monitor Role set to Companion | Companion on the monitor, game on the device |
| EX-2 | Switch the role to Game | They swap, and the game keeps its progress |
| EX-3 | Unplug the monitor during play | Game continues on the device; no crash |
| EX-4 | On a Samsung device, resize the window in DeX | Layout adapts without a restart |

## 6. Game Boy and Game Boy Color clock saves

Use a game with a real-time clock, such as Gold, Silver or Crystal. Live companion data is not available for these games yet.

**Clock saves are not safe on this build.** The app adds the clock data to the end of the save file, but save import, backup and recovery still expect a file of exactly the cartridge RAM size. A clock save can be refused on import or replaced by an older backup when the game loads. Use a save you can lose, keep a copy outside DualDex, and run GB-5 with a game that has no clock.

| ID | Do this | Expect |
|---|---|---|
| GB-1 | Open a `.gb` and a `.gbc` ROM | Both run at the right shape; the companion claims no live data |
| GB-2 | Set the clock, save in-game, close DualDex, wait 10 minutes, reopen | Save loads and the clock has moved forward about 10 minutes |
| GB-3 | **BLOCKED, do not run:** pending RTC-aware battery save validation. Export the clock save, then import it again | Record BLOCKED. Once the fix lands: import succeeds; progress and clock are kept. On this build the import is refused because SRAM + RTC is larger than the expected SRAM size |
| GB-4 | Import a save of the wrong size | Refused with a message; the current save is unchanged |
| GB-5 | Switch from a GB game without a clock to a GBA game and back | Each game keeps its own save |

## 7. Nintendo DS

DS emulation is not in the app yet, so only DS-R1 can run. Mark the others NOT_RUN.

| ID | Do this | Expect |
|---|---|---|
| DS-R1 | With a GBA game running, open an `.nds` file | A message says DS is not supported yet; the GBA game is still running |
| DS-R2 | *Needs a DS core.* Both DS screens on a dual-screen handheld and on a phone | Both visible, correct order and shape |
| DS-R3 | *Needs a DS core.* Touch the four corners and the centre of the lower screen | Touches land where you tapped, in every layout |

## 8. RetroAchievements Hardcore

Use a GBA game that has an achievement set. Turning Hardcore on resets the game, so save in-game first.

| ID | Do this | Expect |
|---|---|---|
| RA-1 | Open More → Achievements signed in, Hardcore off | Banner says Softcore; the progress count matches the list |
| RA-2 | Try All, Locked, Unlocked and Missable | Each shows the right achievements, or a short note when there are none |
| RA-3 | Turn Hardcore on | Game resets; banner names the locked assists |
| RA-4 | Try a save-state load from the hotkey, the touch bar and the Saves screen | All refused with a message |
| RA-5 | Before RA-3, note which of rewind, cheats and touch battle moves work for this game. With Hardcore on, try those | All unavailable. Touch battle moves need a profile verified for them, so on a retail GBA game they are unavailable in both modes |
| RA-6 | Try fast-forward and Turbo A / Turbo B | Both still work; Hardcore does not lock them |
| RA-7 | Close and reopen the game with Hardcore on | It starts from the battery save, not an auto-resume state |
| RA-8 | Turn Hardcore off | The assists that worked before RA-3 work again. Touch battle moves stay unavailable where the profile does not allow them |
| RA-9 | RA-8 left Hardcore off, and leaderboards do not run in Softcore. Turn on airplane mode during play, then unlock an achievement you have not earned yet. To use a leaderboard score instead, turn Hardcore back on before airplane mode. Keep DualDex open and turn airplane mode off | Game continues. After the failed submission the screen says it is offline; after reconnecting, the submission is retried and the offline notice clears |
| RA-10 | Reconnect to the network and check that you are signed in. Open a ROM with no set, then a GB or GBC game, and wait for each lookup to finish | The screen says there is no set, and assists are not locked |
| RA-11 | Sign in and turn Hardcore on. Save in-game, leave with **Exit DualDex**, then use Android Settings → Apps → DualDex → **Force stop**; closing the app alone can keep the old sign-in alive. Turn on airplane mode, start DualDex and open the game | Sign-in fails, but the banner says **HARDCORE LOCKS ON** and Diagnostics lists the same locked assists. State loads are refused. After reconnecting, sign-in is retried by itself |

## Reporting

Open one GitHub issue per problem with the row ID, what you did, what you saw, and the sanitized bug report. Read the report before posting. Never attach ROMs, saves, save states or screenshots of game content.
