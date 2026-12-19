# DualDex Next-Wave ROM Hack Compatibility Candidates

*Baseline audited against `origin/main @ dc686fb` (16 verified GBA ROMs excluded; `ghost_grey` stubbed/excluded). Onboarding follows [ROM_COMPATIBILITY_PIPELINE.md](ROM_COMPATIBILITY_PIPELINE.md) and fits within Gate `G0` of [LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md) (see also [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md) for historical platform notes).*

## 1. Top Recommended Next Wave (Best ROI: High Popularity × Low/Medium Difficulty)

1. **Pokémon Run & Bun** *(GBA — `pokeemerald-expansion`, Diff: 2–3, Pop: S, Calc: High (Essential))*
   The #1 calculation-intensive GBA Nuzlocke phenomenon in 2024–2026; practically every player relies on an external calc (`dekzeh/calc`) and mGBA Lua party exporter. Runs on `pokeemerald-expansion` with EVs removed (`hasEvs=false` already exists in DualDex) — single highest-impact GBA addition.
2. **Pokémon Inflamed Red** *(GBA — `CFRU + DPE`, Diff: 2, Pop: A, Calc: High)*
   Widely played Radical-Red-adjacent Kanto difficulty hack (Gen 8/Hisui, level scaling, no-grinding mode). Built on FireRed Rev 0 `CFRU + DPE` — directly reuses DualDex's shared verified CFRU FireRed battle/UI globals, `cfru_extract.py`, and `CFRU_TIER_B`.
3. **Pokémon Inclement Emerald** *(GBA — `pokeemerald-expansion`, Diff: 2–3, Pop: S/A, Calc: High)*
   Definitive Drayano-style Hoenn difficulty/Nuzlocke overhaul with community source mirrors (`ydarissep/inclementpatch`). Reuses `expansion_extract.py` + `EXPANSION_TIER_B` (verify exact pre-modern expansion `BoxPokemon` bitfield layout).
4. **Pokémon FireRed: Rocket Edition (colonelsalt)** *(GBA — Binary FireRed in-place, Diff: 1–2, Pop: S, Calc: Med)*
   All-time S-tier story hack with public GitHub scripts and `offsets.txt` (`colonelsalt/Rocket-Edition`). Retains vanilla Gen 3 FireRed layout (`PKMN_STORAGE_VANILLA_GEN3` + `VANILLA_GEN3`) — very low-risk onboarding win via `vanilla_inplace_extract.py`. *(Target colonelsalt's original, not Dragonsden's separate hack.)*
5. **Pokémon FireRed Omega (Drayano original)** *(GBA — Binary FireRed in-place, Diff: 1, Pop: A, Calc: High)*
   Iconic classic Drayano Kanto Nuzlocke hack keeping vanilla Gen 3 mechanics (no Phys/Spec split). Effectively a FireRed counterpart to `emerald_kaizo` — near drop-in effort with high Nuzlocke calc value.
6. **Pokémon The Last Fire Red** *(GBA — `CFRU + DPE`, Diff: 2, Pop: A, Calc: Med–High)*
   Widely played `CFRU + DPE` Kanto overhaul (Gen 1–8, Megas/Z-Moves/Dynamax). Drops cleanly into the shared CFRU FireRed Rev 0 pipeline.
7. **Pokémon Scorched Silver** & **Pokémon Dreamstone Mysteries** *(GBA — `pokeemerald-expansion`, Diff: 2–3, Pop: A, Calc: Med–High)*
   Two of the highest-rated modern `pokeemerald-expansion` story hacks (Johto sequel & 2025 mystery breakout). Direct Expansion Trio pipeline reuse (`expansion_extract.py` + `EXPANSION_TIER_B`).
8. *(Stretch R&D Pick)* **Pokémon Emerald Rogue 2.0 / EX** *(GBA — `pokeemerald-expansion`, Diff: 3–4, Pop: S, Calc: High)*
   Full public source (`Pokabbie/pokeemerald-rogue`) and massive roguelike popularity. Harder due to procedural run/hub state transitions and configurable gen/gimmick rulesets, but huge showcase value for a dual-screen handheld.

