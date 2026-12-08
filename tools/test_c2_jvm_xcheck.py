"""Tests for c2_jvm_xcheck that need no JVM: capture, conversion and comparison on the synthetic fixture."""
import os
import tempfile
import unittest

from c2_jvm_xcheck import BASE_POLICY, FIELDS, capture, compare, to_jvm_row
from learning_timeline_export import build_world
from test_learning_timeline import write_fixture


class C2JvmXcheckTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        export, content = write_fixture(cls.tmp.name)
        world = build_world(export, content, window_days=14, utc_offset_min=0)
        policy = dict(BASE_POLICY, cycles=4, c7d0={"arm": "shadow", "legacy_verified": True})
        cls.pairs = capture(world, policy, [0])

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_capture_restores_decide_and_records_rows(self):
        import c2_shadow
        self.assertTrue(self.pairs)
        self.assertEqual(c2_shadow.decide.__name__, "decide")

    def test_conversion_matches_the_jvm_driver_shape(self):
        row, _ = self.pairs[0]
        for zone in ("+09:00", None):
            j = to_jvm_row(row, zone)
            self.assertEqual(j["zone"], zone)
            self.assertIn(j["ph"], (0, 1, 2, None))
            self.assertIsInstance(j["T"], int)
            self.assertEqual(j["mv"] is None, row.get("mapping") == "unknown")
            for a in j["asOf"]:
                self.assertEqual(set(a), {"key", "cx", "atMs", "id", "grade", "mode", "production", "verified"})
                self.assertEqual(a["key"]["stack"], row["target"]["stack"])
            for h in j["targetHistory"]:
                self.assertEqual(set(h), {"mode", "atMs", "grade", "promptType", "detailOk"})

    def test_unmapped_rows_keep_a_known_mapping_version(self):
        # An item outside a known mapping is `u`; sending mv=null would make the JVM report `v` instead.
        unmapped = [(r, o) for r, o in self.pairs if o["st"] == "u"]
        self.assertTrue(unmapped, "fixture should produce unmapped decisions")
        for row, _ in unmapped:
            self.assertEqual(to_jvm_row(row, None)["mv"], "sim")
        self.assertIsNone(to_jvm_row(dict(unmapped[0][0], mapping="unknown"), None)["mv"])

    def test_compare_counts_mismatches_and_rejects_length_differences(self):
        outs = [out for _, out in self.pairs]
        self.assertEqual(compare(outs, [dict(o) for o in outs])["mismatched"], 0)
        bad = [dict(o) for o in outs]
        bad[-1][FIELDS[0]] = "different"
        r = compare(outs, bad)
        self.assertEqual((r["mismatched"], r["first_mismatch_row"], r["fields"]), (1, len(outs) - 1, {FIELDS[0]: 1}))
        with self.assertRaises(ValueError):
            compare(outs, bad[:-1])


if __name__ == "__main__":
    os.chdir(os.path.dirname(os.path.abspath(__file__)))
    unittest.main()
