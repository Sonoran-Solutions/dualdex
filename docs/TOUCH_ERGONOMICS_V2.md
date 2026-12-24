# Touch Ergonomics v2

Layout presets, fine offsets, D-pad calibration and haptic strength for the on-screen controls on
phones and foldables. Everything is in **Settings → Adaptive Display & Touch** and applies
immediately, without a restart.

| Piece | File |
|---|---|
| Config model and clamping | `emulator/TouchErgonomicsConfig.kt` |
| Geometry | `emulator/TouchControlsLayoutEngine.kt` |
| Touch → D-pad direction | `emulator/TouchDpadInputResolver.kt` |
| Glance HUD band | `DisplayLayoutPolicy.tabletopHudRect`, shared with the geometry engine |
| Persistence | `SettingsManager.touchErgonomics` |

## Presets

| Preset | Layout |
|---|---|
| `STANDARD` | D-pad left, A/B right, shoulders above. The default. |
| `COMPACT` | Standard at 0.88x size and spacing, pulled down and up to 12 dp inward. |
| `LEFT_HANDED` | Standard reflected inside the safe area: D-pad right, A/B left with B down-right of A. |
| `ONE_HANDED_RIGHT` | Every gameplay control on the right side. |
| `ONE_HANDED_LEFT` | The reflection of `ONE_HANDED_RIGHT`. |

- **One-handed shape.** Portrait decks and corner-anchored layouts use one bottom-corner cluster with
  the utility pills on top. Pillarbox gutters and tabletop columns stack the gameplay controls in a
  single column, and the utility pills stay in their usual two columns.
- **Fallback.** A one-handed preset that does not fit becomes `COMPACT`, then `STANDARD`.
  `TouchControlsGeometry.effectivePreset` reports what was used. "Does not fit" means the cluster would
  be drawn smaller than Compact at 80% scale, leave the safe area, overlap another control, or cover
  video that the standard layout keeps clear.
- **Short or narrow columns.** Every preset is checked before it is used, `STANDARD` and `LEFT_HANDED`
  included. Where a column is under 96 dp wide, or too narrow to share its shoulder row and too short
  for an 80 dp D-pad, the rows are paired up above the clusters: pills, then shoulder and
  SELECT/START, then the D-pad or A/B. They stack one to a row instead where that gives larger
  targets. A 320 x 188 dp tabletop deck keeps an 88 dp D-pad this way.
- **Shoulders.** Mirrored presets swap L and R along with everything else.
  `swapShouldersWithMirror = false` ("Keep Sides") leaves L on the left and R on the right.
- **Utility-only (Hybrid) mode** ignores the preset and always reports `STANDARD`.

## Geometry guarantees

`TouchErgonomicsLayoutTest` checks these for every preset, scale and extreme offset on phone, small
phone and foldable windows, with asymmetric cutout insets:

- Every drawn rect and hit rect is inside `touchSafeInsets`.
- No two hit rects overlap, counting the D-pad's bounding square.
- Pillarbox, portrait-deck and tabletop controls never cover the video. Corner-anchored controls may
  float over it, as they always have.
- Tabletop controls never enter the glance HUD's band. Each column is 30% of the deck, up to 180 dp.
- Hit targets are at least 48 dp, including A/B when they are drawn smaller. Two exceptions, where
  48 dp targets do not physically fit:
  - With the Rewind pill showing, a portrait deck with under 302 dp of safe width cannot hold six in
    its top row, so L and R narrow.
  - A tabletop deck with under 320 dp of safe width has columns too narrow for two side by side. If it
    is also under about 290 dp tall, they shrink to the largest size that fits.

Overlap is checked separately for container sizes no real window asks for, at several densities.

**Fine offsets** (`dpadOffset*`, `faceOffset*`, ±24 dp) are in screen space for every preset: +x is
right and +y is down. A cluster moves sideways, then vertically, and stops at the first thing in its
way: the safe edge, the video, another control, the centre line, or the tabletop HUD band. It stops
1.25 dp short of the video, the HUD and the safe edge, because outlines are painted up to 1 dp outside
a control.

`STANDARD` with no offsets draws what the engine drew before presets existed, except where that broke
a rule above: L/R move slightly on decks under 324 dp wide, and columns too short to stack every row
without overlap put the shoulders beside the utility pills or pair their rows up. Portrait decks too
narrow for 48 dp A/B targets close up their margins, and tabletop columns are as wide as the HUD leaves
them.

## D-pad calibration

- **Dead zone** (`dpadDeadzoneFraction`): 0.10–0.38 of the pad radius, default 0.20.
- **Diagonals** (`diagonalBiasDegrees`): the width of each diagonal sector, 22.5–60°, default 45°. Each
  cardinal gets the remaining `90° − bias`.

| Setting | Diagonal | Cardinal | Use |
|---|---|---|---|
| Cardinal | 22.5° | 67.5° | Menus and grid movement |
| Balanced | 45° | 45° | Default |
| Wide | 60° | 30° | Frequent diagonals |

`resolve` returns 0 inside the dead zone and beyond 1.25x the radius. `steer` has no outer bound; the
pointer tracker uses it so a thumb that went down on the pad keeps steering after drifting off it.

**Several fingers.** One pointer owns the pad at a time. The newest one on it steers, and lifting it
hands the pad back to the one before, so opposite directions are never pressed together.

**Beside the video.** A touch that starts in the slop ring but over the video is not a D-pad touch. A
drag that started on the pad may continue there. Where the controls float over the video, the whole
ring counts.

## Haptics

Off, Subtle (`CLOCK_TICK`), Normal (`VIRTUAL_KEY`, default) and Strong (`LONG_PRESS`). These are system
feedback effects, so they need no permission and follow the device's touch-feedback setting.

## Persistence

Values are clamped on write and again on read. Unknown preset or haptic names, wrongly typed entries
and non-finite numbers read as defaults; out-of-range numbers clamp to the nearest limit. The older
scale, opacity and touch-mode settings follow the same rules.

- **Reset Touch Layout to Defaults** clears the preset, calibration, offsets, haptics, shoulder choice
  and control scale. It leaves the touch mode and opacity alone.
- **Reset Adaptive Defaults** clears those too, along with the other adaptive settings.
