"""Prospective learning-timeline simulator for shared-allowance and queue-policy experiments.

Data-free: it reads a "world" JSON (see learning_timeline_export.py, or the synthetic fixture) and
replays a planned attendance under seeded, paired answer outcomes. It models the app's rules only as
far as documented in .github/skills/learning-timeline-experiment/SKILL.md; every result is MODELLED,
never an observed outcome. Do not commit worlds, timelines or results derived from a learner export.
"""

from __future__ import annotations

import argparse
import bisect
from collections import Counter, defaultdict
import hashlib
import json
import math
import os
import statistics
from typing import Any

DAY_MS = 86_400_000
NEVER = -10_000          # "never" day sentinel: a section that never introduced anything has an effectively infinite gap
WORLD_FORMAT = "learning-timeline-world/1"
POLICY_VERSION = "ltsim-7"     # ltsim-7: unserved answers per study day, added to study days only; ext_backlog_days by rounded total; ltsim-6: unserved backlog held at its cutoff count, unserved answers in capacity, P0 rejects hold keys; ltsim-5: unserved sections' dues in the shared backlog; ltsim-4: Hard/Easy FSRS factors, cutoff-day charges, chronological externals/probes, instant evidence window, D+1 qualification
# ltsim-3: monotonic session clock, per-answer local day, half-up allowance, scoped counter reviews

try:
    import c2_shadow
except ImportError:              # imported as a package module
    from . import c2_shadow      # type: ignore

# ---------- FSRS-5 (mirrors core/srs/Fsrs.kt defaults; fuzz only with policy "fuzz") ----------
W = [0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
     1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621]
FACTOR = 19 / 81
DECAY = -0.5
GUESS_CAP_DAYS = 1.0
PROBE_DAYS = 28                      # fixed retention probes at cutoff + 28, 56, ... days within the horizon
REPETITIVE_SECTIONS = ("grammar", "counters")


def retrievability(s: float, elapsed_days: float) -> float:
    return (1 + FACTOR * elapsed_days / s) ** DECAY if s > 0 else 0.0


def _init_d(g: int) -> float:
    return min(10.0, max(1.0, W[4] - math.exp(W[5] * (g - 1)) + 1))


def interval_days(s: float) -> int:
    return c2_shadow.interval_days(s)


def review(x: dict | None, g: int, t: float, cap: float | None, fuzz_seed: int | None = None) -> dict:
    """One FSRS-5 update with grade 1..4 (Again, Hard, Good, Easy); [cap] limits a new card's first success; [fuzz_seed] applies
    the app's f1 fuzz to the Review interval (None = unfuzzed)."""
    if x is None or x["phase"] == "New":
        s = max(W[g - 1], 0.1)
        if g > 1 and cap:
            s = min(s, cap)
        n = dict(s=s, d=_init_d(g), reps=0, lapses=0, phase="New")
    else:
        el = max(0.0, (t - x["last"]) / DAY_MS)
        r = retrievability(x["s"], el)
        d = x["d"]
        nd = min(10.0, max(1.0, W[7] * _init_d(4) + (1 - W[7]) * (d + (-W[6] * (g - 3)) * (10 - d) / 9)))
        s = x["s"]
        if el < 1:
            f = math.exp(W[17] * (g - 3 + W[18]))
            s2 = max(s * (max(f, 1) if g >= 3 else f), 0.1)
        elif g == 1:
            s2 = min(W[11] * d ** -W[12] * ((s + 1) ** W[13] - 1) * math.exp(W[14] * (1 - r)), s / math.exp(W[17] * W[18]))
        else:
            bonus = W[15] if g == 2 else W[16] if g == 4 else 1.0      # FSRS-5 hard penalty / easy bonus
            s2 = s * (1 + math.exp(W[8]) * (11 - d) * s ** -W[9] * (math.exp(W[10] * (1 - r)) - 1) * bonus)
        n = dict(x, s=s2, d=nd)
    lapse = g == 1 and x is not None and x["phase"] == "Review"
    n.update(last=t, reps=(x["reps"] if x else 0) + 1, lapses=(x["lapses"] if x else 0) + (1 if lapse else 0))
    if g == 1:
        n.update(phase="Learning", due=t + 600_000)
    else:
        n.update(phase="Review", due=t + c2_shadow.fuzzed(interval_days(n["s"]), fuzz_seed) * DAY_MS)
    return n


def solid(x: dict | None) -> bool:
    return x is not None and x["phase"] == "Review" and x["reps"] >= 2 and x["s"] >= 2.0


def started(x: dict | None) -> bool:
    return x is not None and x["phase"] != "New"


def h01(*parts: Any) -> float:
    """Stable hash in [0, 1): paired seeds and tie order must not depend on Python's hash randomisation."""
    return int(hashlib.sha256("|".join(map(str, parts)).encode()).hexdigest()[:13], 16) / 16 ** 13


class Rng:
    """Deterministic stream from a label (independent of policy so that paired runs share draws where they can)."""

    def __init__(self, *label: Any):
        self.label = label
        self.n = 0

    def random(self) -> float:
        self.n += 1
        return h01(*self.label, self.n)

    def randrange(self, k: int) -> int:
        return min(k - 1, int(self.random() * k))

    def shuffle(self, xs: list) -> None:
        for i in range(len(xs) - 1, 0, -1):
            j = self.randrange(i + 1)
            xs[i], xs[j] = xs[j], xs[i]


def sig(z: float) -> float:
    return 1 / (1 + math.exp(-max(-60.0, min(60.0, z))))


def logit(p: float) -> float:
    p = min(max(p, 1e-4), 1 - 1e-4)
    return math.log(p / (1 - p))


# ---------- policies ----------
ALLOWANCE_SECTIONS = {"kanji", "words", "grammar", "counters"}
P2_DEFAULTS = {"share": 0.2, "release_hour": 18, "d0": 4, "protect": None, "floor": 0}
# protect: None = every other section; floor: fresh cards kept when the hold would otherwise empty a session (0 = off)

DEFAULT_POLICY: dict[str, Any] = {
    "allowance": {"policy": "P0"},          # P0 current; P1 soft hold-back; P2 deficit priority (P2_DEFAULTS)
    "deferral": None,                        # {"section": "counters", "hours": 48, "override": 0.5, "max_late_days": 2}
    "advance": False,                        # model Kanji level advancement once a planned level has no new item
    "concept": None,                         # None | "C1" (concept-ordered intake)
    "c2_shadow": None,                       # {"E": 3, "D": 2, "m": 1.3, "addcap": 30}: record, never apply (#160)
    "fuzz": False,                           # app f1 interval fuzz, seed "item|mode|reps" (mode = the key's mode)
    "c7d0": None,                            # {"arm": "shadow"|"applied", "legacy_verified": false} (#162, c2_shadow.py)
    "evidence": {"E": 3, "D": 2},
    "answers": "M2",                         # M1 raw FSRS R; M2 calibrated; M3 M2 + concept shift
    "ctau": 0.4,
    "attendance": "A1",                      # A1 observed answered caps; A2 uncapped queues
    "cycles": 2,
}


