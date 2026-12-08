"""Python reference port of the c7d0 C2 shadow decision (c2s-7 §3-§7; #162), for simulations and JVM cross-checks.

This is a REFERENCE APPROXIMATION, not implementation proof: the production evaluator is the pure `:core` package
`io.github.stopcran.kanji.core.concept` (`C2Evaluator.decide`), driven by `.\\gradlew.bat -PcoreOnly :core:c2Eval
-Pin=<in.jsonl> -Pout=<out.jsonl>`. Feed both the same JSON-lines input and diff the outputs (`--in`/`--out` here).

Input row (one JSON object per line; times in epoch ms):
  T, zone (ignored since the UTC switch; kept for row compatibility), target {stack, item, mode}, targetCx, cid, mv, production, prompt
  (choose|type|null), pm (0/1/2), ph (persisted pre-phase or null), pl (persisted lastReview or null), vr (reps before
  the answer), grade (1-4), postPhase, b (intervalDays of the new stability, null off the day path), bd (queued due),
  priorSameKeyVerifiedSuccesses, targetHistory [[mode, atMs, grade, promptType|null, detailOk]],
  asOf [[item, cx, atMs, id, grade, mode, production, verified]] (item = the review key's item ID; `ni` counts
  distinct items, as in §3.5 and the JVM evaluator), hw, contexts (the full mapped cx inventory of the
  target's concept, as in the JVM `C2Evaluator`; nk = distinct contexts other than targetCx).
  Fallbacks for older rows: `mapping` ("unknown" when mv is explicitly null, "unmapped" when cid or targetCx is
  null, else "ok"; or given explicitly: "ambiguous"), `nk`, else
  nk derived from asOf, which undercounts contexts without lookback rows.
Output: {st, rs, cid, ne, ni, na, nm, ns, nh, nf, nx, nc, np, nd, nk, b, fb, a, fa, dc, ef, da}.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import math
import os
import re
import sys

DAY_MS = 86_400_000
MAX_INTERVAL_DAYS = 36_500
T_MAX = 9_996_846_399_999
MS_MAX = 9_999_999_999_999
POLICY = "c7d0"

# FSRS-5 defaults, retention 0.9 (fc = c1, mirrors core/srs/Fsrs.kt).
W = [0.40255, 1.18385, 3.173, 15.69105, 7.1949, 0.5345, 1.4604, 0.0046, 1.54575, 0.1192,
     1.01925, 1.9395, 0.11, 0.29605, 2.2698, 0.2315, 2.9898, 0.51655, 0.6621]
FACTOR = 19.0 / 81.0
DECAY = -0.5


def round_half_up(x: float) -> int:
    """Kotlin `Double.roundToLong()` (Math.round): floor(x + 0.5); Python's round() is half-even."""
    return math.floor(x + 0.5)


def java_hash(s: str) -> int:
    """Java String.hashCode over UTF-16 code units, as a signed int32."""
    h = 0
    data = s.encode("utf-16-be")
    for i in range(0, len(data), 2):
        h = (31 * h + ((data[i] << 8) | data[i + 1])) & 0xFFFFFFFF
    return h - (1 << 32) if h >= 1 << 31 else h


def seed(item: str, mode: str, reps: int) -> int:
    return java_hash("%s|%s|%d" % (item, mode, reps))


def fuzzed(days: int, s: int | None) -> int:
    """fz = f1: Fsrs.fuzzed."""
    if s is None or days < 3:
        return days
    spread = 0.10 if days < 7 else 0.05
    unit = (((s * -7046029254386353131) % (1 << 64)) >> 11) / float(1 << 53)
    return min(MAX_INTERVAL_DAYS, max(2, round_half_up(days * (1 + spread * (2 * unit - 1)))))


def interval_days(stability: float) -> int:
    raw = stability / FACTOR * (0.9 ** (1 / DECAY) - 1)
    return min(MAX_INTERVAL_DAYS, max(1, round_half_up(raw)))


def _init_d(g: int) -> float:
    return min(10.0, max(1.0, W[4] - math.exp(W[5] * (g - 1)) + 1))


