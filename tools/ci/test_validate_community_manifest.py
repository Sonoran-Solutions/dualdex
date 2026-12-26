#!/usr/bin/env python3
import contextlib
import copy
import io
import itertools
import json
import os
import re
import subprocess
import sys
import tempfile
import unicodedata
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate_community_manifest as vcm

ROOT = Path(__file__).resolve().parents[2]
VECTORS = json.loads((ROOT / "app/src/test/resources/community/manifest_vectors.json").read_text(encoding="utf-8"))
KOTLIN = (ROOT / "app/src/main/java/com/dualdex/community/CommunityManifestValidator.kt").read_text(encoding="utf-8")
KOTLIN_TEXT = (ROOT / "app/src/main/java/com/dualdex/community/CommunityTextPolicy.kt").read_text(encoding="utf-8")

GEOGRAPHIC_PHRASES = (
    "USA und EU", "Espana y USA", "France et les Pays Bas", "Spanish Y English", "Espana y Portugal",
    "France et Italie", "Deutschland und Frankreich", "El Salvador", "Bosnia and Herzegovina",
    "United States of America",
)

CONNECTED_KEYWORDS = (
    "Emerald Ed. Alpha", "Pokemon Red e Blue", "Pokemon Emerald EUR y J", "Pokemon Emerald DA y FR",
    "Pokemon Green e Red", "Pokemon Green och Red", "Pokemon Emerald JP Ed. Alpha", "Pokemon Emerald US Ed. Alpha",
    "Pokemon Emerald FR og DE", "Pokemon Emerald US or Japan", "Pokemon Emerald FR og Canada", "JP or Europe",
    "Pokemon Emerald JP or Global", "Pokemon Emerald US o Global", "Pokemon Emerald EN or Multi",
)


