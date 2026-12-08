"""Data-free checker for format-10 progress exports carrying c7d0 shadow telemetry (#162 c2s-7 §9-§10, #165).

    python tools/c2_export_check.py EXPORT_DIR [--json]

Reads an unzipped export and prints AGGREGATES only (counts, shares, booleans, failure codes): never payload values,
item IDs or dates, so its output may be quoted for a private learner export. It checks:

- the manifest (`formatVersion` >= 10, boolean `eventsTruncated`, `truncatedBeforeId` present iff true and naming the
  first exported event);
- every `shadow_concept` and `shadow_capture` payload against §9.1/§9.2 (exact key set, types, ranges, nulls that
  are checkable without replay) and the byte bounds of §9.3 (payload <= 384 B, compact row <= 682/683 B);
- coverage (§10.1): one admitted `shadow_concept` per Grammar/Counters review with grade >= 2, none for Again; a
  review with several rows is a failure, none of its rows is evaluable and every UTC date they touch is blocked;
  coverage is kept per (review source, domain);
- sequencing (§10.2): `session_start` < `shadow_capture` < answers in each session, and each `shadow_concept` is
  `answered_attempt.seq + 1` with the same `reviewLogId`; a concept or attempt without a `sessionId` is a failure;
- attribution: the session's capture must match its review's `sourceId` (unless the capture source is null) and
  domain, and the concept row's `mv`; otherwise the row is a failure and never evaluable;
- the ledger: every date row needs a boolean/count `zc` and count `of`/`late`; an invalid or repeated date is a
  failure and never clean;
- the MODELLED-from-export qualification of §10.4/O6 per stratum (source, domain, pv, mv, fz, fc).

Conditions that need content/link replay (§3.4 links, the G2 gate) are NOT checked here; the qualification it prints
is therefore an upper bound labelled `replay_unchecked`. Concept rows of a session without exactly one valid capture,
and rows failing their own checks, are counted as failures and are never evaluable; any failure makes the status
`fail`. Only validated values (app event kinds, integer format version, checked stratum fields) are printed; anything
else is reported as `other`/`invalid`. Exit codes: 0 no check failures (status pass_upper_bound or fail), 1 check
failures or malformed input, 3 inconclusive (no ledger file, no evaluable rows, or truncation that removed every window which
could have qualified), 2 usage. Strata are printed as ordinals `s1..sN` with `pv`/`mv` ordinals (`p1`, `m1`,
`null_mv`) and the fixed enum fields; the source is only `known_source`/`null_source`, and two sources stay separate
strata. Since the UTC switch (#165 comment
7489844620) a null capture `tz` no longer blocks qualification. Qualification groups rows by the UTC date of their
`atMs`, as C2 decisions do (`date_basis: utc`); the ledger records local dates, so the window [D-23, D+1] of a UTC date
D requires clean ledger dates [D-24, D+2] (every local date a zone within +-14 h can map it to). After truncation the
window qualifies only if its UTC start (D-23 00:00) is at or after the first retained event's instant.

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
    if not _int(p["sv"], 1, 1):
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
        if not _int(p["da"], 0, 0):
            e.append("concept.da")
        for k in ("b", "fb", "a", "fa"):
            if not _int(p[k], 1, 36_500, null=True):
                e.append("concept." + k)
        if p["rs"] == "el" and None in (p["b"], p["fb"], p["a"], p["fa"]):
            e.append("concept.el_days")
    if not _int(p["rf"], 1300, 1300):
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
    if not _int(p["sv"], 1, 1):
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


class InputError(Exception):
    """An unreadable or wrongly shaped export file. Its message is a fixed code; it never carries values or paths."""


def _load(d: str, name: str, default=None, shape=None):
    path = os.path.join(d, name)
    if not os.path.exists(path):
        return default
    try:
        with open(path, encoding="utf-8") as f:
            v = json.load(f)
    except (OSError, ValueError):
        raise InputError("input.unreadable") from None
    if v is None or (shape is not None and not shape(v)):
        raise InputError("input.shape")       # a present file holding JSON null is malformed, never "missing"
    return v


def _rows(v) -> bool:
    return isinstance(v, list) and all(isinstance(x, dict) for x in v)


def _day(s: str) -> dt.date:
    return dt.date.fromisoformat(s)


def _utc(ms) -> dt.date | None:
    """UTC date of an epoch-millisecond instant, or None when it is not a valid instant."""
    if not _int(ms, 0, MAX_MS):
        return None
    return dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).date()


def _count(v) -> int:
    """Sum of a (nested) count; invalid values count 0 here and are reported by `ledger_index`."""
    if isinstance(v, dict):
        return sum(_count(x) for x in v.values())
    return v if _int(v, 0, 2**63 - 1) else 0


def _counts_ok(v) -> bool:
    """A nonnegative integer count, or a (nested) map of them."""
    if isinstance(v, dict):
        return all(_counts_ok(x) for x in v.values())
    return _int(v, 0, 2**63 - 1)


def ledger_index(ledger, F: Counter) -> tuple[dict, list, dict, set]:
    """(date -> row, [(from, to)] gaps, state, unusable dates) from the ASSUMED layout; raises ValueError on another
    shape. A date row without valid `zc`/`of`/`late`, or a date listed twice, is a failure and never clean."""
    if not isinstance(ledger, dict) or not isinstance(ledger.get("rows"), list) or not isinstance(ledger.get("state"), dict):
        raise ValueError("ledger layout")
    dates, gaps, bad = {}, [], set()
    for r in ledger["rows"]:
        if "gap" in r:
            g = r["gap"]
            a, b = _day(g["from"]), _day(g["to"])
            if a > b:
                F["ledger.row"] += 1
                a, b = b, a       # still block the whole span
            gaps.append((a, b))
            continue
        day = _day(r["date"])
        zc = r.get("zc")
        if not (isinstance(zc, bool) or _int(zc, 0, 2**31 - 1)) or not all(
                k in r and _counts_ok(r[k]) for k in ("of", "late")) or not all(
                _counts_ok(r[k]) for k in ("ls", "lb", "tl") if k in r):
            F["ledger.row"] += 1
            bad.add(day)
        if day in dates:
            F["ledger.duplicate_date"] += 1
            bad.add(day)
        else:
            dates[day] = r
    return dates, gaps, ledger["state"], bad


def check(d: str) -> dict:
    out: dict = {"failures": Counter(), "replay_unchecked": True}
    F = out["failures"]
    man = _load(d, "export_manifest.json", {}, lambda v: isinstance(v, dict)) or {}
    events = _load(d, "scheduling_events.json", [], _rows) or []
    logs = {}
    for r in (_load(d, "review_log.json", [], _rows) or []):
        # Exact integer ids and grades: a bool or float would otherwise alias another review through hashing.
        if not (_int(r.get("id"), 0, 2**63 - 1) and _int(r.get("grade"), 1, 4)):
            F["review_log.field"] += 1
            continue
        if r["id"] in logs:
            F["review_log.duplicate_id"] += 1
            continue
        logs[r["id"]] = r
    ledger = _load(d, "scheduling_ledger.json")
    fv = man.get("formatVersion")
    out["format_version"] = fv if isinstance(fv, int) and not isinstance(fv, bool) else "invalid" if fv is not None else None
    complete_after = None
    manifest_ok = isinstance(fv, int) and fv >= 10 and isinstance(man.get("eventsTruncated"), bool)
    if manifest_ok:
        if man["eventsTruncated"]:
            tb = man.get("truncatedBeforeId")
            first = events[0] if events else None
            if not _int(tb, 0, 2**63 - 1) or first is None or first.get("id") != tb:
                manifest_ok = False
            else:
                complete_after = first.get("atMs")      # instant: earlier events on its UTC date may be missing
                if _utc(complete_after) is None:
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
    seen_ids: set = set()
    seen_seq: set = set()
    for e in events:
        k = e.get("kind")
        # Envelope fields need exact integers (a bool or float aliases another id or passes seq arithmetic).
        if not (_int(e.get("id"), 0, 2**63 - 1) and _int(e.get("seq"), 0, 2**31 - 1)
                and _int(e.get("reviewLogId"), 0, 2**63 - 1, null=True)
                and (e.get("sessionId") is None or isinstance(e.get("sessionId"), str))):
            F["event.field"] += 1
            invalid_rows.add(id(e))
            continue
        if k != "shadow_concept" and _utc(e.get("atMs")) is None:
            # Every event carries a valid instant (concept rows are counted below); an invalid one never qualifies.
            F[(k if k in KINDS else "event") + ".at_ms"] += 1
            invalid_rows.add(id(e))
        sq = (e.get("sessionId"), e["seq"]) if e.get("sessionId") is not None else None
        if e["id"] in seen_ids or sq in seen_seq:
            # Still processed below, so a duplicate concept row also blocks every date it touches.
            F["sequence.duplicate"] += 1
        seen_ids.add(e["id"])
        if sq is not None:
            seen_seq.add(sq)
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
            if not (type(e.get("payloadVersion")) is int and e["payloadVersion"] == 2):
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
    # A review with several rows is a failure; none of its rows is evaluable and every date they touch is blocked.
    dup_ids = {r["id"] for r in covered if len(concept_by_log.get(r["id"], [])) > 1}
    again = sum(1 for lid, rows in concept_by_log.items()
                if lid is not None and (lid not in logs or logs[lid].get("grade", 0) < 2 or logs[lid].get("stack") not in DOMAIN))
    out["coverage"] = {"covered_reviews": len(covered), "missing": missing, "duplicate": len(dup_ids),
                       "uncovered_kind_rows": again}
    if dup_ids:
        F["coverage.duplicate"] += len(dup_ids)
    if again:
        F["coverage.unexpected_row"] += again
    pair_bad = unbound = instant_bad = 0
    for lid, rows in concept_by_log.items():
        a = attempt_by_log.get(lid)
        if a is None or any(r.get("seq") != a.get("seq", -2) + 1 or r.get("sessionId") != a.get("sessionId") for r in rows):
            pair_bad += 1
        if any(r.get("sessionId") is None for r in rows) or (a is not None and a.get("sessionId") is None):
            unbound += 1
        # The attempt, its concept row and the review are written together: their instants share one UTC date,
        # and a review that names its session names the same one.
        review = logs.get(lid)
        days = {_utc(r.get("atMs")) for r in rows}
        if a is not None:
            days.add(_utc(a.get("atMs")))
        if review is not None:
            days.add(_utc(review.get("atMs")))
            if review.get("sessionId") is not None and any(r.get("sessionId") != review["sessionId"] for r in rows):
                pair_bad += 1
        if len(days) > 1 and None not in days:
            instant_bad += 1
    if pair_bad:
        F["sequence.pair"] += pair_bad
    if unbound:
        F["sequence.unbound"] += unbound
    if instant_bad:
        F["sequence.instant"] += instant_bad
    for r in covered:
        if _utc(r.get("atMs")) is None:
            F["review_log.at_ms"] += 1
        if not isinstance(r.get("sourceId"), str):
            F["review_log.source"] += 1
    for rows in concept_by_log.values():
        for r in rows:
            if _utc(r.get("atMs")) is None:
                F["shadow_concept.at_ms"] += 1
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

    # Attribution: a capture must describe the review it scores (source, domain) and the row's mapping version.
    attributed = []
    for lid, rows in concept_by_log.items():
        review = logs.get(lid)
        if lid in dup_ids or review is None:
            continue
        for r in rows:
            cap = capture_of.get(r.get("sessionId"))
            day = _utc(r.get("atMs"))
            if cap is None or id(r) in invalid_rows or day is None:     # failures above; never evaluable or named
                continue
            p = r["payload"]
            if (cap.get("dm") != DOMAIN.get(review.get("stack")) or cap.get("mv") != p.get("mv")
                    or not isinstance(review.get("sourceId"), str)
                    or (cap.get("src") is not None and cap.get("src") != review["sourceId"])):
                F["attribution.mismatch"] += 1
                continue
            S = (review["sourceId"], cap["dm"], p["pv"], p["mv"], cap["fz"], cap["fc"], cap["src"] is not None)
            attributed.append((S, day, p))

    # Qualification §10.4 / O6 per stratum.
    out["qualification"] = {}
    if ledger is not None:
        try:
            dates, gaps, state, _bad = ledger_index(ledger, F)
        except (ValueError, KeyError, TypeError, AttributeError):
            raise InputError("input.ledger") from None     # a present but wrongly shaped ledger is never "missing"
        bad_dates = _bad
        # Both keys are required; each is null or an ISO date. A malformed value must never read as "no pruning".
        try:
            if "coverageStart" not in state or "prunedThrough" not in state:
                raise ValueError
            cs, pt = (None if v is None else _day(v) if isinstance(v, str) else _day(None)
                      for v in (state["coverageStart"], state["prunedThrough"]))
        except (ValueError, TypeError, AttributeError):
            raise InputError("input.ledger_state") from None
    else:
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

    def clean(day: dt.date) -> bool:
        r = dates.get(day)
        if r is None or day in bad_dates or any(a <= day <= b for a, b in gaps):
            return False
        return not (_count(r.get("of")) or r.get("zc") or _count(r.get("late")))

    strata: dict = defaultdict(lambda: defaultdict(list))
    ck_days: dict = defaultdict(set)
    for S, day, p in attributed:
        if p.get("rs") == "ck":
            ck_days[S].add(day)
        ev = (p.get("bd") is not None and p.get("rs") not in ("tr", "pm", "ck") and p.get("st") not in ("v", "u", "a")
              and p.get("nx") == 0)
        if ev:
            strata[S][day].append(p)
    # Coverage is per (source, domain): a gap in one source never blocks another.
    covered_days: dict = defaultdict(lambda: defaultdict(lambda: [0, 0]))
    for r in covered:
        src = r.get("sourceId") if isinstance(r.get("sourceId"), str) else None
        key = (src, DOMAIN[r["stack"]])
        rows = concept_by_log.get(r["id"], [])
        if r["id"] in dup_ids:
            instants = [x.get("atMs") for x in rows]
        else:
            # A covered review without its row blocks the UTC date of its answer instant.
            instants = [rows[0].get("atMs") if rows else r.get("atMs")]
        for at in instants:
            day = _utc(at)
            if day is not None:
                covered_days[key][day][1 if len(rows) == 1 else 0] += 1
    status = "fail"
    # Strata are named by ordinals plus fixed enum fields; the source, pv and mv values are never printed. The
    # ordinal follows a sort of the full key, so two sources with equal dm/pv/mv/fz/fc stay separate.
    order = sorted(strata, key=lambda s: tuple("" if x is None else str(x) for x in s))
    pvs = sorted({S[2] for S in order})
    mvs = sorted({S[3] for S in order if S[3] is not None})
    for n, S in enumerate(order, 1):
        by_day = strata[S]
        q = []
        for D in sorted(by_day):
            # D is a UTC date; the ledger's rows are local dates. Any zone within +-14 h maps the UTC window
            # [D-23, D+1] into local dates [D-24, D+2], so all of those must be clean (conservative).
            window = [D + dt.timedelta(days=k) for k in range(-24, 3)]
            utc_start = int(dt.datetime(*(D - dt.timedelta(days=23)).timetuple()[:3], tzinfo=dt.timezone.utc)
                            .timestamp() * 1000)
            # Truncation is an instant: the UTC window [D-23, D+1] is complete only if it starts at or after the
            # first retained event (the local ledger dates are checked against coverageStart/prunedThrough).
            ok = (covered_days[(S[0], S[1])][D][0] == 0 and all(clean(x) for x in window) and D not in ck_days[S]
                  and cs is not None and window[0] >= cs and (pt is None or pt < window[0])
                  and manifest_ok and (complete_after is None or utc_start >= complete_after))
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
        mv = "m%d" % (mvs.index(S[3]) + 1) if S[3] is not None else "null_mv"
        name = "s%d|%s|p%d|%s|%s|%s|%s" % (n, S[1], pvs.index(S[2]) + 1, mv, S[4], S[5],
                                           "known_source" if S[6] else "null_source")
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
    failures (missing ledger, no evaluable rows, truncation); 2: usage error (EXPORT_DIR is not a directory)."""
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("export_dir")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args(argv)
    if not os.path.isdir(a.export_dir):
        print("usage error: EXPORT_DIR is not a directory")     # never echo the path
        return 2
    try:
        r = check(a.export_dir)
    except InputError as e:
        print("input failure: %s" % e)       # a fixed code only: never a value or a path
        return 1
    except Exception as e:      # malformed input the checks did not anticipate: name the type, never its message
        print("input failure: input.malformed (%s)" % type(e).__name__)
        return 1
    if a.json:
        print(json.dumps(r, indent=1, sort_keys=True, default=str))
    else:
        for k, v in r.items():
            print("%s: %s" % (k, v))
    return 1 if r["failures"] else 3 if r["qualification_status"] == "inconclusive" else 0


if __name__ == "__main__":
    sys.exit(main())
