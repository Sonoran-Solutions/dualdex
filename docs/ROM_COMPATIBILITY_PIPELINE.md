# ROM compatibility onboarding pipeline

> [ADDING_A_ROM.md](../ADDING_A_ROM.md) is the short walkthrough of the profile schema, the
> diagnostic tool and state-dump fixtures. This page covers the evidence behind the values.

How a new Gen III ROM hack gets from "a file someone asked about" to a reviewed memory config.
Everything here is host-only and ROM-free in CI; real ROMs, saves and RAM dumps stay private and
never enter the repository (AGENTS.md section 4). No step below is a support verdict.

```
rom_identify.py -> gamedata/gen3/<hack>.json (inherit a base) -> rom_observe.py captures
  -> generate_gamedata.py --write -> ROM-free fixture -> ./ci.sh fixture-test -> Tier B -> Tier A
```

## 1. Identify the ROM and pick a family base

```bash
python3 tools/rom-evidence/rom_identify.py /private/hack.gba          # or --json
```

Reads at most 64 MiB, then reports SHA-256, CRC32, header title/game code/maker/revision and the
header checksums, a **family**, and the closest base config in `gamedata/gen3/`.

| Family | Meaning (heuristic) | Base |
|---|---|---|
| `vanilla-retail` | retail code + title + 16 MiB (header-only; pin the SHA-256 to be sure) | `firered_rev0`, `leafgreen`, `emerald`, `ruby`, `sapphire` |
| `pokeemerald-expansion` | `RHHEXP`/`RHH_EXP` marker found | `emerald` |
| `cfru-inplace` | 32 MiB `BPRE` (Complete FireRed Upgrade layout) | `firered_rev0` (siblings: `radical_red`, `unbound`) |
| `firered-inplace` / `emerald-inplace` | retail game code, non-retail size or title | `firered_rev0` / `emerald` |
| `unknown` | no known Gen III game code | none |

Expansion builds relocate symbols per build, so treat their base as a starting point only.

Use the table extractor for the identified family with `--rom /private/hack.gba`.

| Family | Extractor |
|---|---|
| `firered-inplace` / `emerald-inplace` | [vanilla_inplace_extract.py](../tools/rom-evidence/vanilla_inplace_extract.py) |
| `cfru-inplace` | [cfru_extract.py](../tools/rom-evidence/cfru_extract.py) |
| `pokeemerald-expansion` | [expansion_extract.py](../tools/rom-evidence/expansion_extract.py) |

Same-size vanilla-layout hacks can keep their retail header. When the SHA-256 differs from the
pinned retail release, the vanilla in-place extractor can probe those games too. It locates the
vanilla-sized species, move, and item tables and the triple-format type chart, including relocated
tables with intact anchors. It prints addresses, counts, and hashes, and includes a
`runtime_config` spec only when all six probes pass. Use `--output /private/tables.json` for a
private report file. Ambiguous table matches require symbol or pointer evidence for the exact build.

Bind a reviewed `RuntimeRomTableConfig` to the report's exact `rom_sha256` in
`RomSessionManager.runtimeTableConfigs` at construction. The app validates that image with
`RuntimeRomTableReader` and uses the profile's static pack if hydration is unavailable.
The pinned Heart & Soul and Unbound packs retain precedence. Runtime table evidence covers
ROM data only. Live RAM layout verification follows steps 2–6.

## 2. Inherit a base config

Add `gamedata/gen3/<hack>.json` with `"base": "<base id>"` and put **only the fields the hack
changes**, under `signature`, `pointers`, `saveData`, `quirks` and `fields` (tagged addresses such as `{"ewram": "0x24284"}`; see the header comment in
`tools/gamedata/generate_gamedata.py` for the schema). `evidence` is mandatory and must say where each
value came from. Inspect the merged result with
`python3 tools/gamedata/generate_gamedata.py --resolve <hack>`.

## 3. Capture varied boots

```bash
python3 tools/rom-evidence/rom_observe.py --rom /private/hack.gba --core /private/core.so \
  --movie tools/rom-evidence/rowe-starter.movie --boots 3 --boot-jitter 7 \
  --probe party_count=0x02024029:1 --output /private/stability.json
```

Replays the movie (same bounded grammar as `rowe_observe.py`: `run`, `mash`, `save`, `restore`,
`observe <label>`) in 2-3 fresh boots; boot *n* idles `n x --boot-jitter` frames first because the core
is deterministic. At each `observe`, EWRAM and IWRAM are compared across boots and the report lists
drifting address ranges (counts exact, ranges capped), per-boot SHA-256 and a `stable`/`drifting`
verdict per `--probe`. The JSON report contains only hashes, counts, address ranges and probe verdicts;
RAM contents are never written to it. A movie `save` command writes a temporary in-session emulator state
(inside a private temporary directory that is deleted when the run ends); that state is not part of the
report and is never kept. A movie may contain at most 32 `observe` commands, because each one buffers a
full EWRAM+IWRAM dump per boot until the comparison runs. Run it from outside any Git checkout for private
outputs.

- A candidate address that is **stable** across boots *and* movie labels is worth evidence; one that
  **drifts** is a pointer, timer or allocator slot and must be resolved through a pointer (for example a
  save block pointer), not hard-coded.
- Stability is necessary, not sufficient: confirm meaning with a known value (species, HP, party count).

## 4. Regenerate the native header

```bash
python3 tools/gamedata/generate_gamedata.py --write   # then --check must pass
```

Never hand-edit `native/src/gamedata_configs_gen.h`, `pokemon_layouts_gen.h` or
`pokemon_text_tables_gen.h`; `./ci.sh test` checks them byte-for-byte.

## 5. Add a ROM-free fixture and run the focused gate

Check the captured RAM against the profile with `tools/gamedata/profile_doctor.py`, then add a JSON
state dump under `gamedata/fixtures/` (synthetic, no ROM or save bytes) that pins the exact decoded
output; see [ADDING_A_ROM.md](../ADDING_A_ROM.md). Then:

```bash
./ci.sh fixture-test        # focused; ./ci.sh all once per review candidate
```

## 6. Tier B (`ESTIMATED`) versus Tier A (`VERIFIED`)

- **Tier B - `ESTIMATED`**: offsets inherited from a base or taken from documentation or a community
  disassembly, supported by ROM-free fixtures and stable-across-boots captures. Keep the unverified
  storage mode (e.g. `PKMN_STORAGE_CFRU_UNVERIFIED`) so the UI never presents guessed ability/shininess
  data as fact. This is where a new hack lands.
- **Tier A - `VERIFIED`**: promoted only with exact-ROM evidence: the pinned SHA-256 of the release,
  symbol/runtime observations that match the config, and review evidence recorded under
  `tools/rom-evidence/evidence/`. Fields like `battleStateReadVerified` stay owner-gated; promotion
  is a human decision, never a consequence of green CI.

Do not promote on header-only classification, a single boot, or a drifting address.
