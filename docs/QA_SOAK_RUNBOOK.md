# DualDex QA & Soak Runbook

This is the operator procedure for hardware QA. It covers save-safe installs, the AYN Thor pre-beta soak, and the adaptive single-screen hardware acceptance matrix. It turns the requirements in [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) (§4 preflight, §5 matrix, §6 soak recipe) and §6.2 of [SINGLE_SCREEN_ADAPTIVE_PLAN.md](SINGLE_SCREEN_ADAPTIVE_PLAN.md#62-mandatory-device-interruption--performance-acceptance-matrix) into checklists you can run.

This runbook does **not** change any gate. The Thor disposition stays whatever [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) records (currently **HOLD**) until a maintainer updates that document with evidence from a run.

**Ground rules**

- Use only ROMs and saves you legally own, and identify ROMs by SHA-256, never by filename. **Never commit or upload** ROMs, `.sav`/`.srm`/save-state files, RAM dumps, or screenshots of game content.
- Every `adb` command names its target with `-s <serial>`. Confirm the serial belongs to the intended device before you run anything else.
- Every log capture has a wall-clock limit **and** a size limit. Never start an unbounded `logcat` or `tee`.
- Use read-only inspection commands only. Do not run `batterystats --reset`, `pm clear`, `adb uninstall`, or anything that wipes app data.
- Run failure-injection tests (kills, unplugs, ROM switches) on test saves or safe checkpoints, never on your only copy of a save.

---

## 1. Pre-install save safety & environment prep

### 1.1 Back up before any debug/beta install

Follow these steps strictly in order. They condense [THOR_HARDWARE_ACCEPTANCE.md §4](THOR_HARDWARE_ACCEPTANCE.md#4-protecting-existing-data-applies-before-any-install-on-the-thor) and the [ROM session preflight](ROM_SESSION_HARDWARE_ACCEPTANCE.md#thor-preflight-and-save-protection). [ANDROID_BACKUP_POLICY.md](ANDROID_BACKUP_POLICY.md) explains which app-private directories hold saves.

1. **Pick the target explicitly.** Run `adb devices -l`, confirm the manufacturer and model, and use `-s <serial>` from then on.
2. **Check the installed signer.** Mismatched signers force an uninstall, which deletes all app-private data.
   ```bash
   adb -s <serial> shell dumpsys package com.dualdex | grep -E "versionName|versionCode"
   adb -s <serial> shell pm path com.dualdex            # -> package:/data/app/.../base.apk
   adb -s <serial> pull <remote-base.apk> installed-base.apk
   apksigner verify --print-certs installed-base.apk
   apksigner verify --print-certs <candidate.apk>
   ```
   If the certificate SHA-256 values differ, **stop**. Do not uninstall. Ask the owner how to proceed.
3. **Flush live state.** Pause emulation normally, or exit DualDex normally, so battery saves and auto-resume files are written.
4. **Export in-app.** Run **More → Saves → Export / Backup All Saves**. This only covers canonical `saves_v2/` `.sav`/`.state` files, so also complete step 5.
5. **Pull private and external saves off-device and hash every file.** This step needs a debuggable installed build (see the note below). `run-as` starts in the app's data directory, so every path is relative to it. The scripts are fed to the device shell on stdin, and `shell -T` disables the pty, so quoting survives and the tar stream stays binary-safe. Device stderr is discarded so it cannot corrupt the stream, and only paths that exist are archived.
   ```bash
   mkdir -p backup/private && cd backup
   # Paths to protect: legacy and canonical save trees plus the legacy save catalog.
   printf '%s\n' 'SAVE_PATHS=""' \
     'for x in files/saves_v2 files/saves files/saves_fallback files/save_staging shared_prefs/dualdex_legacy_catalog.xml; do' \
     '  [ -e "$x" ] && SAVE_PATHS="$SAVE_PATHS $x"' \
     'done' > save-paths.sh
   # Device-side per-file manifest, reused after install and on failure (section 4.2).
   { cat save-paths.sh; echo '[ -n "$SAVE_PATHS" ] && find $SAVE_PATHS -type f -exec sha256sum {} + 2>/dev/null'; } > device-manifest.sh

   # 5a. Stream only the existing paths and extract them locally into private/.
   { cat save-paths.sh; echo '[ -n "$SAVE_PATHS" ] && tar -cf - $SAVE_PATHS 2>/dev/null'; } \
     | adb -s <serial> shell -T run-as com.dualdex sh -s | tar -xf - -C private

   # 5b. Host manifest of the extracted copy, with the leading ./ removed so paths match the device.
   (cd private && find . -type f -exec sha256sum {} + | sed 's|  \./|  |') | LC_ALL=C sort > manifest.sha256

   # 5c. Device manifest of the live files, sorted on the host with the same collation.
   adb -s <serial> shell -T run-as com.dualdex sh -s < device-manifest.sh | LC_ALL=C sort > device-manifest.sha256

   # 5d. Both manifests list "<sha256>  files/..." or "<sha256>  shared_prefs/..." and must be identical.
   diff -u manifest.sha256 device-manifest.sha256 && wc -l manifest.sha256
   ```
   Any `diff` output means the copy is incomplete or the files changed while you copied them: flush state again (step 3) and repeat step 5. If the line count is 0 but you expect private saves, **stop**. When none of the paths exist, the host `tar` prints `This does not look like a tar archive`; that is expected only in this empty case. Also pull any SAF save mirror, share folder, and ROM-adjacent `.sav` files with `adb -s <serial> pull`, then hash them per file with `sha256sum`. If scoped storage prevents a complete backup, **stop** and ask the owner.

   > **Release-signed and RC builds:** `run-as com.dualdex` only works when the *installed* build is debuggable. On a non-debuggable release or RC build, steps 5a–5d cannot read `files/saves/`, `files/saves_fallback/`, `files/save_staging/` or `shared_prefs/dualdex_legacy_catalog.xml`, and the in-app export from step 4 covers only `saves_v2/`. If private legacy saves may exist outside that `saves_v2/` ZIP export (for example from an older install that used the legacy save paths), **stop** and ask the owner before installing anything.
6. **Install in place only:** `adb -s <serial> install -r <candidate.apk>`. Never uninstall and never clear data. Before you launch a game, re-run the per-file device check and compare it against the pre-install manifest:
   ```bash
   adb -s <serial> shell -T run-as com.dualdex sh -s < device-manifest.sh | LC_ALL=C sort > post-install-manifest.sha256
   diff -u manifest.sha256 post-install-manifest.sha256 && echo "save manifest unchanged"
   ```
   Any difference is a **BLOCKER** (see §4.1): do not launch a game, and restore from `backup/private` with the owner.
7. **Record the build** in the run log: APK SHA-256 (`sha256sum <candidate.apk>`), source commit, `versionName`/`versionCode`, and signer digest.

### 1.2 ADB preflight & bounded inspection commands

Record these once at the start of every session:

```bash
adb devices -l
adb -s <serial> shell getprop ro.build.fingerprint
adb -s <serial> shell getprop ro.build.version.sdk
adb -s <serial> shell dumpsys display | grep -E "mDisplayId|DisplayDeviceInfo" | head -n 40
adb -s <serial> shell wm size; adb -s <serial> shell wm density
adb -s <serial> shell settings get system font_scale     # record it, so you can restore it later
adb -s <serial> shell df -h /data | tail -n 1
```

The sampler below is read-only. Run it every 5 minutes during a soak and every time you hit a failure.

```bash
S=<serial>; OUT=samples; mkdir -p "$OUT"
sample() {  # one bounded snapshot; each command times out after 20 s
  ts=$(date -u +%Y%m%dT%H%M%SZ)
  timeout 20 adb -s $S shell dumpsys meminfo com.dualdex        > "$OUT/$ts-meminfo.txt"
  timeout 20 adb -s $S shell dumpsys battery                    > "$OUT/$ts-battery.txt"
  timeout 20 adb -s $S shell dumpsys thermalservice | head -n 60 > "$OUT/$ts-thermal.txt"
  timeout 20 adb -s $S shell dumpsys gfxinfo com.dualdex | head -n 80 > "$OUT/$ts-gfxinfo.txt"
}
for i in $(seq 1 13); do sample; sleep 300; done   # finite: 13 samples over about 65 min
```

`gfxinfo` measures companion/UI (HWUI) jank only. GBA frame pacing comes from DualDex's opt-in diagnostics, `debug.dualdex.ffdiag`, which is described in [ROM_SESSION_HARDWARE_ACCEPTANCE.md](ROM_SESSION_HARDWARE_ACCEPTANCE.md#owner-rc-repetition-and-remaining-soak-procedure). `FastForwardDiagnostics` reads the property **once per process start**, and only in a debuggable build, so turn it on before the process starts:

1. Flush any active save (pause or exit normally, as in §1.1 step 3).
2. `adb -s <serial> shell setprop debug.dualdex.ffdiag 1`
3. Launch a fresh `com.dualdex` process. If DualDex is still running, exit it normally first; do not force-stop it with an unsaved session.
4. Confirm that `DualDexFFDiag` summary lines (about one per second, with `speed=` and `effFPS=`) appear in the log capture below.

When you finish, run `adb -s <serial> shell setprop debug.dualdex.ffdiag 0` and restart the process again.

> **Release-signed RC builds** (`isDebuggable = false`): `FastForwardDiagnostics` is inert, so no `DualDexFFDiag` lines appear whatever the property says. Missing FFDiag output on such a build is expected and does **not** block RC sign-off. Record frame pacing, audio smoothness and black-screen checks as operator observations instead: watch for visible stutter or judder during overworld scrolling and battle animations, note any audio crackle, dropout or lingering silence, and note every black or frozen frame on either display, each with a UTC timestamp. Mark the frame-pacing exit criterion in §2 as `observed (no FFDiag, release build)`, and if a numeric pacing check is required, repeat it on a debuggable build with the same source commit.

**Bounded log capture.** Use one of the following, never both at once.

```bash
# Device-side: 65-minute cap, 4 x 2 MiB rotating files (8 MiB maximum)
timeout 3900 adb -s <serial> logcat -b crash,main,system -v threadtime \
  -f /sdcard/Download/dualdex-soak.log -r 2048 -n 4 \
  AndroidRuntime:E ActivityManager:W DEBUG:F libc:F DualDex:I DualDexEmu:I DualDexFFDiag:I \
  DualDex_Companion:W DualDex_MoveSelect:I DualDex_JNI:W DualDexAudio:W \
  RomSessionManager:I SaveStateManager:W AtomicSaveFile:W LibretroCoordinator:W '*:S'

# Host-side: 65-minute cap and 16 MiB size cap
timeout 3900 adb -s <serial> logcat -b crash,main,system -v threadtime \
  AndroidRuntime:E ActivityManager:W DEBUG:F libc:F DualDex:I DualDexEmu:I DualDexFFDiag:I \
  DualDex_Companion:W DualDex_MoveSelect:I DualDex_JNI:W DualDexAudio:W \
  RomSessionManager:I SaveStateManager:W AtomicSaveFile:W LibretroCoordinator:W '*:S' \
  | head -c 16777216 > soak.log
```

Watch for these signals: `FATAL EXCEPTION` (crash), `ANR in com.dualdex` (ActivityManager), `Fatal signal` / `DEBUG` tombstones (native crash), and `DualDexEmu` **`GL surface DESTROYED`** (a surface tear; it must not appear during in-place transitions). Before you leave a session, check that no `adb logcat` process you started is still running.

---

## 2. AYN Thor pre-beta soak (gate `F1`)

**Setup:** complete §1 first. Use a verified ROM (H&S 2.0.5 is the primary ROM; vanilla FireRed and Emerald are the baselines) and a test save or safe checkpoint. On a debuggable build, flush any active save, run `adb -s <serial> shell setprop debug.dualdex.ffdiag 1`, and only then launch a fresh `com.dualdex` process (§1.2); the property is read once per process start. On a release-signed RC build, skip this and use the observation fallback in §1.2. Charge the device, set screen timeout as needed, and start the bounded log capture and the 5-minute sampler. Write down the exact wall-clock start time.

**The run must be ≥ 60 minutes of continuous real play.** Mixed or interrupted sessions do not count; the earlier ~37-minute mixed session is why `F1` is still open. Spread these actions across the run:

| # | Check | How | Pass criteria |
|---|---|---|---|
| T1 | Dual-display presentation | Game on Display 0, companion on Display 1, throughout the run | No black, frozen, duplicate or misplaced window. The viewport aspect matches the selected scaling mode (note `O1`) |
| T2 | Audio continuity | Listen during overworld, battle, fast-forward and tab switches | No dropouts, crackle or lingering silence after resume (a listener observation) |
| T3 | Physical controls | D-Pad, stick, A/B, L1/R1, Start/Select; X/Y turbo | Every input registers once. Turbo works. No stuck or repeated keys |
| T4 | L2/R2 shortcuts | Quick Save / Load (default); also cycle Speed Down/Up and Hold Slow/Fast | The action happens once per press. Quick Load refuses stale-ROM saves. No input leaks into the game |
| T5 | Fast-forward and rewind chords | `Select + R1` toggle; `Select + L1` rewind if enabled | Real speed changes (check `speed=` in FFDiag on debuggable builds; observe visibly on release builds). State feedback is shown |
| T6 | Companion tabs | Party, Battle, Map, Calc and PC Box during play; repeated battle entry and exit | Data stays fresh and correct. Battle data clears after battle. No stalls |
| T7 | Sleep / wake / lock screen | At least 3× power-button sleep, lock-screen unlock and resume; lid/fold where the hardware allows | Both displays recover. Restore Companion works if needed. The game resumes paused or live as designed |
| T8 | Save round-trip | Battery save in-game, save-state slot create and load, quick save and load | Loading restores the expected scene. The save SHA-256 changes only when it should |
| T9 | Process death | Once near the end: `adb -s <serial> shell am kill com.dualdex` while in the background, then relaunch and Continue | Auto-resume restores the session. No lost progress since the last save |

**Exit criteria. Every item must hold for the run to PASS:**

- 0 crashes, 0 ANRs, 0 native tombstones for `com.dualdex`
- 0 `GL surface DESTROYED` lines outside an intentional app exit or process kill
- No upward PSS trend across the 5-minute `meminfo` samples. Record the first, last and peak TOTAL PSS. No numeric threshold is documented, so report the trend, not a verdict
- Frame pacing near the GBA's 59.73 fps at 1× (from FFDiag on debuggable builds, or recorded operator observations on release-signed RC builds per §1.2), with no sustained audio underruns
- Thermal status recorded at every sample; any throttling noted with its timestamp
- Every T1–T9 row PASS

### 2.1 Soak recording template

Copy this template into the tracking issue ([#168](https://github.com/Sonoran-Solutions/dualdex/issues/168)) or the PR. Do not commit it with game content.

```markdown
| Field | Value |
|---|---|
| Date / operator | |
| Device / fingerprint / SDK | |
| APK SHA-256 / source commit / signer | |
| ROM profile + SHA-256 (no file) | |
| Start / end (UTC) / total minutes | |
| Pre/post save-manifest match | yes / no (explain) |

| # | Result (PASS/PARTIAL/FAIL/BLOCKED/NOT_RUN) | Notes / timestamps |
|---|---|---|
| T1 Dual-display | | |
| T2 Audio | | |
| T3 Controls | | |
| T4 L2/R2 | | |
| T5 FF / rewind | | |
| T6 Companion tabs | | |
| T7 Sleep / wake | | |
| T8 Save round-trip | | |
| T9 Process death | | |
| Crashes / ANRs / tombstones | | |
| PSS first / peak / last | | |
| Thermal max status | | |
| Disposition | PASS / FAIL / BLOCKED |
```

The result vocabulary matches [THOR_HARDWARE_ACCEPTANCE.md §5](THOR_HARDWARE_ACCEPTANCE.md#5-test-matrix): `PASS`, `PARTIAL`, `FAIL`, `BLOCKED`, `NOT_RUN`, `N/A`.

### 2.2 Remaining Thor §5 / §8 checks outside the soak

`F1` alone does not lift **HOLD**. [THOR_HARDWARE_ACCEPTANCE.md §8](THOR_HARDWARE_ACCEPTANCE.md#8-remaining-owner--hardware-actions-under-hold) also requires every unverified §5 row and subcheck. Run these on the same candidate build, outside the continuous soak window (they interrupt play), and record them with the §2.1 vocabulary:

| §5 row | Check | Pass criteria |
|---|---|---|
| `B2` | Bottom-screen touch isolation | Tapping, dragging and multi-touching anywhere on the bottom (companion) display never injects game input |
| `A4` / `E3` | Full device **reboot** + Continue | Beyond the T9 `am kill`: save, reboot the Thor (`adb -s <serial> reboot` or the power menu), relaunch DualDex and choose Continue. The session resumes with no lost progress and both displays come back correctly. Also repeat background/resume and suspend/wake several times |
| `D2` | Trainer and Doubles battles | Enter at least one trainer Singles battle and one Doubles battle. Switch-ins, HP and stat stages track correctly, battle data clears after battle, and no false Magic Room appears on a fresh battle |
| `D3` | Live Calculator supported vs refused | Supported Singles shapes for the profile use the live participants and field. Unsupported or ambiguous shapes (for example Doubles outside the H&S admitted subset, unmodelled field effects) show a refusal rather than a number |
| `E5` | Save/load during fast-forward; failed-ROM recovery | Quick Save and Quick Load while fast-forward is active restore the expected scene. Opening a ROM whose storage permission was revoked, or that was moved, shows a recoverable error and returns to the frontend without a crash |
| `G1` | Cheat gating (#17) | No built-in cheat is offered as trusted for H&S 2.0.5. Do not apply unsafe cheats to real saves |
| Baselines | Vanilla FireRed and Emerald sanity runs | A short session on each covering T1, T3, T6 and a save round-trip, compared with the H&S run, as planned in §8 item 3 |

---

## 3. Adaptive hardware acceptance matrix

This matrix comes from [SINGLE_SCREEN_ADAPTIVE_PLAN.md §6.2](SINGLE_SCREEN_ADAPTIVE_PLAN.md#62-mandatory-device-interruption--performance-acceptance-matrix). The plan's device and API matrix runs from an **API 28 legacy baseline** (the app's `minSdk 28`) through API 35 (enforced edge-to-edge) and API 36/37 (§3.7). On at least one API 28 device or emulator image, repeat a P1/P2 and T-1 subset plus L-1. Run each row with a verified ROM, live audio and an active battle where the row calls for one. Unless a row says otherwise, these pass criteria apply to every row:

- **G-a.** The game keeps running with no reset back to the title or a save. Audio continues, and SRAM and progress are intact.
- **G-b.** No `GL surface DESTROYED` line appears for in-place transitions (rotation, fold, resize, density change). There is exactly one emulation loop; to check, the game speed must not double after the transition.
- **G-c.** No clipped or overlapping controls, and no dialogs cut off.
- **G-d.** No crashes or ANRs, and no stuck held buttons.

Record `adb -s <serial> shell dumpsys window displays | head -n 60` before and after each layout transition.

### 3.1 Phone (20:9; `360 dp` and `412 dp` widths where available)

| ID | Scenario | Pass criteria |
|---|---|---|
| P1 | Portrait touch play | The game is aspect-fitted at the top and the touch deck sits below it without covering game pixels. Battle glance strip shows during battle. Touch targets ≥ 48 dp |
| P2 | Landscape touch play | Game-dominant fullscreen. Touch controls sit in the pillarbox gutters outside the 3:2 video. The companion opens as an opaque side sheet |
| P3 | Landscape + controller | Connect a USB-C or Bluetooth pad: touch controls auto-hide in **Auto** mode. The L3/R3 Companion Toggle opens and closes the sheet |
| P4 | Compact companion / short pane | With a `340 dp`-tall pane (landscape rail or split window), check Battle, Calc, PC Box, Map, Docs, Party and Settings. All are readable and scroll; nothing is clipped |
| P5 | Rotation stress | 20× rapid portrait↔landscape rotations during a battle with audio playing. G-a and G-b hold |
| P6 | Auto-pause | A full modal sheet covering more than half of the video pauses play; closing it resumes. With the setting **Off**, play continues |

### 3.2 Tablet (11"; also 8.8" or 14.6" if available)

| ID | Scenario | Pass criteria |
|---|---|---|
| T-1 | Landscape | Persistent docked companion rail ≥ `320 dp` beside the aspect-fitted game. The rail collapse toggle works |
| T-2 | Portrait | The game sits on top and the docked companion is below it, with no wasted overlap |
| T-3 | Split-screen and freeform resize | Drag the split divider and resize the freeform window through several sizes. The layout re-resolves without a restart (G-a, G-b) |
| T-4 | Touch controls | dp-bounded, corner-anchored controls that do not scale with screen width |
| T-5 | External display | Attach and detach HDMI/USB-C/DeX 10× with each **External Monitor Role** (Companion / Game). The role is honored, landscape stays pinned while the external companion is active (except on `sw >= 600dp` displays, where Android 16+ ignores the lock, as in X-2), and no orphaned WebView or duplicate presentation remains |

### 3.3 Foldable (Galaxy Z Fold 7 / Fold 8 class)

| ID | Posture | Pass criteria |
|---|---|---|
| F-1 | Cover screen | Phone solver is used. On short wide covers the HUD collapses to a 1-row strip or pill |
| F-2 | Unfolded inner (`FLAT`) | `320–360 dp` right rail in landscape, or a top/bottom stack when height > width. The presets **Docked Split / 50/50 Crease / Fullscreen** each apply |
| F-3 | Tabletop (horizontal `HALF_OPENED`) | The game takes the top half and controls or companion the bottom half. **Clamshell Tabletop** preset works. FLAT → HALF_OPENED → FLAT shows 0 black frames |
| F-4 | Book (vertical `HALF_OPENED`) | Game left, companion right, with nothing drawn under the hinge or crease |
| F-5 | Fold/unfold continuity | Cover → Inner → Cover 5× during a battle, across DPI buckets. **Zero emulation reset**, `GLSurfaceView` continuity (G-b), and no stale layout sizes after the density switch |
| F-6 | Multi-window on the fold | Split-screen with another app. The no-hinge fallback layout is used (the system omits `FoldingFeature` there) |

### 3.4 Input & hot-plug

| ID | Scenario | Pass criteria |
|---|---|---|
| I-1 | USB-C controller hot-plug | Plug in during play: input works within a second and touch controls hide (**Auto**) |
| I-2 | Unplug while holding | Hold `Right + A + R2`, then unplug the USB-C pad (repeat with Bluetooth by powering off the pad). Every held input releases immediately with no runaway movement, touch controls reappear, and nothing crashes, including mid-battle |
| I-3 | Bluetooth reconnect | Reconnect the pad and confirm the mapping is unchanged |
| I-4 | Keyboard play | With a USB or Bluetooth keyboard, arrows plus `Z X C V A S Enter Space` play the game |
| I-5 | Text focus isolation | Type `Z X C V A S Enter Space` into a Calc, Cheats or RetroAchievements text field: **0 game inputs**, and the IME never moves the game surface. Dismissing the field returns ownership to the game |
| I-6 | Back precedence | Back closes, in order: an open dialog, a Docs page, an open companion sheet, a companion sub-screen. Only then does it show the exit confirmation, or return to the frontend when DualDex was launched from ES-DE or Daijisho |
| I-7 | Touch pass-through | Multi-touch, for example holding the D-Pad while tapping A, registers per pointer, and pressed visuals track each finger |

### 3.5 Accessibility & font scale

| ID | Scenario | Pass criteria |
|---|---|---|
| A-1 | `1.3×` font scale | `adb -s <serial> shell settings put system font_scale 1.3`, then afterwards restore the value recorded in §1.2. Every companion tab stays usable in `320 dp` rails and `340 dp` short panes, with no clipped or truncated labels hiding meaning |
| A-2 | Touch targets | Every interactive control is ≥ `48 dp` (check with the Accessibility Scanner or layout bounds) |
| A-3 | TalkBack | Turn TalkBack on in Settings. Focus moves through companion tabs in a logical order. The Battle Glance HUD matchup row reads as a single node and announces both sides. The `TouchOverlayView` utility bar exposes virtual nodes announced as **Open Companion**, **Toggle Fast Forward**, **Rewind** and **Save and Load Menu**, and each activates its action. No unlabeled buttons |
| A-4 | Navigation modes | Repeat a P1/T-1 subset in gesture navigation and 3-button navigation. Insets are respected and the gesture area does not collide with the rail or drawer |

### 3.6 RetroAchievements Hardcore

| ID | Scenario | Pass criteria |
|---|---|---|
| R-1 | Save-state lockout | With Hardcore active, Quick Load (L2/R2, `F8` / `Ctrl+L`, the touch utility bar's **Save** pill and the **Save / Load** menu), slot loads and auto-resume state loads are all refused with a clear message |
| R-2 | Rewind and cheats | Rewind is disabled and its history cleared: the touch utility bar's **Rwd** pill is hidden and TalkBack no longer exposes the **Rewind** node. Cheats are disabled. Interactive battle controls are read-only |
| R-3 | Indicators | The Hardcore state is clearly shown in **More → Achievements**. Switching to Softcore unlocks the features again |

See [RETROACHIEVEMENTS.md](RETROACHIEVEMENTS.md) for the enforced policy.

### 3.7 Android 16 / 17 (API 36 / 37) large-screen compatibility

DualDex targets SDK 36, so Android 16/17 ignore its orientation and resizability restrictions on large screens (`sw >= 600dp`) by default. Before testing, confirm that no compat override is hiding that:

1. On an API 36/37 device or image, check whether the compat change is available: `adb -s <serial> shell dumpsys platform_compat | grep -i resizable`.
2. If `UNIVERSAL_RESIZABLE_BY_DEFAULT` is listed, enable it for the debuggable build with `adb -s <serial> shell am compat enable UNIVERSAL_RESIZABLE_BY_DEFAULT com.dualdex`, and reset it afterwards with `adb -s <serial> shell am compat reset UNIVERSAL_RESIZABLE_BY_DEFAULT com.dualdex`.

| ID | Scenario | Pass criteria |
|---|---|---|
| X-1 | Freeform and multi-window resize | Resize through portrait, landscape and near-square aspect ratios. No restart, clipping or letterbox breakage (G-a to G-c) |
| X-2 | Orientation unlock | With no external companion, the app follows device rotation in single-window mode. With an external companion `Presentation`, landscape stays pinned, except on `sw >= 600dp` displays, where Android 16+ ignores the lock |
| X-3 | Dialogs and sheets | AlertDialogs, choice pickers and modal sheets stay fully on-screen and dismissable at every size |
| X-4 | `Presentation` attach | An external display attached while in freeform or split mode attaches the companion `Presentation` once, with no duplicates |
| X-5 | Predictive Back | The back gesture follows the I-6 order. With a modal sheet open, a slow edge swipe drags the sheet and fades the scrim. Cancelling the swipe settles the sheet back, and the game stays paused (or running) throughout |
| X-6 | Edge-to-edge (API 35+) | Content respects system bar and cutout insets. Touch controls stay out of the gesture zones |

### 3.8 Lifecycle & performance gates (from §6.2)

Run each of these once per device class. The performance budgets in the second table are measured targets from the plan; report the values you measured next to each budget.

| ID | Gate | Pass criteria |
|---|---|---|
| L-1 | Background kill and process death | `adb -s <serial> shell am kill com.dualdex` while backgrounded, then relaunch and Continue. The session auto-resumes |
| L-2 | Frontend round-trip | Launch from ES-DE or Daijisho, then press Back. DualDex moves to the background (`moveTaskToBack`) and relaunching resumes the game |
| L-3 | Companion churn | 25 companion open/close/rebuild cycles. Java and native heap in `meminfo` are stable before and after |

| Budget | Target |
|---|---|
| GBA frame pacing | 59.73 fps during panel toggles, with no audio underruns |
| Surface continuity | 0 `surfaceDestroyed` callbacks across in-place mode switches |
| Sheet open/close | < 16 ms main-thread frame time |
| Loops and pollers | Exactly 1 emulation loop and 1 RAM poller (10 Hz) after any recreation sequence |

### 3.9 AYN Thor zero-regression check

The adaptive MVP gate includes a Thor parity check. Repeat T1, T3, T4, T6 and T7 from §2 on the same candidate build. Any change from pre-adaptive Thor behavior is a **blocker**.

---

## 4. Triage & evidence recording

### 4.1 Severity definitions

| Result | Definition |
|---|---|
| **PASS** | Every pass criterion in the row was observed on the recorded build and device |
| **PARTIAL** | Some criteria were observed and others not yet. The row stays open |
| **FAIL** | A criterion was violated but the session is recoverable, with no data loss: for example clipping, a wrong layout, a slow transition or a single dropped frame burst |
| **BLOCKER** | Any of these: save or progress loss or corruption, a crash, ANR or native tombstone, an emulation reset across rotation, fold or resize, a stuck or runaway input after unplugging, game input leaking from text fields, a Hardcore lockout bypass, or a Thor regression. Stop the row, preserve the evidence, and do not continue on that save |
| **BLOCKED** | The row could not run, for example because hardware is unavailable or a prerequisite failed. Record why |
| **NOT_RUN** | The row was not attempted |

### 4.2 Artifacts to capture on failure

Capture these right after the failure, before you retry anything:

1. **Repro steps:** exact actions, timestamps (UTC), posture, orientation, input device, settings that differ from defaults, and whether it happens again.
2. **Bounded logcat** for the last few minutes:
   `timeout 30 adb -s <serial> logcat -d -v threadtime -t 5000 | head -c 4194304 > fail-logcat.txt`
3. **Window and display state:**
   `timeout 20 adb -s <serial> shell dumpsys window displays | head -n 200 > fail-window.txt`
   `timeout 20 adb -s <serial> shell dumpsys display | head -n 200 > fail-display.txt`
4. **Memory:** `timeout 20 adb -s <serial> shell dumpsys meminfo com.dualdex > fail-meminfo.txt`
5. **Crash and ANR records:** `timeout 20 adb -s <serial> shell dumpsys dropbox --print data_app_crash | head -c 1048576 > fail-dropbox-crash.txt` (and the same for `data_app_anr` and `data_app_native_crash`).
6. **Diagnostics:** **More → Settings → About & Diagnostics → Copy Diagnostics**. The block is sanitized: version, core provenance, display, ROM SHA-256 and capability flags.
7. **Save integrity**, if saves are involved: from the `backup/` directory, re-run the §1.1 per-file device check and compare it against the pre-install manifest (debuggable builds only; on release builds, use the in-app export instead):
   `adb -s <serial> shell -T run-as com.dualdex sh -s < device-manifest.sh | LC_ALL=C sort > fail-manifest.sha256 && diff -u manifest.sha256 fail-manifest.sha256`
   Differences that you did not cause by saving in-game are evidence of save corruption: treat them as a **BLOCKER**.

Before attaching logs, check them for personal data such as account names or file paths, and redact it.

### 4.3 Where to record sign-off

- **AYN Thor results:** comment on [#168](https://github.com/Sonoran-Solutions/dualdex/issues/168) using the §2.1 template. A maintainer then updates [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) §5, §8 and the disposition in a docs PR.
- **Adaptive matrix results:** post a table using the §3 row IDs on the adaptive tracking issue or PR, with the device, fingerprint, APK SHA-256 and source commit for each device.
- **Defects:** open one GitHub issue per defect, with severity, row ID, build, device, repro steps and the sanitized artifacts from §4.2.
- **Never attach or commit** ROMs, saves, save states, RAM dumps or game-content screenshots. Keep screenshots and recordings in local storage only, and describe them in text. Report ROMs by SHA-256 and profile ID only.