def spacings(keyword):
    """Every way of joining the words of a keyword, which are split at spaces and hyphens. Dots and underscores do
    not mix, to keep the number down."""
    words = re.split("[ -]+", keyword)
    if len(words) > 1:
        yield from ("_".join(words), ".".join(words))
    for separators in itertools.product(("", " ", "-"), repeat=len(words) - 1):
        yield "".join(map("".join, itertools.zip_longest(words, separators, fillvalue="")))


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

    def assert_vector(self, raw, expected, keyword):
        # These positive vectors predate their bundled games. Check both catalog states.
        owner = {
            "Crystal Clear": "gbc_crystal_clear",
            "Polished Crystal": "gbc_polished_crystal",
            "PolishedCrystal": "gbc_polished_crystal",
            "Pokemon Polished Crystal": "gbc_polished_crystal",
            "Pokemon FireRed Rocket Edition": "firered_rocket_edition",
        }.get(keyword)
        if owner:
            self.assertEqual(self.codes(raw, [p for p in self.builtins if p.id != owner]), expected)
            expected = ["BUILTIN_KEYWORD_COLLISION"]
        self.assertEqual(self.codes(raw), expected)

    def test_shared_vectors(self):
        self.assertGreater(len(VECTORS["cases"]), 100)
        for case in VECTORS["cases"]:
            with self.subTest(case["name"]):
                match = re.fullmatch("valid keyword '(.+)' with BPEE", case["name"])
                self.assert_vector(case_bytes(case), case["codes"], match.group(1) if match else None)

    def test_separators_never_change_a_keyword_decision(self):
        """Detection ignores separators, so every way of joining a keyword's words must get the same codes."""
        keywords = {keyword: ["GENERIC_KEYWORD"] for keyword in GEOGRAPHIC_PHRASES}
        for case in VECTORS["cases"]:
            match = re.fullmatch("(?:generic|valid) keyword '(.+)' with BPEE", case["name"])
            if match and case["codes"] in ([], ["GENERIC_KEYWORD"]):
                keywords[match.group(1)] = case["codes"]
        self.assertGreater(len(keywords), 100)
        for keyword, codes in keywords.items():
            for variant in spacings(keyword):
                with self.subTest(variant):
                    detection = {"romCode": "BPEE", "headerKeywords": [variant]}
                    self.assert_vector(case_bytes({"set": [["detection", detection]]}), codes, keyword)

    def test_ampersands_do_not_hide_a_connector(self):
        """Detection reads "&" as "and", so one next to a connector must not make the keyword look specific."""
        for keyword in CONNECTED_KEYWORDS:
            words = keyword.split()
            for separators in itertools.product(("", " ", "&"), repeat=len(words) - 1):
                variant = "".join(map("".join, itertools.zip_longest(words, separators, fillvalue="")))
                with self.subTest(variant):
                    detection = {"romCode": "BPEE", "headerKeywords": [variant]}
                    self.assertEqual(self.codes(case_bytes({"set": [["detection", detection]]})), ["GENERIC_KEYWORD"])

    def test_results_do_not_depend_on_the_hash_seed(self):
        """Python orders sets of strings by a random seed, so the script runs in a new process for each one."""
        keywords = list(spacings("France Di Ed Et Italie"))
        self.assertEqual(len(keywords), 3 ** 4 + 2)
        cases = [case_bytes(case) for case in VECTORS["cases"]]
        cases += [case_bytes({"set": [["detection", {"romCode": "BPEE", "headerKeywords": [k]}]]}) for k in keywords]
        with tempfile.TemporaryDirectory() as directory:
            names = [f"{index:04}.json" for index in range(len(cases))]
            for name, data in zip(names, cases):
                (Path(directory) / name).write_bytes(data)
            runs = {seed: subprocess.Popen(
                [sys.executable, vcm.__file__, *names], cwd=directory, env={**os.environ, "PYTHONHASHSEED": seed},
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) for seed in ("0", "1", "2", "3", "4")}
            outputs = {seed: run.communicate(timeout=120)[0] for seed, run in runs.items()}
        for seed, output in outputs.items():
            with self.subTest(seed=seed):
                self.assertEqual(runs[seed].returncode, 1)
                self.assertEqual(output, outputs["0"])
                for name in names[-len(keywords):]:
                    self.assertRegex(output, rf"(?m)^.*{name}.*\n?.*GENERIC_KEYWORD")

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

    def test_text_tables_match_the_app(self):
        for name in ("ALLOWED_TEXT", "COMBINING_MARKS", "CONFUSABLES", "DECORATIVE_MARKS", "CIRCLED_MARKS",
                     "GENERIC_WORDS", "GEOGRAPHIC_NAMES", "GEOGRAPHIC_CONNECTORS", "LONE_CONNECTORS",
                     "NOT_JOINED_AS_PLACES", "NOT_BEFORE_Y", "JOINED_LANGUAGES", "TITLE_WORDS", "ADJECTIVE_STEMS",
                     "ORDINARY_WORDS"):
            with self.subTest(name):
                app = re.search(rf'const val {name} = ("""|")(.*?)\1', KOTLIN_TEXT, re.S).group(2)
                self.assertGreater(len(app.split()), 1)
                self.assertEqual(getattr(vcm, name).split(), app.split())

    def test_accepted_text_has_no_invisible_or_unassigned_characters(self):
        """The fixed table is checked against this Python's Unicode data, which only ever grows."""
        for code_point in (cp for r in vcm._ALLOWED for cp in r if cp != 0x20):
            category = unicodedata.category(chr(code_point))
            self.assertNotIn(category[0], "CZ", hex(code_point))
            is_mark = any(code_point in r for r in vcm._MARKS)
            self.assertEqual(is_mark, category[0] == "M", hex(code_point))
        for filler in (0x034F, 0x115F, 0x1160, 0x3164, 0xFFA0, *range(0xFE00, 0xFE10)):
            self.assertFalse(vcm._is_allowed(chr(filler)), hex(filler))

    def test_error_codes_match_the_app(self):
        app = set(re.findall(r'"([A-Z0-9]+(?:_[A-Z0-9]+)+|OVERSIZED)"', KOTLIN))
        cli = set(re.findall(r'"([A-Z0-9]+(?:_[A-Z0-9]+)+|OVERSIZED)"', Path(vcm.__file__).read_text(encoding="utf-8")))
        # Parser-level codes live in StrictJson.kt.
        cli -= {"MALFORMED_JSON", "DUPLICATE_KEY", "EXCESSIVE_NESTING"}
        self.assertEqual(cli, app)


if __name__ == "__main__":
    unittest.main()
