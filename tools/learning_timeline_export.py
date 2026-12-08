"""Build a learning-timeline world (input of learning_timeline_sim.py) from an app progress export and a content checkout.

The export is private learner data: write the world into private scratch space, never into the repository.
Only the documented subset of app rules is modelled (see .github/skills/learning-timeline-experiment/SKILL.md).
"""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import datetime as dt
import glob
import json
import math
import os
import re
import subprocess
import unicodedata

from learning_timeline_sim import (DAY_MS, GUESS_CAP_DAYS, WORLD_FORMAT, TzTable, guard_output, logit, retrievability,
                                   review, sig)

DEFAULT_WEEK = "FFFFFLL"     # Settings.kt DEFAULT_WEEK: the app's plan when the learner never edited it

KANJI_STACK = "kanji-jlpt"
KANJI_MODES = {"Quiz", "Draw", "KanjiOn", "KanjiKun"}
WORD_MODES = ["WordJpEn", "WordEnJp", "WordType", "WordReading", "WordPicture", "WordToPicture"]
COUNTER_MODES = ["CounterChoose", "CounterType", "CounterNoun", "CounterExpression", "CounterReading"]
CAPPED = {"Quiz", "KanjiOn", "KanjiKun", "WordJpEn", "WordEnJp", "WordReading", "WordPicture", "WordToPicture",
          "CounterChoose", "CounterNoun"}
EXTERNAL_STACKS = {"listening", "reading-texts"}
KANA_STACKS = {"hiragana", "katakana"}
IDEOGRAPH = re.compile("[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff\U00020000-\U0003134f々]")
KANA_ONLY = re.compile("[ぁ-ゟァ-ヿー]+")      # core CounterExpressions.kana, applied to the NFKC written key


def counter_kana_only(written: str) -> bool:
    """Negation of core `CounterExpressions.canRead`: NFKC, whitespace removed, then a non-empty kana match."""
    key = "".join(ch for ch in unicodedata.normalize("NFKC", written) if not kotlin_whitespace(ch))
    return bool(KANA_ONLY.fullmatch(key))


def kotlin_whitespace(ch: str) -> bool:
    """Kotlin/JVM `Char.isWhitespace`: `Character.isWhitespace || Character.isSpaceChar` (Python's isspace differs,
    e.g. it includes U+0085)."""
    return ch in "\t\n\x0b\x0c\r\x1c\x1d\x1e\x1f" or unicodedata.category(ch) in ("Zs", "Zl", "Zp")


def section_of_stack(stack: str) -> str | None:
    """The allowance section a logged stack charges (ReviewDao.itemsIntroducedSince counts every non-Kana stack)."""
    if stack == KANJI_STACK:
        return "kanji"
    if stack.startswith("words-"):
        return "words"
    return stack if stack in ("grammar", "counters") else None


def log_charge(key: str, iid: str) -> str:
    """The charge unit of a logged item, in the deck's charge format, derived from the log identity alone, so that
    answers to items no deck still serves (deleted or mode-ineligible) are charged as `itemsIntroducedSince` does."""
    stack, mode = key.split("|", 1)
    if stack == KANJI_STACK and mode in ("KanjiOn", "KanjiKun") and "/" in iid:
        k, r = iid.split("/", 1)
        return "R|%s|%s|%s" % (k, mode, r)
    if stack == KANJI_STACK:
        return "K|" + iid
    if stack.startswith("words-"):
        return "W|%s|%s" % (stack, iid)
    if stack == "grammar":
        return "G|" + iid
    if stack == "counters":
        return "C|" + iid
    return "X|%s|%s" % (stack, iid)
# Concept mapping (owner decision, #165 comment 7489844620): one Counter concept per counter file; a Grammar concept
# per introduction group, except groups listed here, which split into `<group>#<facetId>`; exercises outside every
# group are unmapped. This is the simulator's approximation of the reviewed `:core:conceptReview` artifact.
FACET_SPLIT_GROUPS = {"ofm-scenes"}


