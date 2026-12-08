"""Data-free checker for format-10 progress exports carrying c7d0 shadow telemetry (#162 c2s-7 §9-§10, #165).

    python tools/c2_export_check.py EXPORT_DIR [--json]

Reads an unzipped export and prints AGGREGATES only (counts, shares, booleans, failure codes): never payload values,
item IDs or dates, so its output may be quoted for a private learner export. It checks:

- the manifest (`formatVersion` >= 10, boolean `eventsTruncated`, `truncatedBeforeId` present iff true and naming the
  first exported event);
- every `shadow_concept` and `shadow_capture` payload against §9.1/§9.2 (exact key set, types, ranges, nulls that
  are checkable without replay) and the byte bounds of §9.3 (payload <= 384 B, compact row <= 682/683 B);
- coverage (§10.1): one admitted `shadow_concept` per Grammar/Counters review with grade >= 2, none for Again;
- sequencing (§10.2): `session_start` < `shadow_capture` < answers in each session, and each `shadow_concept` is
  `answered_attempt.seq + 1` with the same `reviewLogId`;
- the MODELLED-from-export qualification of §10.4/O6 per stratum (source, domain, pv, mv, fz, fc).

Conditions that need content/link replay (§3.4 links, the G2 gate) are NOT checked here; the qualification it prints
is therefore an upper bound labelled `replay_unchecked`. Concept rows of a session without exactly one valid capture,
and rows failing their own checks, are counted as failures and are never evaluable; any failure makes the status
`fail`. Only validated values (app event kinds, integer format version, checked stratum fields) are printed; anything
else is reported as `other`/`invalid`. Exit codes: 0 no check failures (status pass_upper_bound or fail), 1 check
failures, 3 inconclusive (no recognised ledger, no evaluable rows, or truncation that removed every window which
could have qualified), 2 usage. Strata are printed as ordinals `s1..sN` plus their validated fields; the source is
only `known_source`/`null_source`, and two sources stay separate strata. Since the UTC switch (#165 comment
7489844620) a null capture `tz` no longer blocks qualification. Qualification groups rows by the UTC date of their
`atMs`, as C2 decisions do (`date_basis: utc`); the ledger records local dates, so the window [D-23, D+1] of a UTC date
D requires clean ledger dates [D-24, D+2] (every local date a zone within +-14 h can map it to).

ASSUMED LEDGER LAYOUT (confirm against the Phase B exporter): `scheduling_ledger.json` is an object
`{"state": {"coverageStart": "YYYY-MM-DD"|null, "prunedThrough": ...|null}, "rows": [...]}` where each row is either a
date row `{"date", "zone", "zc", "ev", "of", "late", "idle", "ls", "lb", "tl"}` (`of`/`tl` map attribution keys to
counts, `of` possibly nested by kind) or a range row `{"gap": {"from", "to"}}`.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import sys
from collections import Counter, defaultdict

CONCEPT_KEYS = ("sv pv mv cid st rs hw pm ph pl vr sd bd dc da b fb a fa rf ef "
                "ne ni na nm ns nh nf nx nc np nk nd").split()
CAPTURE_KEYS = "sv src rev dm fv fp mv fz fc tz ar br".split()
STATUSES = set("vuasnwep")
REASONS = set("tr pm ck gr nr fr sd if tu tw up um am sm ne si cg fc el".split())
DOMAIN = {"grammar": "g", "counters": "c"}
I32 = (-2**31, 2**31 - 1)
MAX_HW = 2**53 - 2
MAX_MS = 9_999_999_999_999
ROW_BOUND = {"shadow_concept": 682, "shadow_capture": 683}
KINDS = {"session_start", "answered_attempt", "queue_decision", "allowance_decision", "overflow", "shadow_concept",
         "shadow_capture"}
PAYLOAD_BOUND = 384
O6_DATES, O6_ROWS, O6_EL = 28, 200, 30
ID = re.compile(r"[a-z0-9]{1,6}\Z")
HEX40 = re.compile(r"[0-9a-f]{40}\Z")
HEX64 = re.compile(r"[0-9a-f]{64}\Z")


def compact(x) -> int:
    return len(json.dumps(x, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))


def _int(v, lo, hi, null=False) -> bool:
    if v is None:
        return null
    return isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi


def concept_errors(p: dict) -> list[str]:
    """§9.1 checks that need no replay. Returns failure codes (no values)."""
    if not isinstance(p, dict) or set(p) != set(CONCEPT_KEYS):
        return ["concept.keys"]
    e = []
    row0 = p["bd"] is None
    if p["sv"] != 1:
        e.append("concept.sv")
    if not (isinstance(p["pv"], str) and re.fullmatch(r"[a-z0-9]{4}", p["pv"])):
        e.append("concept.pv")
    if p["st"] not in STATUSES:
        e.append("concept.st")
    if p["rs"] not in REASONS:
        e.append("concept.rs")
    if not (p["mv"] is None or (isinstance(p["mv"], str) and ID.match(p["mv"]))):
        e.append("concept.mv")
    if p["st"] in ("v", "u", "a"):
        if p["cid"] is not None:
            e.append("concept.cid_null")
    elif not (isinstance(p["cid"], str) and ID.match(p["cid"])):
        e.append("concept.cid")
    if row0 and p["st"] != "v":
        e.append("concept.row0_status")
    if not _int(p["hw"], 0, MAX_HW, null=row0):
        e.append("concept.hw")
    if not _int(p["pm"], 0, 2):
        e.append("concept.pm")
    if not _int(p["ph"], 0, 2, null=True):
        e.append("concept.ph")
    if not _int(p["pl"], 0, MAX_MS, null=True):
        e.append("concept.pl")
    for k in ("vr", "sd"):
        if not _int(p[k], *I32):
            e.append("concept." + k)
    if not _int(p["bd"], 0, MAX_MS, null=True):
        e.append("concept.bd")
    for k in ("dc", "da", "b", "fb", "a", "fa"):
        if row0 and p[k] is not None:
            e.append("concept.row0_" + k)
    if not row0:
        if not _int(p["dc"], 0, 36_499) or (p["dc"] != 0 and p["rs"] != "el"):
            e.append("concept.dc")
        if p["da"] != 0:
            e.append("concept.da")
        for k in ("b", "fb", "a", "fa"):
            if not _int(p[k], 1, 36_500, null=True):
                e.append("concept." + k)
        if p["rs"] == "el" and None in (p["b"], p["fb"], p["a"], p["fa"]):
            e.append("concept.el_days")
    if p["rf"] != 1300:
        e.append("concept.rf")
    if (p["rs"] == "tr") != row0:
        e.append("concept.row0_reason")
    if not row0 and p["rs"] not in ("cg", "fc", "el") and (p["a"] is not None or p["fa"] is not None):
        e.append("concept.a_before_row13")
    if not _int(p["ef"], 1000, 1400) or (p["rs"] != "el" and p["ef"] != 1000):
        e.append("concept.ef")
    for k, hi in (("ne", 2**53 - 1), ("ni", 2**53 - 1), ("na", 2**53 - 1), ("nm", 2**53 - 1),
                  ("ns", 4200), ("nh", 4200), ("nf", 4200), ("nx", 4200),
                  ("nc", 200), ("np", 200), ("nk", 200), ("nd", 21)):
        if not _int(p[k], 0, hi):
            e.append("concept." + k)
    if compact(p) > PAYLOAD_BOUND:
        e.append("concept.payload_bytes")
    return e


def capture_errors(p: dict) -> list[str]:
    if not isinstance(p, dict) or set(p) != set(CAPTURE_KEYS):
        return ["capture.keys"]
    e = []
    if p["sv"] != 1:
        e.append("capture.sv")
    if p["dm"] not in ("g", "c"):
        e.append("capture.dm")
    if p["src"] is not None and not (isinstance(p["src"], str) and len(p["src"]) <= 140):
        e.append("capture.src")
    if p["rev"] is not None and not (isinstance(p["rev"], str) and HEX40.match(p["rev"])):
        e.append("capture.rev")
    if (p["fv"] is None) != (p["fp"] is None) or p["fv"] not in (None, "f1"):
        e.append("capture.fv_fp")
    if p["fp"] is not None and not (isinstance(p["fp"], str) and HEX64.match(p["fp"])):
        e.append("capture.fp")
    if not (p["mv"] is None or (isinstance(p["mv"], str) and ID.match(p["mv"]))):
        e.append("capture.mv")
    if p["fz"] != "f1" or p["fc"] != "c1":
        e.append("capture.fz_fc")
    if p["tz"] is not None and not (isinstance(p["tz"], str) and re.fullmatch(r"[0-9a-z]{1,8}", p["tz"])):
        e.append("capture.tz")
    if not _int(p["ar"], 1, 999_999):
        e.append("capture.ar")
    if p["br"] is not None and not (isinstance(p["br"], str) and 0 < len(p["br"]) <= 17 and p["br"].isascii()):
        e.append("capture.br")
    if compact(p) > PAYLOAD_BOUND:
        e.append("capture.payload_bytes")
    return e


def _load(d: str, name: str, default=None):
    path = os.path.join(d, name)
    if not os.path.exists(path):
        return default
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def _day(s: str) -> dt.date:
    return dt.date.fromisoformat(s)


def _utc(ms) -> dt.date | None:
    """UTC date of an epoch-millisecond instant, or None when it is not a valid instant."""
    if not _int(ms, 0, MAX_MS):
        return None
    return dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).date()


def ledger_index(ledger) -> tuple[dict, list, dict | None]:
    """(date -> row, [(from, to)] gaps, state) from the ASSUMED layout; raises ValueError on another shape."""
    if not isinstance(ledger, dict) or not isinstance(ledger.get("rows"), list) or not isinstance(ledger.get("state"), dict):
        raise ValueError("ledger layout")
    dates, gaps = {}, []
    for r in ledger["rows"]:
        if "gap" in r:
            gaps.append((_day(r["gap"]["from"]), _day(r["gap"]["to"])))
        else:
            dates[_day(r["date"])] = r
    return dates, gaps, ledger["state"]


def _count(v) -> int:
    if isinstance(v, dict):
        return sum(_count(x) for x in v.values())
    return int(v or 0)


def check(d: str) -> dict:
    out: dict = {"failures": Counter(), "replay_unchecked": True}
    F = out["failures"]
    man = _load(d, "export_manifest.json", {}) or {}
    events = _load(d, "scheduling_events.json", []) or []
    logs = {r["id"]: r for r in (_load(d, "review_log.json", []) or [])}
    ledger = _load(d, "scheduling_ledger.json")
    fv = man.get("formatVersion")
    out["format_version"] = fv if isinstance(fv, int) and not isinstance(fv, bool) else "invalid" if fv is not None else None
    complete_after = None
    manifest_ok = isinstance(fv, int) and fv >= 10 and isinstance(man.get("eventsTruncated"), bool)
    if manifest_ok:
        if man["eventsTruncated"]:
            tb = man.get("truncatedBeforeId")
            first = events[0] if events else None
            if not isinstance(tb, int) or first is None or first.get("id") != tb:
                manifest_ok = False
            else:
                complete_after = _utc(first.get("atMs"))
                if complete_after is None:
                    manifest_ok = False
        elif "truncatedBeforeId" in man:
            manifest_ok = False
    if not manifest_ok:
        F["manifest"] += 1
    out["manifest_ok"] = manifest_ok
    out["events_truncated"] = man.get("eventsTruncated") if isinstance(man.get("eventsTruncated"), bool) else None

    # Only the app's kinds (SchedulingEventKind) are named; anything else is counted as "other".
    by_kind = Counter(e.get("kind") if e.get("kind") in KINDS else "other" for e in events)
    out["events"] = len(events)
    out["by_kind"] = dict(sorted(by_kind.items()))
    concept_by_log: dict = defaultdict(list)
    attempt_by_log: dict = {}
    per_session: dict = defaultdict(list)
    sizes = defaultdict(int)
    invalid_rows: set = set()
    for e in events:
        k = e.get("kind")
        if e.get("sessionId") is not None:
            per_session[e["sessionId"]].append(e)
        if k in ROW_BOUND:
            n = compact(e)
            sizes[k] = max(sizes[k], n)
            if n > ROW_BOUND[k]:
                F[k + ".row_bytes"] += 1
            errs = concept_errors(e.get("payload")) if k == "shadow_concept" else capture_errors(e.get("payload"))
            for c in errs:
                F[c] += 1
            if e.get("payloadVersion") != 2:
                F[k + ".payload_version"] += 1
                errs = errs + ["version"]
            if errs:
                invalid_rows.add(id(e))
        if k == "shadow_concept":
            concept_by_log[e.get("reviewLogId")].append(e)
        elif k == "answered_attempt" and e.get("reviewLogId") is not None:
            attempt_by_log[e["reviewLogId"]] = e
    out["max_row_bytes"] = dict(sizes)

    # Coverage §10.1 and pair sequencing §10.2.
    covered = [r for r in logs.values() if r.get("stack") in DOMAIN and r.get("grade", 0) >= 2]
    missing = sum(1 for r in covered if len(concept_by_log.get(r["id"], [])) == 0)
    dup = sum(1 for r in covered if len(concept_by_log.get(r["id"], [])) > 1)
    again = sum(1 for lid, rows in concept_by_log.items()
                if lid is not None and (lid not in logs or logs[lid].get("grade", 0) < 2 or logs[lid].get("stack") not in DOMAIN))
    out["coverage"] = {"covered_reviews": len(covered), "missing": missing, "duplicate": dup, "uncovered_kind_rows": again}
    if again:
        F["coverage.unexpected_row"] += again
    pair_bad = 0
    for lid, rows in concept_by_log.items():
        a = attempt_by_log.get(lid)
        if a is None or any(r.get("seq") != a.get("seq", -2) + 1 or r.get("sessionId") != a.get("sessionId") for r in rows):
            pair_bad += 1
    if pair_bad:
        F["sequence.pair"] += pair_bad
    order_bad = 0
    capture_of = {}      # session -> its single valid capture, admitted after session_start and before any answer
    for sid, rows in per_session.items():
        rows = sorted(rows, key=lambda r: r.get("seq", 0))
        kinds = [r.get("kind") for r in rows]
        if "shadow_capture" in kinds:
            ci = kinds.index("shadow_capture")
            if "session_start" not in kinds[:ci] or kinds.count("shadow_capture") > 1:
                order_bad += 1
            elif any(k in ("answered_attempt", "shadow_concept") for k in kinds[:ci]):
                order_bad += 1
            elif id(rows[ci]) not in invalid_rows:
                capture_of[sid] = rows[ci]["payload"]
        elif "shadow_concept" in kinds:
            F["sequence.capture_missing"] += 1
    if order_bad:
        F["sequence.session"] += order_bad

    # Qualification §10.4 / O6 per stratum.
    out["qualification"] = {}
    try:
        dates, gaps, state = ledger_index(ledger)
    except (ValueError, KeyError, TypeError):
        out["ledger"] = "missing_or_unrecognised"
        out["qualification_status"] = "inconclusive"
        out["failures"] = dict(F)
        return out
    out["ledger"] = {"date_rows": len(dates), "gap_rows": len(gaps),
                     "overflow": sum(_count(r.get("of")) for r in dates.values()),
                     "late_dates": sum(1 for r in dates.values() if _count(r.get("late"))),
                     "zone_change_dates": sum(1 for r in dates.values() if r.get("zc")),
                     "lossy_session_start": sum(_count(r.get("ls")) for r in dates.values()),
                     "lossy_branch": sum(_count(r.get("lb")) for r in dates.values()),
                     "target_lossy": sum(_count(r.get("tl")) for r in dates.values())}
    cs = state.get("coverageStart")
    pt = state.get("prunedThrough")
    cs = _day(cs) if cs else None
    pt = _day(pt) if pt else None

    def clean(day: dt.date) -> bool:
        r = dates.get(day)
        if r is None or any(a <= day <= b for a, b in gaps):
            return False
        return not (_count(r.get("of")) or r.get("zc") or _count(r.get("late")))

    strata: dict = defaultdict(lambda: defaultdict(list))
    ck_days: dict = defaultdict(set)
    for lid, rows in concept_by_log.items():
        for r in rows:
            cap = capture_of.get(r.get("sessionId"))
            if cap is None or id(r) in invalid_rows:     # failures above; never evaluable or named
                continue
            p = r["payload"]
            S = (cap.get("src"), cap.get("dm"), p.get("pv"), p.get("mv"), cap.get("fz"), cap.get("fc"))
            day = _utc(r.get("atMs"))
            if day is None:
                F["shadow_concept.at_ms"] += 1
                continue
            if p.get("rs") == "ck":
                ck_days[S].add(day)
            ev = (p.get("bd") is not None and p.get("rs") not in ("tr", "pm", "ck") and p.get("st") not in ("v", "u", "a")
                  and p.get("nx") == 0)
            if ev:
                strata[S][day].append(p)
    covered_days: dict = defaultdict(lambda: defaultdict(lambda: [0, 0]))
    for r in covered:
        lid = r["id"]
        rows = concept_by_log.get(lid, [])
        if rows:
            day = _utc(rows[0].get("atMs"))
            if day is not None:
                covered_days[DOMAIN[r["stack"]]][day][1 if len(rows) == 1 else 0] += 1
        # A covered review without its row blocks the UTC date of its answer instant.
        else:
            day = _utc(r.get("atMs"))
            if day is None:
                F["review_log.at_ms"] += 1
            else:
                covered_days[DOMAIN[r["stack"]]][day][0] += 1
    status = "fail"
    # Strata are named by ordinal plus validated fields; the source itself is never printed. The ordinal follows a
    # sort of the full key, so two sources with equal dm/pv/mv/fz/fc stay separate.
    for n, S in enumerate(sorted(strata, key=lambda s: tuple("" if x is None else str(x) for x in s)), 1):
        by_day = strata[S]
        q = []
        for D in sorted(by_day):
            # D is a UTC date; the ledger's rows are local dates. Any zone within +-14 h maps the UTC window
            # [D-23, D+1] into local dates [D-24, D+2], so all of those must be clean (conservative).
            window = [D + dt.timedelta(days=k) for k in range(-24, 3)]
            ok = (covered_days[S[1]][D][0] == 0 and all(clean(x) for x in window) and D not in ck_days[S]
                  and cs is not None and window[0] >= cs and (pt is None or pt < window[0])
                  and manifest_ok and (complete_after is None or window[0] > complete_after))
            if ok:
                q.append(D)
        rows_q = sum(len(by_day[D]) for D in q)
        el_q = sum(p.get("rs") == "el" for D in q for p in by_day[D])
        run, best = 0, 0
        for i, D in enumerate(q):
            run = run + 1 if i and (D - q[i - 1]).days == 1 else 1
            best = max(best, run)
        o6a = len(q) >= O6_DATES and rows_q >= O6_ROWS and el_q >= O6_EL
        o6b = best >= O6_DATES and rows_q >= O6_ROWS and el_q >= O6_EL
        name = "s%d|%s|%s|%s|%s|%s|%s" % (n, S[1], S[2], S[3], S[4], S[5], "known_source" if S[0] else "null_source")
        out["qualification"][name] = {"evaluable_dates": len(by_day), "qualifying_dates": len(q),
                                      "longest_run": best, "evaluable_rows": rows_q, "el_rows": el_q,
                                      "o6a_upper_bound": o6a, "o6b_upper_bound": o6b}
        if o6a:
            status = "pass_upper_bound"
    if not strata or not manifest_ok:
        status = "inconclusive"
    elif F:
        status = "fail"          # a failed check is never an upper-bound pass
    elif status != "pass_upper_bound" and complete_after is not None:
        status = "inconclusive"  # truncation removed the windows that could have qualified
    out["qualification_status"] = status
    # C2 decisions use UTC dates (#165, owner decision 2026-12-09): rows are grouped by the UTC date of their instant;
    # the local-dated ledger is checked over every local date such a UTC window can touch.
    out["date_basis"] = "utc"
    out["failures"] = dict(F)
    return out


def main(argv=None) -> int:
    """Exit 0: no check failures (status pass_upper_bound or fail); 1: check failures; 3: inconclusive without check
    failures (missing/unrecognised ledger, no evaluable rows, truncation); 2: usage error."""
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("export_dir")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args(argv)
    r = check(a.export_dir)
    if a.json:
        print(json.dumps(r, indent=1, sort_keys=True, default=str))
    else:
        for k, v in r.items():
            print("%s: %s" % (k, v))
    return 1 if r["failures"] else 3 if r["qualification_status"] == "inconclusive" else 0


if __name__ == "__main__":
    sys.exit(main())
