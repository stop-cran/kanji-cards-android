"""Known-answer tests for the c7d0 reference evaluator (c2s-7 §3.2, §6, §7.3, §7.4). Data-free.

Run: cd tools; python -m unittest test_c2_shadow
"""

import struct
import unittest

import c2_shadow as c
import learning_timeline_sim as sim

T0 = 1767225600000
DAY = c.DAY_MS
R = dict(phase="Review", s=10.0, d=5.0, last=T0, due=T0 + 10 * DAY, reps=3, lapses=0)


def bits(x: float) -> str:
    return "0x%016x" % struct.unpack(">Q", struct.pack(">d", x))[0]


class Cli(unittest.TestCase):
    def test_output_never_replaces_its_input_or_an_existing_file(self):
        import contextlib
        import io
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            inp = os.path.join(d, "rows.jsonl")
            with open(inp, "w", encoding="utf-8") as f:
                f.write("keep\n")
            for out in (inp, os.path.join(d, ".", "rows.jsonl")):
                with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()):
                    c.main(["--in", inp, "--out", out])
            with open(inp, encoding="utf-8") as f:
                self.assertEqual(f.read(), "keep\n")

    def test_io_and_row_errors_print_the_type_only(self):
        import contextlib
        import io
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            bad = os.path.join(d, "PRIVATE_rows.jsonl")
            with open(bad, "w", encoding="utf-8") as f:
                f.write('{"PRIVATE": 1}\n')
            for inp in (os.path.join(d, "PRIVATE_MISSING.jsonl"), bad):
                out = os.path.join(d, "out.jsonl")
                buf = io.StringIO()
                with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
                    self.assertEqual(c.main(["--in", inp, "--out", out]), 2)
                self.assertNotIn("PRIVATE", buf.getvalue())
                self.assertFalse(os.path.exists(out))

    def test_a_failed_write_leaves_no_partial_output(self):
        import builtins
        import contextlib
        import io
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            inp = os.path.join(d, "rows.jsonl")
            with open(inp, "w", encoding="utf-8") as f:
                import json
                f.write(json.dumps(ev_row([], nk=5)) + "\n")
            out = os.path.join(d, "out.jsonl")
            real_open = builtins.open

            class Failing:
                def __init__(self, f):
                    self.f = f
                def __enter__(self):
                    return self
                def __exit__(self, *e):
                    self.f.close()
                def write(self, data):
                    self.f.write(data[:10])
                    raise OSError("PRIVATE disk full")

            def fake_open(path, mode="r", *a, **k):
                f = real_open(path, mode, *a, **k)
                return Failing(f) if path == out else f
            builtins.open = fake_open
            try:
                buf = io.StringIO()
                with contextlib.redirect_stdout(buf):
                    self.assertEqual(c.main(["--in", inp, "--out", out]), 2)
            finally:
                builtins.open = real_open
            self.assertFalse(os.path.exists(out))
            self.assertNotIn("PRIVATE", buf.getvalue())
            # an existing destination is never removed
            with open(out, "w", encoding="utf-8") as f:
                f.write("keep\n")
            with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()):
                c.main(["--in", inp, "--out", out])
            with open(out, encoding="utf-8") as f:
                self.assertEqual(f.read(), "keep\n")


