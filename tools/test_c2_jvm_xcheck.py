"""Tests for c2_jvm_xcheck that need no JVM: capture, conversion and comparison on the synthetic fixture."""
import contextlib
import io
import json
import os
import subprocess
import tempfile
import unittest

import c2_jvm_xcheck as X
from c2_jvm_xcheck import BASE_POLICY, FIELDS, capture, compare, to_jvm_row
from learning_timeline_export import build_world
from test_learning_timeline import write_fixture


class C2JvmXcheckTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        export, content = write_fixture(cls.tmp.name)
        world = build_world(export, content, window_days=14, utc_offset_min=0)
        cls.world = world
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

    def test_compare_requires_present_fields_of_the_same_type(self):
        # Review D: absent vs null and True vs 1 compared equal through dict.get and ==.
        outs = [dict(cid=None, dc=True, **{k: 0 for k in FIELDS if k not in ("cid", "dc")})]
        absent = [{k: v for k, v in outs[0].items() if k != "cid"}]
        as_int = [dict(outs[0], dc=1)]
        self.assertEqual(compare(outs, absent)["fields"], {"cid": 1})
        self.assertEqual(compare(outs, as_int)["fields"], {"dc": 1})
        self.assertEqual(compare(outs, [dict(outs[0])])["mismatched"], 0)

    def test_unreadable_inputs_exit_2_not_1(self):
        with tempfile.TemporaryDirectory() as d:
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                missing = X.main([os.path.join(d, "absent.json"), "--android", d])
                bad = os.path.join(d, "bad.json")
                with open(bad, "w", encoding="utf-8") as f:
                    f.write("{not json")
                broken = X.main([bad, "--android", d])
            self.assertEqual((missing, broken), (2, 2))
            self.assertNotIn("absent", buf.getvalue())   # paths can name a private export

    def test_unreplayable_world_exits_2_with_the_type_only(self):
        with tempfile.TemporaryDirectory() as d:
            world = os.path.join(d, "w.json")
            with open(world, "w", encoding="utf-8") as f:
                json.dump(dict(self.world, format="C2_PRIVATE_VALUE"), f)
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
                self.assertEqual(X.main([world, "--android", d,
                                         "--allow-repo-output"]), 2)
            self.assertNotIn("PRIVATE", buf.getvalue())
            self.assertNotIn("Traceback", buf.getvalue())
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
                self.assertEqual(X.main([world, "--android", d, "--policy", "[1, 2]"]), 2)
            self.assertNotIn("Traceback", buf.getvalue())

    def test_non_object_jvm_rows_exit_2_without_a_traceback(self):
        with tempfile.TemporaryDirectory() as d:
            world = os.path.join(d, "w.json")
            with open(world, "w", encoding="utf-8") as f:
                json.dump(self.world, f)
            original = X.run_jvm
            for row in (None, [1], "x"):
                X.run_jvm = lambda android, rows, work, row=row: [row for _ in rows]
                try:
                    buf = io.StringIO()
                    with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
                        self.assertEqual(X.main([world, "--android", d, "--allow-repo-output"]), 2, row)
                finally:
                    X.run_jvm = original
                self.assertNotIn("Traceback", buf.getvalue())

    def test_existing_work_files_are_not_overwritten(self):
        with tempfile.TemporaryDirectory() as d:
            world = os.path.join(d, "w.json")
            with open(world, "w", encoding="utf-8") as f:
                json.dump(self.world, f)
            work = os.path.join(d, "work")
            os.mkdir(work)
            keep = os.path.join(work, "c2_in.jsonl")
            with open(keep, "w", encoding="utf-8") as f:
                f.write("keep\n")
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                self.assertEqual(X.main([world, "--android", d, "--work", work, "--allow-repo-output"]), 2)
            self.assertNotIn(work, buf.getvalue())
            self.assertNotIn("--overwrite", buf.getvalue())
            with open(keep, encoding="utf-8") as f:
                self.assertEqual(f.read(), "keep\n")

    def test_missing_work_or_android_exits_2_without_paths(self):
        with tempfile.TemporaryDirectory() as d:
            world = os.path.join(d, "w.json")
            with open(world, "w", encoding="utf-8") as f:
                json.dump(self.world, f)
            for args in (["--android", d, "--work", os.path.join(d, "PRIVATE_absent")],
                         ["--android", os.path.join(d, "PRIVATE_absent")]):
                buf = io.StringIO()
                with contextlib.redirect_stdout(buf):
                    self.assertEqual(X.main([world, *args, "--allow-repo-output"]), 2)
                self.assertNotIn("PRIVATE", buf.getvalue())

    def test_jvm_failure_does_not_echo_child_output(self):
        real = X.subprocess.run
        X.subprocess.run = lambda *a, **k: subprocess.CompletedProcess(a, 1, stdout="", stderr="SECRET row value")
        try:
            with tempfile.TemporaryDirectory() as work, self.assertRaises(RuntimeError) as cm:
                X.run_jvm(work, [{"T": 1}], work)
            self.assertNotIn("SECRET", str(cm.exception))
        finally:
            X.subprocess.run = real

    def test_main_runs_and_reports_the_given_policy(self):
        with tempfile.TemporaryDirectory() as d:
            world, pol = os.path.join(d, "w.json"), os.path.join(d, "p.json")
            with open(world, "w", encoding="utf-8") as f:
                json.dump(self.world, f)
            with open(pol, "w", encoding="utf-8") as f:
                json.dump(dict(BASE_POLICY, cycles=4, deferral=None), f)
            seen = {}
            real_run, real_compare = X.run_jvm, X.compare
            X.run_jvm = lambda android, rows, work: rows
            X.compare = lambda py, jv: seen.setdefault("r", {"rows": len(py), "mismatched": 0})
            try:
                buf = io.StringIO()
                with contextlib.redirect_stdout(buf):
                    code = X.main([world, "--android", d, "--policy", "@" + pol, "--legacy-verified"])
            finally:
                X.run_jvm, X.compare = real_run, real_compare
            self.assertEqual(code, 0)
            out = json.loads(buf.getvalue())
            self.assertIsNone(out["policy"]["deferral"])
            self.assertEqual(out["policy"]["c7d0"]["arm"], "shadow")
            self.assertIn("evaluator", out)


if __name__ == "__main__":
    os.chdir(os.path.dirname(os.path.abspath(__file__)))
    unittest.main()