class TzTable:
    """Local time from the world's UTC-offset transitions (`tz_offsets`, written by the exporter from an IANA zone),
    or its single `utc_offset_min` when no zone was given (then DST changes are not modelled)."""

    def __init__(self, world: dict):
        rows = sorted(world.get("tz_offsets") or [])
        self.at = [r[0] for r in rows]
        self.off = [r[1] * 60_000 for r in rows] or [world.get("utc_offset_min", 0) * 60_000]

    def offset_ms(self, t: float) -> int:
        return self.off[max(0, bisect.bisect_right(self.at, t) - 1)] if self.at else self.off[0]

    def day(self, t: float) -> int:
        return int((t + self.offset_ms(t)) // DAY_MS)

    def hour(self, t: float) -> float:
        return ((t + self.offset_ms(t)) % DAY_MS) / 3_600_000


def merged(policy: dict | None) -> dict:
    """Fill defaults and reject what the engine would otherwise silently run as something else (a misspelt key or an
    unknown allowance policy behaves like P0)."""
    unknown = sorted(set(policy or {}) - set(DEFAULT_POLICY))
    if unknown:
        raise ValueError("unknown policy keys: %r" % unknown)
    p = dict(DEFAULT_POLICY)
    p.update(policy or {})
    nested = {"allowance": {"policy"} | set(P2_DEFAULTS), "deferral": {"section", "hours", "override", "max_late_days"},
              "c7d0": {"arm", "legacy_verified"}, "c2_shadow": {"E", "D", "m", "addcap"}, "evidence": {"E", "D"}}
    for k, allowed in nested.items():
        v = p[k]
        if v is None:
            continue
        if not isinstance(v, dict):
            raise ValueError("%s must be an object or null: %r" % (k, v))
        bad = sorted(set(v) - allowed)
        if bad:
            raise ValueError("unknown %s keys: %r" % (k, bad))
    if p["allowance"] is None:
        raise ValueError("allowance must be an object")
    p["evidence"] = {**DEFAULT_POLICY["evidence"], **(p["evidence"] or {})}
    if p["c2_shadow"] is not None and set(p["c2_shadow"]) != nested["c2_shadow"]:
        raise ValueError("c2_shadow needs E, D, m and addcap: %r" % p["c2_shadow"])
    if p["concept"] not in (None, "C1"):
        raise ValueError("unknown concept policy: %r" % p["concept"])
    if p["allowance"].get("policy") not in ("P0", "P1", "P2"):
        raise ValueError("unknown allowance policy: %r" % p["allowance"].get("policy"))
    if p["allowance"]["policy"] != "P0":
        p["allowance"] = {**P2_DEFAULTS, **p["allowance"]}
        protect = p["allowance"]["protect"]
        if protect is not None and not set(protect) <= ALLOWANCE_SECTIONS:
            raise ValueError("protect names unknown sections: %r" % sorted(set(protect) - ALLOWANCE_SECTIONS))
    if p["deferral"] is not None:
        if "section" not in p["deferral"] or "hours" not in p["deferral"]:
            raise ValueError("deferral needs section and hours: %r" % p["deferral"])
        p["deferral"] = {"override": 0.5, "max_late_days": None, **p["deferral"]}
    if p["c7d0"] is not None:
        p["c7d0"] = {"arm": "shadow", "legacy_verified": False, **p["c7d0"]}
        if p["c7d0"]["arm"] not in ("shadow", "applied"):
            raise ValueError("unknown c7d0 arm: %r" % p["c7d0"]["arm"])
        if p["c7d0"]["arm"] == "applied" and not p["fuzz"]:
            # dc is the fuzzed extension (c2_shadow): applying the unfuzzed interval would move dues by another amount.
            raise ValueError("c7d0 arm 'applied' requires \"fuzz\": true")
    if p["answers"] not in ("M1", "M2", "M3") or p["attendance"] not in ("A1", "A2"):
        raise ValueError("unknown answers/attendance model: %r/%r" % (p["answers"], p["attendance"]))
    _check_values(p)
    return p


def _num(v, lo=None, hi=None, lo_open=False, integer=False) -> bool:
    if isinstance(v, bool) or not isinstance(v, (int, float)) or (integer and not isinstance(v, int)):
        return False
    if not math.isfinite(v):
        return False
    if lo is not None and (v <= lo if lo_open else v < lo):
        return False
    return hi is None or v <= hi


def _check_values(p: dict) -> None:
    """Reject values the engine would silently run as something else (a string 'false' is truthy, an unknown
    deferral section is a no-op, a negative share or evidence threshold changes the rule)."""
    def need(ok, what):
        if not ok:
            raise ValueError("invalid policy value: %s" % what)
    for k in ("advance", "fuzz"):
        need(isinstance(p[k], bool), "%s=%r" % (k, p[k]))
    need(_num(p["ctau"]), "ctau=%r" % (p["ctau"],))
    need(_num(p["cycles"], 1, integer=True), "cycles=%r" % (p["cycles"],))
    for k in ("E", "D"):
        need(_num(p["evidence"][k], 1, integer=True), "evidence.%s=%r" % (k, p["evidence"][k]))
    a = p["allowance"]
    if a["policy"] == "P0":
        # P0 ignores every hold parameter: reject them instead of recording values that never ran.
        need(set(a) == {"policy"}, "allowance keys under P0: %r" % sorted(set(a) - {"policy"}))
    else:
        need(_num(a["share"], 0, 1, lo_open=True), "allowance.share=%r" % (a["share"],))
        need(_num(a["release_hour"], 0, 23, integer=True), "allowance.release_hour=%r" % (a["release_hour"],))
        need(_num(a["d0"], 0), "allowance.d0=%r" % (a["d0"],))
        need(_num(a["floor"], 0, integer=True), "allowance.floor=%r" % (a["floor"],))
        need(a["protect"] is None or (isinstance(a["protect"], list) and all(isinstance(s, str) for s in a["protect"])),
             "allowance.protect=%r" % (a["protect"],))
    d = p["deferral"]
    if d is not None:
        need(d["section"] in ALLOWANCE_SECTIONS, "deferral.section=%r" % (d["section"],))
        need(_num(d["hours"], 0, lo_open=True), "deferral.hours=%r" % (d["hours"],))
        need(_num(d["override"], 0, lo_open=True), "deferral.override=%r" % (d["override"],))
        need(d["max_late_days"] is None or _num(d["max_late_days"], 0), "deferral.max_late_days=%r" % (d["max_late_days"],))
    c = p["c2_shadow"]
    if c is not None:
        need(_num(c["E"], 1, integer=True) and _num(c["D"], 1, integer=True), "c2_shadow.E/D=%r/%r" % (c["E"], c["D"]))
        need(_num(c["m"], 1) and _num(c["addcap"], 0), "c2_shadow.m/addcap=%r/%r" % (c["m"], c["addcap"]))
    if p["c7d0"] is not None:
        need(isinstance(p["c7d0"]["legacy_verified"], bool), "c7d0.legacy_verified=%r" % (p["c7d0"]["legacy_verified"],))


def guard_output(path: str, overwrite: bool = False, allow_repo: bool = False) -> None:
    """Refuse to overwrite a file or to write inside a Git work tree: outputs built from an export are private."""
    full = os.path.realpath(path)      # physical path: a junction or symlink into a work tree must not escape the check
    if os.path.lexists(path) and not overwrite:
        raise SystemExit("refusing to overwrite %s (pass --overwrite)" % full)
    if os.path.exists(full) and os.stat(full).st_nlink > 1:
        # A hard link can share its inode with a file inside a work tree, where realpath cannot see it.
        raise SystemExit("refusing to overwrite %s: it has several hard links" % full)
    d = os.path.dirname(full)
    while not allow_repo:
        if os.path.exists(os.path.join(d, ".git")):
            raise SystemExit("refusing to write private output inside the Git work tree %s (use a private directory, "
                             "or --allow-repo-output for synthetic fixtures)" % d)
        parent = os.path.dirname(d)
        if parent == d:
            break
        d = parent


class Evidence:
    """Lagged concept evidence: answers from prior local days only, within 21 days (the #160 definition)."""

    def __init__(self, day_of):
        self.by: dict[tuple, list] = defaultdict(list)
        self.day_of = day_of
        self.cache: dict[tuple, str] = {}

    def add(self, t: float, key: str, item: str, ok: bool, concept: tuple | None) -> None:
        if concept:
            self.by[concept].append((t, key, item, ok))

    def status(self, concept: tuple | None, now: float, e_min: int, d_min: int) -> str:
        if not concept:
            return "none"
        today = self.day_of(now)
        ck = (concept, today, e_min, d_min)
        hit = self.cache.get(ck)
        if hit is not None and now - hit[1] <= 21 * DAY_MS:      # hit[1]: the oldest included answer (window by instant)
            return hit[0]
        ev = [x for x in self.by.get(concept, []) if self.day_of(x[0]) < today and now - x[0] <= 21 * DAY_MS]
        if not ev:
            out = "none"
        else:
            per_day: dict[int, list] = defaultdict(list)
            first: dict[tuple, bool] = {}
            for t, key, item, ok in ev:
                per_day[self.day_of(t)].append(ok)
                first.setdefault((self.day_of(t), key, item), ok)
            fail_recent = any(not all(v) for d, v in per_day.items() if today - d <= 7)
            acc = sum(first.values()) / len(first)
            if fail_recent or acc < 0.8:
                out = "weak"
            else:
                items = {(k, i) for (d, k, i), ok in first.items() if ok}
                days = {d for d, v in per_day.items() if all(v)}
                out = "est" if len(items) >= e_min and len(days) >= d_min and acc >= 0.9 else "prog"
        self.cache[ck] = (out, min((x[0] for x in ev), default=math.inf))
        return out


class Sim:
    def __init__(self, world: dict, policy: dict | None, seed: int):
        if world.get("format") != WORLD_FORMAT:
            raise ValueError("unsupported world format: %r" % world.get("format"))
        self.w = world
        self.p = merged(policy)
        self.seed = seed
        self.tz = TzTable(world)
        self.decks = {d["id"]: d for d in world["decks"]}
        self.state: dict[tuple, dict] = {}
        for s in world["states"]:
            self.state[(s["key"], s["item"])] = {k: s[k] for k in ("s", "d", "due", "last", "reps", "lapses", "phase")}
        self.dues: list = sorted((x["due"], k) for k, x in self.state.items() if x["phase"] != "New")
        self.paid = set(world.get("paid_charges", []))
        self.charge_day: Counter = Counter()      # local day -> charged introductions (all sections + external)
        # The cutoff day's earlier charges (sections and external reservations) already consumed part of its allowance.
        self.charge_day[self.day(world["start_ms"])] += int(world.get("charged_today", 0))
        self.section_intro_day: dict[str, int] = dict(world.get("last_intro_day", {}))
        self.daily_reviews: Counter = Counter({int(k): v for k, v in world.get("daily_reviews", {}).items()})
        self.ext_limited_days: set = set()
        self.ev = Evidence(self.day)
        self.own: dict[tuple, list] = defaultdict(list)
        self.last_any: dict[tuple, list] = defaultdict(list)   # (section, item) -> [(t, key)] for cross-mode spacing
        self.learn = {"dates": defaultdict(set), "since": defaultdict(list), "index": 0}
        self.learned: set = set()
        self.section_of_key = {}
        self.deck_of_key = {}
        for d in world["decks"]:
            for it in d["items"]:
                self.section_of_key[it["key"]] = d["section"]
                self.deck_of_key.setdefault(it["key"], d["id"])
        for h in sorted(world.get("history", []), key=lambda h: h["t"]):
            self._observe_history(h)
        self.ordinal: Counter = Counter()
        self.records: list = []
        self.sessions: list = []
        self.deferred_open: dict[tuple, float] = {}
        self.deferred_events: list = []
        self.fresh_seen: dict[str, tuple] = {}     # section -> (session index, distinct uncharged fresh charge keys)
        self.session_index = -1
        self.last_session_day: dict[str, int] = {k: int(v) for k, v in world.get("last_session_day", {}).items()}
        self.used_decks = {s["deck"] for s in world["sessions"]}
        self.advanced: dict[str, str] = {}
        # c7d0 evidence store (MODELLED ids/verification): concept -> asOf rows; (section, item) -> target history.
        self.c7 = self.p.get("c7d0")
        self.c7_rows: dict[tuple, list] = defaultdict(list)
        self.c7_hist: dict[tuple, list] = defaultdict(list)
        self.c7_ver: Counter = Counter()
        self.c7_id = 0
        self.c7_nk: dict[tuple, set] = defaultdict(set)
        for ck, c in world.get("concepts", {}).items():
            key, item = ck.split("\u001f", 1)
            self.c7_nk[(self.section_of_key.get(key), c)].add(item)
        if self.c7 is not None:
            for h in sorted(world.get("history", []), key=lambda h: h["t"]):
                self._c7_add(h["key"], h["item"], h["t"], h.get("grade", 3 if h["ok"] else 1), h.get("prompt"),
                             bool(self.c7.get("legacy_verified", False)))

    # ----- time -----
    def day(self, t: float) -> int:
        return self.tz.day(t)

    def hour(self, t: float) -> float:
        return self.tz.hour(t)

    def weekday(self, t: float) -> int:
        return (self.day(t) + 3) % 7      # 1970-01-01 was a Thursday; Monday = 0

    # ----- history-derived bookkeeping -----
    def _observe_history(self, h: dict) -> None:
        key, item, ok, t = h["key"], h["item"], h["ok"], h["t"]
        self.own[(key, item)].append((t, ok))
        sec = self.section_of_key.get(key)
        if sec:
            self.last_any[(sec, item)].append((t, key))
        self.ev.add(t, key, item, ok, self._concept(key, item))
        self._learned_update(key, item, ok, t)

    def _concept(self, key: str, item: str) -> tuple | None:
        c = self.w.get("concepts", {}).get(key + "\u001f" + item)
        return (self.section_of_key.get(key), c) if c else None

    # ----- c7d0 (#162) -----
    C7_SECTIONS = ("grammar", "counters")
    C7_PRODUCTION = ("CounterType", "CounterExpression", "CounterReading")

    def _c7_production(self, mode: str, prompt: str | None) -> bool:
        return mode in self.C7_PRODUCTION or (mode == "Grammar" and prompt == "type")

    def _c7_add(self, key: str, item: str, t: float, grade: int, prompt: str | None, verified: bool) -> None:
        sec = self.section_of_key.get(key)
        if sec not in self.C7_SECTIONS:
            return
        mode = key.split("|")[-1]
        self.c7_id += 1
        concept = self._concept(key, item)
        if concept:
            self.c7_rows[concept].append([item, item, t, self.c7_id, grade, mode,
                                          self._c7_production(mode, prompt), verified])
        self.c7_hist[(sec, item)].append([mode, t, grade, prompt if mode == "Grammar" else None, True])
        if verified and grade >= 3:
            self.c7_ver[(key, item)] += 1

    def _c7_decide(self, deck: dict, it: dict, x: dict, n: dict, now: float, prompt: str | None) -> dict:
        """The c7d0 decision for a recorded successful answer. Contexts (cx) are item IDs: Grammar exercise IDs, and
        Counter card IDs shared across that card's modes (ASSUMPTION, pending the reviewed mapping artifact)."""
        key, item = it["key"], it["id"]
        concept = self._concept(key, item)
        lo = now - 24 * DAY_MS
        rows = [r for r in self.c7_rows.get(concept, ()) if r[2] >= lo] if concept else []
        row = dict(T=int(now), hw=self.c7_id, target=dict(stack=key.split("|")[0], item=item, mode=deck["mode"]),
                   targetCx=item, cid=concept[1] if concept else None, mapping="ok" if concept else "unmapped",
                   contexts=sorted(self.c7_nk.get(concept, set()) | {item}) if concept else [],
                   production=self._c7_production(deck["mode"], prompt), prompt=prompt,
                   pm=1 if started(x) else 0, ph=x["phase"] if x else None, pl=int(x["last"]) if x and x.get("last") is not None else None,
                   vr=x["reps"] if x else 0, grade=3, postPhase=n["phase"],
                   b=interval_days(n["s"]) if n["phase"] == "Review" else None, bd=int(n["due"]),
                   priorSameKeyVerifiedSuccesses=self.c7_ver[(key, item)],
                   targetHistory=self.c7_hist.get((deck["section"], item), []), asOf=rows)
        return c2_shadow.decide(row)   # UTC dates / elapsed time (owner decision, #165 comment 7489844620)

    def _learned_update(self, key: str, item: str, ok: bool, t: float) -> None:
        lk = self.w.get("learned_key")
        if not lk or key.split("|")[0] != lk.split("|")[0]:
            return
        self.learn["index"] += 1
        if key != lk:
            return
        if ok:
            self.learn["dates"][item].add(self.day(t))
            self.learn["since"][item].append((t, self.learn["index"]))
        else:
            self.learn["since"][item] = []
        since = self.learn["since"][item]
        spaced = len(since) >= 2 and since[-1][0] - since[0][0] >= 600_000 and since[-1][1] - since[0][1] - 1 >= 10
        if len(self.learn["dates"][item]) >= 2 or (self.w.get("unlock_rule") == "SpacedSameDay" and spaced):
            self.learned.add(item)

    # ----- eligibility -----
    def gate_ok(self, it: dict) -> bool:
        for g in it.get("gate", []):
            kind = g[0]
            if kind == "solid" and not solid(self.state.get((g[1], g[2]))):
                return False
            if kind == "review":
                x = self.state.get((g[1], g[2]))
                if not (x and x["phase"] == "Review"):
                    return False
            if kind == "learned" and g[1] not in self.learned:
                return False
            if kind == "count_solid" and sum(solid(self.state.get((g[1], i))) for i in g[2]) < g[3]:
                return False
        return True

    def split(self, deck: dict) -> tuple[list, list]:
        seen, fresh = [], []
        for it in deck["items"]:
            if it.get("scoped") is False:      # outside the section's selected scope: the app serves neither reviews nor new
                continue
            x = self.state.get((it["key"], it["id"]))
            if started(x):
                seen.append(it)
            elif it.get("new_ok", True) and self.gate_ok(it):
                fresh.append(it)
        return seen, fresh

    # ----- allowance -----
    def ext_backlog(self, now: float) -> int:
        """Unserved sections' dues (Reading): held at most at their count at the export cutoff. The model never answers
        them, so letting later dues accumulate would saturate the backlog factor in every arm; the cap assumes the learner
        keeps that section at its cutoff backlog."""
        dues = self.w.get("backlog_dues", [])
        return min(bisect.bisect_right(dues, now), bisect.bisect_right(dues, self.w["start_ms"]))

    def due_count(self, now: float) -> int:
        return bisect.bisect_right(self.dues, (now, (chr(0x10FFFF),))) + self.ext_backlog(now)

    def capacity(self, today: int) -> int:
        # Simulated days lack the unserved sections' answers that the app's capacity counts: add their observed mean.
        extra = self.w.get("unserved_daily", 0.0)
        first = self.day(self.w["start_ms"])
        # Only study days get the extra: a rest day answers no Reading either, and the app's median skips it.
        act = sorted(v + (extra if today - i > first else 0)
                     for i, v in ((i, self.daily_reviews.get(today - i, 0)) for i in range(1, 15)) if v > 0)
        if not act:
            return 40
        n = len(act)
        med = act[n // 2] if n % 2 else (act[n // 2 - 1] + act[n // 2]) / 2
        return max(self.w["allowance"].get("min_capacity", 40), int(med))

    def allowance(self, now: float) -> tuple[int, int]:
        a = self.w["allowance"]
        level = a["week"][self.weekday(now)]
        factor = {"F": 1.0, "L": 0.5, "O": 0.0}[level]
        today = self.day(now)
        due, cap = self.due_count(now), self.capacity(today)
        def rounded(b: float) -> int:
            scaled = a["base"] * factor * b
            return math.ceil(scaled) if level == "L" else math.floor(scaled + 0.5)     # Kotlin roundToInt is half-up
        total = rounded(min(1.0, max(0.0, 2 - due / cap)))
        if total < rounded(min(1.0, max(0.0, 2 - (due - self.ext_backlog(now)) / cap))):
            self.ext_limited_days.add(today)     # the unmodelled sections' backlog alone lowered the allowance
        return total, max(0, total - self.charge_day[today])

    def fresh_charged(self, section: str) -> int:
        """Distinct uncharged charge keys of eligible fresh items in [section]'s used decks, at this session's start."""
        hit = self.fresh_seen.get(section)
        if hit and hit[0] == self.session_index:
            return hit[1]
        keys = set()
        for d in self.w["decks"]:
            if d["section"] != section or d["id"] not in self.used_decks:
                continue
            _, fresh = self.split(d)
            keys.update(it["charge"] for it in fresh if it.get("charge") and it["charge"] not in self.paid)
        self.fresh_seen[section] = (self.session_index, len(keys))
        return len(keys)

    def held(self, section: str, now: float, total: int) -> int:
        """P1/P2 hold-back for other sections. A section that never introduced anything has an infinite gap, so a
        never-introduced W is protected only when S has introduced something; "active" means a session (any kind,
        even empty or extra) started on one of the last 7 local days."""
        pol = self.p["allowance"]
        if pol["policy"] == "P0" or self.hour(now) >= pol["release_hour"]:
            return 0
        today = self.day(now)
        per = max(1, math.floor(pol["share"] * total))
        mine = today - self.section_intro_day.get(section, NEVER)
        sections = self.w.get("allowance_sections", [])
        protect = pol.get("protect")
        if protect is not None and not set(protect) <= set(sections):
            raise ValueError("protect names unknown sections: %r" % sorted(set(protect) - set(sections)))
        hold = 0
        for w in sections:
            if w == section or self.section_intro_day.get(w) == today or (protect is not None and w not in protect):
                continue
            if not 0 <= today - self.last_session_day.get(w, NEVER) <= 7:
                continue
            gap = today - self.section_intro_day.get(w, NEVER)
            if pol["policy"] == "P2" and not (gap > mine and gap >= pol["d0"]):
                continue
            hold += min(per, self.fresh_charged(w))
        return hold

    # ----- answers -----
    def p_correct(self, deck: dict, key: str, x: dict | None, now: float, status: str) -> float:
        m = self.w["answers"].get(deck["agroup"]) or self.w["answers"]["default"]
        if not started(x):
            return m["new"].get(key.split("|")[-1], m["new"].get("*", 0.85))
        el = (now - x["last"]) / DAY_MS
        if el < 1:
            return m["same_day"]
        r = retrievability(x["s"], el)
        if self.p["answers"] == "M1":
            return r
        z = m["a"] + m["b"] * logit(r)
        if self.p["answers"] == "M3":
            z += {"est": self.p["ctau"], "weak": -self.p["ctau"]}.get(status, 0.0)
        return sig(z)

    # ----- queue -----
    def urgency(self, x: dict, now: float) -> float:
        return (now - x["due"]) / max(3_600_000.0, x["due"] - x["last"])

    def defer_hit(self, deck: dict, it: dict, now: float) -> bool:
        d = self.p["deferral"]
        if not d or deck["section"] != d["section"]:
            return False
        lim = now - d["hours"] * 3_600_000
        return any(t >= lim and k != it["key"] for t, k in self.last_any.get((deck["section"], it["id"]), ()))

    def build(self, deck: dict, now: float, budget: int, extra: bool, rng: Rng, sidx: int) -> tuple[list, dict]:
        seen, fresh = self.split(deck)
        info = {"fresh_eligible": sum(1 for it in fresh if it.get("charge") and it["charge"] not in self.paid), "deferred": 0, "deferred_due": 0}
        noise = deck.get("noise", 0.3)
        st = lambda it: self.state[(it["key"], it["id"])]
        scored = [(it, self.urgency(st(it), now) + noise * (rng.random() * 2 - 1)) for it in seen]
        due = [it for it, _ in sorted((p for p in scored if st(p[0])["due"] <= now), key=lambda p: -p[1])]
        upcoming = [it for it, _ in sorted((p for p in scored if st(p[0])["due"] > now), key=lambda p: -p[1])]
        if deck.get("shuffle_fresh", True):
            rng.shuffle(fresh)
        if self.p["concept"] == "C1" and deck.get("concepts"):
            rank = {"prog": 0, "est": 0, "none": 1, "weak": 2}
            e = self.p["evidence"]
            keyed = sorted(fresh, key=lambda it: (rank[self.ev.status(self._concept(it["key"], it["id"]), now, e["E"], e["D"])],
                                                  h01("tie", self.seed, it["key"], it["id"])))
            per: Counter = Counter()
            first, rest = [], []
            for it in keyed:
                c = self._concept(it["key"], it["id"])
                (first if per[c] < 2 else rest).append(it)
                per[c] += 1
            fresh = first + rest
        dpol = self.p["deferral"]
        if dpol and deck["section"] == dpol["section"]:
            would_serve = {id(it) for it in (fresh if extra else fresh[:budget])}
            keep_due, held_due = [], []
            cap = dpol.get("max_late_days")
            for it in due:
                late_ok = cap is None or now - st(it)["due"] < cap * DAY_MS
                (held_due if self.defer_hit(deck, it, now) and late_ok and self.urgency(st(it), now) < dpol.get("override", 0.5)
                 else keep_due).append(it)
            keep_f, held_f = [], []
            for it in fresh:
                (held_f if self.defer_hit(deck, it, now) else keep_f).append(it)
            due = keep_due
            fresh = keep_f + held_f       # deferred fresh items go last: used only when nothing else is eligible
            usable_f = keep_f if extra else keep_f[:budget]
            if not due and not usable_f:   # work conservation: never leave a session empty because of deferral
                due = held_due
            elif held_due:
                upcoming = upcoming + held_due
        q = self._queue(deck, due, fresh, upcoming, budget, extra, rng)
        if dpol and deck["section"] == dpol["section"]:
            # A deferral counts only when the held item is finally omitted from this session's queue; held items served
            # by work conservation or after the kept ones are not deferred, nor are fresh items beyond the budget anyway.
            served = {id(it) for it in q}
            om_due = [it for it in held_due if id(it) not in served]
            om_f = [it for it in held_f if id(it) not in served and id(it) in would_serve]
            info["deferred"] = len(om_due) + len(om_f)
            info["deferred_due"] = len(om_due)
            for it in om_due:     # omitted fresh items stay unintroduced, so only omitted due reviews are tracked
                self.deferred_open.setdefault((it["key"], it["id"]), now)
        return q, info

    def _queue(self, deck: dict, due: list, fresh: list, upcoming: list, budget: int, extra: bool, rng: Rng) -> list:
        if extra:
            lim = max(deck.get("extra_limit", 10), self.w.get("practice_minimum", 10))
            nl = deck.get("extra_new_limit")
            return (due + (fresh if nl is None else fresh[:nl]) + upcoming)[:lim]
        new = fresh[:budget]
        if not deck.get("interleave", True):
            return due + new
        q, a, b = [], list(due), list(new)
        while a or b:
            q.append(a.pop(0) if (a and (not b or rng.randrange(len(a) + len(b)) < len(a))) else b.pop(0))
        return q

    def deck_for(self, did: str) -> dict:
        """Planned deck, or (policy "advance") the next level's deck once the planned one has no eligible new item."""
        while self.p.get("advance") and did in self.advanced:
            did = self.advanced[did]
        deck = self.decks[did]
        nxt = deck.get("next")
        if self.p.get("advance") and nxt in self.decks:
            gate = self.decks.get(deck.get("advance_when", did), deck)
            if not self.split(gate)[1] and not any(it.get("new_ok", True) and not started(self.state.get((it["key"], it["id"])))
                                                   for it in gate["items"]):
                self.advanced[did] = nxt
                self.used_decks.add(nxt)
                self.fresh_seen.clear()
                return self.deck_for(nxt)
        return deck

    # ----- run -----
    def _set_state(self, k: tuple, n: dict) -> None:
        old = self.state.get(k)
        if old is not None and old["phase"] != "New":
            i = bisect.bisect_left(self.dues, (old["due"], k))
            if i < len(self.dues) and self.dues[i] == (old["due"], k):
                self.dues.pop(i)
        self.state[k] = n
        if n["phase"] != "New":
            bisect.insort(self.dues, (n["due"], k))

    def plan(self) -> list:
        """Planned sessions (kind 1) and external charges (kind 0), sorted by (time, kind): externals first on ties."""
        cyc = self.w["cycle_days"] * DAY_MS
        ev = []
        for k in range(self.p["cycles"]):
            for s in self.w["sessions"]:
                ev.append((s["t"] + (k + 1) * cyc, 1, s))
            for x in self.w.get("external_intros", []):
                ev.append((x["t"] + (k + 1) * cyc, 0, x))
        ev.sort(key=lambda e: (e[0], e[1]))
        return ev

    def _advance(self, now: float) -> None:
        """Process external charges and retention probes due at or before `now`, in time order (externals first on
        ties), so a delayed session or a later answer sees every earlier charge and a probe sees no later answer."""
        while (self._ext and self._ext[0][0] <= now) or (self._probes and self._probes[0] <= now):
            if self._ext and (not self._probes or self._ext[0][0] <= self._probes[0]):
                t, x = self._ext.pop(0)
                self.charge_day[self.day(t)] += x["count"]
            else:
                t = self._probes.pop(0)
                self.probes.append((t, self.probe(t)))

    def run(self) -> "Sim":
        e = self.p["evidence"]
        plan = self.plan()
        origin = self.w["start_ms"]
        horizon = origin + self.p["cycles"] * self.w["cycle_days"] * DAY_MS
        self.horizon = horizon
        self._probes = [origin + k * PROBE_DAYS * DAY_MS for k in range(1, 1 + int((horizon - origin) // (PROBE_DAYS * DAY_MS)))]
        self._ext = [(t, x) for t, kind, x in plan if kind == 0]
        plan = [(t, kind, x) for t, kind, x in plan if kind == 1]
        self.probe_cohort = {k for k, x in self.state.items() if started(x) and k[0] in self.deck_of_key}
        self.backlog_days: list = []     # (local day, {section: started items due at the day's first session})
        self.probes: list = []           # (probe time, {section: mean modelled P(correct) of the cutoff cohort})
        self.confirm_n: Counter = Counter()   # unrecorded same-session confirmations per section
        clock = 0                        # end of the previous session: a session never starts before it (cycled plans overlap)
        for si, (now, kind, s) in enumerate(plan):
            self.session_index = si
            now = max(now, clock)
            self._advance(now)
            today = self.day(now)
            if not self.backlog_days or self.backlog_days[-1][0] != today:
                self.backlog_days.append((today, self.backlog(now)))
            start = now
            deck = self.deck_for(s["deck"])
            sec = deck["section"]
            self.last_session_day[sec] = today
            total, remaining = self.allowance(now)
            hold = 0 if s["extra"] else self.held(sec, now, total)
            budget = max(0, remaining - hold)
            rng = Rng("queue", self.seed, si)
            q, info = self.build(deck, now, budget, s["extra"], rng, si)
            floor = self.p["allowance"].get("floor", 0)
            if hold and not q and floor and remaining > budget and info["fresh_eligible"]:
                # Work-conserving floor: the hold never empties a session that the shared allowance could fill.
                budget = min(remaining, floor)
                hold = remaining - budget
                q, info = self.build(deck, now, budget, s["extra"], Rng("queue", self.seed, si), si)
            cap_ans = s.get("answered") if self.p["attendance"] == "A1" else None
            queue = list(q)
            stage: dict[str, int] = {}
            answered = asked = 0
            srec = []
            confirms = []
            while queue and (cap_ans is None or answered < cap_ans):
                it = queue.pop(0)
                self._advance(now)
                aday = self.day(now)          # an answer after local midnight belongs to the next day
                k = (it["key"], it["id"])
                x = self.state.get(k)
                is_new = not started(x)
                concept = self._concept(it["key"], it["id"])
                status = self.ev.status(concept, now, e["E"], e["D"]) if concept else "none"
                prompt = None
                if deck.get("prompts") == "alternate":
                    prompt = "choose" if asked % 2 == 0 else "type"
                asked += 1
                p = self.p_correct(deck, it["key"], x, now, status)
                self.ordinal[k] += 1
                ok = h01("ans", self.seed, it["key"], it["id"], self.ordinal[k]) < p
                s0 = stage.get(it["id"], 0)
                alone = not queue
                record = True
                if not ok:
                    if alone:
                        stage.pop(it["id"], None)
                    else:
                        stage[it["id"]] = 1
                        queue.insert(min(3, len(queue)), it)
                elif s0 == 1:
                    if alone:
                        stage.pop(it["id"], None)
                    else:
                        stage[it["id"]] = 2
                        queue.insert(min(7, len(queue)), it)
                elif s0 == 2:
                    stage.pop(it["id"], None)
                    record = False
                answered += 1
                if not record:
                    self.confirm_n[sec] += 1
                    confirms.append((len(srec), it.get("label", it["id"])))   # (recorded answers before it, label)
                    now += 20_000
                    continue
                cap = GUESS_CAP_DAYS if (deck.get("cap_first") or prompt == "choose") else None
                fz = c2_shadow.seed(it["id"], it["key"].split("|")[-1], x["reps"] if x else 0) if self.p.get("fuzz") else None
                n = review(x, 3 if ok else 1, now, cap, fz)
                c7 = None
                if self.c7 is not None and sec in self.C7_SECTIONS:
                    if ok:
                        c7 = self._c7_decide(deck, it, x, n, now, prompt)
                        if self.c7.get("arm") == "applied" and c7["rs"] == "el":   # TEST-ONLY arm: the app stays shadow
                            n = dict(n, due=now + (c7["fa"] if fz is not None else c7["a"]) * DAY_MS)
                    self._c7_add(it["key"], it["id"], now, 3 if ok else 1, prompt, True)
                shadow = None
                c2 = self.p["c2_shadow"]
                if c2 and deck.get("concepts") and ok and not is_new and x["phase"] == "Review":
                    own = self.own[k]
                    lapsed = any((not o) and now - t <= 21 * DAY_MS for t, o in own)
                    if sum(o for _, o in own) >= 2 and not lapsed and self.ev.status(concept, now, c2["E"], c2["D"]) == "est":
                        base = interval_days(n["s"])
                        boosted = min(round(base * c2["m"]), base + c2["addcap"], 365)
                        if boosted > base:
                            shadow = boosted - base
                within = {}
                for hours in (24, 48, 72):
                    lim = now - hours * 3_600_000
                    within[hours] = any(t >= lim and kk != it["key"] for t, kk in self.last_any.get((sec, it["id"]), ()))
                charged = False
                if is_new and it.get("charge") and it["charge"] not in self.paid:
                    self.paid.add(it["charge"])
                    self.charge_day[aday] += 1
                    self.section_intro_day[sec] = aday
                    charged = True
                    self.fresh_seen.pop(sec, None)
                late = 0.0 if is_new else max(0.0, (now - x["due"]) / DAY_MS)
                if k in self.deferred_open:
                    self.deferred_open.pop(k)
                    self.deferred_events.append((sec, late))   # overdue days at answer of a once-deferred review
                el = None if is_new else (now - x["last"]) / DAY_MS
                rep24 = (not is_new) and any(now - t < DAY_MS for t, _ in self.own[k])
                gate_at_answer = self.gate_ok(it) if is_new else None
                self._set_state(k, n)
                self.own[k].append((now, ok))
                self.last_any[(sec, it["id"])].append((now, it["key"]))
                self.ev.add(now, it["key"], it["id"], ok, concept)
                self._learned_update(it["key"], it["id"], ok, now)
                self.daily_reviews[aday] += 1
                r = dict(si=si, t=now, day=aday, sec=sec, deck=deck["id"], mode=deck["mode"], key=it["key"], item=it["id"],
                         label=it.get("label", it["id"]), concept=concept[1] if concept else None, status=status, new=is_new,
                         charged=charged, ok=ok, p=p, late=late, el=el, iv=(n["due"] - now) / DAY_MS, extra=s["extra"],
                         within=within, shadow=shadow, gate=gate_at_answer, rep24=rep24,
                         c7=None if c7 is None else dict(st=c7["st"], rs=c7["rs"], dc=c7["dc"], ef=c7["ef"], b=c7["b"], nx=c7["nx"]))
                self.records.append(r)
                srec.append(r)
                now += 20_000
            self.sessions.append(dict(si=si, t=start, day=today, sec=sec, deck=deck["id"], extra=s["extra"], total=total,
                                      remaining=remaining, hold=hold, budget=budget, cap=cap_ans, fresh_eligible=info["fresh_eligible"],
                                      deferred=info["deferred"], deferred_due=info["deferred_due"], charged=sum(r["charged"] for r in srec), n=len(srec), recs=srec,
                                      confirms=confirms))
            clock = now
        self.end = max(plan[-1][0], clock) if plan else 0
        self._advance(math.inf)   # later probes see the state left by the last session
        return self

    def backlog(self, now: float) -> dict:
        """Started items per section whose due time has passed at `now` (the time-averaged backlog's daily sample)."""
        out: Counter = Counter()
        for (key, _), x in self.state.items():
            if started(x) and x["due"] <= now:
                out[self.section_of_key.get(key)] += 1
        return dict(out)

    def probe(self, t: float) -> dict:
        """Fixed-time retention probe (MODELLED): the mean modelled P(correct) at `t` of the cutoff cohort (items started
        before the simulation) per section, from their current state, without answering or changing anything. The
        cohort and the probe times are policy-independent; the answer model is the run's (M1/M2), without concept shifts."""
        acc: dict = defaultdict(list)
        for k in sorted(self.probe_cohort):
            deck = self.decks[self.deck_of_key[k[0]]]
            acc[deck["section"]].append(self.p_correct(deck, k[0], self.state[k], t, "none"))
        return {sec: statistics.mean(v) for sec, v in acc.items()}


def metrics(sim: Sim) -> dict:
    """Aggregate, learner-free metrics for one run (all MODELLED)."""
    M: dict[str, float] = {}
    recs, sessions = sim.records, sim.sessions
    secs = sorted({d["section"] for d in sim.w["decks"]})
    days = sorted({s["day"] for s in sessions})
    for sec in secs:
        rs = [r for r in recs if r["sec"] == sec]
        old = [r for r in rs if not r["new"]]
        mature = [r for r in old if r["el"] is not None and r["el"] >= 1]
        M[sec + ".intro"] = sum(r["charged"] for r in rs)
        M[sec + ".intro_extra"] = sum(r["charged"] for r in rs if r["extra"])
        M[sec + ".new_asked"] = sum(r["new"] for r in rs)
        M[sec + ".reviews"] = len(old)
        M[sec + ".late_mean"] = statistics.mean([r["late"] for r in old]) if old else 0.0
        M[sec + ".lapse_exp"] = sum(1 - r["p"] for r in mature)
        M[sec + ".lapse_rate"] = M[sec + ".lapse_exp"] / max(1, len(mature))
        ordin = [s for s in sessions if s["sec"] == sec and not s["extra"] and s["fresh_eligible"] > 0]
        M[sec + ".zero_share"] = sum(1 for s in ordin if s["budget"] == 0) / max(1, len(ordin))
        M[sec + ".held_share"] = sum(1 for s in ordin if s["hold"] > 0 and s["remaining"] > 0 and s["budget"] < s["remaining"]) / max(1, len(ordin))
        M[sec + ".held_empty"] = sum(1 for s in ordin if s["hold"] > 0 and s["n"] == 0 and s["remaining"] > s["budget"]
                                     and s["cap"] != 0)
        end = max(sim.end, sim.horizon)   # the nominal horizon, unless the last cycled session ran past it
        M[sec + ".backlog_end"] = sum(1 for (key, _), x in sim.state.items()
                                      if sim.section_of_key.get(key) == sec and started(x) and x["due"] <= end)
        # Time-averaged backlog: mean over the simulated days *with a session* of the section's overdue started items at
        # the day's first session. Unlike backlog_end, postponing dues past the horizon cannot hide a backlog carried
        # during the run.
        M[sec + ".backlog_mean"] = statistics.mean([b.get(sec, 0) for _, b in sim.backlog_days]) if sim.backlog_days else 0.0
        M[sec + ".due_next28"] = sum(1 for (key, _), x in sim.state.items() if sim.section_of_key.get(key) == sec
                                     and started(x) and end < x["due"] <= end + 28 * DAY_MS)
        for t, pr in sim.probes:
            if sec in pr:
                M["%s.probe%d" % (sec, round((t - sim.w["start_ms"]) / DAY_MS))] = 100 * pr[sec]
        # Repetitive reviews (primary sanity metric for c7d0): recorded review answers of an item already answered in
        # the previous 24 h (same-session re-asks included), plus unrecorded same-session confirmations, plus other
        # recorded review answers whose concept is already established under the policy-independent #160 evidence.
        r24 = sum(1 for r in old if r["rep24"])
        M[sec + ".rep24"] = r24 + sim.confirm_n[sec]
        M[sec + ".rep_est"] = sum(1 for r in old if not r["rep24"] and r["status"] == "est")
        M[sec + ".repetitive"] = M[sec + ".rep24"] + M[sec + ".rep_est"]
        intro_days = sorted({r["day"] for r in rs if r["charged"]})
        start = sim.w.get("last_intro_day", {}).get(sec)
        M[sec + ".never_intro"] = int(start is None and not intro_days)
        gaps = []
        for d in days:
            prev = [x for x in intro_days if x <= d]
            # A section without any earlier introduction is measured from the first simulated day, so that complete
            # starvation shows growing gaps rather than none (never_intro flags it).
            last = prev[-1] if prev else (start if start is not None else days[0])
            gaps.append(d - last)
        M[sec + ".gap_mean"] = statistics.mean(gaps) if gaps else 0.0
        M[sec + ".gap_max"] = max(gaps) if gaps else 0
        M[sec + ".stale7_days"] = sum(1 for g in gaps if g >= 7)
        if sim.p["c2_shadow"]:
            M[sec + ".c2_shadow_n"] = sum(1 for r in rs if r["shadow"])
            M[sec + ".c2_shadow_days"] = sum(r["shadow"] or 0 for r in rs)
        if sim.c7 is not None and sec in Sim.C7_SECTIONS:
            M.update(_c7_metrics(sim, sec, rs, sessions))
    by_day: dict[int, Counter] = defaultdict(Counter)
    for r in recs:
        if r["charged"]:
            by_day[r["day"]][r["sec"]] += 1
    M["days_with_intro"] = len(by_day)
    M["single_section_days"] = sum(1 for c in by_day.values() if len(c) == 1)
    last_total: dict[int, tuple] = {}
    for s in sessions:
        last_total[s["day"]] = (s["total"], sim.charge_day[s["day"]])
    M["unused_per_day"] = statistics.mean([max(0, t - c) for t, c in last_total.values()]) if last_total else 0.0
    # Days on which only the unmodelled sections' (Reading) backlog lowered the allowance: a nonzero value makes an
    # allowance comparison inconclusive (SKILL.md).
    M["ext_backlog_days"] = len(sim.ext_limited_days)
    M["intro_total"] = sum(r["charged"] for r in recs)
    M["repetitive"] = sum(M.get(s + ".repetitive", 0) for s in REPETITIVE_SECTIONS)
    M["backlog_mean"] = statistics.mean([sum(b.values()) for _, b in sim.backlog_days]) if sim.backlog_days else 0.0
    for t, _ in sim.probes:
        d = round((t - sim.w["start_ms"]) / DAY_MS)
        vals = [(len([k for k in sim.probe_cohort if sim.section_of_key.get(k[0]) == s]), M.get("%s.probe%d" % (s, d)))
                for s in REPETITIVE_SECTIONS]
        n = sum(c for c, v in vals if v is not None)
        if n:
            M["gc.probe%d" % d] = sum(c * v for c, v in vals if v is not None) / n
    dpol = sim.p["deferral"]
    dsec = dpol["section"] if dpol else "counters"
    cr = [r for r in recs if r["sec"] == dsec]
    for h in (24, 48, 72):
        M["%s.within%d" % (dsec, h)] = sum(r["within"][h] for r in cr) / max(1, len(cr))
    lat = [d for s, d in sim.deferred_events if s == dsec]
    M[dsec + ".deferred_n"] = len(lat)
    M[dsec + ".deferred_late_mean"] = statistics.mean(lat) if lat else 0.0
    M[dsec + ".deferred_late_max"] = max(lat) if lat else 0.0
    M[dsec + ".deferred_unresolved"] = len(sim.deferred_open)
    M[dsec + ".deferred_unresolved_overdue"] = statistics.mean(
        [(sim.end - sim.state[k]["due"]) / DAY_MS for k in sim.deferred_open]) if sim.deferred_open else 0.0
    if sim.c7 is not None:
        M.update(_c7_telemetry(sim))
    return M


# c2s-7 §9 byte bounds of exported rows (MODELLED telemetry size; answered_attempt rows are not counted here).
C7_BYTES = dict(shadow_concept=682, shadow_capture=683, session_start=352)
C7_RETENTION_EVENTS, C7_RETENTION_DAYS = 40_000, 180


def _c7_metrics(sim: Sim, sec: str, rs: list, sessions: list) -> dict:
    """c7d0 decision distribution and MODELLED §10 qualification for one section. A date qualifies when it has an
    evaluable row (rs not pm/ck, st not v/u/a, nx = 0) and the modelled ledger covers [D-23, D+1]: coverage starts on
    the first simulated UTC day (no prospective ledger gaps or admission losses are modelled). Dates are UTC dates of
    the answer instant, like C2 decisions (#165), not the learner's local days. O6-a needs 28 qualifying
    dates with >= 200 evaluable and >= 30 el rows; `o6_day` is the first simulated day index where it holds (-1 never)."""
    M: dict[str, float] = {}
    dec = [r for r in rs if r["c7"] is not None]
    p = sec + ".c7."
    M[p + "n"] = len(dec)
    for st in ("e", "p", "w", "n", "s", "u"):
        M[p + "st_" + st] = sum(r["c7"]["st"] == st for r in dec) / max(1, len(dec))
    for rs_ in ("nr", "fr", "sd", "if", "tu", "tw", "sm", "um", "ne", "si", "cg", "fc", "el"):
        M[p + "rs_" + rs_] = sum(r["c7"]["rs"] == rs_ for r in dec) / max(1, len(dec))
    el = [r for r in dec if r["c7"]["rs"] == "el"]
    M[p + "el_n"] = len(el)
    M[p + "dc_mean"] = statistics.mean([r["c7"]["dc"] for r in el]) if el else 0.0
    M[p + "ef_mean"] = statistics.mean([r["c7"]["ef"] for r in el]) if el else 0.0
    day0 = int(sessions[0]["t"] // DAY_MS) if sessions else 0
    by_day: dict[int, list] = defaultdict(list)
    for r in dec:
        if r["c7"]["rs"] not in ("pm", "ck") and r["c7"]["st"] not in ("v", "u", "a") and r["c7"]["nx"] == 0:
            by_day[int(r["t"] // DAY_MS)].append(r)     # UTC dates, as C2 decisions (#165)
    # D+1 must lie inside the modelled run: a date whose next UTC day is not fully simulated cannot qualify yet.
    end = max(getattr(sim, "end", 0) or 0, getattr(sim, "horizon", 0) or 0)
    qdates = sorted(d for d in by_day if d - 23 >= day0 and (d + 2) * DAY_MS <= end)
    M[p + "qual_dates"] = len(qdates)
    M[p + "eval_rows"] = sum(len(by_day[d]) for d in qdates)
    M[p + "eval_el"] = sum(r["c7"]["rs"] == "el" for d in qdates for r in by_day[d])
    o6, nd, ne, nel = -1, 0, 0, 0
    for d in qdates:
        nd += 1
        ne += len(by_day[d])
        nel += sum(r["c7"]["rs"] == "el" for r in by_day[d])
        if nd >= 28 and ne >= 200 and nel >= 30:
            o6 = d - day0
            break
    M[p + "o6_day"] = o6
    # Concept concentration: answers whose concept was already answered earlier in the same session.
    rep = tot = 0
    for s in sessions:
        if s["sec"] != sec:
            continue
        seen = set()
        for r in s["recs"]:
            if r["concept"]:
                tot += 1
                rep += r["concept"] in seen
                seen.add(r["concept"])
    M[p + "concept_repeat"] = rep / max(1, tot)
    return M


def _c7_telemetry(sim: Sim) -> dict:
    """MODELLED telemetry volume: every recorded answer is one answered_attempt event; Grammar/Counters successes add a
    shadow_concept row; every session adds session_start; Grammar/Counters sessions add shadow_capture."""
    ev: Counter = Counter()
    by: Counter = Counter()
    per_session = []
    for s in sim.sessions:
        n_sc = sum(1 for r in s["recs"] if r["c7"] is not None)
        cap = 1 if s["sec"] in Sim.C7_SECTIONS else 0
        e = 1 + len(s["recs"]) + n_sc + cap
        ev[s["day"]] += e
        b = C7_BYTES["session_start"] + n_sc * C7_BYTES["shadow_concept"] + cap * C7_BYTES["shadow_capture"]
        by[s["day"]] += b
        per_session.append(e)
    days = max(1, len(ev))
    return {"tele.events_day_mean": sum(ev.values()) / days, "tele.events_day_max": max(ev.values()) if ev else 0,
            "tele.shadow_bytes_day_mean": sum(by.values()) / days, "tele.shadow_bytes_day_max": max(by.values()) if by else 0,
            "tele.events_session_max": max(per_session) if per_session else 0,
            "tele.retained_days": min(C7_RETENTION_DAYS, C7_RETENTION_EVENTS * days / max(1, sum(ev.values())))}


def observed(world: dict, section: str = "counters") -> dict:
    """OBSERVED counterparts of `metrics` over the export window (the last `cycle_days` before `start_ms`), from the
    world's logged history and planned sessions with the same definitions. Only logged answers are visible:
    lapse/lateness/backlog need FSRS state history the export lacks, so they are not reported here; `intro` counts the
    first logged answer of each charge key (pre-window introductions are excluded), and logged repeats within a session
    replace unlogged successful confirmations."""
    tz = TzTable(world)
    lo = world["start_ms"] - world["cycle_days"] * DAY_MS
    sec_of = {it["key"]: d["section"] for d in world["decks"] for it in d["items"]}
    charge = {(it["key"], it["id"]): it.get("charge") for d in world["decks"] for it in d["items"]}
    deck_sec = {d["id"]: d["section"] for d in world["decks"]}
    paid, seen, last_any = set(), set(), defaultdict(list)
    pre: dict[str, int] = {}        # last charged introduction day per section at or before the window start
    rows = []
    for h in sorted(world.get("history", []), key=lambda h: h["t"]):
        k, sec = (h["key"], h["item"]), sec_of.get(h["key"])
        ch = charge.get(k)
        charged = bool(ch) and ch not in paid
        if ch:
            paid.add(ch)
        new = k not in seen
        seen.add(k)
        if h["t"] <= lo and sec and charged:
            pre[sec] = tz.day(h["t"])
        if h["t"] > lo and sec:
            within = {H: any(t >= h["t"] - H * 3_600_000 and kk != h["key"] for t, kk in last_any[(sec, h["item"])]) for H in (24, 48, 72)}
            rows.append(dict(sec=sec, day=tz.day(h["t"]), new=new, charged=charged, within=within))
        if sec:
            last_any[(sec, h["item"])].append((h["t"], h["key"]))
    # Charged introductions come from the exporter's log-derived events when present: they include answers to items no
    # deck serves any more (deleted Counter cards), which the app still charged (ReviewDao.itemsIntroducedSince).
    ins = [dict(sec=r["sec"], day=r["day"]) for r in rows if r["charged"]]
    if world.get("intro_events") is not None:
        pre = {}
        ins = []
        for e in sorted(world["intro_events"], key=lambda e: e["t"]):
            if e["t"] <= lo:
                pre[e["section"]] = tz.day(e["t"])
            else:
                ins.append(dict(sec=e["section"], day=tz.day(e["t"])))
    days = sorted({tz.day(s["t"]) for s in world["sessions"]})
    M: dict[str, float] = {}
    for sec in sorted(set(deck_sec.values())):
        rs = [r for r in rows if r["sec"] == sec]
        M[sec + ".intro"] = sum(1 for r in ins if r["sec"] == sec)
        M[sec + ".reviews"] = sum(not r["new"] for r in rs)
        intro_days = sorted({r["day"] for r in ins if r["sec"] == sec})
        M[sec + ".never_intro"] = int(sec not in pre and not intro_days)
        gaps = []
        for d in days:
            prev = [x for x in intro_days if x <= d] or ([pre[sec]] if sec in pre else [days[0]])
            gaps.append(d - prev[-1])
        M[sec + ".gap_mean"] = statistics.mean(gaps) if gaps else 0.0
        M[sec + ".gap_max"] = max(gaps) if gaps else 0
        M[sec + ".stale7_days"] = sum(1 for g in gaps if g >= 7)
    by_day: dict[int, Counter] = defaultdict(Counter)
    for r in ins:
        by_day[r["day"]][r["sec"]] += 1
    M["days_with_intro"] = len(by_day)
    M["single_section_days"] = sum(1 for c in by_day.values() if len(c) == 1)
    M["intro_total"] = len(ins)
    cr = [r for r in rows if r["sec"] == section]
    for H in (24, 48, 72):
        M["%s.within%d" % (section, H)] = sum(r["within"][H] for r in cr) / max(1, len(cr))
    return M


def timeline(sim: Sim, title: str) -> str:
    """Learner-readable Markdown timeline (private when the world comes from a learner export)."""
    out = ["# " + title, "", "MODELLED timeline (policy %s, seed %d). Legend: + new, ✓ correct, ✗ again, "
           "↔ same item answered in another mode of this section within 48 h, ~ C2 shadow would extend." % (POLICY_VERSION, sim.seed), ""]
    cur = None
    for s in sim.sessions:
        if s["day"] != cur:
            cur = s["day"]
            out += ["", "## day %d (weekday %d)" % (cur - sim.sessions[0]["day"], (cur + 3) % 7)]
        hdr = "- %s%s: allowance %d/%d%s, %d recorded answers" % (s["deck"], " (extra)" if s["extra"] else "", s["remaining"], s["total"],
                                                                  ", held %d" % s["hold"] if s["hold"] else "", s["n"])
        if s.get("confirms"):
            hdr += " + %d unrecorded confirmations (=)" % len(s["confirms"])
        if s["deferred"]:
            hdr += ", deferred %d" % s["deferred"]
        out.append(hdr)
        items = []
        conf = list(s.get("confirms", []))
        for i, r in enumerate(s["recs"]):
            while conf and conf[0][0] <= i:
                items.append("=" + str(conf.pop(0)[1]))
            mark = ("+" if r["new"] else "") + ("✓" if r["ok"] else "✗") + ("↔" if r["within"][48] else "") + \
                   ("~" if r["shadow"] or (r.get("c7") and r["c7"]["rs"] == "el") else "")
            items.append(mark + str(r["label"]))
        items += ["=" + str(c[1]) for c in conf]
        if items:
            out.append("  " + " · ".join(items))
    return "\n".join(out) + "\n"


def _one(args: tuple) -> dict:
    world, policy, seed = args
    return metrics(Sim(world, policy, seed).run())


def _schedule(args: tuple) -> str:
    """Digest of the applied schedule: what a shadow arm must leave unchanged."""
    world, policy, seed = args
    h = hashlib.sha256()
    for r in Sim(world, policy, seed).run().records:
        h.update(json.dumps([r["t"], r["key"], r["item"], r["ok"], round(r["iv"], 9)]).encode())
    return h.hexdigest()


def shadow_mismatches(world: dict, policy: dict | None, seeds: int, jobs: int = 1) -> list[int] | None:
    """Seeds where a shadow-only arm (c2_shadow, or a c7d0 arm "shadow") changes the applied schedule compared with the
    same policy without it; None when the policy has no shadow component."""
    p = dict(policy or {})
    if p.get("c2_shadow") is None and (p.get("c7d0") is None or p["c7d0"].get("arm", "shadow") != "shadow"):
        return None
    bare = {k: v for k, v in p.items() if k != "c2_shadow"}
    if (p.get("c7d0") or {}).get("arm", "shadow") == "shadow":
        bare.pop("c7d0", None)          # only shadow components are removed; an applied c7d0 stays in both arms
    work = [(world, x, sd) for sd in range(seeds) for x in (p, bare)]
    if jobs <= 1:
        out = [_schedule(w) for w in work]
    else:
        import multiprocessing
        with multiprocessing.Pool(jobs) as pool:
            out = pool.map(_schedule, work)
    return [sd for sd in range(seeds) if out[2 * sd] != out[2 * sd + 1]]


def run_world(world: dict, policy: dict | None, seeds: int, jobs: int = 1) -> list[dict]:
    """Metrics for seeds 0..seeds-1; seeds are paired across policies (same seed, same random streams)."""
    work = [(world, policy, sd) for sd in range(seeds)]
    if jobs <= 1:
        return [_one(w) for w in work]
    import multiprocessing
    with multiprocessing.Pool(jobs) as pool:
        return pool.map(_one, work)


def summarize(rows: list[dict]) -> dict:
    return {k: (statistics.mean(r[k] for r in rows), min(r[k] for r in rows), max(r[k] for r in rows)) for k in rows[0]}


def paired(a: list[dict], b: list[dict]) -> dict:
    """Per metric: the paired deltas a − b (mean, min, max), how many seeds rose/fell/tied, and the relative change of
    the arm means (mean(a) − mean(b)) / mean(b): the guardrail formula; None when the baseline mean is 0 and a's is not."""
    out = {}
    for k in a[0]:
        if k not in b[0]:
            continue
        d = [x[k] - y[k] for x, y in zip(a, b)]
        ma, mb = statistics.mean(x[k] for x in a), statistics.mean(y[k] for y in b)
        rel = (ma - mb) / mb if mb else (0.0 if ma == mb else None)
        out[k] = dict(mean=statistics.mean(d), min=min(d), max=max(d), up=sum(x > 0 for x in d), down=sum(x < 0 for x in d),
                      same=sum(x == 0 for x in d), rel=rel)
    return out


def parse_policy(arg: str) -> tuple[str, dict]:
    """`name=JSON` or `name=@policy.json` (the file form avoids shell quoting of JSON, e.g. in PowerShell)."""
    name, spec = arg.split("=", 1)
    if spec.startswith("@"):
        with open(spec[1:], encoding="utf-8") as f:
            return name, json.load(f)
    return name, json.loads(spec)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("world")
    ap.add_argument("--policy", action="append", default=[], help="name=JSON policy override; repeat (first is baseline)")
    ap.add_argument("--seeds", type=int, default=20)
    ap.add_argument("--jobs", type=int, default=1)
    ap.add_argument("--timeline", help="write a Markdown timeline of seed 0 for each policy to this prefix")
    ap.add_argument("--observed", action="store_true", help="also print OBSERVED metrics of the export window")
    ap.add_argument("--overwrite", action="store_true", help="allow replacing existing timeline files")
    ap.add_argument("--allow-repo-output", action="store_true", help="allow timelines inside a Git work tree (synthetic only)")
    a = ap.parse_args(argv)
    with open(a.world, "rb") as f:
        raw = f.read()
    world = json.loads(raw.decode("utf-8"))
    pols = [parse_policy(s) for s in a.policy] or [("P0", {})]
    names = [n.casefold() for n, _ in pols]      # case-insensitive: timeline files alias on Windows
    if len(set(names)) != len(names):
        raise SystemExit("duplicate policy names: %r" % [n for (n, _), k in zip(pols, names) if names.count(k) > 1])
    for name, pol in pols:
        merged(pol)                      # reject a misspelt policy before any run
        if a.timeline:
            guard_output("%s-%s.md" % (a.timeline, name), a.overwrite, a.allow_repo_output)
    print("# engine %s, world sha256 %s, %d seeds" % (POLICY_VERSION, hashlib.sha256(raw).hexdigest(), a.seeds))
    if a.observed:
        print("## OBSERVED export window (%d days)" % world["cycle_days"])
        for k, v in sorted(observed(world).items()):
            print("  %-34s %10.3f" % (k, v))
    base = None
    for name, pol in pols:
        bad = shadow_mismatches(world, pol, a.seeds, a.jobs)
        if bad:
            raise SystemExit("%s: the shadow arm changed the applied schedule in seeds %s" % (name, bad))
        rows = run_world(world, pol, a.seeds, a.jobs)
        print("##", name, "MODELLED", json.dumps(merged(pol), sort_keys=True))
        if bad is not None:
            print("  shadow identity: applied schedule unchanged in all %d seeds" % a.seeds)
        for k, (m, lo, hi) in sorted(summarize(rows).items()):
            print("  %-34s %10.6g [%g, %g]" % (k, m, lo, hi))
        if base is None:
            base = rows
        else:
            print("  paired vs %s: mean delta [min, max], seeds +rose/-fell/=tied, rel = change of arm means" % pols[0][0])
            for k, d in sorted(paired(rows, base).items()):
                if d["mean"] or d["min"] or d["max"]:
                    rel = "n/a (base 0)" if d["rel"] is None else "%+.4f%%" % (100 * d["rel"])
                    print("  Δ %-32s %+10.6g [%+g, %+g] +%d/-%d/=%d rel %s"
                          % (k, d["mean"], d["min"], d["max"], d["up"], d["down"], d["same"], rel))
        if a.timeline:
            with open("%s-%s.md" % (a.timeline, name), "w", encoding="utf-8") as f:
                f.write(timeline(Sim(world, pol, 0).run(), name))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
