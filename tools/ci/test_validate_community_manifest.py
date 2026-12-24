#!/usr/bin/env python3
import contextlib
import copy
import io
import json
import re
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate_community_manifest as vcm

ROOT = Path(__file__).resolve().parents[2]
VECTORS = json.loads((ROOT / "app/src/test/resources/community/manifest_vectors.json").read_text(encoding="utf-8"))
KOTLIN = (ROOT / "app/src/main/java/com/dualdex/community/CommunityManifestValidator.kt").read_text(encoding="utf-8")


def case_bytes(case):
    if "raw" in case:
        return case["raw"].encode("utf-8")
    doc = copy.deepcopy(VECTORS["base"])
    for edit in case["set"]:
        *parents, leaf = edit[0].split(".")
        node = doc
        for key in parents:
            node = node[key]
        if len(edit) == 1:
            del node[leaf]
        else:
            node[leaf] = edit[1]
    return json.dumps(doc).encode("utf-8")


class ValidateCommunityManifestTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.builtins = vcm.load_builtins(vcm.DEFAULT_PROFILES_DIR)

    def codes(self, raw, builtins=None):
        _, errors = vcm.validate(raw, self.builtins if builtins is None else builtins)
        return sorted({e.code for e in errors})

    def run_cli(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            status = vcm.main([str(a) for a in args])
        return status, out.getvalue()

    def write(self, data):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / "manifest.json"
        path.write_bytes(data)
        return path

    def test_shared_vectors(self):
        self.assertGreater(len(VECTORS["cases"]), 100)
        for case in VECTORS["cases"]:
            with self.subTest(case["name"]):
                self.assertEqual(self.codes(case_bytes(case)), case["codes"])

    def test_every_builtin_id_name_and_hash_is_refused(self):
        self.assertEqual(len(self.builtins), len(list(vcm.DEFAULT_PROFILES_DIR.glob("*.json"))))
        for builtin in self.builtins:
            edits = [("manifestId", builtin.id, "BUILTIN_ID_COLLISION"),
                     ("displayName", builtin.name, "BUILTIN_NAME_COLLISION")]
            edits += [("detection.sha256", [h], "BUILTIN_SHA256_COLLISION") for h in builtin.sha256]
            for path, value, code in edits:
                with self.subTest(builtin=builtin.id, path=path):
                    self.assertEqual(self.codes(case_bytes({"set": [[path, value]]})), [code])

    def test_size_limit_is_exact(self):
        base = case_bytes({"set": []})
        self.assertEqual(self.codes(base.ljust(vcm.MAX_BYTES)), [])
        self.assertEqual(self.codes(base.ljust(vcm.MAX_BYTES + 1)), ["OVERSIZED"])

    def test_invalid_utf8_is_rejected(self):
        self.assertEqual(self.codes(case_bytes({"set": []}) + b"\xff"), ["INVALID_ENCODING"])

    def test_missing_builtin_catalog_fails_closed(self):
        self.assertEqual(self.codes(case_bytes({"set": []}), builtins=[]), ["BUILTIN_CATALOG_UNAVAILABLE"])
        with tempfile.TemporaryDirectory() as empty:
            status, _ = self.run_cli("--profiles-dir", empty, self.write(case_bytes({"set": []})))
        self.assertEqual(status, 2)

    def test_digest_ignores_formatting(self):
        document, _ = vcm.validate(json.dumps(VECTORS["base"], indent=4).encode(), self.builtins)
        self.assertEqual(vcm.canonical_digest(document), VECTORS["baseDigest"])

    def test_cli_reports_status_and_codes(self):
        good = self.write(case_bytes({"set": []}))
        status, output = self.run_cli(good)
        self.assertEqual(status, 0)
        self.assertIn(VECTORS["baseDigest"], output)
        bad = self.write(case_bytes({"set": [["isVerified", True]]}))
        status, output = self.run_cli(good, bad)
        self.assertEqual(status, 1)
        self.assertIn("FORBIDDEN_FIELD", output)
        status, _ = self.run_cli(good.parent / "missing.json")
        self.assertEqual(status, 1)

    def test_documented_example_is_valid(self):
        docs = (ROOT / "docs/COMMUNITY_MANIFESTS.md").read_text(encoding="utf-8")
        example = re.search(r"```json\n(.*?)```", docs, re.S).group(1)
        self.assertEqual(self.codes(example.encode("utf-8")), [])

    def test_error_codes_match_the_app(self):
        app = set(re.findall(r'"([A-Z0-9]+(?:_[A-Z0-9]+)+|OVERSIZED)"', KOTLIN))
        cli = set(re.findall(r'"([A-Z0-9]+(?:_[A-Z0-9]+)+|OVERSIZED)"', Path(vcm.__file__).read_text(encoding="utf-8")))
        # Parser-level codes live in StrictJson.kt.
        cli -= {"MALFORMED_JSON", "DUPLICATE_KEY", "EXCESSIVE_NESTING"}
        self.assertEqual(cli, app)


if __name__ == "__main__":
    unittest.main()
