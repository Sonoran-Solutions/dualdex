# Touch Ergonomics v2

Layout presets, fine offsets, D-pad calibration and haptic strength for the on-screen controls on
phones and foldables. Everything is in **Settings → Adaptive Display & Touch** and applies
immediately, without a restart.

| Piece | File |
|---|---|
| Config model and clamping | `emulator/TouchErgonomicsConfig.kt` |
| Geometry | `emulator/TouchControlsLayoutEngine.kt` |
| Touch → D-pad direction | `emulator/TouchDpadInputResolver.kt` |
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
- Hit targets are at least 48 dp, including A/B when they are drawn smaller. One exception: with the
  Rewind pill showing, a portrait deck with under 302 dp of safe width cannot hold six 48 dp targets
  in its top row, so L and R narrow.

**Fine offsets** (`dpadOffset*`, `faceOffset*`, ±24 dp) are in screen space for every preset: +x is
right and +y is down. A cluster moves sideways, then vertically, and stops at the first thing in its
way: the safe edge, the video, another control, the centre line, or the tabletop HUD band.

`STANDARD` with no offsets draws what the engine drew before presets existed, except where that broke
a rule above: L/R move slightly on decks under 324 dp wide, and columns too short to stack every row
without overlap put the shoulders beside the utility pills.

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

## Haptics

Off, Subtle (`CLOCK_TICK`), Normal (`VIRTUAL_KEY`, default) and Strong (`LONG_PRESS`). These are system
feedback effects, so they need no permission and follow the device's touch-feedback setting.

## Persistence

Values are clamped on write and again on read. Unknown preset or haptic names, wrongly typed entries
and non-finite numbers read as defaults; out-of-range numbers clamp to the nearest limit.

- **Reset Touch Layout to Defaults** clears the preset, calibration, offsets, haptics, shoulder choice
  and control scale. It leaves the touch mode and opacity alone.
- **Reset Adaptive Defaults** clears those too, along with the other adaptive settings.