def read_json(path: str):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def front_matter(path: str) -> dict:
    """Single-line `key: value` / `key: [a, b]` entries of a Markdown header (enough for the fields used here)."""
    out: dict = {}
    with open(path, encoding="utf-8") as f:
        if f.readline().strip() != "---":
            return out
        for line in f:
            if line.strip() == "---":
                break
            if ":" not in line or line.startswith(" "):
                continue
            k, v = line.split(":", 1)
            v = v.strip()
            out[k.strip()] = [x.strip() for x in v[1:-1].split(",") if x.strip()] if v.startswith("[") and v.endswith("]") else v
    return out


def reading_key(raw: str) -> str:
    folded = "".join(chr(ord(c) - 0x60) if "\u30a1" <= c <= "\u30f6" else c for c in raw)
    return "".join(c for c in folded if c not in ".-・" and not c.isspace())


def quiz_keys(raws: list) -> list:
    seen_stem, seen_key, out = set(), set(), []
    for r in raws:
        k = reading_key(r)
        stem = reading_key(r.split(".")[0])
        if not k or stem in seen_stem or k in seen_key:
            continue
        seen_stem.add(stem)
        seen_key.add(k)
        out.append(k)
    return out[:3]


def state_key(stack: str, mode: str) -> str:
    if mode in KANJI_MODES and (stack.startswith("jlpt-n") or stack == KANJI_STACK):
        stack = KANJI_STACK
    return stack + "|" + mode


def item_id(row: dict) -> str:
    return row["kanji"] + ("/" + row["reading"] if row.get("reading") else "")


def load_content(root: str) -> dict:
    kanji = {}
    for f in sorted(glob.glob(os.path.join(root, "kanji", "*.md"))):
        h = front_matter(f)
        if "kanji" not in h:
            continue
        levels = [t for t in h.get("tags", []) if re.fullmatch(r"jlpt-n[1-5]", t)]
        # A present quiz list, even an empty one, replaces the full list (empty = no reading questions), as in the app.
        kanji[h["kanji"]] = dict(level=int(levels[0][-1]) if len(levels) == 1 else None,
                                 on=quiz_keys(h["quizOnyomi"] if "quizOnyomi" in h else h.get("onyomi") or []),
                                 kun=quiz_keys(h["quizKunyomi"] if "quizKunyomi" in h else h.get("kunyomi") or []))
    words = {}
    for f in sorted(glob.glob(os.path.join(root, "words", "*.md"))):
        h = front_matter(f)
        wid = os.path.splitext(os.path.basename(f))[0]
        jlpt = h.get("jlpt")
        authored = h.get("kanji") or []
        words[wid] = dict(jlpt=int(jlpt) if isinstance(jlpt, str) and jlpt.isdigit() else None, tags=h.get("tags", []),
                          image=bool(h.get("image")), written=h.get("word", wid),
                          kanji=authored if isinstance(authored, list) else [authored])
    grammar, gconcept = {}, {}
    for f in sorted(glob.glob(os.path.join(root, "grammar", "*.json"))):
        d = read_json(f)
        if "exercises" not in d:
            continue
        member = {m["exerciseId"]: (g["id"] + "#" + m["facetId"]) if g["id"] in FACET_SPLIT_GROUPS and m.get("facetId") else g["id"]
                  for g in d.get("introductionGroups", []) for m in g["members"]}
        for e in d["exercises"]:
            j = e.get("jlpt")
            grammar[e["id"]] = dict(jlpt=int(j) if j not in (None, "") else None)
            if e["id"] in member:          # exercises outside every introduction group stay unmapped (c7d0 `u`)
                gconcept[e["id"]] = member[e["id"]]
    counters = []
    for f in sorted(glob.glob(os.path.join(root, "counters", "*.json"))):
        counters.append(read_json(f))
    return dict(kanji=kanji, words=words, grammar=grammar, gconcept=gconcept, counters=counters)


