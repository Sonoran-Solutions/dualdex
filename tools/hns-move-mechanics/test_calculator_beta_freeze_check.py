#!/usr/bin/env python3
"""Negative mutation tests for the calculator-beta freeze record and evidence inventory."""
import hashlib
import json
import shutil
import tempfile
import unittest
from pathlib import Path

import check_calculator_beta_freeze as freeze

REPO = Path(__file__).resolve().parents[2]


class CalculatorBetaFreezeCheckTest(unittest.TestCase):
    def _copy_tree(self, root: Path) -> dict:
        doc = json.loads((REPO / freeze.SNAPSHOT).read_text(encoding="utf-8"))
        for entry in doc["evidenceInventory"]:
            target = root / entry["path"]
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(REPO / entry["path"], target)
        (root / freeze.SNAPSHOT).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(REPO / freeze.SNAPSHOT, root / freeze.SNAPSHOT)
        return doc

    def test_committed_inventory_is_intact_and_lifted_by_owner(self):
        self.assertEqual([], freeze.verify(REPO))
        doc = json.loads((REPO / freeze.SNAPSHOT).read_text(encoding="utf-8"))
        self.assertEqual(freeze.LIFTED_STATE, doc["state"])
        self.assertEqual("project-owner", doc["liftedBy"])
        self.assertEqual("2026-12-17", doc["liftedDate"])
        self.assertGreaterEqual(len(doc["admittedMoves"]), freeze.FROZEN_BASELINE_MOVE_COUNT)

    def test_corrupted_evidence_artifact_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self._copy_tree(root)
            self.assertEqual([], freeze.verify(root))
            # Corrupt the Rapid Spin lifecycle evidence by one observed HP value.
            victim = root / "tools/hns-damage-oracle/rapid-spin-evidence.json"
            text = victim.read_text(encoding="utf-8")
            self.assertIn('"targetHp": 188', text)
            victim.write_text(text.replace('"targetHp": 188', '"targetHp": 187', 1), encoding="utf-8")
            problems = freeze.verify(root)
            self.assertEqual(["sha256 mismatch: tools/hns-damage-oracle/rapid-spin-evidence.json"], problems)

    def test_missing_evidence_file_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            doc = json.loads((REPO / freeze.SNAPSHOT).read_text(encoding="utf-8"))
            (root / freeze.SNAPSHOT).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(REPO / freeze.SNAPSHOT, root / freeze.SNAPSHOT)
            problems = freeze.verify(root)
            self.assertTrue(any(p.startswith("missing: ") for p in problems))
            self.assertEqual(len(doc["evidenceInventory"]), len(problems))

    def test_lifted_state_allows_post_beta_evolving_artifacts_while_rejecting_missing_or_empty(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self._copy_tree(root)
            bundle = root / "app/src/main/assets/calc_bundle.js"
            bundle.write_bytes(bundle.read_bytes() + b"\n// post-beta move update\n")
            self.assertEqual([], freeze.verify(root))

            bundle.write_bytes(b"")
            self.assertEqual(["empty post-beta artifact: app/src/main/assets/calc_bundle.js"], freeze.verify(root))

            bundle.unlink()
            self.assertEqual(["missing: app/src/main/assets/calc_bundle.js"], freeze.verify(root))

    def test_lifted_state_keeps_corpus_json_hash_locked(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self._copy_tree(root)
            corpus = root / "tools/hns-damage-oracle/corpus.json"
            corpus.write_bytes(corpus.read_bytes() + b"\n")
            self.assertEqual(["sha256 mismatch: tools/hns-damage-oracle/corpus.json"], freeze.verify(root))

    def test_lifted_state_requires_owner_approval_metadata(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            doc = self._copy_tree(root)
            doc["liftedBy"] = "agent"
            doc["liftedDate"] = ""
            (root / freeze.SNAPSHOT).write_text(json.dumps(doc), encoding="utf-8")
            problems = freeze.verify(root)
            self.assertIn("lifted state requires liftedBy == 'project-owner'", problems)
            self.assertIn("lifted state requires a non-empty liftedDate", problems)

    def test_truncated_admitted_moves_baseline_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            doc = self._copy_tree(root)
            doc["admittedMoves"].pop("229")
            (root / freeze.SNAPSHOT).write_text(json.dumps(doc), encoding="utf-8")
            problems = freeze.verify(root)
            self.assertEqual(1, len(problems))
            self.assertIn("must preserve at least the 422 frozen baseline moves", problems[0])

    def test_frozen_state_still_rejects_evolving_artifact_drift(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            doc = self._copy_tree(root)
            doc["state"] = freeze.FROZEN_STATE
            for entry in doc["evidenceInventory"]:
                if entry["path"] in freeze.POST_BETA_EVOLVING_ARTIFACTS:
                    entry["sha256"] = hashlib.sha256((root / entry["path"]).read_bytes()).hexdigest()
            (root / freeze.SNAPSHOT).write_text(json.dumps(doc), encoding="utf-8")
            self.assertEqual([], freeze.verify(root))
            bundle = root / "app/src/main/assets/calc_bundle.js"
            bundle.write_bytes(bundle.read_bytes() + b"\n// unauthorized drift\n")
            self.assertEqual(["sha256 mismatch: app/src/main/assets/calc_bundle.js"], freeze.verify(root))


if __name__ == "__main__":
    unittest.main()
