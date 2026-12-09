"""Synthetic-only regression checks; run from the repository root with unittest."""
import importlib.util
from copy import deepcopy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parent
REPO = SCRIPTS.parents[3]
GRADLE = REPO / ("gradlew.bat" if os.name == "nt" else "gradlew")


def gradle(task, *properties):
    env = os.environ.copy()
    env.pop("ONLY", None)
    return subprocess.run(
        [str(GRADLE), "--console=plain", "-q", "-PcoreOnly", "-I",
         str(SCRIPTS / "replay.init.gradle"), task, *properties],
        cwd=REPO, env=env, text=True, encoding="utf-8", errors="replace", capture_output=True,
    )


class ReplayGuardTest(unittest.TestCase):
    def test_relative_output_is_refused_before_writing(self):
        outputs = [REPO / "core" / "build" / name for name in ("overlay.json", "replay.txt")]
        self.assertFalse(any(path.exists() for path in outputs), "Use a clean replay output location")
        try:
            result = gradle(":core:drawingReplay", "-PreplayOut=build")
            self.assertNotEqual(result.returncode, 0, result.stdout)
            self.assertIn("absolute", result.stderr)
            self.assertFalse(any(path.exists() for path in outputs))
        finally:
            for path in outputs:
                path.unlink(missing_ok=True)

    def test_other_git_worktree_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["git", "init", "-q", tmp], check=True)
            out = Path(tmp) / "not-created"
            result = gradle(":core:drawingReplay", f"-PreplayOut={out}")
            self.assertNotEqual(result.returncode, 0, result.stdout)
            self.assertIn("Git work tree", result.stderr)
            self.assertFalse(out.exists())

    def test_absolute_own_worktree_is_refused(self):
        out = REPO / "core" / "build" / "replay-must-not-be-created"
        result = gradle(":core:drawingReplay", f"-PreplayOut={out}")
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("Git work tree", result.stderr)
        self.assertFalse(out.exists())

    def test_replay_matches_core_and_reports_schema_edges(self):
        result = gradle(":core:drawingReplayCheck")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("Replay checks passed", result.stdout)


