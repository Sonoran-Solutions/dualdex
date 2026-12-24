#!/usr/bin/env python3
"""The verification invariants of check_profiles_schema.py depend on the profile's system."""
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_profiles_schema as chk

PROFILES = ROOT / "app/src/main/assets/profiles"
VERIFIED = {"isVerified": True, "memoryLayoutVerified": True, "battleStateReadVerified": True}
IDENTITY_ONLY = {"isVerified": True, "memoryLayoutVerified": False}
NEEDS_GAME_ID = "memoryLayoutVerified=true requires gameId > 0"
IDENTITY_NEEDS_GAME_ID = "isVerified=true requires gameId > 0"


def profile(pid, **changes):
    return {**json.loads((PROFILES / f"{pid}.json").read_text(encoding="utf-8")), **changes}


class VerifiedProfileTest(unittest.TestCase):
    def errors(self, doc):
        return chk.validate_profile_doc(doc, f"{doc['id']}.json")

    def repository_errors(self, *docs):
        """The full catalog check with [docs] replacing the shipped profiles of the same id."""
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        for path in ("app/src/main/assets/profiles", "gamedata/gen3"):
            shutil.copytree(ROOT / path, root / path)
        (root / "native/include").mkdir(parents=True)
        shutil.copy(ROOT / "native/include/pokemon_reader.h", root / "native/include")
        for doc in docs:
            (root / f"app/src/main/assets/profiles/{doc['id']}.json").write_text(json.dumps(doc), encoding="utf-8")
        return chk.verify_repository(root)[0]

    def test_every_nds_profile_can_be_verified(self):
        shipped = sorted(p.stem for p in PROFILES.glob("nds_*.json"))
        self.assertEqual(len(shipped), 13)
        docs = [profile(pid, sha256Hashes=[f"{i:064x}"], **VERIFIED) for i, pid in enumerate(shipped, 1)]
        for doc in docs:
            self.assertEqual(self.errors(doc), [])
        self.assertEqual(self.repository_errors(*docs), [])

    def test_verified_nds_profile_keeps_the_other_invariants(self):
        verified = profile("nds_platinum", sha256Hashes=["d" * 64], **VERIFIED)
        for change, message in (
            ({"gameId": 3}, "must leave gameId"),
            ({"sha256Hashes": []}, "requires non-empty sha256Hashes"),
            ({"isVerified": False}, "memoryLayoutVerified=true requires isVerified=true"),
            ({"memoryLayoutVerified": False}, "battleStateReadVerified=true requires memoryLayoutVerified=true"),
        ):
            errors = self.errors({**verified, **change})
            self.assertTrue(any(message in e for e in errors), (change, errors))

    def test_other_systems_still_need_a_game_id(self):
        for system in (None, "gba", "gb", "gbc"):
            doc = profile("vanilla_emerald", gameId=0)
            doc.pop("systemId", None)
            if system:
                doc["systemId"] = system
            self.assertTrue(doc["memoryLayoutVerified"])
            self.assertTrue(any(NEEDS_GAME_ID in e for e in self.errors(doc)), system)
        errors = self.repository_errors(profile("vanilla_emerald", gameId=0))
        self.assertIn("vanilla_emerald: gameId=0 scaffold cannot claim verification", errors)

    def test_identity_only_verification_needs_a_game_id_except_on_nds(self):
        emerald = profile("vanilla_emerald")
        flags_off = {k: False for k in emerald if k.endswith("Verified")}
        for system in ("gba", "gb", "gbc"):
            doc = {**emerald, **flags_off, **IDENTITY_ONLY, "systemId": system}
            self.assertEqual(self.errors(doc), [], system)
            doc["gameId"] = 0
            self.assertEqual(self.errors(doc), [f"vanilla_emerald.json (vanilla_emerald): {IDENTITY_NEEDS_GAME_ID}"], system)
            errors = self.repository_errors(doc)
            self.assertTrue(any(IDENTITY_NEEDS_GAME_ID in e for e in errors), (system, errors))
            self.assertIn("vanilla_emerald: gameId=0 scaffold cannot claim verification", errors)
            doc["isVerified"] = False
            self.assertEqual(self.errors(doc), [], system)
        nds = profile("nds_platinum", sha256Hashes=["d" * 64], **IDENTITY_ONLY)
        self.assertEqual(nds["gameId"], 0)
        self.assertEqual(self.errors(nds), [])
        self.assertEqual(self.repository_errors(nds), [])
        self.assertTrue(any("requires non-empty sha256Hashes" in e for e in self.errors({**nds, "sha256Hashes": []})))

    def test_shipped_nds_profiles_are_unverified(self):
        for path in PROFILES.glob("nds_*.json"):
            doc = json.loads(path.read_text(encoding="utf-8"))
            self.assertEqual(doc["sha256Hashes"], [], path.name)
            self.assertFalse(any(v for k, v in doc.items() if k.endswith("Verified")), path.name)


if __name__ == "__main__":
    unittest.main()
