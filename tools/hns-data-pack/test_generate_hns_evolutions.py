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

    def test_durations_include_the_counted_second_after_the_last_turn(self):
        for param, text in {
            "SPIN_CCW_SHORT": "counterclockwise for less than 4 seconds (under 5 counted, ",
            "SPIN_CCW_LONG": "counterclockwise for at least 4 but under 9 seconds (5 to under 10 counted, ",
            "SPIN_CW_LONG": "spinning clockwise for at least 4 but under 9 seconds (5 to under 10 counted, ",
            "SPIN_EITHER": "in either direction for at least 9 seconds (10 or more counted, ",
        }.items():
            self.assertIn(text + "including the 1 second after the last turn)", self.rule(param))

    def test_only_the_short_clockwise_spin_is_unavailable(self):
        self.assertEqual(["SPIN_CW_SHORT"], [p for p in gen.SPINS if "unavailableReason" in self.rule(p)])
        self.assertNotIn("second", self.rule("SPIN_CW_SHORT"))
        self.assertIn("private const val CW_SHORT_BUG = ", gen.render(*FAKE_BUILD))

    def test_unknown_spin_parameter_fails(self):
        with self.assertRaisesRegex(ValueError, "SPIN_NEW"):
            self.rule("SPIN_NEW")


if __name__ == "__main__":
    unittest.main()
