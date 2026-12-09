"""Build a private paired review queue from two drawingReplay run directories."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys

from render_overlay import draw_tile, drawing_bounds, font, private_output, write_sheet

PAGE_SIZE = 8
MATCH_FIELDS = ("adapterSha256", "runtime", "mode", "gate", "only", "inputs")
REFERENCE_FIELDS = ("target", "origin", "recordSha256", "referenceSource", "referenceSha256")
ISSUE_FIELDS = ("type", "refIndex", "drawnIndex", "part", "component")
UNORDERED_FIELDS = ("faults", "otherRef", "otherDrawn")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def invalid_constant(_):
    raise ValueError("Non-finite JSON value")


def load_run(root, side):
    try:
        manifest = json.loads((root / "run.json").read_bytes(), parse_constant=invalid_constant)
        overlay = (root / "overlay.json").read_bytes()
    except FileNotFoundError:
        raise ValueError(f"{side}: missing run.json or overlay.json; rerun with the comparison-capable adapter") from None
    require(type(manifest["version"]) is int and manifest["version"] == 1, f"{side}: unsupported run version")
    for key in ("codeSha256", "adapterSha256"):
        require(isinstance(manifest[key], str) and re.fullmatch("[0-9a-f]{64}", manifest[key]),
                f"{side}: no {key} fingerprint; use the Gradle replay task")
    require(manifest["overlaySha256"] == hashlib.sha256(overlay).hexdigest(),
            f"{side}: overlay.json does not belong to run.json")
    return manifest, json.loads(overlay, parse_constant=invalid_constant)


def issues(entry):
    return Counter(tuple(issue[key] for key in ISSUE_FIELDS) +
                   tuple(tuple(sorted(issue[key])) for key in UNORDERED_FIELDS)
                   for issue in entry["issues"])


def outcome(entry):
    if "outcome" in entry:
        return f"Kanji {entry['outcome']}", entry["outcome"] != "Clean"
    return ("Kana Clean", False) if entry["componentClean"] else ("Kana Flagged", True)


def compare(before, after, controls):
    base_run, old = before
    next_run, new = after
    for field in MATCH_FIELDS:
        require(base_run[field] == next_run[field], f"Runs are not comparable: {field} differs")
    require(old.keys() == new.keys(), "Runs are not comparable: replayed record sets differ")
    require(old, "No comparable replayed records")
    require(all(control in old for control in controls), "A control ID is missing from the matched replay set")
    controls = set(controls)
    transitions, counts, rows = Counter(), Counter(), []
    for label in sorted(old):
        a, b = old[label], new[label]
        require(all(a[key] == b[key] for key in REFERENCE_FIELDS),
                "Runs are not comparable: a record input or effective reference differs")
        old_outcome, old_flagged = outcome(a)
        new_outcome, new_flagged = outcome(b)
        transitions[f"{old_outcome} -> {new_outcome}"] += 1
        changed_issues = issues(a) != issues(b)
        reasons = []
        if old_outcome != new_outcome:
            reasons.append("outcome")
        if a.get("matcherClean") != b.get("matcherClean"):
            reasons.append("matcher cleanliness")
        if changed_issues:
            reasons.append("issue attribution")
        if a.get("strokeLookalike") != b.get("strokeLookalike"):
            reasons.append("lookalike")
        if not reasons and a["verdict"] != b["verdict"]:
            reasons.append("rendered verdict text")
        control = None
        if label in controls:
            require(old_flagged, "Every control must be flagged in the baseline")
            control = "cleared" if not new_flagged else ("retained with changes" if reasons else "retained unchanged")
        if reasons or control:
            counts.update(reasons)
            rows.append({"id": label, "origin": a["origin"], "target": a["target"],
                         "before": review_state(a, old_outcome), "after": review_state(b, new_outcome),
                         "changes": reasons, "control": control, "fitChanged": a["fit"] != b["fit"]})
    return {"beforeRun": base_run, "afterRun": next_run,
            "sameCodeFingerprint": base_run["codeSha256"] == next_run["codeSha256"],
            "compared": len(old), "transitions": dict(sorted(transitions.items())),
            "changeCounts": dict(sorted(counts.items())), "controlCount": len(controls), "queue": rows}


def review_state(entry, verdict):
    return {"verdict": verdict, "issues": entry["issues"], "lookalike": entry.get("strokeLookalike")}


def panel(label, entry, side, face, bounds):
    if entry["fit"] is None:
        return draw_tile(f"{side} | {label} | Unaligned raw drawing (no reference overlay)",
                         {**entry, "ref": []}, face)
    qualifier = " | independent scale" if bounds is None else ""
    return draw_tile(f"{side} | {label}{qualifier}", entry, face, bounds)


def compare_runs(before_dir, after_dir, output, controls=()):
    require(output.is_absolute(), "Pass an absolute private output directory")
    out = private_output(output)
    before, after = load_run(before_dir, "Before"), load_run(after_dir, "After")
    report = compare(before, after, controls)
    if report["beforeRun"]["inputs"].get("export") is None:
        coverage = "Coverage: synthetic-only (no export supplied)"
    else:
        selected = [run["coverage"]["exportSelected"] for run in (before[0], after[0])]
        require(all(type(count) is int and count >= 0 for count in selected), "Invalid export coverage")
        coverage = f"Coverage: export supplied; selected records before={selected[0]}, after={selected[1]}"
    out.mkdir()
    face = font(13)
    queue = report["queue"]
    for offset in range(0, len(queue), PAGE_SIZE):
        name = f"pairs-{offset // PAGE_SIZE + 1:03}.png"
        tiles = []
        for row in queue[offset:offset + PAGE_SIZE]:
            label = row["id"]
            a, b = before[1][label], after[1][label]
            bounds = drawing_bounds(a, b) if a["fit"] is not None and b["fit"] is not None else None
            tiles.extend([panel(label, a, "Before", face, bounds), panel(label, b, "After", face, bounds)])
            row["sheet"] = name
        write_sheet(out / name, tiles, cols=2)
    with (out / "review.json").open("x", encoding="utf-8") as stream:
        json.dump(report, stream, ensure_ascii=False, indent=2)
    if report["sameCodeFingerprint"]:
        print("Notice: matcher source/build fingerprints are identical", file=sys.stderr)
    print(coverage)
    print(f"Compared {report['compared']} records; rendered {len(queue)} pairs "
          f"({report['controlCount']} controls; private output)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--control", action="append", default=[], help="Known baseline error ID (repeatable)")
    args = parser.parse_args()
    try:
        compare_runs(args.before, args.after, args.output, args.control)
    except json.JSONDecodeError:
        parser.exit(1, "Cannot compare runs: malformed replay JSON\n")
    except ValueError as error:
        parser.exit(1, f"Cannot compare runs: {error}\n")
    except (KeyError, TypeError, AttributeError):
        parser.exit(1, "Cannot compare runs: invalid replay fields\n")
    except OSError as error:
        parser.exit(1, f"Cannot read or write comparison output: {error.strerror}\n")


if __name__ == "__main__":
    main()