---

## 2. Full Ranked Matrix (22 Candidates, Ordered by DualDex ROI)

*Difficulty scale: **1** = Drop-in / vanilla layout, **2** = Existing extractor + minor offset/pack work, **3** = Existing engine family with custom data/struct/mode caveats, **4** = Custom GBA engine/mechanics or full Fakemon pack, **5** = New platform / emulator core (GBC/NDS).*

| # | Name | Platform | Base Engine / Decomp | Public Source / Symbols? | Pop Tier | Calc Value | Diff (1–5) | Key Technical Notes / Risks |
|---:|---|---|---|---|---|---|:---:|---|
| 1 | **Pokémon Run & Bun** (dekzeh) | GBA | `pokeemerald-expansion` (Gen 8, v1.07) | Private source; **public** `dekzeh/calc` & mGBA Lua RAM export scripts | **S** | **High** (Essential) | **2–3** | Zero EVs (`hasEvs=false`), Gen 8 mechanics, Megas, ~500 custom fights + Doubles + custom field effects. Party/battle reads reuse expansion stack; full Nuzlocke payoff benefits from Doubles/item/ability expansion. |
| 2 | **Pokémon Inflamed Red** | GBA | `CFRU + DPE` (FireRed Rev 0) | Private | **A** | **High** | **2** | Gen 8 + Hisui, level scaling, minimal-grinding mode. Direct reuse of DualDex's shared CFRU FireRed battle/UI globals + `cfru_extract.py` + `CFRU_TIER_B`. |
| 3 | **Pokémon Inclement Emerald** | GBA | `pokeemerald-expansion` (earlier DizzyEgg/RHH era) | **Community mirrors** (`ydarissep/inclementpatch`, `kleeenexfeu/inclementemerald`) | **S / A** | **High** | **2–3** | Drayano-style Hoenn difficulty hack (Gen 1–8, Megas). Verify pre-modern expansion `BoxPokemon` layout & `gBattleMons` offsets; fits `EXPANSION_TIER_B`. |
| 4 | **Pokémon FireRed: Rocket Edition** (colonelsalt) | GBA | Binary FireRed (in-place + XSE/ASM) | **Yes** (`colonelsalt/Rocket-Edition`, incl. `offsets.txt`) | **S** | **Med** | **1–2** | Vanilla Gen 3 battle/storage mechanics + custom Pokémon-stealing story scripts. Ideal `vanilla_inplace_extract.py` + `VANILLA_GEN3` target. |
| 5 | **Pokémon FireRed Omega** (Drayano 2009) | GBA | Binary FireRed (in-place) | Private (decomp fan remakes exist) | **A** | **High** | **1** | Classic Drayano Nuzlocke; original release has no Phys/Spec split → drop-in `PKMN_STORAGE_VANILLA_GEN3` + `VANILLA_GEN3`. *(DX/Plus fan forks differ.)* |
| 6 | **Pokémon The Last Fire Red** | GBA | `CFRU + DPE` (FireRed Rev 0) | Private | **A** | **Med–High** | **2** | Popular Kanto overhaul (Gen 1–8, Megas/Z-Moves/Dynamax). Reuses shared CFRU FireRed Rev 0 globals + `cfru_extract.py` + `CFRU_TIER_B`. |
| 7 | **Pokémon Scorched Silver** (Sloo) | GBA | `pokeemerald-expansion` | Private (community web-dex repos) | **A** | **Med–High** | **2–3** | Acclaimed Johto sequel on modern `pokeemerald-expansion`. Direct Expansion Trio pipeline reuse. |
| 8 | **Pokémon Dreamstone Mysteries** | GBA | `pokeemerald-expansion` | Mostly private releases | **A** | **Med** | **2–3** | Major 2025 original-story hit on modern `pokeemerald-expansion`. Direct Expansion Trio pipeline reuse. |
| 9 | **Pokémon Ultra Violet** | GBA | Binary FireRed (in-place) | Private | **A** | **Low–Med** | **1** | Classic Gen 1–3 catch-'em-all FireRed QoL hack; vanilla Gen 3 mechanics. Trivial drop-in for `VANILLA_GEN3`. |
| 10 | **Pokémon Modern Emerald** (resetes12) | GBA | `pokeemerald` decomp | **Yes** (`resetes12/pokeemerald`) | **A** | **Med** | **2** | Clean Emerald QoL decomp (sibling to `emerald_legacy`). Public source gives exact symbol map; watch configurable Phys/Spec & modern toggle flags. |
| 11 | **Pokémon Emerald Rogue (2.0 / EX)** | GBA | `pokeemerald-expansion` (heavily customized) | **Yes** (`Pokabbie/pokeemerald-rogue`) | **S** | **High** | **3–4** | Public source simplifies RAM symbols, but procedural run/hub state transitions, dynamic trainers, frequent party resets, and configurable rulesets need custom lifecycle guards. |
| 12 | **Pokémon Recharged Emerald** (Jaizu) | GBA | `pokeemerald` custom fork *(verify struct layout)* | Private release | **A** | **Med** | **2–3** | Beloved polished Hoenn QoL + Rebalanced mode. Needs 2-boot verification of party struct size & battle mechanics before choosing `VANILLA_GEN3` vs `EXPANSION_TIER_B`. |
| 13 | **Pokémon Dreams** (MonopolyRubix) | GBA | `CFRU + DPE` (FireRed Rev 0) | Private | **B+** | **Med** | **2–3** | Well-liked original-region (Solda) CFRU story hack. Reuses CFRU stack; custom regional forms/Fakemon require `cfru_extract.py` table hydration. |
| 14 | **Pokémon Super Mariomon** | GBA | `pokeemerald-expansion` | Private | **S** | **Med–High** | **3–4** | Massive 2025–2026 breakout with built-in Nuzlocke + EV toggle. Likely standard expansion RAM layout, but 151/152 custom Mario "Captures" + custom moves/abilities require a bespoke data pack. |
| 15 | **Pokémon Gaia (v3.2)** | GBA | Binary FireRed (pre-CFRU custom ASM) | Private | **S / A** | **Med** | **3–4** | Beloved classic (Orbtus region, Gen 1–6, Fairy, Phys/Spec split, Megas) built before CFRU. `cfru_extract.py` won't apply cleanly; needs custom binary audit & non-vanilla calc ruleset. |
| 16 | **Pokémon Elite Redux (v2.5)** | GBA | `pokeemerald` / Inclement Emerald custom fork | **Yes** (`Elite-Redux/eliteredux`) | **S** | **Very High** | **4** | Public source makes Level 2 party/battle reading feasible, **but** 1 switchable + up to 3 simultaneous innate abilities (500+ custom abilities) breaks `@smogon/calc` and `EXPANSION_TIER_B`. |
| 17 | **Pokémon Quetzal** | GBA | `pokeemerald-expansion` (heavily customized, Gen 9) | Private | **A** | **Med** | **3–4** | Huge QoL/co-op/multiplayer Gen 9 fork. Closed-source heavy fork carries R.O.W.E.-like EWRAM/struct drift risk. |
| 18 | **Pokémon Clover** | GBA | Binary FireRed (non-CFRU custom ASM, Gen 7/8 mechanics) | Partial legacy repo (`DEEEEELEEEETE/Pokemon-Clover`) | **A** | **High** | **4** | Difficult Nuzlocke with 386 original Fakemon, Fairy type, and custom FireRed ASM hooks. High calc value, but needs custom binary verification + full Fakemon data pack. |
| 19 | **Pokémon Renegade Platinum** (Drayano) | **NDS** | Gen 4 Platinum binary | Docs/tables on GitHub | **S** | **Very High** | **5** | #1 Nuzlocke hack across all platforms. Blocked on NDS libretro core (melonDS DS / DeSmuME), NDS memory transport, and Gen 4 struct/calc integration. |
| 20 | **Pokémon Blaze Black 2 / Volt White 2 Redux** | **NDS** | Gen 5 BW2 binary | Docs/issue tracking on GitHub | **S** | **Very High** | **5** | Definitive Gen 5 difficulty overhaul. Same NDS core/transport blocker as Renegade Platinum + Gen 5 memory/battle parser. |
| 21 | **Pokémon Polished Crystal** (Rangi42) | **GBC** | `pokecrystal` disassembly | **Yes** (`Rangi42/polishedcrystal`) | **S** | **High** | **5** | Gold-standard GBC hack (Phys/Spec split, Fairy, built-in Nuzlocke, full public source/symbols). mGBA already emulates GB/GBC, but requires a new Gen 2 banked-RAM reader & GBC calc pipeline. |
| 22 | **Pokémon Prism** | **GBC** | `pokecrystal` custom ASM | Community archival repos | **A** | **Med** | **5** | Beloved original-region (Naljo) GBC hack with custom types (Gas/Sound). Needs Gen 2 RAM reader + custom type/data pack. |

