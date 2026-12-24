# Unbound host damage oracle

Compiles **external, read-only** CFRU `src/damage_calc.c` at
`b637a27898b14e25dd24d0f69a3e302f0069deb8`. No ROM, ARM compiler, emulator,
calculator library, or distributed engine source is needed.

```bash
# ROM-free: schema, numeric inputs, complete matrix, 16 monotone rolls,
# random-multiplier consistency, canonical serialization and harness hash.
python3 tools/unbound-damage-oracle/oracle.py
python3 -m unittest discover -s tools/unbound-damage-oracle -p 'test_*.py' -v

# Developer-only: GCC-compatible host C compiler + clean private source checkout.
python3 tools/unbound-damage-oracle/oracle.py --verify --source /private/path/cfru

# Recreate corpus after an intentional harness/matrix revision.
python3 tools/unbound-damage-oracle/oracle.py --regenerate --source /private/path/cfru
```

Set `TMPDIR` to an isolated existing scratch directory before tests/builds.
`CFRU_SOURCE_DIR` can replace `--source`; `CC` or `--cc` chooses the host compiler.
`--verify` reports **SKIP** and exits 0 if the source path is unspecified or absent,
after checking the committed corpus. An existing invalid/dirty/wrong-commit source
path, compile failure, missing results or damage mismatch fails; regeneration never
skips. Private-source verification is deliberately outside CI.

The Python runner supervises each process group: compile ≤120 s, each other command
≤15 s, total run ≤300 s, combined stdout/stderr ≤1 MiB per command, files ≤16 MiB
each, core dumps disabled, TERM then five-second grace then KILL. At least 20 GiB
free is required at launch; jobs stop below 10 GiB. Temporary binaries/manifests
are removed on success; failures retain bounded diagnostics under `TMPDIR` and
print their directory. There are no engine-native logs, daemons, or background jobs.
A normal verify takes about one second and uses less than 1 MiB of scratch artifacts.

`host.c` includes the private implementation in place. `unsupported.h` contains
fail-closed aliases for unreachable dependencies. `matrix.py` declares only
numeric inputs; `corpus.json` is generated, never hand-edited. The compiler/host
identity records the generating environment; verification permits another compiler
only if every roll and all pinned source/harness/configuration identities match.

## Extended oracle

`corpus.json` stays frozen at the 24 required operands. `extended_corpus.json` pins the optional
ones (terrain, Doubles, move rules, multi-strike hits, abilities, items) against the same CFRU
commit. `extended_host.c` compiles `damage_calc.c` together with the helper functions and tables that
those mechanics call, once with the public `OLD_ATE_BOOST`/`OLD_GEM_BOOST` defaults and once with both
enabled as in the Unbound ROM.

```bash
python3 tools/unbound-damage-oracle/extended_oracle.py                                       # ROM-free
python3 tools/unbound-damage-oracle/extended_oracle.py --verify --source /private/path/cfru
python3 tools/unbound-damage-oracle/extended_oracle.py --regenerate --source /private/path/cfru
```

It uses `oracle.py`'s runner limits and source checks. Changing any harness file, including
`matrix.py`, `oracle.py`, or `unsupported.h`, makes the corpus stale until it is regenerated.
`tools/calc-bundler/test_unbound_cfru.js` compares the calculator and shipped bundle with both
corpora; `test_extended_oracle.py` runs it during unittest discovery.

`extended_host.c` reproduces two attack-canceller steps that precede damage: Mold Breaker hides the
ignored abilities of every other battler, including the target's ally, and a thawing move cures its
user's Frostbite. The check also pins the CFRU tree and `damage_calc.c` hashes.

Parental Bond with a move that changes stats between strikes is refused, not modelled.

Three more rules are outside this oracle: Snow (not in CFRU), Dry Skin's Water immunity (decided outside
`damage_calc.c`), and the two-to-five-strike envelope (a presentation rule).

See [authority, stub inventory and future consumption](../../docs/UNBOUND_DAMAGE_ORACLE.md).
