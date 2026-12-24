#!/usr/bin/env python3
"""Tests of the H&S evolution generator that need no upstream checkout or toolchain."""
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import generate_hns_evolutions as gen  # noqa: E402

ARGS = ["--upstream-dir", "unused", "--cpp-bin", "unused"]
FAKE_BUILD = ({1: "Bulbasaur", 2: "Ivysaur"}, {1: ["EvolutionRule(LEVEL_UP, 2, level = 16)"]})


class ByteExactCheckTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.output = Path(tmp.name) / "Hns205Evolutions.kt"
        for patch in (
            mock.patch.object(gen, "OUTPUT", self.output),
            mock.patch.object(gen, "build", return_value=FAKE_BUILD),
            mock.patch.object(gen.data_pack, "verify_git_commit"),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def test_written_file_passes_and_uses_lf(self):
        gen.main(ARGS)
        self.assertNotIn(b"\r", self.output.read_bytes())
        gen.main(ARGS + ["--check"])

    def test_crlf_copy_fails(self):
        gen.main(ARGS)
        self.output.write_bytes(self.output.read_bytes().replace(b"\n", b"\r\n"))
        with self.assertRaisesRegex(ValueError, "stale"):
            gen.main(ARGS + ["--check"])

    def test_missing_file_fails(self):
        with self.assertRaisesRegex(ValueError, "stale"):
            gen.main(ARGS + ["--check"])


class SpinTest(unittest.TestCase):
    def rule(self, param):
        return gen.Renderer({868: "Milcery"}, {}, {}, {}).rule(868, "EVO_SPIN", param, 869, [])

    def test_each_spin_parameter_renders_differently(self):
        self.assertEqual(5, len({self.rule(param) for param in gen.SPINS}))
        self.assertIn("counterclockwise for at least 5 but under 10 seconds", self.rule("SPIN_CCW_LONG"))

    def test_unknown_spin_parameter_fails(self):
        with self.assertRaisesRegex(ValueError, "SPIN_NEW"):
            self.rule("SPIN_NEW")


if __name__ == "__main__":
    unittest.main()
