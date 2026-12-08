"""Synthetic-only regression cases for the learning-timeline simulator; never use a learner's export as a fixture.

Run from tools/: python -m unittest test_learning_timeline
Write the fixture for manual runs: python test_learning_timeline.py --write-fixture <dir>
"""

from __future__ import annotations

import copy
import json
import os
import sys
import tempfile
import unittest

from learning_timeline_export import build_world
from learning_timeline_sim import DAY_MS, Rng, Sim, merged, metrics, observed, timeline

REPO = "example/learning-content"
T0 = 1_700_000_000_000  # synthetic anchor, not a learner's time


def dump(data, path: str) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)


def write_fixture(root: str) -> tuple[str, str]:
    """A tiny made-up content tree and export covering all four allowance sections."""
    if os.path.isdir(root) and os.listdir(root):
        raise SystemExit("refusing to write the fixture into the non-empty directory %s" % root)
    content, export = os.path.join(root, "content"), os.path.join(root, "export")
    for d in ("kanji", "words", "grammar", "counters"):
        os.makedirs(os.path.join(content, d), exist_ok=True)
    os.makedirs(export, exist_ok=True)
    kanji = {"一": (5, "いち", "ひと.つ"), "二": (5, "に", "ふた.つ"), "三": (5, "さん", "みっ.つ"),
             "山": (4, "さん", "やま"), "川": (4, "せん", "かわ")}
    for k, (lvl, on, kun) in kanji.items():
        with open(os.path.join(content, "kanji", "k%04x.md" % ord(k)), "w", encoding="utf-8") as f:
            f.write("---\nkanji: %s\ntags: [jlpt-n%d]\nonyomi: [%s]\nkunyomi: [%s]\n---\nbody\n" % (k, lvl, on, kun))
    for i, w in enumerate(["山道", "川上", "一つ", "二人"]):
        with open(os.path.join(content, "words", "w%d.md" % i), "w", encoding="utf-8") as f:
            f.write("---\nword: %s\njlpt: 5\ntags: [noun]\n---\nbody\n" % w)
    ex = [dict(id="g%d" % i, jlpt=5, relationship="core") for i in range(6)]
    dump(dict(id="set-a", exercises=ex, introductionGroups=[
        dict(id="grp-x", members=[{"exerciseId": "g0"}, {"exerciseId": "g1"}, {"exerciseId": "g2"}]),
        dict(id="grp-y", members=[{"exerciseId": "g3"}, {"exerciseId": "g4"}, {"exerciseId": "g5"}])]),
        os.path.join(content, "grammar", "set-a.json"))
    # Facet-split group (as `ofm-scenes`) plus one exercise outside every group (unmapped).
    exb = [dict(id="o%d" % i, jlpt=5, relationship="core") for i in range(4)]
    dump(dict(id="set-b", exercises=exb, introductionGroups=[
        dict(id="ofm-scenes", members=[{"exerciseId": "o0", "facetId": "adverb"}, {"exerciseId": "o1", "facetId": "adverb"},
                                       {"exerciseId": "o2", "facetId": "suru"}])]),
        os.path.join(content, "grammar", "set-b.json"))
    cards = [dict(id="hon-%d" % i, text="{}", en="pens", phrase="%d本" % (i + 1), reading="ほん") for i in range(4)]
    dump(dict(id="hon", level=5, counter="本", cards=cards, reverse=[dict(id="hon-r")],
                   expressions=[dict(id="hon-e", written="三本", cue="three pens")]),
         os.path.join(content, "counters", "hon.json"))
    log, states, sessions = [], {}, []

    def answer(day: int, minute: int, stack: str, mode: str, item: str, ok: bool, reading: str = "", extra=False):
        t = T0 + day * DAY_MS + minute * 60_000
        log.append(dict(id=len(log) + 1, sourceId=REPO, stack=stack, kanji=item, mode=mode, reading=reading,
                        grade=3 if ok else 1, atMs=t, sessionId=0, previousReadingStarted=0))
        st = states.setdefault((stack, mode, item, reading), dict(
            sourceId=REPO, stack=stack, kanji=item, mode=mode, reading=reading, phase="Review", stability=1.0,
            difficulty=5.0, reps=0, lapses=0))
        st.update(lastReviewMs=t, dueMs=t + 2 * DAY_MS, reps=st["reps"] + 1, stability=3.0 if ok else 0.5,
                  lapses=st["lapses"] + (not ok))
        return t

    for day in range(14):
        sessions.append(dict(sourceId=REPO, stack="jlpt-n5", mode="Quiz", extra=False, answered=4,
                             startedAtMs=answer(day, 600, "jlpt-n5", "Quiz", "一二三"[day % 3], True), endReason="Completed"))
        if day % 3 == 0:     # evening session (T0 is 22:13 UTC, so +1230 min is 18:43 at offset 0): after the hold-back release
            sessions.append(dict(sourceId=REPO, stack="jlpt-n5", mode="Quiz", extra=False, answered=3,
                                 startedAtMs=T0 + day * DAY_MS + 1230 * 60_000, endReason="Completed"))
        sessions.append(dict(sourceId=REPO, stack="words-n5", mode="WordJpEn", extra=False, answered=4,
                             startedAtMs=answer(day, 660, "words-n5", "WordJpEn", "w%d" % (day % 2), True), endReason="Completed"))
        if day % 2:
            sessions.append(dict(sourceId=REPO, stack="grammar", mode="Grammar", extra=day % 4 == 1, answered=5,
                                 startedAtMs=answer(day, 720, "grammar", "Grammar", "g%d" % (day % 2), day % 3 > 0),
                                 endReason="Completed"))
            sessions.append(dict(sourceId=REPO, stack="counters", mode="CounterChoose", extra=False, answered=5,
                                 startedAtMs=answer(day, 780, "counters", "CounterChoose", "hon-%d" % (day % 2), True),
                                 endReason="Completed"))
            sessions.append(dict(sourceId=REPO, stack="counters", mode="CounterType", extra=False, answered=5,
                                 startedAtMs=T0 + day * DAY_MS + 790 * 60_000, endReason="Completed"))
    settings = {"repoUrl": "https://github.com/" + REPO, "dailyNewCards": 4, "weekPlan": "FFFFFLL",
                "unlockRule": "NextDay", "counterScope:" + REPO: "n5"}
    for name, data in (("settings.json", settings), ("review_log.json", log), ("review_state.json", list(states.values())),
                       ("study_sessions.json", sessions), ("grammar_responses.json", [])):
        dump(data, os.path.join(export, name))
    return export, content


class LearningTimelineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        export, content = write_fixture(cls.tmp.name)
        cls.world = build_world(export, content, window_days=14, utc_offset_min=0)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_sim(self, policy=None, seed=0):
        return Sim(self.world, policy, seed).run()

    def test_world_covers_all_allowance_sections(self):
        self.assertEqual({d["section"] for d in self.world["decks"]}, {"kanji", "words", "grammar", "counters"})
        self.assertTrue(self.world["sessions"])
        self.assertTrue(self.world["history"])

    def test_same_seed_and_policy_is_deterministic(self):
        self.assertEqual(metrics(self.run_sim(seed=3)), metrics(self.run_sim(seed=3)))

    def test_ordinary_sessions_never_exceed_the_daily_allowance(self):
        for policy in (None, {"allowance": {"policy": "P1", "share": 0.2, "release_hour": 18, "d0": 2}},
                       {"allowance": {"policy": "P2", "share": 0.2, "release_hour": 18, "d0": 2}}):
            sim = self.run_sim(policy)
            for s in sim.sessions:
                if not s["extra"]:
                    self.assertLessEqual(sum(r["charged"] for r in s["recs"]), s["budget"])
                    self.assertLessEqual(s["budget"], s["remaining"])

    def test_extra_sessions_are_never_held(self):
        sim = self.run_sim({"allowance": {"policy": "P1", "share": 0.5, "release_hour": 23, "d0": 0}})
        self.assertTrue(all(s["hold"] == 0 for s in sim.sessions if s["extra"]))

    def test_counter_type_waits_for_a_solid_choose_card(self):
        sim = self.run_sim()
        new_type = [r for r in sim.records if r["key"] == "counters|CounterType" and r["new"]]
        self.assertTrue(new_type, "fixture never introduces a CounterType card")
        for r in new_type:
            self.assertTrue(r["gate"], "CounterType introduced while its Choose card was not solid at answer time")

    def test_counter_gate_rejects_a_started_but_not_solid_choose_card(self):
        sim = self.run_sim()
        deck = next(d for d in self.world["decks"] if d["id"] == "counters:CounterType")
        it = deck["items"][0]
        sim.state[(it["key"], it["id"])] = dict(phase="New")
        base = dict(s=5.0, d=5.0, due=0, last=0, reps=3, lapses=0, phase="Review")
        sim.state[("counters|CounterChoose", it["id"])] = dict(base, s=1.0)
        self.assertNotIn(it, sim.split(deck)[1])
        sim.state[("counters|CounterChoose", it["id"])] = base
        self.assertIn(it, sim.split(deck)[1])

    def test_hold_back_is_released_in_the_evening(self):
        sim = self.run_sim({"allowance": {"policy": "P1", "share": 0.5, "release_hour": 18}})
        evening = [s for s in sim.sessions if sim.hour(s["t"]) >= 18]
        self.assertTrue(evening, "fixture has no evening session")
        self.assertTrue(all(s["hold"] == 0 for s in evening))
        self.assertTrue(any(s["hold"] > 0 for s in sim.sessions if sim.hour(s["t"]) < 18), "hold-back never applied")

    def test_p2_d0_and_never_introduced_sections(self):
        def hold(d0, intro):
            sim = Sim(self.world, {"allowance": {"policy": "P2", **({"d0": d0} if d0 is not None else {})}}, 0)
            now = self.world["start_ms"] + 30 * DAY_MS
            now -= (sim.hour(now) - 10) * 3_600_000          # 10:00 local, before the release hour
            today = sim.day(now)
            sim.section_intro_day = dict(intro(today))
            sim.last_session_day = {"kanji": today, "grammar": today - 1, "words": today - 100, "counters": today - 100}
            return sim.held("kanji", now, 10)

        gap3 = lambda today: {"kanji": today, "grammar": today - 3}
        self.assertGreater(hold(2, gap3), 0)        # W 3 days without an introduction, S introduced today: protected
        self.assertEqual(hold(4, gap3), 0)          # d0 decides: a 3-day gap is below d0 = 4
        self.assertEqual(hold(None, gap3), 0)       # default d0 is 4
        self.assertGreater(hold(4, lambda today: {"kanji": today}), 0)   # never-introduced W: infinite gap
        self.assertEqual(hold(4, lambda today: {}), 0)                  # ... but not when S never introduced either

    def test_p2_protect_limits_held_sections(self):
        sim = Sim(self.world, {"allowance": {"policy": "P2", "d0": 2, "protect": ["counters"]}}, 0)
        now = self.world["start_ms"] + 30 * DAY_MS
        now -= (sim.hour(now) - 10) * 3_600_000
        today = sim.day(now)
        sim.section_intro_day = {"kanji": today, "grammar": today - 3}
        sim.last_session_day = {"kanji": today, "grammar": today - 1}
        self.assertEqual(sim.held("kanji", now, 10), 0)          # grammar would qualify but is not protected
        sim.p["allowance"]["protect"] = ["grammar"]
        self.assertGreater(sim.held("kanji", now, 10), 0)
        sim.p["allowance"]["protect"] = ["listening"]
        self.assertRaises(ValueError, sim.held, "kanji", now, 10)

    def test_p2_floor_never_lets_the_hold_empty_a_session(self):
        def emptied(floor):
            out = []
            for seed in range(3):
                sim = Sim(self.world, {"allowance": {"policy": "P2", "floor": floor}}, seed)
                sim.held = lambda section, now, total: 99      # hold everything, wherever P2 would hold
                sim.run()
                out += [s for s in sim.sessions if not s["extra"] and s["fresh_eligible"] and s["hold"] and s["n"] == 0
                        and s["remaining"] > s["budget"]]
                self.assertTrue(all(s["budget"] <= max(0, s["remaining"]) for s in sim.sessions))
            return out
        self.assertTrue(emptied(0))
        self.assertEqual(emptied(1), [])

    def test_extra_practice_deferral_order_and_truncation(self):
        """Spec mirrored by #164: kept due, kept fresh, deferred fresh, upcoming, deferred due; take(limit) can leave
        deferred items unserved (they stay due) and only those count as deferred."""
        day, now = DAY_MS, self.world["start_ms"] + 40 * DAY_MS
        key = "counters|CounterChoose"
        names = ["due_keep", "due_held", "fresh_keep", "fresh_held", "upcoming"]
        deck = dict(id="t:extra", section="counters", mode="CounterChoose", noise=0.0, shuffle_fresh=False, extra_limit=5,
                    items=[dict(key=key, id=n, label=n, charge="C|" + n) for n in names])
        world = dict(copy.deepcopy(self.world), practice_minimum=1)
        for limit, served, deferred in ((5, names[:1] + names[2:] + names[1:2], 0), (4, ["due_keep", "fresh_keep", "fresh_held", "upcoming"], 1),
                                        (2, ["due_keep", "fresh_keep"], 2)):
            sim = Sim(world, {"deferral": {"section": "counters", "hours": 48, "override": 0.5}}, 0)
            st = dict(s=5.0, d=5.0, reps=3, lapses=0, phase="Review")
            sim.state[(key, "due_keep")] = dict(st, due=now - 3_600_000, last=now - 5 * day)
            sim.state[(key, "due_held")] = dict(st, due=now - 3_600_000, last=now - 5 * day)
            sim.state[(key, "upcoming")] = dict(st, due=now + day, last=now - day)
            for n in ("due_held", "fresh_held"):
                sim.last_any[("counters", n)] = [(now - 3_600_000, "counters|CounterType")]
            q, info = sim.build(dict(deck, extra_limit=limit), now, 0, True, Rng(1), 0)
            self.assertEqual([it["id"] for it in q], served, limit)
            self.assertEqual(info["deferred"], deferred, limit)
            self.assertEqual(info["deferred_due"], int(limit < 5), limit)
            self.assertEqual((key, "due_held") in sim.deferred_open, limit < 5, limit)

    def test_deferral_never_empties_a_counter_session(self):
        base = self.run_sim()
        defer = self.run_sim({"deferral": {"section": "counters", "hours": 48, "override": 0.5}})
        # Paired trajectories diverge, so compare the invariant rather than session-by-session sizes.
        self.assertTrue(any(s["deferred"] for s in defer.sessions), "fixture never defers")
        for d in defer.sessions:
            if d["sec"] == "counters" and d["deferred"]:
                self.assertGreater(d["n"], 0, "deferral emptied a counter session")
        self.assertLessEqual(metrics(defer)["counters.within48"], metrics(base)["counters.within48"])

    def test_deferral_serves_held_reviews_when_no_new_item_fits_the_budget(self):
        world = copy.deepcopy(self.world)
        sim = Sim(world, {"deferral": {"section": "counters", "hours": 48, "override": 0.5}}, 0)
        now = world["start_ms"] + 20 * 86_400_000
        deck = next(d for d in world["decks"] if d["section"] == "counters" and sim.split(d)[0] and sim.split(d)[1])
        due = sim.split(deck)[0][0]
        for it in sim.split(deck)[0]:
            sim.state[(it["key"], it["id"])] = dict(sim.state[(it["key"], it["id"])], due=now + 86_400_000, last=now - 86_400_000)
        sim.state[(due["key"], due["id"])] = dict(sim.state[(due["key"], due["id"])], due=now - 3_600_000, last=now - 5 * 86_400_000)
        sim.last_any[("counters", due["id"])] = [(now - 3_600_000, "counters|other-mode")]
        queue, info = sim.build(deck, now, 0, False, Rng(1), 0)
        self.assertIn(due, queue)
        self.assertEqual(info["deferred_due"], 0, "a held review served by work conservation is not a deferral")
        self.assertNotIn((due["key"], due["id"]), sim.deferred_open)

    def test_deferral_never_holds_a_review_past_the_overdue_cap(self):
        day = 86_400_000
        key = "counters|CounterChoose"
        deck = dict(id="t:cap", section="counters", mode="CounterChoose", noise=0.0,
                    items=[dict(key=key, id=n, label=n) for n in ("kept", "late")])
        for cap, held in ((None, 1), (2, 0)):
            pol = {"section": "counters", "hours": 48, "override": 0.5}
            if cap is not None:
                pol["max_late_days"] = cap
            sim = Sim(self.world, {"deferral": pol}, 0)
            now = self.world["start_ms"] + 40 * day
            st = dict(s=5.0, d=5.0, reps=3, lapses=0, phase="Review")
            sim.state[(key, "kept")] = dict(st, due=now - 3_600_000, last=now - 5 * day)
            sim.state[(key, "late")] = dict(st, due=now - 3 * day, last=now - 33 * day)
            sim.last_any[("counters", "late")] = [(now - 3_600_000, "counters|other-mode")]
            q, info = sim.build(deck, now, 0, False, Rng(1), 0)
            self.assertEqual(info["deferred_due"], held, cap)
            self.assertEqual(len(q), 2 - held, cap)

    def test_c2_shadow_never_changes_the_applied_schedule(self):
        plain = metrics(self.run_sim({"concept": "C1"}))
        shadow = metrics(self.run_sim(merged({"concept": "C1", "c2_shadow": {"E": 3, "D": 2, "m": 1.3, "addcap": 30}})))
        for k, v in plain.items():
            self.assertEqual(v, shadow[k], k)

    def test_c7d0_shadow_is_noninterfering_and_applied_moves_only_el_dues(self):
        base = {"fuzz": True, "cycles": 4}
        plain = self.run_sim(base)
        shadow = self.run_sim(dict(base, c7d0={"arm": "shadow", "legacy_verified": True}))
        self.assertEqual([(r["t"], r["key"], r["item"], r["ok"], r["iv"]) for r in plain.records],
                         [(r["t"], r["key"], r["item"], r["ok"], r["iv"]) for r in shadow.records])
        dec = [r for r in shadow.records if r["c7"]]
        self.assertTrue(dec and {r["sec"] for r in dec} <= {"grammar", "counters"})
        self.assertTrue(all(r["ok"] for r in dec))
        M = metrics(shadow)
        self.assertIn("grammar.c7.qual_dates", M)
        self.assertGreater(M["tele.events_day_mean"], 0)
        applied = self.run_sim(dict(base, c7d0={"arm": "applied", "legacy_verified": True}))
        el = [r for r in applied.records if r["c7"] and r["c7"]["rs"] == "el"]
        if not el:
            self.skipTest("fixture produced no established decision")
        first = el[0]
        self.assertGreater(first["iv"], first["c7"]["b"] * 0.9)
        same = [r for r in shadow.records if (r["t"], r["key"], r["item"]) == (first["t"], first["key"], first["item"])]
        self.assertEqual(len(same), 1)
        self.assertGreater(first["iv"], same[0]["iv"])
        self.assertAlmostEqual(first["iv"] - same[0]["iv"], first["c7"]["dc"], delta=0.01)

    def test_c7d0_qualification_groups_by_utc_day_of_the_answer(self):
        # Owner decision (#165): C2 qualification uses UTC dates, not the learner's local days. Two answers per UTC
        # day whose local days differ (the later one is already past local midnight) must count as one date.
        from learning_timeline_sim import _c7_metrics, DAY_MS
        c7 = dict(st="e", rs="el", dc=1, ef=1300, b=10, nx=0)
        rs = []
        for d in range(40):
            rs.append(dict(t=d * DAY_MS + 3_600_000, day=d, c7=c7))
            rs.append(dict(t=d * DAY_MS + 23 * 3_600_000, day=d + 1, c7=c7))
        sessions = [dict(t=3_600_000, day=0, sec="other", recs=[])]
        import types
        M = _c7_metrics(types.SimpleNamespace(end=41 * DAY_MS, horizon=41 * DAY_MS), "grammar", rs, sessions)
        self.assertEqual(M["grammar.c7.qual_dates"], 17)      # UTC days 23..39 (D+1 = 40 is fully modelled)
        self.assertEqual(M["grammar.c7.eval_rows"], 34)
        M = _c7_metrics(types.SimpleNamespace(end=40 * DAY_MS, horizon=40 * DAY_MS), "grammar", rs, sessions)
        self.assertEqual(M["grammar.c7.qual_dates"], 16)      # day 39 needs day 40, which is not modelled

    def test_fuzz_rounds_half_up_like_kotlin(self):
        from learning_timeline_sim import interval_days, FACTOR, DECAY
        s = 2.5 / (0.9 ** (1 / DECAY) - 1) * FACTOR     # raw interval exactly 2.5 days
        self.assertEqual(interval_days(s), 3)

    def test_timeline_is_labelled_as_modelled(self):
        self.assertIn("MODELLED timeline", timeline(self.run_sim(), "fixture"))

    def test_concept_mapping_splits_facets_and_leaves_ungrouped_exercises_unmapped(self):
        c = self.world["concepts"]
        g = "grammar|Grammar\u001f"
        self.assertEqual((c[g + "g0"], c[g + "g3"]), ("grp-x", "grp-y"))
        self.assertEqual((c[g + "o0"], c[g + "o1"], c[g + "o2"]), ("ofm-scenes#adverb", "ofm-scenes#adverb", "ofm-scenes#suru"))
        self.assertNotIn(g + "o3", c)
        self.assertFalse(any(v.startswith("legacy:") for v in c.values()))

    def test_sessions_carry_their_simulated_start_time(self):
        sim = self.run_sim()
        for s in sim.sessions:
            self.assertGreaterEqual(s["t"], self.world["start_ms"])
            if s["recs"]:
                self.assertEqual(s["t"], s["recs"][0]["t"])

    def test_postponing_dues_past_the_horizon_hides_backlog_end_but_not_backlog_mean(self):
        sim = self.run_sim()
        before = metrics(sim)
        self.assertEqual(len(sim.backlog_days), len({s["day"] for s in sim.sessions}))
        for k, x in list(sim.state.items()):
            if x and x["phase"] != "New" and x["due"] <= sim.end:
                sim.state[k] = dict(x, due=sim.end + DAY_MS)
        after = metrics(sim)
        for sec in ("kanji", "grammar", "counters"):
            self.assertEqual(after[sec + ".backlog_end"], 0)
            self.assertEqual(after[sec + ".backlog_mean"], before[sec + ".backlog_mean"])
        self.assertGreater(before["backlog_mean"], 0)
        self.assertGreater(after["kanji.due_next28"] + after["grammar.due_next28"], 0)

    def test_probe_and_repetitive_metrics(self):
        sim = self.run_sim()
        M = metrics(sim)
        self.assertEqual([round((t - self.world["start_ms"]) / DAY_MS) for t, _ in sim.probes], [28])
        for sec in ("kanji", "grammar", "counters"):
            self.assertTrue(0 <= M[sec + ".probe28"] <= 100)
        self.assertIn("gc.probe28", M)
        self.assertEqual(M["repetitive"], M["grammar.repetitive"] + M["counters.repetitive"])
        self.assertGreaterEqual(M["grammar.rep24"], sim.confirm_n["grammar"])
        rec24 = sum(1 for r in sim.records if r["sec"] == "grammar" and not r["new"] and r["rep24"])
        self.assertEqual(M["grammar.rep24"], rec24 + sim.confirm_n["grammar"])
        # The probe answers nothing: an unprobed rerun has the same schedule.
        again = self.run_sim()
        self.assertEqual([(r["t"], r["item"], r["ok"]) for r in again.records], [(r["t"], r["item"], r["ok"]) for r in sim.records])

    def test_observed_metrics_come_from_logged_history(self):
        obs = observed(self.world)
        self.assertGreater(obs["intro_total"], 0)
        self.assertGreater(obs["kanji.reviews"] + obs["kanji.intro"], 0)
        self.assertIn("counters.within48", obs)

    def test_exporter_refuses_unknown_word_stacks(self):
        export, content = write_fixture(os.path.join(self.tmp.name, "bad"))
        with open(os.path.join(export, "settings.json"), encoding="utf-8") as f:
            settings = json.load(f)
        settings["wordStack"] = "words-unknown"
        dump(settings, os.path.join(export, "settings.json"))
        with self.assertRaises(ValueError):
            build_world(export, content, window_days=14, utc_offset_min=0)

    def test_exporter_refuses_unknown_grammar_scopes(self):
        export, content = write_fixture(os.path.join(self.tmp.name, "badgrammar"))
        with open(os.path.join(export, "settings.json"), encoding="utf-8") as f:
            settings = json.load(f)
        settings["grammarNew:" + REPO] = "n9"
        dump(settings, os.path.join(export, "settings.json"))
        with self.assertRaises(ValueError):
            build_world(export, content, window_days=14, utc_offset_min=0)

    def test_shadow_identity_is_checked_per_seed(self):
        import learning_timeline_sim as S
        self.assertIsNone(S.shadow_mismatches(self.world, merged({}), 2))
        shadow = merged({"c7d0": {"arm": "shadow", "legacy_verified": True}, "fuzz": True})
        self.assertEqual(S.shadow_mismatches(self.world, shadow, 2), [])
        real = S._schedule
        S._schedule = lambda args: json.dumps(sorted(args[1])) + str(args[2])
        try:
            self.assertEqual(S.shadow_mismatches(self.world, shadow, 2), [0, 1])
        finally:
            S._schedule = real

    # ----- accuracy review D on 902d23d (docs/skill-lessons.md) -----
    def test_reading_texts_in_two_modes_charge_once(self):
        def edit(export, _):
            path = os.path.join(export, "review_log.json")
            with open(path, encoding="utf-8") as f:
                log = json.load(f)
            t = max(r["atMs"] for r in log) - 3_600_000
            for i, mode in enumerate(("ReadOpen", "ReadClosed")):
                log.append(dict(id=len(log) + 1, sourceId=REPO, stack="reading-texts", kanji="text-1", mode=mode,
                                reading="", grade=3, atMs=t + i, sessionId=0, previousReadingStarted=0))
            dump(log, path)
        self.assertEqual(len(self.variant("reading2", edit)["external_intros"]), len(self.world["external_intros"]) + 1)

    def test_sessions_after_the_cutoff_are_not_activity(self):
        def edit(export, _):
            path = os.path.join(export, "study_sessions.json")
            with open(path, encoding="utf-8") as f:
                sessions = json.load(f)
            last = max(s["startedAtMs"] for s in sessions)
            sessions.append(dict(sourceId=REPO, stack="counters", mode="CounterChoose", extra=False, answered=0,
                                 startedAtMs=last + 4 * DAY_MS, endReason="Abandoned"))
            dump(sessions, path)
        self.assertEqual(self.variant("future", edit)["last_session_day"], self.world["last_session_day"])
        sim = Sim(self.world, {"allowance": {"policy": "P2", "d0": 2}}, 0)
        now = self.world["start_ms"] + 30 * DAY_MS
        now -= (sim.hour(now) - 10) * 3_600_000
        today = sim.day(now)
        sim.section_intro_day = {"kanji": today, "grammar": today - 3}
        sim.last_session_day = {"kanji": today, "grammar": today + 4}
        self.assertEqual(sim.held("kanji", now, 10), 0)
        sim.last_session_day["grammar"] = today - 1
        self.assertGreater(sim.held("kanji", now, 10), 0)

    def test_held_empty_counts_only_sessions_that_would_have_answered(self):
        def held_empty(world):
            sim = Sim(world, {"allowance": {"policy": "P2"}}, 0)
            sim.held = lambda section, now, total: 99
            return sum(v for k, v in metrics(sim.run()).items() if k.endswith(".held_empty"))
        self.assertGreater(held_empty(self.world), 0)
        silent = copy.deepcopy(self.world)
        for s in silent["sessions"]:
            s["answered"] = 0
        self.assertEqual(held_empty(silent), 0)

    def test_merged_records_nested_defaults_and_rejects_unsound_combinations(self):
        p = merged({"deferral": {"section": "counters", "hours": 48}, "c7d0": {"arm": "shadow"}})
        self.assertEqual(p["deferral"], {"section": "counters", "hours": 48, "override": 0.5, "max_late_days": None})
        self.assertEqual(p["c7d0"], {"arm": "shadow", "legacy_verified": False})
        with self.assertRaises(ValueError):
            merged({"c7d0": {"arm": "applied"}})          # dc is a fuzzed delta: applying it needs fuzz
        self.assertEqual(merged({"c7d0": {"arm": "applied"}, "fuzz": True})["c7d0"]["arm"], "applied")
        with self.assertRaises(ValueError):
            merged({"allowance": {"policy": "P2", "protect": ["listening"]}})
        with self.assertRaises(ValueError):
            merged({"deferral": {"hours": 48}})

    def test_word_level_fallback_uses_the_authored_kanji_list(self):
        def edit(export, content):
            with open(os.path.join(content, "words", "w9.md"), "w", encoding="utf-8") as f:
                f.write("---\nword: 山\nkanji: [一]\ntags: [noun]\n---\nbody\n")
            with open(os.path.join(content, "words", "w8.md"), "w", encoding="utf-8") as f:
                f.write("---\nword: 一\ntags: [noun]\n---\nbody\n")
        ids = {it["id"] for d in self.variant("wordlevel", edit)["decks"] if d["id"] == "words-n5:WordJpEn" for it in d["items"]}
        self.assertIn("w9", ids)          # authored 一 (N5), although the written 山 is N4
        self.assertNotIn("w8", ids)       # no authored kanji and no jlpt: only in words-all

    def test_unknown_word_stack_raises_without_word_content(self):
        def edit(export, content):
            for f in os.listdir(os.path.join(content, "words")):
                os.remove(os.path.join(content, "words", f))
            path = os.path.join(export, "settings.json")
            with open(path, encoding="utf-8") as f:
                settings = json.load(f)
            settings["wordStack"] = "words-unknown"
            dump(settings, path)
        with self.assertRaises(ValueError):
            self.variant("nowords", edit)

    def test_end_metrics_use_the_nominal_horizon(self):
        sim = self.run_sim()
        horizon = self.world["start_ms"] + 2 * self.world["cycle_days"] * DAY_MS
        self.assertEqual(sim.horizon, horizon)
        sim.end = horizon - 2 * DAY_MS
        keys = [k for k, x in sim.state.items() if sim.section_of_key.get(k[0]) == "kanji" and x and x.get("phase", "New") != "New"]
        for i, k in enumerate(keys):
            sim.state[k] = dict(sim.state[k], due=horizon + (27.5 if i == 0 else 40) * DAY_MS)
        self.assertEqual(metrics(sim)["kanji.due_next28"], 1)
        self.assertEqual(metrics(sim)["kanji.backlog_end"], 0)

    # ----- review findings on 902d23d (docs/skill-lessons.md) -----
    def variant(self, name: str, edit) -> dict:
        export, content = write_fixture(os.path.join(self.tmp.name, name))
        edit(export, content)
        return build_world(export, content, window_days=14, utc_offset_min=0)

    def test_empty_quiz_readings_mean_no_reading_questions(self):
        def edit(_, content):
            with open(os.path.join(content, "kanji", "k4e8c.md"), "w", encoding="utf-8") as f:
                f.write("---\nkanji: 二\ntags: [jlpt-n5]\nonyomi: [に]\nquizOnyomi: []\nkunyomi: [ふた.つ]\n---\nbody\n")
        w = self.variant("emptyquiz", edit)
        ids = {it["id"] for d in w["decks"] if d["mode"] == "KanjiReadings" for it in d["items"] if it["key"].endswith("KanjiOn")}
        self.assertNotIn("二/に", ids)
        self.assertIn("一/いち", ids)

    def test_every_new_reading_charges_the_allowance(self):
        def edit(_, content):
            with open(os.path.join(content, "kanji", "k4e8c.md"), "w", encoding="utf-8") as f:
                f.write("---\nkanji: 二\ntags: [jlpt-n5]\nonyomi: [に, じ]\nkunyomi: [ふた.つ]\n---\nbody\n")
        w = self.variant("tworeadings", edit)
        on = [it for d in w["decks"] if d["id"] == "jlpt-n5:KanjiReadings" for it in d["items"] if it["id"].startswith("二/")]
        self.assertEqual(len(on), 3)
        self.assertEqual(len({it["charge"] for it in on}), 3)
        self.assertTrue(all(it["charge"] for it in on))

    def test_week_plan_defaults_to_the_app_default(self):
        def edit(export, _):
            path = os.path.join(export, "settings.json")
            with open(path, encoding="utf-8") as f:
                s = json.load(f)
            del s["weekPlan"]
            dump(s, path)
        self.assertEqual(self.variant("noweek", edit)["allowance"]["week"], "FFFFFLL")

    def test_out_of_scope_counter_reviews_are_not_served(self):
        def edit(export, content):
            dump(dict(id="hai", level=4, counter="杯", cards=[dict(id="hai-0", text="{}", en="cups")]),
                 os.path.join(content, "counters", "hai.json"))
            path = os.path.join(export, "review_state.json")
            with open(path, encoding="utf-8") as f:
                st = json.load(f)
            st.append(dict(sourceId=REPO, stack="counters", kanji="hai-0", mode="CounterChoose", reading="", phase="Review",
                           stability=3.0, difficulty=5.0, reps=2, lapses=0, lastReviewMs=T0, dueMs=T0 + DAY_MS))
            dump(st, path)
        w = self.variant("counterscope", edit)
        sim = Sim(w, None, 0)
        deck = next(d for d in w["decks"] if d["id"] == "counters:CounterChoose")
        seen, fresh = sim.split(deck)
        self.assertNotIn("hai-0", {it["id"] for it in seen + fresh})
        self.assertTrue({it["id"] for it in seen} & {"hon-0", "hon-1", "hon-2", "hon-3"})

    def test_counter_labels_distinguish_cards(self):
        for d in self.world["decks"]:
            if d["section"] == "counters":
                labels = [it["label"] for it in d["items"]]
                self.assertEqual(len(labels), len(set(labels)), d["id"])

    def test_world_records_provenance(self):
        self.assertEqual(self.world["provenance"], dict(content_commit=None, export_format=None, events_truncated=None))
        w = self.variant("manifest", lambda export, _: dump(dict(formatVersion=10, eventsTruncated=False),
                                                            os.path.join(export, "export_manifest.json")))
        self.assertEqual(w["provenance"]["export_format"], 10)
        self.assertIs(w["provenance"]["events_truncated"], False)

    def test_full_day_allowance_rounds_half_up_like_kotlin(self):
        sim = Sim(copy.deepcopy(self.world), None, 0)
        sim.w["allowance"] = dict(base=5, week="FFFFFFF", min_capacity=40)
        sim.due_count = lambda now: 60
        sim.capacity = lambda today: 40
        self.assertEqual(sim.allowance(self.world["start_ms"] + DAY_MS)[0], 3)     # 5 × 0.5 = 2.5 → 3

    def test_unknown_policies_are_rejected(self):
        for bad in ({"allowance": {"policy": "P3"}}, {"alowance": {"policy": "P2"}}, {"c7d0": {"arm": "aplied"}},
                    {"answers": "M4"}, {"attendance": "A3"}):
            with self.assertRaises(ValueError, msg=bad):
                merged(bad)
        merged({"allowance": {"policy": "P2", "share": 0.1}, "c7d0": {"arm": "applied"}, "fuzz": True, "answers": "M3"})

    def test_paired_reports_sign_counts_and_relative_change_of_means(self):
        from learning_timeline_sim import paired
        d = paired([{"x": 1}, {"x": 2}, {"x": 3}, {"x": 0}], [{"x": 1}, {"x": 1}, {"x": 5}, {"x": 0}])["x"]
        self.assertEqual((d["up"], d["down"], d["same"]), (1, 1, 2))
        self.assertAlmostEqual(d["rel"], (6 / 4 - 7 / 4) / (7 / 4))
        self.assertIsNone(paired([{"x": 1}], [{"x": 0}])["x"]["rel"])

    def test_sessions_never_start_before_the_previous_one_ended(self):
        w = copy.deepcopy(self.world)
        w["sessions"] = sorted(w["sessions"] + [dict(s) for s in w["sessions"]], key=lambda s: s["t"])
        sim = Sim(w, None, 0).run()
        ts = [r["t"] for r in sim.records]
        self.assertEqual(ts, sorted(ts))
        self.assertGreaterEqual(sim.end, ts[-1])

    def test_answers_after_midnight_belong_to_the_next_day(self):
        w = copy.deepcopy(self.world)
        s = max(w["sessions"], key=lambda s: s["answered"] or 0)
        s["t"] = (s["t"] // DAY_MS + 1) * DAY_MS - 30_000          # offset 0: 23:59:30 local
        sim = Sim(w, None, 0).run()
        crossing = [r for r in sim.records if r["t"] % DAY_MS < 60_000]
        self.assertTrue(crossing, "no answer crossed midnight")
        for r in sim.records:
            self.assertEqual(r["day"], sim.day(r["t"]))
        for x in sim.sessions:
            self.assertEqual(x["charged"], sum(r["charged"] for r in x["recs"]))

    def test_observed_gap_uses_the_last_introduction_before_the_window(self):
        start = T0 + 40 * DAY_MS
        lo = start - 28 * DAY_MS
        deck = dict(id="counters:CounterChoose", section="counters",
                    items=[dict(key="counters|CounterChoose", id=i, charge="C|" + i) for i in "ab"])
        w = dict(start_ms=start, cycle_days=28, utc_offset_min=0, decks=[deck],
                 history=[dict(t=lo - 5 * DAY_MS, key="counters|CounterChoose", item="a", ok=True),
                          dict(t=lo + 10 * DAY_MS, key="counters|CounterChoose", item="b", ok=True)],
                 sessions=[dict(t=lo + 2 * DAY_MS, deck=deck["id"]), dict(t=lo + 10 * DAY_MS, deck=deck["id"])],
                 last_intro_day={"counters": (lo + 10 * DAY_MS) // DAY_MS})
        self.assertEqual(observed(w)["counters.gap_mean"], 3.5)

    def test_outputs_refuse_overwrites_and_the_repository(self):
        from learning_timeline_sim import guard_output
        here = os.path.dirname(os.path.abspath(__file__))
        with self.assertRaises(SystemExit):
            guard_output(os.path.join(here, "world-private.json"))
        guard_output(os.path.join(here, "world-private.json"), allow_repo=True)
        existing = os.path.join(self.tmp.name, "existing.json")
        dump({}, existing)
        with self.assertRaises(SystemExit):
            guard_output(existing)
        guard_output(existing, overwrite=True)
        guard_output(os.path.join(self.tmp.name, "new.json"))
        busy = os.path.join(self.tmp.name, "busy")
        os.makedirs(busy)
        dump({}, os.path.join(busy, "keep.json"))
        with self.assertRaises(SystemExit):
            write_fixture(busy)

    def test_clis_label_modelled_output_and_print_every_non_ok_fit(self):
        import contextlib
        import io
        import learning_timeline_export
        import learning_timeline_sim
        export, content = write_fixture(os.path.join(self.tmp.name, "cli"))
        out = os.path.join(self.tmp.name, "cli", "world.json")
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            learning_timeline_export.main([export, content, out, "--window-days", "14", "--utc-offset-min", "0"])
            learning_timeline_sim.main([out, "--seeds", "1"])
        text = buf.getvalue()
        self.assertRegex(text, r"grammar: sparse \(n=\d+\)")
        self.assertIn("content commit: none", text)
        self.assertIn("## P0 MODELLED", text)

    # ----- final review on b5b519f (docs/skill-lessons.md) -----
    def test_guard_follows_junctions_into_the_work_tree(self):
        from learning_timeline_sim import guard_output
        here = os.path.dirname(os.path.abspath(__file__))
        link = os.path.join(self.tmp.name, "junction")
        try:
            import _winapi
            _winapi.CreateJunction(here, link)
        except Exception:
            try:
                os.symlink(here, link, target_is_directory=True)
            except (OSError, NotImplementedError):
                self.skipTest("cannot create a junction or symlink here")
        try:
            with self.assertRaises(SystemExit):
                guard_output(os.path.join(link, "world-private.json"))
        finally:
            os.rmdir(link) if os.path.isdir(link) and not os.path.islink(link) else os.unlink(link)

    def test_cutoff_day_charges_consume_the_first_days_allowance(self):
        self.assertIsInstance(self.world["charged_today"], int)
        w = copy.deepcopy(self.world)
        w["charged_today"] = 0
        free = Sim(w, None, 0).allowance(w["start_ms"] + 60_000)
        w["charged_today"] = 2
        used = Sim(w, None, 0).allowance(w["start_ms"] + 60_000)
        self.assertEqual(used[0], free[0])
        self.assertEqual(used[1], max(0, free[1] - 2))

    def test_external_charges_precede_a_delayed_session(self):
        w = copy.deepcopy(self.world)
        s = next(x for x in w["sessions"] if not x["extra"] and (x["answered"] or 0) >= 3)
        w["sessions"] = sorted(w["sessions"] + [dict(s)], key=lambda x: x["t"])   # the copy is delayed by the first
        w["external_intros"] = [dict(t=s["t"] + 1_000, count=50)]
        sim = Sim(w, None, 0).run()
        cyc = w["cycle_days"] * DAY_MS
        first = [x for x in sim.sessions if x["deck"] == s["deck"] and x["t"] >= s["t"] + cyc][:2]
        self.assertEqual(len(first), 2)
        if first[1]["t"] == first[0]["t"]:
            self.skipTest("the first session was empty, so the copy was not delayed")
        self.assertEqual(first[1]["remaining"], 0)

    def test_fallback_keeps_excluded_states_out_of_active_decks(self):
        def edit(export, content):
            with open(os.path.join(content, "words", "w4.md"), "w", encoding="utf-8") as f:
                f.write("---\nword: これ\njlpt: 5\ntags: [pronoun]\n---\nbody\n")
            path = os.path.join(export, "review_state.json")
            with open(path, encoding="utf-8") as f:
                st = json.load(f)
            for stack, mode, item in (("words-n5", "WordReading", "w4"), ("counters", "CounterChoose", "gone-0")):
                st.append(dict(sourceId=REPO, stack=stack, kanji=item, mode=mode, reading="", phase="Review",
                               stability=3.0, difficulty=5.0, reps=2, lapses=0, lastReviewMs=T0, dueMs=T0 + DAY_MS))
            dump(st, path)
        w = self.variant("excluded", edit)
        active = {(it["key"], it["id"]) for d in w["decks"] for it in d["items"]}
        self.assertFalse({k for k in active if k[1] in ("w4", "gone-0") and k[0].split("|")[-1] in ("WordReading", "CounterChoose")})
        self.assertIn(("counters|CounterChoose", "gone-0"), {(s["key"], s["item"]) for s in w["states"]})

    def test_world_discloses_the_assumed_counter_group(self):
        self.assertIn("All (assumed", self.world["counter_group"])

    def test_evidence_expires_by_instant_within_a_day(self):
        from learning_timeline_sim import Evidence
        ev = Evidence(lambda t: int(t // DAY_MS))
        c = ("grammar", "grp-x")
        ev.add(10 * DAY_MS + 3_600_000, "grammar|Grammar", "g0", False, c)
        self.assertEqual(ev.status(c, 31 * DAY_MS, 2, 2), "weak")
        self.assertEqual(ev.status(c, 31 * DAY_MS + 2 * 3_600_000, 2, 2), "none")   # 21 days + 1 hour later

    def test_probes_use_the_state_at_the_probe_instant(self):
        sim = Sim(copy.deepcopy(self.world), None, 0)
        seen = []
        orig = sim.probe
        sim.probe = lambda t: (seen.append((t, max((r["t"] for r in sim.records), default=0))), orig(t))[1]
        sim.run()
        self.assertTrue(seen)
        for t, last in seen:
            self.assertLessEqual(last, t, "probe saw a later answer")

    def test_shadow_comparison_keeps_an_applied_c7d0_arm(self):
        from learning_timeline_sim import shadow_mismatches
        pol = dict(fuzz=True, c7d0={"arm": "applied", "legacy_verified": True},
                   c2_shadow={"E": 2, "D": 2, "m": 1.5, "addcap": 7})
        self.assertEqual(shadow_mismatches(self.world, pol, 2), [])

    def test_nested_policy_keys_and_values_are_validated(self):
        for bad in ({"allowance": {"policy": "P2", "shar": 0.1}}, {"concept": "CI"}, {"evidence": {"E": 2, "X": 1}},
                    {"c2_shadow": {"E": 2, "D": 2, "m": 1.5}}, {"deferral": {"section": "counters", "hours": 24, "ovr": 1}},
                    {"allowance": None}, {"c7d0": "shadow"}):
            with self.assertRaises(ValueError, msg=bad):
                merged(bad)
        from learning_timeline_sim import DEFAULT_POLICY
        self.assertEqual(merged({"evidence": {"E": 9}})["evidence"], {**DEFAULT_POLICY["evidence"], "E": 9})

    def test_hard_grades_use_fsrs_hard_factors(self):
        from learning_timeline_sim import W, review
        self.assertAlmostEqual(review(None, 2, 0, None)["s"], W[1])
        x = dict(s=5.0, d=5.0, last=0, reps=2, lapses=0, phase="Review", due=5 * DAY_MS)
        hard, good, easy = (review(x, g, 6 * DAY_MS, None)["s"] for g in (2, 3, 4))
        self.assertLess(hard, good)
        self.assertLess(good, easy)
        self.assertAlmostEqual((hard - 5.0) / (good - 5.0), W[15])
        self.assertAlmostEqual((easy - 5.0) / (good - 5.0), W[16])

    # ----- re-review on 761d30c (docs/skill-lessons.md) -----
    def test_nested_policy_values_are_validated(self):
        for bad in ({"deferral": {"section": "counter", "hours": 48}}, {"deferral": {"section": "counters", "hours": 0}},
                    {"allowance": {"policy": "P2", "share": -1}}, {"allowance": {"policy": "P2", "share": float("nan")}},
                    {"allowance": {"policy": "P2", "release_hour": 24}}, {"evidence": {"E": -4, "D": -2}},
                    {"fuzz": "false"}, {"advance": 1},
                    {"fuzz": True, "c7d0": {"arm": "applied", "legacy_verified": "false"}}):
            with self.assertRaises(ValueError, msg=bad):
                merged(bad)
        merged({"fuzz": True, "c7d0": {"arm": "applied", "legacy_verified": False},
                "allowance": {"policy": "P2", "share": 1}, "deferral": {"section": "counters", "hours": 48}})

    def test_guard_refuses_hard_linked_outputs(self):
        from learning_timeline_sim import guard_output
        inside = os.path.join(self.tmp.name, "inside.json")
        outside = os.path.join(self.tmp.name, "outside.json")
        with open(inside, "w", encoding="utf-8") as f:
            f.write("keep")
        try:
            os.link(inside, outside)
        except (OSError, NotImplementedError):
            self.skipTest("cannot create a hard link here")
        with self.assertRaises(SystemExit):
            guard_output(outside, overwrite=True, allow_repo=True)

    def test_fallback_skips_mode_ineligible_counter_reviews(self):
        def edit(export, content):
            path = os.path.join(content, "counters", "hon.json")
            with open(path, encoding="utf-8") as f:
                hon = json.load(f)
            hon["cards"][0]["phrase"] = "さんぼん"
            dump(hon, path)
            path = os.path.join(export, "review_state.json")
            with open(path, encoding="utf-8") as f:
                st = json.load(f)
            st.append(dict(sourceId=REPO, stack="counters", kanji="hon-0", mode="CounterReading", reading="", phase="Review",
                           stability=3.0, difficulty=5.0, reps=2, lapses=0, lastReviewMs=T0, dueMs=T0 + DAY_MS))
            dump(st, path)
        w = self.variant("kana-counter", edit)
        active = {(it["key"], it["id"]) for d in w["decks"] for it in d["items"]}
        self.assertNotIn(("counters|CounterReading", "hon-0"), active)
        self.assertIn(("counters|CounterReading", "hon-0"), {(s["key"], s["item"]) for s in w["states"]})

    def test_unserved_section_states_count_in_the_shared_backlog(self):
        def edit(export, content):
            path = os.path.join(export, "review_state.json")
            with open(path, encoding="utf-8") as f:
                st = json.load(f)
            for i in range(80):
                st.append(dict(sourceId=REPO, stack="reading-texts", kanji="text-%d" % i, mode="ReadingOpenBook", reading="",
                               phase="Review", stability=3.0, difficulty=5.0, reps=2, lapses=0, lastReviewMs=T0,
                               dueMs=T0 + DAY_MS))
            st.append(dict(sourceId=REPO, stack="listening", kanji="l-0", mode="Listening", reading="", phase="Review",
                           stability=3.0, difficulty=5.0, reps=2, lapses=0, lastReviewMs=T0, dueMs=T0 + DAY_MS))
            dump(st, path)
        w = self.variant("reading-backlog", edit)
        self.assertEqual(len(w["backlog_dues"]), 80)      # Listening is excluded, as in ReviewDao.dueCount callers
        at = w["start_ms"] + 2 * DAY_MS
        self.assertEqual(Sim(w, None, 0).due_count(at) - Sim(self.world, None, 0).due_count(at), 80)
        self.assertTrue(all(h["grade"] in (1, 2, 3, 4) for h in self.world["history"]))

    # ----- re-review on d015fe9 (docs/skill-lessons.md) -----
    def test_unserved_backlog_is_held_at_its_cutoff_count(self):
        from learning_timeline_sim import metrics
        def edit(export, content):
            path = os.path.join(export, "review_state.json")
            with open(path, encoding="utf-8") as f:
                st = json.load(f)
            for i in range(80):
                due = T0 + 14 * DAY_MS + (1 + i % 10) * DAY_MS       # all due after the cutoff
                st.append(dict(sourceId=REPO, stack="reading-texts", kanji="text-%d" % i, mode="ReadingOpenBook",
                               reading="", phase="Review", stability=3.0, difficulty=5.0, reps=2, lapses=0,
                               lastReviewMs=T0, dueMs=due))
            dump(st, path)
        w = self.variant("reading-later", edit)
        self.assertTrue(all(d > w["start_ms"] for d in w["backlog_dues"]))
        at = w["start_ms"] + 20 * DAY_MS
        self.assertEqual(Sim(w, None, 0).due_count(at), Sim(self.world, None, 0).due_count(at))
        budgets = lambda world: sum(1 for s in Sim(world, None, 0).run().sessions if not s["extra"] and s["remaining"] > 0)
        self.assertEqual(budgets(w), budgets(self.world))
        sat = copy.deepcopy(self.world)
        sat["backlog_dues"] = [sat["start_ms"] - 1] * 200
        sim = Sim(sat, None, 0).run()
        self.assertGreater(metrics(sim)["ext_backlog_days"], 0)
        self.assertEqual(metrics(Sim(self.world, None, 0).run())["ext_backlog_days"], 0)

    def test_unserved_answers_count_in_later_capacity(self):
        self.assertIn("unserved_daily", self.world)
        w = copy.deepcopy(self.world)
        w["unserved_daily"] = 0
        sim = Sim(w, None, 0).run()
        day = sim.day(w["start_ms"]) + 20
        w = copy.deepcopy(w)
        w["unserved_daily"] = 500
        more = Sim(w, None, 0).run()
        self.assertGreater(more.capacity(day), sim.capacity(day))

    def test_answers_of_deleted_counters_still_charge(self):
        cutoff = []
        def edit(export, content):
            path = os.path.join(export, "review_log.json")
            with open(path, encoding="utf-8") as f:
                log = json.load(f)
            last = max(r["atMs"] for r in log)
            cutoff.append(last)
            nid = max(r["id"] for r in log)
            for i in range(4):
                log.append(dict(log[-1], id=nid + 1 + i, stack="counters", kanji="deleted-%d" % i, mode="CounterChoose",
                                reading="", grade=3, atMs=last - 1000 + i, sessionId=None))
            log.sort(key=lambda r: r["atMs"])
            dump(log, path)
        w = self.variant("deleted-counters", edit)
        self.assertEqual(w["charged_today"] - self.world["charged_today"], 4)
        self.assertEqual(w["last_intro_day"]["counters"], (cutoff[0] - 1000) // DAY_MS)
        self.assertEqual(observed(w)["counters.intro"] - observed(self.world)["counters.intro"], 4)
        active = {it["id"] for d in w["decks"] for it in d["items"]}
        self.assertFalse({"deleted-%d" % i for i in range(4)} & active)

    def test_counter_reading_normalizes_kana_like_the_app(self):
        def edit(export, content):
            path = os.path.join(content, "counters", "hon.json")
            with open(path, encoding="utf-8") as f:
                hon = json.load(f)
            hon["cards"][0]["phrase"] = "ｻﾝﾎﾞﾝ"
            dump(hon, path)
        w = self.variant("halfwidth", edit)
        reading = [it["id"] for d in w["decks"] if d["id"] == "counters:CounterReading" for it in d["items"]]
        self.assertNotIn("hon-0", reading)
        self.assertIn("hon-1", reading)

    def test_p0_rejects_hold_parameters(self):
        for extra in ({"share": -1}, {"release_hour": 99}, {"d0": 4}):
            with self.assertRaises(ValueError, msg=extra):
                merged({"allowance": dict(policy="P0", **extra)})
    # ----- re-review on 9a37497 (docs/skill-lessons.md) -----
    def test_unserved_answers_never_lower_capacity(self):
        sims = []
        for extra in (0, 6):
            w = copy.deepcopy(self.world)
            w["unserved_daily"] = extra
            sim = Sim(w, None, 0)
            f = sim.day(w["start_ms"])
            sim.daily_reviews.clear()
            sim.daily_reviews.update({f + i: (60 if i % 3 == 0 else 0) for i in range(1, 15)})
            sims.append(sim.capacity(f + 15))
        self.assertGreaterEqual(sims[0], 60)
        self.assertGreater(sims[1], sims[0])

    def test_ext_backlog_days_count_only_a_changed_allowance(self):
        w = copy.deepcopy(self.world)
        w["allowance"]["week"] = ["O"] * 7
        w["backlog_dues"] = [w["start_ms"] - 1] * 200
        sim = Sim(w, None, 0)
        sim.allowance(w["start_ms"] + DAY_MS)
        self.assertFalse(sim.ext_limited_days)
        w = copy.deepcopy(self.world)
        w["allowance"]["week"] = ["F"] * 7
        w["backlog_dues"] = [w["start_ms"] - 1] * 200
        sim = Sim(w, None, 0)
        sim.allowance(w["start_ms"] + DAY_MS)
        self.assertTrue(sim.ext_limited_days)

    def test_counter_reading_whitespace_follows_kotlin(self):
        from learning_timeline_export import counter_kana_only
        self.assertFalse(counter_kana_only("ほん\u0085"))
        self.assertTrue(counter_kana_only("ほ ん\u3000"))
    # ----- re-review on d8b9301 (docs/skill-lessons.md) -----
    def test_unserved_daily_uses_the_same_window_for_days_and_answers(self):
        def edit(export, content):
            path = os.path.join(export, "review_log.json")
            with open(path, encoding="utf-8") as f:
                log = json.load(f)
            last = max(log, key=lambda r: r["atMs"])
            if last["stack"] in ("hiragana", "katakana") or last["mode"] == "Listening":
                self.skipTest("fixture cutoff row is not a modelled answer")
            reading = dict(last, id=last["id"] + 1, stack="reading-texts", kanji="t1", mode="ReadingOpenBook",
                           reading="", atMs=last["atMs"] - 14 * DAY_MS + 1000, sessionId=None)
            dump([reading, last], path)
        w = self.variant("unserved-boundary", edit)
        self.assertEqual(w["unserved_daily"], 0.5)      # one unserved answer over two study days, boundary day included

    def test_policy_names_differing_only_in_case_are_rejected(self):
        import learning_timeline_sim
        out = os.path.join(self.tmp.name, "caseworld.json")
        dump(self.world, out)
        with self.assertRaises(SystemExit):
            learning_timeline_sim.main([out, "--seeds", "1", "--policy", "A={}", "--policy", "a={}"])

    def test_never_introducing_section_is_flagged(self):
        w = copy.deepcopy(self.world)
        for d in w["decks"]:
            if d["section"] == "grammar":
                for it in d["items"]:
                    it["new_ok"] = False
        w["last_intro_day"].pop("grammar", None)
        M = metrics(Sim(w, None, 0).run())
        if "grammar.never_intro" not in M:
            self.skipTest("no grammar sessions modelled")
        self.assertEqual(M["grammar.never_intro"], 1)
        self.assertGreater(M["grammar.gap_mean"], 0)

    def test_exact_dst_transition_instant(self):
        from learning_timeline_export import offset_rows
        try:
            import zoneinfo
            zoneinfo.ZoneInfo("Australia/Lord_Howe")
        except Exception:
            self.skipTest("no tz data")
        start = 1728086400000                       # 2024-10-05 00:00 UTC; Lord Howe +10:30 -> +11:00 at 15:30 UTC
        rows = offset_rows("Australia/Lord_Howe", start, start + DAY_MS)
        self.assertEqual([r[1] for r in rows], [630, 660])
        self.assertEqual(rows[1][0], start + (15 * 60 + 30) * 60_000)

    def test_duplicate_policy_names_are_rejected(self):
        import learning_timeline_sim
        out = os.path.join(self.tmp.name, "dupworld.json")
        dump(self.world, out)
        with self.assertRaises(SystemExit):
            learning_timeline_sim.main([out, "--seeds", "1", "--policy", 'A={"answers":"M1"}', "--policy", 'A={"answers":"M2"}'])

    def test_timelines_list_unrecorded_confirmations(self):
        sim = Sim(copy.deepcopy(self.world), {"attendance": "A2"}, 0).run()
        n = sum(len(s["confirms"]) for s in sim.sessions)
        if not n:
            self.skipTest("no confirmation modelled")
        text = timeline(sim, "A2")
        self.assertIn("unrecorded confirmations", text)
        labels = [lbl for s in sim.sessions for _, lbl in s["confirms"]]
        self.assertTrue(all(("=" + lbl) in text for lbl in labels))

    def test_scopes_are_validated_before_content_is_read(self):
        def edit(export, content):
            with open(os.path.join(content, "grammar", "broken.json"), "w", encoding="utf-8") as f:
                f.write("{not json")
            path = os.path.join(export, "settings.json")
            with open(path, encoding="utf-8") as f:
                s = json.load(f)
            s["grammarNew:" + REPO] = "n9"
            dump(s, path)
        with self.assertRaises(ValueError) as e:
            self.variant("badscope", edit)
        self.assertIn("grammar scope", str(e.exception))

    def test_world_bytes_do_not_depend_on_the_hash_seed(self):
        import hashlib
        import subprocess
        export, content = write_fixture(os.path.join(self.tmp.name, "hashseed"))
        here = os.path.dirname(os.path.abspath(__file__))
        digests = []
        for seed in ("1", "2"):
            out = os.path.join(self.tmp.name, "hashseed", "world%s.json" % seed)
            env = dict(os.environ, PYTHONHASHSEED=seed)
            subprocess.run([sys.executable, os.path.join(here, "learning_timeline_export.py"), export, content, out,
                            "--window-days", "14", "--utc-offset-min", "0"], check=True, env=env, capture_output=True)
            with open(out, "rb") as f:
                digests.append(hashlib.sha256(f.read()).hexdigest())
        self.assertEqual(digests[0], digests[1])


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--write-fixture":
        print(write_fixture(sys.argv[2]))
    else:
        unittest.main()