def validate_scopes(settings: dict, word_stacks: set) -> None:
    """Reject unsupported Words stacks and Grammar scopes before any content is read."""
    repo = settings.get("repoUrl", "").replace("https://github.com/", "").lower()
    for s in sorted(word_stacks):
        if s not in ("words-onomatopoeia", "words-all") and not re.fullmatch(r"words-n[1-5]", s):
            raise ValueError("unsupported word stack %r: extend build_decks before simulating it" % s)
    gscope = settings.get("grammarNew:" + repo, "all")
    if gscope not in ("all", "unclassified") and not re.fullmatch(r"n[1-5]", gscope):
        raise ValueError("unknown grammar scope %r" % gscope)


# The app keeps the Counters Home group filter (Everyday/Time/All) only in UI saved state; it is not in the export.
COUNTER_GROUP_NOTE = "All (assumed: the app does not persist or export the Counters Home group filter)"


def build_decks(c: dict, settings: dict, word_stacks: set | None = None) -> tuple[list, dict]:
    repo = settings.get("repoUrl", "").replace("https://github.com/", "").lower()
    word_stacks = word_stacks or {settings.get("wordStack", "words-n5")}
    validate_scopes(settings, word_stacks)
    decks, concepts = [], {}
    # Kanji: meaning, drawing and readings decks per exact JLPT stack; reviews cumulative, new items exact-level.
    for lvl in (5, 4, 3, 2, 1):
        stack = "jlpt-n%d" % lvl
        pool = [k for k, v in c["kanji"].items() if v["level"] and v["level"] >= lvl]
        exact = {k for k in pool if c["kanji"][k]["level"] == lvl}
        nxt = lambda m: dict(next="jlpt-n%d:%s" % (lvl - 1, m), advance_when=stack + ":Quiz") if lvl > 1 else {}
        decks.append(dict(id=stack + ":Quiz", section="kanji", **nxt("Quiz"), agroup="K-meaning", mode="Quiz", cap_first=True,
                          items=[dict(key=KANJI_STACK + "|Quiz", id=k, label=k + " meaning", charge="K|" + k, new_ok=k in exact)
                                 for k in pool]))
        decks.append(dict(id=stack + ":Draw", section="kanji", **nxt("Draw"), agroup="K-draw", mode="Draw",
                          items=[dict(key=KANJI_STACK + "|Draw", id=k, label=k + " draw", charge="K|" + k, new_ok=k in exact,
                                      gate=[["learned", k]]) for k in pool]))
        items = []
        for k in pool:
            for mode, keys in (("KanjiOn", c["kanji"][k]["on"]), ("KanjiKun", c["kanji"][k]["kun"])):
                key = KANJI_STACK + "|" + mode
                for i, r in enumerate(keys):
                    rid = k + "/" + r
                    gate = [["learned", k]] if i == 0 else [["review", key, k + "/" + keys[i - 1]]]
                    # every new reading card charges one unit: the app's previousReadingStarted is the card's own phase
                    items.append(dict(key=key, id=rid, label="%s %s" % (k, r), new_ok=k in exact, gate=gate,
                                      charge="R|%s|%s|%s" % (k, mode, r)))
        decks.append(dict(id=stack + ":KanjiReadings", section="kanji", **nxt("KanjiReadings"), agroup="K-reading", mode="KanjiReadings", cap_first=True,
                          noise=0.3, items=items))
    # Words: every stack the learner used or selected; membership follows core WordStacks/wordLevel.
    def word_level(v: dict) -> int | None:
        if v["jlpt"] is not None:
            return v["jlpt"]
        ks = v["kanji"]     # the authored `kanji` list (core wordLevel), not the ideographs of the written form
        lv = [c["kanji"].get(k, {}).get("level") for k in ks]
        return min(lv) if ks and all(x is not None for x in lv) else None

    def in_stack(stack: str, v: dict) -> bool:
        if stack == "words-onomatopoeia":
            return "onomatopoeia" in v["tags"]
        if stack == "words-all":
            return True
        m = re.fullmatch(r"words-n([1-5])", stack)
        if not m:
            raise ValueError("unsupported word stack %r: extend build_decks before simulating it" % stack)
        lvl = word_level(v)
        return lvl is not None and lvl >= int(m.group(1))

    for s in sorted(word_stacks):
        if s not in ("words-onomatopoeia", "words-all") and not re.fullmatch(r"words-n[1-5]", s):
            raise ValueError("unsupported word stack %r: extend build_decks before simulating it" % s)
    stacks = {s: [w for w, v in c["words"].items() if in_stack(s, v)] for s in sorted(word_stacks)}
    for stack, ids in stacks.items():
        for mode in WORD_MODES:
            key = stack + "|" + mode
            items = []
            for w in ids:
                v = c["words"][w]
                if mode == "WordReading" and not IDEOGRAPH.search(v["written"]):
                    continue
                if mode in ("WordPicture", "WordToPicture") and not v["image"]:
                    continue
                gate = [] if mode == "WordJpEn" else [["solid", stack + "|" + ("WordEnJp" if mode == "WordType" else "WordJpEn"), w]]
                items.append(dict(key=key, id=w, label=w, charge="W|%s|%s" % (stack, w), gate=gate))
            decks.append(dict(id=stack + ":" + mode, section="words", agroup="words", mode=mode, cap_first=mode in CAPPED, items=items))
    # Grammar: one deck; prompts alternate choose/type, choose first successes are capped. New items follow the
    # source's cumulative GrammarScope (`grammarNew:<repo>`, app default "all").
    gscope = settings.get("grammarNew:" + repo, "all")
    if gscope not in ("all", "unclassified") and not re.fullmatch(r"n[1-5]", gscope):
        raise ValueError("unknown grammar scope %r" % gscope)
    gnew = lambda j: True if gscope == "all" else (j is None) if gscope == "unclassified" else (j is not None and j >= int(gscope[1]))
    gitems = []
    for e, v in c["grammar"].items():
        gitems.append(dict(key="grammar|Grammar", id=e, label=e, charge="G|" + e, new_ok=gnew(v["jlpt"])))
        if e in c["gconcept"]:
            concepts["grammar|Grammar\u001f" + e] = c["gconcept"][e]
    decks.append(dict(id="grammar:Grammar", section="grammar", agroup="grammar", mode="Grammar", prompts="alternate",
                      concepts=True, items=gitems))
    # Counters: cumulative CounterScope (`counterScope:<repo>`; n5/n4/n3, "all" = every level, unknown = n5 as in Settings).
    scope = settings.get("counterScope:" + repo, "n5")
    max_level = 1 if scope == "all" else int(scope[1]) if re.fullmatch(r"n[345]", scope) else 5
    per_mode = defaultdict(list)
    for f in c["counters"]:
        ok_level = f.get("level", 5) >= max_level
        cards = [x["id"] for x in f.get("cards", [])]
        for x in f.get("cards", []):
            # the expected answer (phrase, else the id) distinguishes cards that share one sentence frame
            label = (x.get("text", "").replace("{}", "＿") + " (" + x.get("en", "") + ") " + (x.get("phrase") or x["id"])).strip()
            per_mode["CounterChoose"].append(dict(key="counters|CounterChoose", id=x["id"], label=label, new_ok=ok_level,
                                                  scoped=ok_level))
            per_mode["CounterType"].append(dict(key="counters|CounterType", id=x["id"], label=label + " [type]", new_ok=ok_level,
                                                scoped=ok_level, gate=[["solid", "counters|CounterChoose", x["id"]]]))
        for x in f.get("reverse", []):
            per_mode["CounterNoun"].append(dict(key="counters|CounterNoun", id=x["id"],
                                                label="noun for %s (%s)" % (f.get("counter", f["id"]), x["id"]),
                                                new_ok=ok_level, scoped=ok_level,
                                                gate=[["count_solid", "counters|CounterChoose", cards, 3]]))
        for x in f.get("expressions", []) + [card for card in f.get("cards", []) if card.get("phrase")]:
            written = x.get("written") or x.get("phrase", "")
            modes = ("CounterExpression", "CounterReading") if "written" in x else ("CounterReading",)
            for m in modes:
                if m == "CounterReading" and counter_kana_only(written):
                    continue
                per_mode[m].append(dict(key="counters|" + m, id=x["id"], new_ok=ok_level, scoped=ok_level,
                                        label="%s (%s) [%s]" % (written or x["id"], x.get("cue") or x.get("en") or x["id"],
                                                                m[7:].lower())))
        for k in ("cards", "reverse", "expressions"):
            for x in f.get(k, []):
                for m in COUNTER_MODES:
                    concepts["counters|%s\u001f%s" % (m, x["id"])] = f["id"]
    for m in COUNTER_MODES:
        for it in per_mode[m]:
            it["charge"] = "C|" + it["id"]
        decks.append(dict(id="counters:" + m, section="counters", agroup="counters", mode=m, cap_first=m in CAPPED, concepts=True,
                          items=per_mode[m]))
    return decks, concepts


