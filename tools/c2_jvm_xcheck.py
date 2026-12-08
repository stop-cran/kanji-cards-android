"""Cross-check the Python c7d0 reference (c2_shadow.decide) against the production `:core` evaluator.

Runs the timeline simulator on a world, captures every row passed to `c2_shadow.decide` together with the
Python decision, converts the rows to the JVM driver's JSON-lines format, runs
`gradlew -PcoreOnly :core:c2Eval` in an Android checkout that contains the evaluator, and compares all
decision fields. Prints only counts and decision-reason distributions, never row values, so the output
is safe to quote even for a private world.

    python c2_jvm_xcheck.py WORLD.json --android DIR [--arm shadow|applied] [--seeds 0 1 2]
                            [--zone +09:00|null] [--legacy-verified] [--work DIR]

`--zone` is the zone sent to the JVM evaluator. Since the UTC switch (#165 comment 7489844620) both
evaluators ignore it; send a non-UTC offset and `null` in separate runs to check that. Exit status 0 means
zero mismatched rows; 1 means mismatches; 2 means the JVM driver failed or returned a different row count.
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import c2_shadow  # noqa: E402
import learning_timeline_sim as L  # noqa: E402

PHASES = {"New": 0, "Learning": 1, "Review": 2, None: None}
FIELDS = ["st", "rs", "cid", "ne", "ni", "na", "nm", "ns", "nh", "nf", "nx", "nc", "np", "nd", "nk",
          "b", "fb", "a", "fa", "dc", "ef", "da"]
BASE_POLICY = {"advance": True, "fuzz": True,
               "allowance": {"policy": "P2", "share": 0.1, "d0": 4, "release_hour": 18,
                             "protect": ["grammar", "counters"], "floor": 1},
               "deferral": {"section": "counters", "hours": 48, "override": 0.5, "max_late_days": 2}}


def mapping_version(row: dict):
    """`mv` for the JVM: null only for an unknown mapping (status v); an unmapped item under a known mapping is u."""
    mapping = row.get("mapping")
    if mapping is None:
        return row.get("mv", "sim")
    return None if mapping == "unknown" else "sim"


def to_jvm_row(row: dict, zone) -> dict:
    """Convert one captured `c2_shadow.decide` input row to the `:core:c2Eval` input object."""
    stack = row["target"]["stack"]
    return {"T": int(row["T"]), "zone": zone, "target": row["target"], "targetCx": row["targetCx"],
            "cid": row["cid"], "mv": mapping_version(row), "ambiguous": row.get("mapping") == "ambiguous",
            "production": bool(row["production"]),
            "prompt": row["prompt"], "pm": row["pm"], "ph": PHASES[row["ph"]],
            "pl": row["pl"], "vr": row["vr"], "grade": row["grade"], "postPhase": PHASES[row["postPhase"]],
            "b": row["b"], "bd": int(row["bd"]),
            "priorSameKeyVerifiedSuccesses": row["priorSameKeyVerifiedSuccesses"],
            "targetHistory": [dict(mode=h[0], atMs=int(h[1]), grade=h[2], promptType=h[3], detailOk=h[4])
                              for h in row["targetHistory"]],
            "asOf": [dict(key=dict(stack=stack, item=r[0], mode=r[5]), cx=r[1], atMs=int(r[2]), id=r[3],
                          grade=r[4], mode=r[5], production=bool(r[6]), verified=bool(r[7]))
                     for r in row["asOf"]],
            "hw": row["hw"], "contexts": row["contexts"]}


def compare(python_out: list, jvm_out: list) -> dict:
    """Compare decision fields row by row; return counts only."""
    if len(python_out) != len(jvm_out):
        raise ValueError(f"row count differs: python {len(python_out)}, jvm {len(jvm_out)}")
    mismatched, fields, reasons = 0, Counter(), Counter()
    first = None
    for i, (py, jv) in enumerate(zip(python_out, jvm_out)):
        reasons[py["rs"]] += 1
        diff = [k for k in FIELDS if py.get(k) != jv.get(k)]
        if diff:
            mismatched += 1
            fields.update(diff)
            first = i if first is None else first
    return {"rows": len(python_out), "mismatched": mismatched, "fields": dict(fields),
            "first_mismatch_row": first, "reasons": dict(sorted(reasons.items()))}


def capture(world: dict, policy: dict, seeds: list) -> list:
    """Run the simulator and return (input row, python decision) pairs in call order."""
    pairs, original = [], c2_shadow.decide

    def wrapped(row, day_of=None):
        out = original(row, day_of)
        pairs.append((json.loads(json.dumps(row)), out))
        return out

    c2_shadow.decide = wrapped
    try:
        for seed in seeds:
            L.Sim(world, L.merged(policy), seed).run()
    finally:
        c2_shadow.decide = original
    return pairs


def run_jvm(android: str, rows: list, work: str) -> list:
    inp, outp = os.path.join(work, "c2_in.jsonl"), os.path.join(work, "c2_out.jsonl")
    with open(inp, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    gradlew = os.path.join(android, "gradlew.bat" if os.name == "nt" else "gradlew")
    proc = subprocess.run([gradlew, "-q", "-PcoreOnly", ":core:c2Eval", "-Pin=" + inp, "-Pout=" + outp],
                          cwd=android, capture_output=True, text=True)
    if proc.returncode != 0 or not os.path.exists(outp):
        raise RuntimeError(f"c2Eval failed with exit {proc.returncode}: {proc.stderr[-2000:]}")
    with open(outp, encoding="utf-8") as f:
        return [json.loads(line) for line in f]


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("world")
    ap.add_argument("--android", required=True, help="Android checkout that contains :core:c2Eval")
    ap.add_argument("--arm", choices=["shadow", "applied"], default="shadow")
    ap.add_argument("--seeds", type=int, nargs="+", default=[0])
    ap.add_argument("--zone", default="+09:00", help="zone sent to the JVM; 'null' sends JSON null")
    ap.add_argument("--legacy-verified", action="store_true")
    ap.add_argument("--work", help="directory for the JSON-lines files (default: a temporary directory)")
    a = ap.parse_args(argv)
    with open(a.world, encoding="utf-8") as f:
        world = json.load(f)
    policy = dict(BASE_POLICY, c7d0={"arm": a.arm, "legacy_verified": a.legacy_verified})
    zone = None if a.zone == "null" else a.zone
    pairs = capture(world, policy, a.seeds)
    if not pairs:
        print("no c7d0 decisions captured; nothing to compare")
        return 2
    with tempfile.TemporaryDirectory() as tmp:
        work = a.work or tmp
        try:
            jvm_out = run_jvm(a.android, [to_jvm_row(r, zone) for r, _ in pairs], work)
            result = compare([out for _, out in pairs], jvm_out)
        except (RuntimeError, ValueError) as e:
            print(f"FAILED: {e}")
            return 2
    print(json.dumps({"arm": a.arm, "seeds": a.seeds, "zone": a.zone, "policy_version": L.POLICY_VERSION,
                      **result}, sort_keys=True))
    return 0 if result["mismatched"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
