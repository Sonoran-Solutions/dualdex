#!/usr/bin/env python3
"""Verify the calculator-beta freeze record and evidence inventory (calculator_beta_freeze.json).

When the freeze is active (state != "lifted-by-owner"), every SHA-256 in evidenceInventory must
match its committed file exactly.

When the freeze has been explicitly lifted by the project owner (state == "lifted-by-owner"),
owner-lift metadata is required, the 422-move pre-beta baseline snapshot must stay intact, every
immutable historical slice evidence artifact must still match its recorded SHA-256 exactly, and
post-beta evolving calculator artifacts (calc_bundle.js, corpus.json, census.json.gz) must exist
and remain non-empty while being validated by their own CI suites as post-beta mechanics land.

Pass --root to check a copied tree (used by test_calculator_beta_freeze_check.py for negative
mutation tests).
"""
import argparse
import hashlib
import json
import sys
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parents[2]
SNAPSHOT = "tools/hns-move-mechanics/calculator_beta_freeze.json"
FROZEN_BASELINE_MOVE_COUNT = 422
LIFTED_STATE = "lifted-by-owner"
FROZEN_STATE = "effective-on-reviewed-PR-merge"
# Active post-beta calculator artifacts that legitimately evolve once the freeze is lifted.
# Historical pre-beta slice *-evidence.json files and pinned Hns205MoveEffects.kt stay hash-locked.
POST_BETA_EVOLVING_ARTIFACTS = frozenset({
    "app/src/main/assets/calc_bundle.js",
    "tools/hns-damage-oracle/corpus.json",
    "tools/hns-calc-census/census.json.gz",
})


def verify(root):
    """Return a list of problems; an empty list means the record and inventory are intact."""
    root = Path(root)
    problems = []
    snapshot_path = root / SNAPSHOT
    if not snapshot_path.is_file():
        return [f"missing: {SNAPSHOT}"]
    doc = json.loads(snapshot_path.read_text(encoding="utf-8"))

    admitted = doc.get("admittedMoves") or {}
    if not admitted:
        problems.append("admittedMoves is empty")
    elif len(admitted) < FROZEN_BASELINE_MOVE_COUNT:
        problems.append(
            f"admittedMoves has {len(admitted)} entries; must preserve at least the {FROZEN_BASELINE_MOVE_COUNT} frozen baseline moves"
        )

    state = doc.get("state")
    if state == LIFTED_STATE:
        if doc.get("liftedBy") != "project-owner":
            problems.append("lifted state requires liftedBy == 'project-owner'")
        lifted_date = doc.get("liftedDate")
        if not isinstance(lifted_date, str) or not lifted_date.strip():
            problems.append("lifted state requires a non-empty liftedDate")
    elif state != FROZEN_STATE:
        problems.append(f"unexpected freeze state: {state!r}")

    inventory = doc.get("evidenceInventory") or []
    if not inventory:
        problems.append("evidenceInventory is empty")
    for entry in inventory:
        rel_path = entry["path"]
        path = root / rel_path
        if not path.is_file():
            problems.append(f"missing: {rel_path}")
            continue
        raw = path.read_bytes()
        if state == LIFTED_STATE and rel_path in POST_BETA_EVOLVING_ARTIFACTS:
            if not raw:
                problems.append(f"empty post-beta artifact: {rel_path}")
            continue
        digest = hashlib.sha256(raw).hexdigest()
        if digest != entry["sha256"]:
            problems.append(f"sha256 mismatch: {rel_path}")
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    args = parser.parse_args()
    problems = verify(args.root)
    if problems:
        for problem in problems:
            print("FREEZE CHECK FAILED:", problem, file=sys.stderr)
        return 1
    doc = json.loads((args.root / SNAPSHOT).read_text(encoding="utf-8"))
    inventory = doc["evidenceInventory"]
    admitted_count = len(doc["admittedMoves"])
    if doc.get("state") == LIFTED_STATE:
        locked = sum(1 for e in inventory if e["path"] not in POST_BETA_EVOLVING_ARTIFACTS)
        evolving = len(inventory) - locked
        print(
            f"calculator beta freeze ({LIFTED_STATE} on {doc['liftedDate']}): "
            f"{locked} immutable evidence hashes verified, {evolving} post-beta artifacts present; "
            f"{admitted_count}-move baseline snapshot intact"
        )
    else:
        print(
            f"calculator beta freeze: {len(inventory)} frozen evidence hashes verified; "
            f"{admitted_count}-move admitted-move snapshot present"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