def fsrs_review(x: dict | None, g: int, now: int, cap: float | None = None, fuzz_seed: int | None = None) -> dict:
    """Fsrs.review for grades 1-4. State: phase, s, d, last, due, reps, lapses (ms times)."""
    if x is None or x["phase"] == "New" or x.get("last") is None:
        s = max(W[g - 1], 0.1)
        n = dict(s=min(s, cap) if g > 1 and cap is not None else s, d=_init_d(g))
    else:
        el = max(0.0, (now - x["last"]) / DAY_MS)
        r = (1 + FACTOR * el / x["s"]) ** DECAY if x["s"] > 0 else 0.0
        d0 = x["d"]
        damped = d0 + (-W[6] * (g - 3)) * (10 - d0) / 9
        d = min(10.0, max(1.0, W[7] * _init_d(4) + (1 - W[7]) * damped))
        s0 = x["s"]
        if el < 1.0:
            f = math.exp(W[17] * (g - 3 + W[18]))
            s = max(s0 * (max(f, 1.0) if g >= 3 else f), 0.1)
        elif g == 1:
            s = min(W[11] * d0 ** -W[12] * ((s0 + 1) ** W[13] - 1) * math.exp(W[14] * (1 - r)), s0 / math.exp(W[17] * W[18]))
        else:
            hard = W[15] if g == 2 else 1.0
            easy = W[16] if g == 4 else 1.0
            s = s0 * (1 + math.exp(W[8]) * (11 - d0) * s0 ** -W[9] * (math.exp(W[10] * (1 - r)) - 1) * hard * easy)
        n = dict(s=s, d=d)
    lapse = g == 1 and x is not None and x["phase"] == "Review"
    n.update(last=now, reps=(x["reps"] if x else 0) + 1, lapses=(x["lapses"] if x else 0) + (1 if lapse else 0))
    if g == 1:
        n.update(phase="Learning", due=now + 600_000, b=None, fb=None)
    else:
        b = interval_days(n["s"])
        fb = fuzzed(b, fuzz_seed)
        n.update(phase="Review", due=now + fb * DAY_MS, b=b, fb=fb)
    return n


class Zone:
    """Local dates for a fixed `UTC±HH:MM` offset or an IANA zone (needs tzdata on Windows)."""

    def __init__(self, name: str | None):
        name = name or "UTC"
        m = re.fullmatch(r"UTC(?:([+-])(\d\d):(\d\d))?", name)
        if m:
            sign = -1 if m.group(1) == "-" else 1
            self.fixed = sign * (int(m.group(2) or 0) * 60 + int(m.group(3) or 0)) * 60_000
            self.zone = None
        else:
            from zoneinfo import ZoneInfo
            self.zone, self.fixed = ZoneInfo(name), None

    def day(self, t: int) -> int:
        if self.zone is None:
            return (t + self.fixed) // DAY_MS
        return dt.datetime.fromtimestamp(t / 1000, self.zone).date().toordinal() - dt.date(1970, 1, 1).toordinal()


def _zero(row: dict) -> dict:
    return dict(ne=0, ni=0, na=0, nm=0, ns=0, nh=0, nf=0, nx=0, nc=0, np=0, nd=0, nk=0)


def concept_status(row: dict, day_of) -> tuple[str, dict]:
    """§3-§4: status and exact counts."""
    T, hw, cx = row["T"], row["hw"], row["targetCx"]
    D = day_of(T)
    mapping = row.get("mapping")
    if mapping is None:
        if "mv" in row and row["mv"] is None:
            mapping = "unknown"
        elif row.get("cid") is None or cx is None:
            mapping = "unmapped"
        else:
            mapping = "ok"
    rows = [r for r in row.get("asOf", []) if r[3] <= hw]
    hist = [h for h in row.get("targetHistory", [])]
    if mapping == "unknown" or any(r[3] <= 0 for r in rows) or any(len(h) > 5 and h[5] <= 0 for h in hist):
        return "v", _zero(row)
    if mapping == "unmapped":
        return "u", _zero(row)
    if mapping == "ambiguous":
        return "a", _zero(row)
    ev = [r for r in rows if r[2] <= T and D - 21 <= day_of(r[2]) <= D - 1 and r[1] != cx]
    ev.sort(key=lambda r: (r[2], r[3]))
    if row.get("contexts") is not None:
        nk = len({c for c in row["contexts"] if c != cx})
    elif row.get("nk") is not None:
        nk = row["nk"]
    else:
        nk = len({r[1] for r in rows if r[1] != cx})
    units: dict[tuple, dict] = {}
    for key, rcx, at, rid, grade, mode, prod, ver in ev:
        u = units.setdefault((rcx, day_of(at)), dict(fail=False, hard=False, prod=False, ver=True))
        u["fail"] |= grade == 1
        u["hard"] |= grade == 2
        u["prod"] |= bool(prod)
        u["ver"] &= bool(ver)
    ns = nh = nf = nx = 0
    nc, np_, nd = set(), set(), set()
    recent_fail = False
    by_date: dict[int, list] = {}
    for (rcx, d), u in units.items():
        if u["fail"]:
            nf += 1
            recent_fail |= D - 7 <= d <= D - 1
        elif u["hard"]:
            nh += 1
        elif not u["ver"]:
            nx += 1
        else:
            by_date.setdefault(d, []).append((not u["prod"], rcx.encode("utf-8"), rcx, u))
    for d, us in by_date.items():
        for _, _, rcx, u in sorted(us)[:3]:
            ns += 1
            nc.add(rcx)
            nd.add(d)
            if u["prod"]:
                np_.add(rcx)
    counts = dict(ne=len(ev), ni=len({r[0] for r in ev}), na=len({day_of(r[2]) for r in ev}), nm=len({r[5] for r in ev}),
                  ns=ns, nh=nh, nf=nf, nx=nx, nc=len(nc), np=len(np_), nd=len(nd), nk=nk)
    den = ns + nh + nf
    if nk < 3:
        return "s", counts
    if den == 0:
        return "n", counts
    if recent_fail or 10 * ns < 8 * den:
        return "w", counts
    if 10 * ns >= 9 * den and len(nc) >= 3 and len(nd) >= 2 and (len(np_) >= 2 or not row.get("production")):
        return "e", counts
    return "p", counts


