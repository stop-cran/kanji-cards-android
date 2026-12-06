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
from learning_timeline_sim import DAY_MS, Rng, Sim, merged, metrics, timeline

REPO = "example/learning-content"
T0 = 1_700_000_000_000  # synthetic anchor, not a learner's time


def dump(data, path: str) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)


def write_fixture(root: str) -> tuple[str, str]:
    """A tiny made-up content tree and export covering all four allowance sections."""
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
        cls.world = build_world(export, content, window_days=14)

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
        for r in sim.records:
            if r["key"] == "counters|CounterType" and r["new"]:
                ch = sim.state.get(("counters|CounterChoose", r["item"]))
                self.assertIsNotNone(ch)

    def test_deferral_never_empties_a_counter_session(self):
        base = self.run_sim()
        defer = self.run_sim({"deferral": {"section": "counters", "hours": 48, "override": 0.5}})
        for b, d in zip(base.sessions, defer.sessions):
            if b["sec"] == "counters" and b["n"]:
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
        self.assertEqual(info["deferred_due"], 1)
        self.assertIn(due, queue)

    def test_deferral_never_holds_a_review_past_the_overdue_cap(self):
        day = 86_400_000
        for cap, held in ((None, 1), (2, 0)):
            pol = {"section": "counters", "hours": 48, "override": 0.5}
            if cap is not None:
                pol["max_late_days"] = cap
            world = copy.deepcopy(self.world)
            sim = Sim(world, {"deferral": pol}, 0)
            now = world["start_ms"] + 40 * day
            deck = next(d for d in world["decks"] if d["section"] == "counters" and sim.split(d)[0])
            due = sim.split(deck)[0][0]
            sim.state[(due["key"], due["id"])] = dict(sim.state[(due["key"], due["id"])], due=now - 3 * day, last=now - 33 * day)
            sim.last_any[("counters", due["id"])] = [(now - 3_600_000, "counters|other-mode")]
            _, info = sim.build(deck, now, 0, False, Rng(1), 0)
            self.assertEqual(info["deferred_due"], held, cap)

    def test_c2_shadow_never_changes_the_applied_schedule(self):
        plain = metrics(self.run_sim({"concept": "C1"}))
        shadow = metrics(self.run_sim(merged({"concept": "C1", "c2_shadow": {"E": 3, "D": 2, "m": 1.3, "addcap": 30}})))
        for k, v in plain.items():
            self.assertEqual(v, shadow[k], k)

    def test_timeline_is_labelled_as_modelled(self):
        self.assertIn("MODELLED timeline", timeline(self.run_sim(), "fixture"))


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--write-fixture":
        print(write_fixture(sys.argv[2]))
    else:
        unittest.main()