*(Notable GBA honorable mentions: **Pokémon Pisces** [2025 `pokeemerald` sequel, 250+ Fakemon, Diff 3–4], **Pokémon Emerald Crest** [open-world Gen 9 expansion, Diff 3], **FireRed & LeafGreen+ (`FRLG+`)** [public `Deokishisu/FRLG-Plus` decomp, Diff 2], **Pokémon Blazed Glazed** [pre-decomp binary Emerald, Diff 3–4], **Pokémon Sors / Sors 2** [FireRed/CFRU, Diff 3], and **Pokémon Crystal Clear** [GBC, Diff 5].)*

---

## 3. Grouped by DualDex Engine Reuse

- **Drop-in / Easy (Vanilla / In-Place Emerald or FireRed):** FireRed Omega (Diff 1), FireRed: Rocket Edition (Diff 1–2, public `offsets.txt`), Ultra Violet (Diff 1), Modern Emerald (Diff 2, public source), FRLG+ (Diff 2, public source).
- **Medium — `pokeemerald-expansion` Reuse:** **Run & Bun** (#1 GBA target, Diff 2–3), Inclement Emerald (Diff 2–3), Scorched Silver (Diff 2–3), Dreamstone Mysteries (Diff 2–3), Recharged Emerald (Diff 2–3, verify struct layout), Emerald Crest (Diff 3).
- **Medium — `CFRU + DPE` Reuse:** **Inflamed Red** (Diff 2), The Last Fire Red (Diff 2), Dreams (Diff 2–3).
- **Hard / Custom GBA Mechanics:** Emerald Rogue 2.0 / EX (Diff 3–4, public source), Elite Redux v2.5 (Diff 4, public source — great candidate for Level 2/3 live inspection before custom 4-ability calc), Super Mariomon (Diff 3–4), Pisces (Diff 3–4), Gaia v3.2 (Diff 3–4), Quetzal (Diff 3–4), Clover (Diff 4).
- **Future Platforms (GBC / NDS per [LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md) & [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md)):** Renegade Platinum & Blaze Black 2 / Volt White 2 Redux (NDS — needs melonDS DS / DeSmuME core + Gen 4/5 reader); Polished Crystal & Prism (GBC — mGBA supports GB/GBC, needs Gen 2 banked-RAM reader & calc).

---

## 4. Strategic Recommendations

1. **Quickest 3-hack sprint (lowest risk, immediate wins):** **Inflamed Red** (CFRU) + **FireRed Omega** (vanilla FireRed) + **FireRed: Rocket Edition** (vanilla FireRed, public offsets).
2. **Highest-impact flagship GBA addition:** **Pokémon Run & Bun** (`pokeemerald-expansion`) — pairing Run & Bun onboarding with verified trainer-battle/item/ability Expansion calc unlocks the single most calc-hungry community in Pokémon ROM hacking.
3. **Level-2-first option for hard S-tier hacks:** Both **Elite Redux** and **Emerald Rogue 2.0** have public GitHub source, enabling trustworthy live party/battle inspection well before building custom multi-ability or dynamic-roguelike calculators.