def agroup_of(key: str) -> str | None:
    stack, mode = key.split("|")
    if stack == KANJI_STACK:
        return {"Quiz": "K-meaning", "Draw": "K-draw"}.get(mode, "K-reading")
    if stack.startswith("words-"):
        return "words"
    if stack in ("grammar", "counters"):
        return stack
    return None


def fit_answers(log: list, prompt_type: dict) -> dict:
    """M2: per answer group, logistic calibration on logit(FSRS R) for gaps >= 1 day; same-day and new-item rates."""
    states: dict = {}
    obs, sd, new = defaultdict(list), defaultdict(lambda: [0, 0]), defaultdict(lambda: [0, 0])
    for r in log:
        key = state_key(r["stack"], r["mode"])
        g = agroup_of(key)
        if not g:
            continue
        k = (key, item_id(r))
        x = states.get(k)
        ok = r["grade"] > 1
        if x is None:
            new[(g, r["mode"])][0] += ok
            new[(g, r["mode"])][1] += 1
        else:
            el = (r["atMs"] - x["last"]) / DAY_MS
            if el >= 1:
                obs[g].append((retrievability(x["s"], el), ok))
            else:
                sd[g][0] += ok
                sd[g][1] += 1
        capped = r["mode"] in CAPPED or prompt_type.get(r["id"]) == "choose"
        states[k] = review(x, min(4, max(1, int(r["grade"]))), r["atMs"], GUESS_CAP_DAYS if capped else None)
    out = {}
    for g in sorted(set(obs) | set(sd) | {g for g, _ in new}):
        a, b = 0.0, 1.0
        xs = obs.get(g, [])
        converged = False
        for _ in range(50):
            ga = gb = haa = hab = hbb = 0.0
            for rr, y in xs:
                z = logit(rr)
                p = sig(a + b * z)
                e, w = y - p, p * (1 - p)
                ga += e
                gb += e * z
                haa += w
                hab += w * z
                hbb += w * z * z
            det = haa * hbb - hab * hab
            if det <= 1e-9:
                break
            da = (hbb * ga - hab * gb) / det
            db = (-hab * ga + haa * gb) / det
            a += da
            b += db
            if max(abs(da), abs(db)) < 1e-6 and max(abs(ga), abs(gb)) < 1e-4 * max(1, len(xs)):
                converged = True
                break
        if len(xs) < 30:
            fit = "sparse"
        elif not converged or not (math.isfinite(a) and math.isfinite(b)) or abs(a) > 20 or abs(b) > 20:
            fit = "unstable"
        else:
            fit = "ok"
        if fit != "ok":
            a, b = 0.0, 1.0      # too little, separable or non-converging evidence: raw FSRS retrievability
        s = sd.get(g, [0, 0])
        out[g] = dict(a=a, b=b, n=len(xs), fit=fit, same_day=(s[0] + 1) / (s[1] + 2),
                      new={m: (v[0] + 1) / (v[1] + 2) for (gg, m), v in new.items() if gg == g})
    out["default"] = dict(a=0.0, b=1.0, n=0, fit="default", same_day=0.9, new={"*": 0.85})
    return out


