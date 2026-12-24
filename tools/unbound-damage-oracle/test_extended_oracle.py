"""ROM-free checks of extended_corpus.json, plus the calculator suite that consumes it."""
import copy
import json
from pathlib import Path
import subprocess
import unittest

import extended_oracle

ROOT = Path(__file__).resolve().parent


class ExtendedOracleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.document = json.loads(extended_oracle.CORPUS.read_bytes())

    def test_committed_corpus_matches_matrix_and_harness(self):
        self.assertEqual(extended_oracle.check(self.document), len(self.document["cases"]))
        self.assertEqual(extended_oracle.encoded(self.document), extended_oracle.CORPUS.read_bytes())

    def test_tampering_is_rejected(self):
        def edited(change):
            document = copy.deepcopy(self.document)
            change(document)
            return document

        for name, change in {
            "missing case": lambda d: d["cases"].pop(),
            "reordered cases": lambda d: d["cases"].reverse(),
            "short vector": lambda d: d["cases"][0]["rolls"].pop(),
            "unsorted vector": lambda d: d["cases"][0].update(rolls=[2] + [1] * 15),
            "other source": lambda d: d["provenance"].update(cfru_commit="0" * 40),
            "other tree": lambda d: d["provenance"].update(cfru_tree="bogus"),
            "other tree hash": lambda d: d["provenance"].update(cfru_tree="0" * 40),
            "other damage source": lambda d: d["provenance"].update(damage_source_sha256="bogus"),
            "other damage source hash": lambda d: d["provenance"].update(damage_source_sha256="0" * 64),
            "stale harness": lambda d: d["provenance"].update(harness_sha256="0" * 64),
        }.items():
            with self.subTest(name), self.assertRaises(ValueError):
                extended_oracle.check(edited(change))

    def test_calculator_reproduces_every_corpus(self):
        # ci.sh discovers this directory's Python tests, so this keeps the Node suite in CI.
        run = subprocess.run(["node", str(ROOT.parent / "calc-bundler" / "test_unbound_cfru.js")],
                             capture_output=True, text=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr)[-4000:])
        self.assertIn(f"{len(self.document['cases'])} extended source-backed cases", run.stdout)


if __name__ == "__main__":
    unittest.main()