class Arithmetic(unittest.TestCase):
    def test_seed_and_fuzz_vectors(self):
        self.assertEqual(c.seed("synthetic0", "CounterChoose", 2), -1602349800)
        self.assertEqual(c.fuzzed(100, -1602349800), 102)
        self.assertEqual(c.seed("synthetic0", "CounterChoose", 3), -1602349799)
        self.assertEqual(c.fuzzed(100, -1602349799), 99)
        s6 = c.seed("synthetic6", "CounterChoose", 2)
        self.assertEqual(s6, -2072426210)
        self.assertEqual([c.fuzzed(d, s6) for d in (6, 7, 8)], [5, 7, 8])
        self.assertEqual(c.seed("é", "Grammar", 0), 73713064)
        self.assertEqual(c.seed("𠮷x", "Grammar", 1), -1782490205)
        self.assertEqual(c.fuzzed(2, s6), 2)
        self.assertEqual(c.fuzzed(100, None), 100)

    def test_fsrs_known_answers(self):
        s0 = c.seed("synthetic0", "CounterChoose", 0)
        self.assertEqual(s0, -1602349802)
        k1 = c.fsrs_review(None, 3, T0, None, s0)
        self.assertEqual((bits(k1["s"]), bits(k1["d"]), k1["b"], k1["fb"], k1["due"], k1["reps"]),
                         ("0x4009624dd2f1a9fc", "0x401521367d3c7fc6", 3, 3, 1767484800000, 1))
        k2 = c.fsrs_review(None, 3, T0, 1.0, s0)
        self.assertEqual((k2["s"], k2["d"], k2["fb"], k2["due"]), (1.0, k1["d"], 1, 1767312000000))
        g = c.seed("g-ex-1", "Grammar", 3)
        self.assertEqual(g, -781457665)
        cases = {3: ("0x40407a25528faa90", "0x4013f7a2fe440474", 33, 32, 1770854400000),
                 2: ("0x402ea0b916b11124", "0x4017329ecd5cdbdc", 15, 15, 1769385600000),
                 4: ("0x4053a83bf0cbf6a7", "0x4010bca72f2b2d0d", 79, 77, 1774742400000)}
        for grade, (s, d, b, fb, due) in cases.items():
            n = c.fsrs_review(R, grade, T0 + 10 * DAY, None, g)
            self.assertEqual((bits(n["s"]), bits(n["d"]), n["b"], n["fb"], n["due"]), (s, d, b, fb, due), grade)
        k6 = c.fsrs_review(R, 1, T0 + 10 * DAY, None, g)
        self.assertEqual((k6["phase"], bits(k6["s"]), bits(k6["d"]), k6["due"], k6["lapses"]),
                         ("Learning", "0x4000dc8fdb050631", "0x401a6d9a9c75b343", 1768090200000, 1))
        k7 = c.fsrs_review(R, 3, T0 + 2 * 3_600_000, None, g)
        self.assertEqual((bits(k7["s"]), bits(k7["d"]), k7["fb"], k7["due"]), ("0x402c27c9e2f6f56a", cases[3][1], 14, 1768442400000))
        x8 = dict(phase="Review", s=300.0, d=3.0, last=T0, due=T0, reps=9, lapses=1)
        k8 = c.fsrs_review(x8, 3, T0 + 300 * DAY, None, c.seed("synthetic6", "CounterType", 9))
        self.assertEqual((bits(k8["s"]), bits(k8["d"]), k8["b"], k8["fb"], k8["due"], k8["reps"]),
                         ("0x408c811e000bbe5b", "0x4008021d6fa10538", 912, 889, 1869955200000, 10))

    def test_simulator_fsrs_matches_reference(self):
        for x, g, t in ((None, 3, T0), (R, 3, T0 + 10 * DAY), (R, 1, T0 + 10 * DAY), (R, 3, T0 + 7_200_000)):
            a = sim.review(x, g, t, None, -781457665)
            b = c.fsrs_review(x, g, t, None, -781457665)
            self.assertEqual((a["s"], a["d"], a["due"], a["phase"]), (b["s"], b["d"], b["due"], b["phase"]))

    def test_o1a_grid(self):
        cg = fc = 0
        for b in range(3, 366):
            a = min(13 * b // 10, b + 30, 365)
            for i in range(1000):
                unit = (i + 0.5) / 1000
                spread = lambda d: 0.10 if d < 7 else 0.05
                fz = lambda d: d if d < 3 else min(36500, max(2, c.round_half_up(d * (1 + spread(d) * (2 * unit - 1)))))
                fb, fa = fz(b), fz(a)
                if a <= b or fa <= fb:
                    cg += 1
                elif 10 * fa > 13 * fb:
                    fc += 1
        self.assertEqual((cg, fc), (2180, 17211))


def ev_row(rows, cx="T", production=False, nk=None, **kw):
    """A decision row on local day 1000 (UTC) whose target passes every per-key gate."""
    T = 1000 * DAY + 12 * 3_600_000
    asof = [[k, x, at, i + 1, g, "Grammar", p, True] for i, (k, x, at, g, p) in enumerate(rows)]
    row = dict(T=T, zone="UTC", target=dict(stack="grammar", item="t", mode="Grammar"), targetCx=cx, cid="c1",
               production=production, prompt="choose", pm=1, ph="Review", pl=T - 5 * DAY, vr=4, grade=3,
               postPhase="Review", b=10, bd=T + 10 * DAY, priorSameKeyVerifiedSuccesses=2,
               targetHistory=[["Grammar", T - 5 * DAY, 3, "choose", True]], asOf=asof, hw=len(asof) + 1)
    if nk is not None:
        row["nk"] = nk
    row.update(kw)
    return row


def at(day_before, h=10):
    return (1000 - day_before) * DAY + h * 3_600_000


class Status(unittest.TestCase):
    def test_burst_is_capped(self):
        rows = [("k%d" % i, "c%03d" % i, at(10), 3, False) for i in range(197)]
        rows += [("y", "y1", at(11), 3, False), ("z", "z1", at(11), 1, False)]
        st, n = c.concept_status(ev_row(rows), c.Zone("UTC").day)
        self.assertEqual((n["ns"], n["nf"], st), (4, 1, "p"))

    def test_dominant_context_counterexample(self):
        rows = [("a%d" % i, "A", at(10), 3, False) for i in range(100)]
        rows += [("b", "B", at(11), 3, False), ("c", "C", at(11), 3, False), ("b", "B", at(10), 1, False), ("c", "C", at(10), 1, False)]
        st, n = c.concept_status(ev_row(rows, nk=5), c.Zone("UTC").day)
        self.assertEqual((n["ns"], n["nf"], st), (3, 2, "w"))

    def test_items_counted_once_across_modes(self):
        rows = [("i", "A", at(3), 3, False), ("i", "A", at(4), 3, False), ("j", "B", at(4), 3, False)]
        st, n = c.concept_status(ev_row(rows, nk=5), c.Zone("UTC").day)
        self.assertEqual((n["ne"], n["ni"]), (3, 2))

    def established(self, production=False, prod_rows=True):
        return [("a", "A", at(3), 3, prod_rows), ("b", "B", at(3), 3, prod_rows), ("c", "C", at(4), 3, False)]

    def test_el_and_arithmetic(self):
        out = c.decide(ev_row(self.established()))
        self.assertEqual((out["st"], out["rs"]), ("e", "el"))
        self.assertEqual((out["a"], out["dc"], out["ef"]), (13, out["fa"] - out["fb"], (2000 * 13 + 10) // 20))

    def test_dates_are_utc_and_zone_is_ignored(self):
        # 23:30 UTC on the day before T: evidence day D-1 in UTC, but day D at UTC+01:00 (excluded under local dates).
        late = 1000 * DAY - 1_800_000
        rows = [("a", "A", at(3), 3, False), ("b", "B", late, 3, False)]
        utc = c.decide(ev_row(rows, nk=5, zone=None))
        self.assertEqual(utc, c.decide(ev_row(rows, nk=5, zone="UTC+01:00")))
        self.assertEqual(utc["ne"], 2)
        self.assertEqual(c.decide(ev_row(rows, nk=5), c.Zone("UTC+01:00").day)["ne"], 1)

    def test_target_context_and_today_excluded(self):
        rows = self.established() + [("t2", "T", at(2), 1, False), ("d", "D", at(0), 1, False)]
        self.assertEqual(c.decide(ev_row(rows))["rs"], "el")

    def test_production_needs_two_production_contexts(self):
        self.assertEqual(c.decide(ev_row(self.established(prod_rows=False), production=True))["rs"], "ne")
        self.assertEqual(c.decide(ev_row(self.established(), production=True))["rs"], "el")

    def test_recent_failure_and_small_concept(self):
        self.assertEqual(c.decide(ev_row(self.established() + [("d", "D", at(7), 1, False)]))["st"], "w")
        self.assertEqual(c.decide(ev_row(self.established(), nk=2))["rs"], "sm")

    def test_precedence(self):
        e = self.established()
        cases = [(dict(pm=2), "pm"), (dict(grade=4, pm=2), "pm"), (dict(grade=2), "gr"), (dict(ph="Learning"), "nr"),
                 (dict(priorSameKeyVerifiedSuccesses=1), "fr"), (dict(pl=1000 * DAY + 3_600_000), "sd"),
                 (dict(prompt=None), "tu"), (dict(b=2, bd=None), "si"), (dict(cid=None, mapping="unmapped"), "um")]
        for kw, want in cases:
            self.assertEqual(c.decide(ev_row(e, **kw))["rs"], want, kw)

    def test_history_without_a_valid_prompt_type_is_unknown(self):
        # C2-POLICIES §5.2: an invalid promptType anywhere in the target history is `tu`, even with detailOk
        # (found by the strict JVM cross-check on 6779d23).
        T = 1000 * DAY + 12 * 3_600_000
        for pt in (None, "listen"):
            hist = [["Grammar", T - 9 * DAY, 3, pt, True], ["Grammar", T - 5 * DAY, 3, "choose", True]]
            self.assertEqual(c.decide(ev_row(self.established(), targetHistory=hist))["rs"], "tu", pt)

    def test_payload_nulls_follow_reason_rows(self):
        gr = c.decide(ev_row(self.established(), grade=2))
        self.assertEqual((gr["rs"], gr["a"], gr["fa"], gr["dc"], gr["da"]), ("gr", None, None, 0, 0))
        tr = c.decide(ev_row(self.established(), T=-1))
        self.assertEqual((tr["rs"], tr["dc"], tr["da"], tr["a"]), ("tr", None, None, None))

    def test_jvm_mapping_inputs(self):
        e = self.established()
        self.assertEqual(c.decide(ev_row(e, mv=None))["st"], "v")
        self.assertEqual(c.decide(ev_row(e, targetCx=None))["st"], "u")
        self.assertEqual(c.decide(ev_row(e, contexts=["T", "A", "B"]))["rs"], "sm")
        self.assertEqual(c.decide(ev_row(e, contexts=["T", "A", "B", "C", "C"]))["rs"], "el")
        row = ev_row(e)
        row["targetHistory"].append(["Grammar", at(1), 1, "type", True])
        self.assertEqual(c.decide(row)["rs"], "if")
        row = ev_row(e)
        row["targetHistory"] = [["Grammar", at(30), 1, "type", True], ["Grammar", row["pl"], 3, "choose", True]]
        self.assertEqual(c.decide(row)["rs"], "tw")
        row = ev_row(e)
        row["asOf"].append(["late", "L", row["T"] + 1, row["hw"] - 1 + 0, 3, "Grammar", False, True])
        self.assertEqual(c.decide(row)["rs"], "ck")
        self.assertEqual(c.decide(ev_row(e, b=500))["rs"], "cg")

    def test_unverified_evidence_is_not_counted(self):
        rows = [r[:4] + (False,) for r in self.established()]
        row = ev_row(rows)
        for r in row["asOf"]:
            r[7] = False
        out = c.decide(row)
        self.assertEqual((out["nx"], out["ns"], out["st"]), (3, 0, "n"))


if __name__ == "__main__":
    unittest.main()
