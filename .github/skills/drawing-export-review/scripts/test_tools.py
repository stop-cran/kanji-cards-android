"""Synthetic-only regression checks; run from the repository root with unittest."""
import importlib.util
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
    return subprocess.run(
        [str(GRADLE), "--console=plain", "-q", "-PcoreOnly", "-I",
         str(SCRIPTS / "replay.init.gradle"), task, *properties],
        cwd=REPO, text=True, encoding="utf-8", errors="replace", capture_output=True,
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


if __name__ == "__main__":
    unittest.main()