class ComparisonTest(unittest.TestCase):
    @staticmethod
    def write_run(directory, manifest, overlay):
        directory.mkdir(exist_ok=True)
        payload = json.dumps(overlay).encode()
        (directory / "overlay.json").write_bytes(payload)
        (directory / "run.json").write_text(json.dumps({
            **manifest, "overlaySha256": hashlib.sha256(payload).hexdigest(),
        }), encoding="utf-8")

    @staticmethod
    def invoke(before, after, out, *options):
        return subprocess.run([sys.executable, str(SCRIPTS / "compare_replays.py"),
                               str(before), str(after), str(out), *options],
                              text=True, capture_output=True)

    def test_real_replay_metadata_pairs_only_matching_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            before, after, out = (root / name for name in ("before", "after", "pairs"))
            for run in (before, after):
                result = gradle(":core:drawingReplay", f"-PreplayOut={run}", "-PreplayMode=kana")
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            match = self.invoke(before, after, out)
            self.assertEqual(match.returncode, 0, match.stderr)
            self.assertIn("synthetic-only (no export supplied)", match.stdout)
            report = json.loads((out / "review.json").read_bytes())
            self.assertTrue(report["sameCodeFingerprint"])
            self.assertGreater(report["compared"], 0)
            self.assertEqual(report["queue"], [])
            self.assertEqual(sum(report["transitions"].values()), report["compared"])
            self.assertTrue(all(a == b for a, b in (key.split(" -> ") for key in report["transitions"])))
            self.assertEqual(list(out.glob("*.png")), [])
            manifest = json.loads((after / "run.json").read_bytes())
            overlays = json.loads((after / "overlay.json").read_bytes())
            for field, changed in (("adapterSha256", "a" * 64), ("gate", True), ("only", ["missing"]),
                                   ("mode", "all"), ("inputs", {**manifest["inputs"], "contentStrokes": "b" * 64})):
                with self.subTest(field=field):
                    self.write_run(after, {**manifest, field: changed}, overlays)
                    failure = self.invoke(before, after, root / "refused")
                    self.assertNotEqual(failure.returncode, 0)
                    self.assertIn(field, failure.stderr)
                    self.assertFalse((root / "refused").exists())
            self.write_run(after, manifest, overlays)
            (after / "overlay.json").write_bytes(b"{}")
            failure = self.invoke(before, after, root / "refused")
            self.assertIn("does not belong", failure.stderr)
            self.assertFalse((root / "refused").exists())

    def test_queue_reports_both_directions_and_same_grade_reattribution(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            issue = {"type": "Placement", "refIndex": 0, "drawnIndex": 0, "faults": ["Right", "High"],
                     "otherRef": [1], "otherDrawn": [1], "part": None, "component": "Dakuten"}
            clean = {"target": "kana", "origin": "synthetic", "referenceSha256": "a" * 64, "recordSha256": "e" * 64,
                     "referenceSource": "fixture", "ref": [[[0, 0], [100, 100]]],
                     "drawn": [[[0, 0], [100, 100]]], "fit": [0, 0, 0, 0, 1, 1],
                     "extra": "", "componentClean": True, "issues": [], "verdict": "CLEAN"}
            flagged = {**clean, "componentClean": False, "issues": [issue], "verdict": "Placement"}
            manifest = {"version": 1, "codeSha256": "b" * 64, "adapterSha256": "c" * 64,
                        "runtime": "fixture", "mode": "kana", "gate": False, "only": None, "inputs": {}}
            old = {"cleared": flagged, "new-flag": clean, "retained": deepcopy(flagged), "unmoved": deepcopy(flagged)}
            new = deepcopy(old)
            new["cleared"] = clean
            new["new-flag"] = {**flagged, "fit": None}
            new["retained"]["issues"][0]["otherDrawn"] = [2]
            new["unmoved"]["issues"][0]["faults"].reverse()
            self.write_run(root / "before", manifest, old)
            self.write_run(root / "after", manifest, new)
            def run(out, *args):
                return self.invoke(root / "before", root / "after", out, *args)
            out = root / "pairs"
            result = run(out, "--control", "cleared", "--control", "retained")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn("retained", result.stdout + result.stderr)
            report = json.loads((out / "review.json").read_bytes())
            queue = {row["id"]: row for row in report["queue"]}
            self.assertEqual(set(queue), {"cleared", "new-flag", "retained"})
            self.assertEqual(queue["cleared"]["control"], "cleared")
            self.assertEqual(queue["retained"]["changes"], ["issue attribution"])
            self.assertEqual(queue["retained"]["control"], "retained with changes")
            self.assertEqual(queue["retained"]["after"]["issues"][0]["otherDrawn"], [2])
            self.assertTrue(queue["new-flag"]["fitChanged"])
            self.assertEqual(report["transitions"], {"Kana Clean -> Kana Flagged": 1,
                                                     "Kana Flagged -> Kana Clean": 1,
                                                     "Kana Flagged -> Kana Flagged": 2})
            from PIL import Image
            with Image.open(out / queue["retained"]["sheet"]) as image:
                self.assertEqual(image.width, 624)
                self.assertGreaterEqual(image.height, 3 * 302)
            for control, reason in (("new-flag", "flagged in the baseline"), ("unknown", "missing")):
                self.assertIn(reason, run(root / "no", "--control", control).stderr)
                self.assertFalse((root / "no").exists())
            new["cleared"] = {**clean, "referenceSha256": "d" * 64}
            self.write_run(root / "after", manifest, new)
            self.assertIn("effective reference differs", run(root / "no").stderr)
            self.assertFalse((root / "no").exists())
            self.assertIn("overwrite", run(out).stderr)
            repo = root / "checkout"
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
            self.assertIn("Git work tree", run(repo / "forbidden").stderr)
            self.assertFalse((repo / "forbidden").exists())
            export_manifest = {**manifest, "inputs": {"export": "e" * 64}}
            self.write_run(root / "before", export_manifest, old)
            self.write_run(root / "after", export_manifest, old)
            self.assertIn("invalid replay fields", run(root / "no").stderr)
            self.assertFalse((root / "no").exists())
            export_manifest["coverage"] = {"exportSelected": len(old)}
            self.write_run(root / "before", export_manifest, old)
            self.write_run(root / "after", export_manifest, old)
            self.assertIn("export supplied; selected records before=4, after=4", run(root / "export-pair").stdout)


class RenderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location("render_overlay", SCRIPTS / "render_overlay.py")
        cls.renderer = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.renderer)

    def test_other_worktree_and_overwrite_are_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            repo = root / "other-checkout"
            repo.mkdir()
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
            for output, reason in ((repo / "new" / "sheet.png", "Git work tree"),
                                   (root / "existing.png", "overwrite")):
                if reason == "overwrite":
                    output.write_bytes(b"keep")
                with patch.object(sys, "argv", ["render_overlay.py", str(root), str(output)]):
                    with self.assertRaisesRegex(SystemExit, reason):
                        self.renderer.main()
            self.assertEqual((root / "existing.png").read_bytes(), b"keep")
            self.assertFalse((repo / "new").exists())

    def test_caption_lines_fit_tile_and_render(self):
        label = "long-export-name-" * 12 + ".json"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            entry = {"target": "ki", "ref": [[[0, 0], [100, 100]]],
                     "drawn": [[[0, 0], [100, 100]]], "verdict": "a long issue " * 30,
                     "extra": "saved=Mistakes\n   saved: many issues"}
            (root / "overlay.json").write_text(json.dumps({label: entry}), encoding="utf-8")
            with patch.object(sys, "argv", ["render_overlay.py", str(root), str(root / "sheet.png")]):
                self.renderer.main()
            with self.renderer.Image.open(root / "sheet.png") as image:
                self.assertGreater(image.height, 300)
            font = self.renderer.font(13)
            lines = self.renderer.caption_lines(label + "\n" + entry["verdict"], font, 280, 2)
            self.assertLessEqual(len(lines), 2)
            self.assertTrue(all(font.getlength(line) <= 280 for line in lines))

    def test_empty_extra_renders_gate_only_verdict(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            entry = {"target": "noon", "ref": [[[0, 0], [100, 100]]],
                     "drawn": [[[0, 0], [100, 100]]], "verdict": "NotRecognized (lookalike)",
                     "extra": ""}
            (root / "overlay.json").write_text(json.dumps({"gate-only": entry}), encoding="utf-8")
            with patch.object(sys, "argv", ["render_overlay.py", str(root), str(root / "sheet.png")]):
                self.renderer.main()
            with self.renderer.Image.open(root / "sheet.png") as image:
                self.assertEqual(image.format, "PNG")
                self.assertGreater(image.height, 302)
            entry.update(outcome="Clean", verdict="Clean (gate=disabled): CLEAN")
            (root / "overlay.json").write_text(json.dumps({"clean-kanji": entry}), encoding="utf-8")
            with patch.object(sys, "argv", ["render_overlay.py", str(root), str(root / "clean.png")]), \
                    patch.object(self.renderer, "font", return_value=self.renderer.ImageFont.load_default()):
                self.renderer.main()
            with self.renderer.Image.open(root / "clean.png") as image:
                caption = image.crop((0, 302, image.width, image.height))
                colors = {color for _, color in caption.getcolors(caption.width * caption.height)}
                self.assertTrue(any(g > r + 20 and g > b + 20 for r, g, b in colors))
                self.assertFalse(any(r > g + 20 and r > b + 20 for r, g, b in colors))


if __name__ == "__main__":
    unittest.main()