def utc_day(t: int) -> int:
    """UTC date number of an epoch-ms instant: the c7d0 evidence/qualification/replay day basis (owner decision,
    #165 comment 7489844620). Learner-facing daily limits keep the local day; C2 never uses it."""
    return t // DAY_MS


def decide(row: dict, day_of=None) -> dict:
    """c7d0 decision (§6 precedence, §7 arithmetic). `da` is always 0: shadow only. Dates are UTC dates and spacing
    is elapsed time (>= 24 h); the row's `zone` is ignored, so a null zone is fine. [day_of] overrides the day basis
    for tests of the historical local-date variant only."""
    if day_of is None:
        day_of = utc_day
    T, hw, pl, bd, b = row["T"], row["hw"], row.get("pl"), row.get("bd"), row.get("b")
    out = dict(st="v", rs="tr", cid=None, b=None, fb=None, a=None, fa=None, dc=None, ef=1000, da=None, **_zero(row))
    if not (0 <= T <= T_MAX) or hw < 0 or (pl is not None and not 0 <= pl <= MS_MAX) or (bd is not None and not 0 <= bd <= MS_MAX):
        return out
    st, counts = concept_status(row, day_of)
    out.update(counts, st=st, cid=row.get("cid") if st not in ("v", "u", "a") else None)
    tgt = row["target"]
    sd = seed(tgt["item"], tgt["mode"], row["vr"])
    if b is not None and row.get("postPhase") == "Review":
        fb = fuzzed(b, sd)
        a = min(13 * b // 10, b + 30, 365, MAX_INTERVAL_DAYS)
        out.update(b=b, fb=fb, a=a, fa=fuzzed(a, sd))
    D = day_of(T)
    hist = sorted(row.get("targetHistory", []), key=lambda h: (h[1], h[5] if len(h) > 5 else 0))
    concept_rows = [r for r in row.get("asOf", []) if r[3] <= hw]
    grammar = tgt["mode"] == "Grammar"

    def reason() -> str:
        if row["pm"] == 2:
            return "pm"
        if any(r[2] > T for r in concept_rows) or any(h[1] > T for h in hist) or (pl is not None and pl > T):
            return "ck"
        if row["grade"] != 3:
            return "gr"
        if row["pm"] == 0 or row.get("ph") != "Review":
            return "nr"
        if row.get("priorSameKeyVerifiedSuccesses", 0) < 2:
            return "fr"
        if pl is None or T - pl < DAY_MS or day_of(pl) >= D:
            return "sd"
        if any(h[2] == 1 and D - 21 <= day_of(h[1]) <= D for h in hist):
            return "if"
        if grammar:
            if row.get("prompt") not in ("choose", "type") or any(not h[4] or h[3] not in ("choose", "type")
                                                                    for h in hist):
                return "tu"
            typed = [h for h in hist if h[3] == "type"]
            if typed and typed[-1][2] != 3:
                return "tw"
        if st in ("v", "u", "a", "s"):
            return {"v": "up", "u": "um", "a": "am", "s": "sm"}[st]
        if st != "e":
            return "ne"
        if out["b"] is None or out["b"] < 3:
            return "si"
        if out["a"] <= out["b"] or out["fa"] <= out["fb"]:
            return "cg"
        if 10 * out["fa"] > 13 * out["fb"]:
            return "fc"
        return "el"

    out["rs"] = reason()
    out.update(dc=0, da=0)
    if out["rs"] not in ("cg", "fc", "el"):
        out.update(a=None, fa=None)
    if out["rs"] == "el":
        out["dc"] = out["fa"] - out["fb"]
        out["ef"] = (2000 * out["a"] + out["b"]) // (2 * out["b"])
    return out


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--in", dest="inp", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args(argv)
    if os.path.exists(a.out):
        # Also covers --out naming --in: opening it for writing would truncate the input first.
        ap.error("--out already exists; choose a new file")
    try:
        with open(a.inp, encoding="utf-8") as f:
            rows = [decide(json.loads(line)) for line in f if line.strip()]
        data = "".join(json.dumps(row, sort_keys=True, ensure_ascii=False) + "\n" for row in rows).encode("utf-8")
    except Exception as e:      # messages can quote private paths or row values: print the type only
        print(f"FAILED: {type(e).__name__}")
        return 2
    created = False
    try:
        with open(a.out, "xb") as g:
            created = True
            g.write(data)
    except Exception as e:
        if created:
            try:
                os.remove(a.out)        # only the file this run created; never leave a partial file behind
            except OSError:
                pass
        print(f"FAILED: {type(e).__name__}")
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