def offset_rows(tz: str, start_ms: int, end_ms: float) -> list:
    """[[from_ms, offset_min], ...] for an IANA zone: an hourly scan finds every transition, then a bisection locates
    its exact instant (to the second), so half-hour and other non-hour transitions are not delayed."""
    from zoneinfo import ZoneInfo     # Windows needs the tzdata package for IANA names
    zone = ZoneInfo(tz)
    off = lambda t: int(dt.datetime.fromtimestamp(t / 1000, zone).utcoffset().total_seconds() // 60)
    rows, prev = [], None
    for t in range(start_ms, int(end_ms) + 3_600_000, 3_600_000):
        o = off(t)
        if o != prev:
            at = 0
            if prev is not None:
                lo, hi = t - 3_600_000, t
                while hi - lo > 1000:
                    mid = (lo + hi) // 2
                    lo, hi = (mid, hi) if off(mid) == prev else (lo, mid)
                at = hi
            rows.append([at, o])
            prev = o
    return rows


def build_world(export_dir: str, content_dir: str, window_days: int = 28, tz: str | None = None, horizon_days: int = 120,
                utc_offset_min: int | None = None) -> dict:
    """`tz` (IANA) models DST transitions; otherwise one fixed offset (`utc_offset_min`, default this machine's at the
    export's last answer) is used and must be disclosed."""
    tz_rows = None
    E = lambda n: read_json(os.path.join(export_dir, n))
    settings = E("settings.json")
    repo = settings.get("repoUrl", "").replace("https://github.com/", "").lower()
    log = sorted((r for r in E("review_log.json") if r["sourceId"].lower() == repo), key=lambda r: (r["atMs"], r["id"]))
    states = [s for s in E("review_state.json") if s["sourceId"].lower() == repo]
    sessions = [s for s in E("study_sessions.json") if s["sourceId"].lower() == repo]
    try:
        prompt_type = {r["reviewLogId"]: r.get("promptType") for r in E("grammar_responses.json")}
    except FileNotFoundError:
        prompt_type = {}
    t0 = max(r["atMs"] for r in log)
    if tz:
        start = int(min(r["atMs"] for r in log) // 3_600_000) * 3_600_000
        tz_rows = offset_rows(tz, start, t0 + (horizon_days + window_days) * DAY_MS)
        off_min = tz_rows[0][1]
    else:
        off = dt.datetime.fromtimestamp(t0 / 1000).astimezone().utcoffset()
        off_min = utc_offset_min if utc_offset_min is not None else int(off.total_seconds() // 60) if off else 0
    tzt = TzTable(dict(tz_offsets=tz_rows, utc_offset_min=off_min))
    day = tzt.day
    word_stacks = {s["stack"] for s in sessions if s["stack"].startswith("words-")} | {settings.get("wordStack", "words-n5")}
    validate_scopes(settings, word_stacks)       # before any content is read
    content = load_content(content_dir)
    decks, concepts = build_decks(content, settings, word_stacks)
    # Started items that the modelled content selection misses (legacy level fallbacks, older content) stay review-only,
    # except items the app deliberately excludes: kana-only WordReading and every Counter card outside the decks.
    # Counter decks already hold every mode-eligible card of every level (out-of-scope levels as review-only), so a
    # Counter state that is missing is ineligible in that mode (deleted card, kana-only Reading phrase).

    def excluded(key: str, iid: str) -> bool:
        if key.endswith("|WordReading") and iid in content["words"]:
            return not IDEOGRAPH.search(content["words"][iid]["written"])
        return key.startswith("counters|")
    by_key = defaultdict(list)
    for d in decks:
        for k in {it["key"] for it in d["items"]}:
            by_key[k].append(d)
    have = {(it["key"], it["id"]) for d in decks for it in d["items"]}
    for s in states:
        key, iid = state_key(s["stack"], s["mode"]), item_id(s)
        if len(by_key.get(key, [])) == 1 and (key, iid) not in have and s["phase"] != "New" and not excluded(key, iid):
            by_key[key][0]["items"].append(dict(key=key, id=iid, label=iid, charge=None, new_ok=False))
            have.add((key, iid))
    deck_ids = {d["id"] for d in decks}
    known_keys = {it["key"] for d in decks for it in d["items"]}
    section_of = {it["key"]: d["section"] for d in decks for it in d["items"]}
    charge_of = {(it["key"], it["id"]): it["charge"] for d in decks for it in d["items"]}
    history, paid, daily, last_intro, last_sess = [], set(), Counter(), {}, {}
    externals, firsts, intro_events = [], set(), []
    charged_today = unserved = 0
    window_days_seen = set()     # local study days of the same instant window as `unserved`
    for r in log:
        if r["stack"] in KANA_STACKS:
            continue
        key = state_key(r["stack"], r["mode"])
        iid = item_id(r)
        if r["mode"] != "Listening":
            daily[day(r["atMs"])] += 1
            if t0 - window_days * DAY_MS < r["atMs"]:
                window_days_seen.add(day(r["atMs"]))
                if key not in known_keys:
                    unserved += 1       # answers of sections the model never serves still count in the app's capacity
        first = (key, iid) not in firsts
        firsts.add((key, iid))
        if r["stack"] in EXTERNAL_STACKS:
            # The app's shared-intro count groups by stack, item and reading, splitting modes only for readings
            # (ReviewDao.itemsIntroducedSince): one Reading text in two modes charges once.
            ext = ("ext", r["stack"], r["kanji"], r.get("reading") or "", r["mode"] if r.get("reading") else "")
            if ext not in firsts and t0 - window_days * DAY_MS < r["atMs"]:
                externals.append(dict(t=r["atMs"], count=1))
            if ext not in firsts and day(r["atMs"]) == day(t0):
                charged_today += 1      # the cutoff day's external reservations already used part of its allowance
            firsts.add(ext)
            continue
        sec = section_of.get(key) or section_of_stack(key.split("|", 1)[0])
        ch = (charge_of.get((key, iid)) or log_charge(key, iid)) if sec else None
        if first and ch and ch not in paid and not r.get("previousReadingStarted"):
            # charged from the log identity even when no deck serves the item any more, as itemsIntroducedSince does
            last_intro[sec] = day(r["atMs"])
            intro_events.append(dict(t=r["atMs"], section=sec))
            if day(r["atMs"]) == day(t0):
                charged_today += 1
        if ch:
            paid.add(ch)
        if key not in known_keys:
            continue
        h = dict(t=r["atMs"], key=key, item=iid, ok=r["grade"] > 1, grade=min(4, max(1, int(r["grade"]))))
        if prompt_type.get(r["id"]):
            h["prompt"] = prompt_type[r["id"]]
        history.append(h)
    world_states, backlog_dues = [], []
    for s in states:
        key = state_key(s["stack"], s["mode"])
        if key in known_keys:
            world_states.append(dict(key=key, item=item_id(s), s=s["stability"], d=s["difficulty"], due=s["dueMs"],
                                     last=s["lastReviewMs"], reps=s["reps"], lapses=s["lapses"], phase=s["phase"]))
            continue      # unserved (excluded) items of known keys stay in Sim.dues and so in its backlog
        if s["stack"] in KANA_STACKS or s["mode"] == "Listening" or s["phase"] == "New":
            continue
        # Sections the model does not serve (Reading) still count in the app's shared backlog
        # (ReviewDao.dueCount: every non-New, non-Listening state of the source). They are never answered here.
        backlog_dues.append(s["dueMs"])
    backlog_dues.sort()
    active_days = len(window_days_seen)
    planned = []
    for s in sessions:
        did = "%s:%s" % ("grammar" if s["stack"] == "grammar" else "counters" if s["stack"] == "counters" else s["stack"], s["mode"])
        if did not in deck_ids:
            continue
        sec = next(d["section"] for d in decks if d["id"] == did)
        if s["startedAtMs"] > t0:
            continue      # after the cutoff (the last answer): not history the simulation starts from
        last_sess[sec] = max(last_sess.get(sec, 0), day(s["startedAtMs"]))
        if t0 - window_days * DAY_MS < s["startedAtMs"]:
            planned.append(dict(t=s["startedAtMs"], deck=did, extra=bool(s.get("extra")), answered=s.get("answered")))
    planned.sort(key=lambda s: s["t"])
    return dict(format=WORLD_FORMAT, utc_offset_min=off_min, tz=tz, tz_offsets=tz_rows, start_ms=t0, cycle_days=window_days,
                unlock_rule=settings.get("unlockRule", "NextDay"), learned_key=KANJI_STACK + "|Quiz",
                allowance=dict(base=settings.get("dailyNewCards", 10), week=settings.get("weekPlan", DEFAULT_WEEK), min_capacity=40),
                allowance_sections=["kanji", "words", "grammar", "counters"],
                daily_reviews={str(k): v for k, v in daily.items()}, decks=decks, concepts=concepts, states=world_states,
                history=history, paid_charges=sorted(paid), last_intro_day=last_intro, last_session_day=last_sess,
                sessions=planned, external_intros=externals, answers=fit_answers(log, prompt_type), charged_today=charged_today,
                counter_group=COUNTER_GROUP_NOTE, backlog_dues=backlog_dues,
                  unserved_daily=unserved / active_days if active_days else 0.0,     # per study day, as capacity uses it
                intro_events=intro_events, provenance=provenance(export_dir, content_dir))


def provenance(export_dir: str, content_dir: str) -> dict:
    """What the world was built from: the content checkout's commit (None outside its own Git work tree) and the
    export's format/truncation marker (None for exports without `export_manifest.json`)."""
    commit = None
    try:
        top = subprocess.run(["git", "-C", content_dir, "rev-parse", "--show-toplevel"], capture_output=True, text=True)
        if top.returncode == 0 and os.path.normcase(os.path.realpath(top.stdout.strip())) == \
                os.path.normcase(os.path.realpath(content_dir)):
            head = subprocess.run(["git", "-C", content_dir, "rev-parse", "HEAD"], capture_output=True, text=True)
            commit = head.stdout.strip() if head.returncode == 0 else None
    except OSError:
        pass
    try:
        m = read_json(os.path.join(export_dir, "export_manifest.json"))
    except FileNotFoundError:
        m = {}
    return dict(content_commit=commit, export_format=m.get("formatVersion"), events_truncated=m.get("eventsTruncated"))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("export_dir")
    ap.add_argument("content_dir")
    ap.add_argument("out")
    ap.add_argument("--window-days", type=int, default=28)
    ap.add_argument("--tz", help="IANA zone of the learner (e.g. Europe/Berlin); default: this machine's fixed UTC offset")
    ap.add_argument("--horizon-days", type=int, default=120, help="span after the export covered by --tz transitions")
    ap.add_argument("--utc-offset-min", type=int, help="fixed learner UTC offset in minutes when --tz is not given")
    ap.add_argument("--overwrite", action="store_true", help="allow replacing an existing world file")
    ap.add_argument("--allow-repo-output", action="store_true", help="allow writing inside a Git work tree (synthetic only)")
    a = ap.parse_args(argv)
    guard_output(a.out, a.overwrite, a.allow_repo_output)
    w = build_world(a.export_dir, a.content_dir, a.window_days, a.tz, a.horizon_days, a.utc_offset_min)
    if not a.tz:
        print("note: no --tz, using the fixed UTC offset %+d min (DST changes are not modelled)" % w["utc_offset_min"])
    p = w["provenance"]
    print("content commit: %s; export format: %s; events truncated: %s"
          % (p["content_commit"] or "none", p["export_format"] if p["export_format"] is not None else "unknown",
             "unknown" if p["events_truncated"] is None else p["events_truncated"]))
    for g, v in sorted(w["answers"].items()):
        if v.get("fit") != "ok":       # non-ok groups use M1 (raw FSRS R) under M2/M3
            print("answer fit %s: %s (n=%d)" % (g, v.get("fit"), v.get("n", 0)))
    with open(a.out, "w", encoding="utf-8") as f:
        json.dump(w, f, ensure_ascii=False, sort_keys=True)
    print("counter group: %s" % w["counter_group"])
    print("world: %d decks, %d states, %d history rows, %d planned sessions, %d external introductions" %
          (len(w["decks"]), len(w["states"]), len(w["history"]), len(w["sessions"]), len(w["external_intros"])))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
