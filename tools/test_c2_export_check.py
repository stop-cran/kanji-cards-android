"""Tests for c2_export_check on synthetic format-10 exports (no learner data)."""
import contextlib
import datetime as dt
import io
import json
import os
import tempfile
import unittest

import c2_export_check as C

DAY0 = dt.date(2027, 1, 1)
MS0 = int(dt.datetime(2027, 1, 1, 12, tzinfo=dt.timezone.utc).timestamp() * 1000)


def concept(rs="el", st="e", nx=0, dc=None):
    p = {k: 0 for k in C.CONCEPT_KEYS}
    p.update(sv=1, pv="c7d0", mv="m1", cid="k1", st=st, rs=rs, hw=10, pm=1, ph=2, pl=MS0 - 86400000 * 5,
             vr=3, sd=-7, bd=MS0 + 86400000 * 10, dc=(3 if rs == "el" else 0) if dc is None else dc, da=0,
             b=10, fb=10, a=13, fa=13, rf=1300, ef=1300 if rs == "el" else 1000, nx=nx)
    if rs not in ("cg", "fc", "el"):
        p.update(a=None, fa=None)
    return p


def capture():
    return {"sv": 1, "src": "stop-cran/learning-japanese", "rev": "a" * 40, "dm": "g", "fv": "f1", "fp": "b" * 64,
            "mv": "m1", "fz": "f1", "fc": "c1", "tz": "2026a", "ar": 1, "br": "main"}


def build(days=30, per_day=8, el_every=4, drop=None, truncated=False, src="stop-cran/learning-japanese", base=0):
    logs, events, nid = [], [], [base]

    def ev(kind, sid, seq, day, at, payload, lid=None, pv=2):
        nid[0] += 1
        events.append({"id": nid[0], "sessionId": sid, "reviewLogId": lid, "decisionId": None, "seq": seq,
                       "atMs": at, "localDate": day.isoformat(), "zone": "UTC", "kind": kind,
                       "payloadVersion": pv, "payload": payload})

    lid = base
    for d in range(days):
        day = DAY0 + dt.timedelta(days=d)
        sid = "00000000-0000-0000-%04d-%012d" % (base // 100000, d)
        at = MS0 + d * 86400000
        ev("session_start", sid, 0, day, at, {}, pv=1)
        ev("shadow_capture", sid, 1, day, at, dict(capture(), src=src))
        seq = 2
        for i in range(per_day):
            lid += 1
            logs.append({"id": lid, "atMs": at + i, "grade": 3, "stack": "grammar", "mode": "Grammar",
                         "sessionId": sid, "sourceId": src, "kanji": "x"})
            ev("answered_attempt", sid, seq, day, at + i, {}, lid=lid, pv=1)
            if drop != lid:
                ev("shadow_concept", sid, seq + 1, day, at + i, concept("el" if i % el_every == 0 else "ne",
                                                                         "e" if i % el_every == 0 else "p"), lid=lid)
            seq += 2
    man = {"formatVersion": 10, "eventsTruncated": truncated}
    rows = [{"date": (DAY0 + dt.timedelta(days=k)).isoformat(), "zone": "UTC", "zc": False, "ev": 1, "of": {},
             "late": 0, "idle": False, "ls": 0, "lb": 0, "tl": {}} for k in range(-30, days + 2)]
    ledger = {"state": {"coverageStart": (DAY0 - dt.timedelta(days=30)).isoformat(), "prunedThrough": None},
              "rows": rows}
    return {"export_manifest.json": man, "review_log.json": logs, "scheduling_events.json": events,
            "scheduling_ledger.json": ledger}


def run(bundle):
    with tempfile.TemporaryDirectory() as d:
        for k, v in bundle.items():
            with open(os.path.join(d, k), "w", encoding="utf-8") as f:
                json.dump(v, f)
        return C.check(d)


class ExportCheckTest(unittest.TestCase):
    def test_clean_export_qualifies_as_upper_bound(self):
        r = run(build())
        self.assertEqual(r["failures"], {})
        (q,) = r["qualification"].values()
        self.assertEqual(q["qualifying_dates"], 30)
        self.assertEqual(q["evaluable_rows"], 240)
        self.assertEqual(q["el_rows"], 60)
        self.assertTrue(q["o6a_upper_bound"] and q["o6b_upper_bound"])
        self.assertEqual(r["qualification_status"], "pass_upper_bound")
        self.assertLessEqual(r["max_row_bytes"]["shadow_concept"], 682)

    def test_missing_pair_blocks_its_dates(self):
        r = run(build(drop=5))
        self.assertEqual(r["coverage"]["missing"], 1)
        (q,) = r["qualification"].values()
        self.assertEqual(q["qualifying_dates"], 29)
        self.assertEqual(q["longest_run"], 29)

    def test_overflow_or_zone_change_blocks_window(self):
        b = build()
        b["scheduling_ledger.json"]["rows"][30 + 10]["of"] = {"g|c7d0": {"shadow_concept": 1}}
        (q,) = run(b)["qualification"].values()
        # UTC windows D-23..D+1 can touch local dates D-24..D+2; a blocked local day 10 blocks D = 8..29.
        self.assertEqual(q["qualifying_dates"], 8)

    def test_qualification_groups_by_utc_date_of_the_instant(self):
        # Owner decision (#165): qualification uses UTC dates like C2 decisions. Shifting only the exported local
        # dates (fixed instants) must not change the result; review D saw 30 -> 29 evaluable dates.
        base = run(build())
        b = build()
        for e in b["scheduling_events.json"]:
            e["localDate"] = (dt.date.fromisoformat(e["localDate"]) + dt.timedelta(days=1)).isoformat()
            e["zone"] = "Pacific/Kiritimati"
        r = run(b)
        self.assertEqual(r["qualification"], base["qualification"])
        self.assertEqual(r["date_basis"], "utc")

    def test_midnight_crossing_answer_lands_on_its_utc_date(self):
        b = build(days=30)
        # Move every event of the last day to 23:30 UTC of the previous day; local dates stay unchanged.
        last = (DAY0 + dt.timedelta(days=29)).isoformat()
        for e in b["scheduling_events.json"]:
            if e["localDate"] == last:
                e["atMs"] -= 12 * 3600000 + 1800000
        for r in b["review_log.json"]:          # reviews share their attempt's instant
            if r["atMs"] >= MS0 + 29 * 86400000:
                r["atMs"] -= 12 * 3600000 + 1800000
        r = run(b)
        self.assertEqual(r["failures"], {})
        (q,) = r["qualification"].values()
        self.assertEqual(q["evaluable_dates"], 29)
        self.assertEqual(q["evaluable_rows"], 240)

    def test_manifest_requires_boolean_marker(self):
        b = build()
        del b["export_manifest.json"]["eventsTruncated"]
        r = run(b)
        self.assertIn("manifest", r["failures"])
        self.assertEqual(r["qualification_status"], "inconclusive")
        b = build(truncated=True)
        b["export_manifest.json"]["truncatedBeforeId"] = b["scheduling_events.json"][0]["id"]
        self.assertNotIn("manifest", run(b)["failures"])

    def test_distinct_sources_are_distinct_strata_without_naming_them(self):
        # Review D: two sources with equal dm/pv/mv overwrote one output entry, hiding a passing or failing stratum.
        b = build(days=40)
        late = {"00000000-0000-0000-0000-%012d" % d for d in range(30, 40)}
        for e in b["scheduling_events.json"]:
            if e["kind"] == "shadow_capture" and e["sessionId"] in late:
                e["payload"]["src"] = "SYNTHETIC_PRIVATE_MARKER/other"
        for r in b["review_log.json"]:
            if r["sessionId"] in late:
                r["sourceId"] = "SYNTHETIC_PRIVATE_MARKER/other"
        r = run(b)
        self.assertEqual(len(r["qualification"]), 2)
        self.assertEqual(sorted(q["evaluable_dates"] for q in r["qualification"].values()), [10, 30])
        self.assertNotIn("SYNTHETIC_PRIVATE_MARKER", json.dumps(r, default=str))
        self.assertEqual(r["date_basis"], "utc")

    def test_row_without_a_valid_instant_is_a_failure_not_a_date(self):
        b = build(days=2)
        sc = next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept")
        sc["atMs"] = "SYNTHETIC_PRIVATE_MARKER"
        r = run(b)
        self.assertEqual(r["failures"].get("shadow_concept.at_ms"), 1)
        self.assertEqual(r["qualification_status"], "fail")
        self.assertNotIn("SYNTHETIC_PRIVATE_MARKER", json.dumps(r, default=str))

    def test_truncation_that_prevents_qualification_is_inconclusive(self):
        b = build(truncated=True)
        b["export_manifest.json"]["truncatedBeforeId"] = b["scheduling_events.json"][0]["id"]
        r = run(b)
        self.assertEqual(r["failures"], {})
        self.assertEqual(r["qualification_status"], "inconclusive")

    def test_payload_and_sequence_violations_are_codes_not_values(self):
        b = build(days=2)
        sc = [e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept"]
        sc[0]["payload"]["da"] = 5
        sc[1]["payload"]["dc"] = 4
        sc[1]["payload"]["rs"] = "ne"
        sc[2]["seq"] += 10
        r = run(b)
        self.assertEqual(r["failures"].get("concept.da"), 1)
        self.assertEqual(r["failures"].get("concept.dc"), 1)
        self.assertEqual(r["failures"].get("sequence.pair"), 1)
        self.assertNotIn("stop-cran", json.dumps(r, default=str))

    def test_row0_and_unverified_rows_are_not_evaluable(self):
        p = concept(rs="tr", st="v")
        for k in ("bd", "dc", "da", "b", "fb", "a", "fa", "cid"):
            p[k] = None
        self.assertEqual(C.concept_errors(p), [])
        bad = dict(p, bd=MS0)
        self.assertIn("concept.row0_reason", C.concept_errors(bad))
        self.assertIn("concept.a_before_row13", C.concept_errors(concept(rs="gr", st="e") | {"a": 13, "fa": 13}))
        self.assertIn("concept.ef", C.concept_errors(concept(rs="ne", st="p") | {"ef": 1300}))
        b = build(days=1)
        for e in b["scheduling_events.json"]:
            if e["kind"] == "shadow_concept":
                e["payload"]["nx"] = 1
        self.assertEqual(run(b)["qualification"], {})

    def test_missing_ledger_is_inconclusive(self):
        b = build()
        del b["scheduling_ledger.json"]
        self.assertEqual(run(b)["qualification_status"], "inconclusive")

    def test_concept_rows_need_one_valid_capture(self):
        for name, edit in (("missing", lambda evs: [e for e in evs if not (e["kind"] == "shadow_capture" and e["seq"] == 1
                                                                          and e["sessionId"].endswith("0"))]),
                           ("invalid", None)):
            b = build()
            evs = b["scheduling_events.json"]
            if edit:
                b["scheduling_events.json"] = edit(evs)
            else:
                next(e for e in evs if e["kind"] == "shadow_capture")["payload"]["fz"] = "f9"
            r = run(b)
            self.assertTrue(r["failures"], name)
            (q,) = r["qualification"].values()
            self.assertLess(q["evaluable_dates"], 30, name)
            self.assertNotEqual(r["qualification_status"], "pass_upper_bound", name)

    def test_failures_never_pass(self):
        b = build()
        next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept")["payload"]["da"] = 5
        r = run(b)
        self.assertEqual(r["qualification_status"], "fail")

    def test_unvalidated_values_are_not_echoed(self):
        b = build(days=2)
        b["export_manifest.json"]["formatVersion"] = "secret-fv"
        b["scheduling_events.json"][0]["kind"] = "secret-kind"
        for e in b["scheduling_events.json"]:
            if e["kind"] == "shadow_concept":
                e["payload"]["pv"] = "secret-pv"
        r = run(b)
        text = json.dumps(r, default=str)
        self.assertNotIn("secret", text)
        self.assertEqual(r["format_version"], "invalid")
        self.assertIn("other", r["by_kind"])

    # Final review cycle (PR #167): evidence that is missing, duplicated, misattributed or unbound must never pass.

    def test_incomplete_ledger_rows_are_failures_not_clean_dates(self):
        b = build()
        for row in b["scheduling_ledger.json"]["rows"]:
            for k in ("of", "zc", "late"):
                del row[k]
        r = run(b)
        self.assertIn("ledger.row", r["failures"])
        self.assertNotEqual(r["qualification_status"], "pass_upper_bound")
        b = build()
        rows = b["scheduling_ledger.json"]["rows"]
        rows.insert(0, dict(rows[30 + 10], zc=True))   # a dirty duplicate of local day 10, listed first
        r = run(b)
        self.assertIn("ledger.duplicate_date", r["failures"])
        self.assertNotEqual(r["qualification_status"], "pass_upper_bound")

    def test_duplicate_concept_row_is_a_failure_and_blocks_every_date_it_touches(self):
        b = build()
        evs = b["scheduling_events.json"]
        first = next(e for e in evs if e["kind"] == "shadow_concept" and e["localDate"] == (DAY0 + dt.timedelta(days=5)).isoformat())
        evs.append(dict(first, id=10**6, atMs=first["atMs"] + 86400000))
        r = run(b)
        self.assertEqual(r["failures"].get("coverage.duplicate"), 1)
        self.assertEqual(r["failures"].get("sequence.duplicate"), 1)
        self.assertEqual(r["qualification_status"], "fail")
        (q,) = r["qualification"].values()
        self.assertEqual(q["qualifying_dates"], 28)
        self.assertEqual(q["evaluable_rows"], 224)

    def assertFails(self, b, code):
        r = run(b)
        self.assertIn(code, r["failures"])
        self.assertEqual(r["qualification_status"], "fail")

    def test_duplicate_review_ids_are_a_failure(self):
        b = build(drop=5)
        b["review_log.json"].append(dict(b["review_log.json"][4], grade=1))
        self.assertFails(b, "review_log.duplicate_id")

    def test_bool_or_float_integers_are_rejected(self):
        def concept_of(b, lid):
            return next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept" and e["reviewLogId"] == lid)
        for code, edit in (("event.field", lambda b: concept_of(b, 1).update(reviewLogId=True)),
                           ("event.field", lambda b: concept_of(b, 1).update(reviewLogId=1.0)),
                           ("event.field", lambda b: concept_of(b, 1).update(seq=float(concept_of(b, 1)["seq"]))),
                           ("review_log.field", lambda b: b["review_log.json"][4].update(grade=True)),
                           ("review_log.field", lambda b: b["review_log.json"][4].update(grade=2.5))):
            b = build(drop=5)
            edit(b)
            self.assertFails(b, code)
        b = build(truncated=True)
        b["export_manifest.json"]["truncatedBeforeId"] = True
        self.assertFalse(run(b)["manifest_ok"])

    def test_concept_instant_must_match_its_attempt_and_review(self):
        b = build()
        next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept")["atMs"] += 27 * 86400000
        self.assertFails(b, "sequence.instant")

    def test_review_session_must_match_its_concept(self):
        b = build()
        b["review_log.json"][0]["sessionId"] = "other"
        self.assertFails(b, "sequence.pair")

    def test_covered_review_needs_a_string_source(self):
        for bad in (None, ["x"]):
            b = build(drop=5)
            b["review_log.json"][4]["sourceId"] = bad
            self.assertFails(b, "review_log.source")

    def test_duplicate_events_are_a_failure(self):
        b = build()
        evs = b["scheduling_events.json"]
        evs.append(dict(next(e for e in evs if e["kind"] == "answered_attempt")))
        self.assertFails(b, "sequence.duplicate")

    def test_inverted_gap_row_is_a_failure(self):
        b = build()
        b["scheduling_ledger.json"]["rows"].append({"gap": {"from": "2027-01-20", "to": "2027-01-10"}})
        self.assertFails(b, "ledger.row")

    def test_capture_must_match_its_review_and_concept(self):
        for name, edit in (("domain", lambda e: e["payload"].update(dm="c")),
                           ("source", lambda e: e["payload"].update(src="other/source")),
                           ("mapping", lambda e: e["payload"].update(mv="m2"))):
            b = build()
            for e in b["scheduling_events.json"]:
                if e["kind"] == "shadow_capture":
                    edit(e)
            r = run(b)
            self.assertIn("attribution.mismatch", r["failures"], name)
            self.assertEqual(r["qualification"], {}, name)
            self.assertEqual(r["qualification_status"], "inconclusive", name)

    def test_coverage_is_isolated_per_source(self):
        a, b = build(drop=5), build(src="other/source", base=100000)
        merged = {k: a[k] + b[k] for k in ("review_log.json", "scheduling_events.json")}
        r = run(dict(a, **merged))
        self.assertEqual(sorted(q["qualifying_dates"] for q in r["qualification"].values()), [29, 30])

    def test_every_covered_instant_is_validated(self):
        b = build(days=2)
        b["review_log.json"][0]["atMs"] = "SYNTHETIC_PRIVATE_MARKER"
        r = run(b)
        self.assertEqual(r["failures"].get("review_log.at_ms"), 1)
        b = build(days=2)
        del b["scheduling_ledger.json"]
        next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept")["atMs"] = None
        r = run(b)
        self.assertEqual(r["failures"].get("shadow_concept.at_ms"), 1)

    def test_unbound_concept_and_attempt_rows_are_failures(self):
        b = build()
        evs = b["scheduling_events.json"]
        i = next(i for i, e in enumerate(evs) if e["kind"] == "shadow_concept")
        evs[i]["sessionId"] = evs[i - 1]["sessionId"] = None
        r = run(b)
        self.assertEqual(r["failures"].get("sequence.unbound"), 1)
        self.assertEqual(r["qualification_status"], "fail")

    def test_truncation_cutoff_is_compared_with_the_utc_window(self):
        # The first retained event is on UTC day 0: the UTC window [D-23, D+1] is complete from D = 24 on.
        b = build(truncated=True)
        b["export_manifest.json"]["truncatedBeforeId"] = b["scheduling_events.json"][0]["id"]
        for e in b["scheduling_events.json"]:
            e["atMs"] += 12 * 3600000
        (q,) = run(b)["qualification"].values()
        self.assertEqual(q["qualifying_dates"], 6)

    def test_valid_payload_values_are_not_echoed_in_strata_names(self):
        b = build(days=2)
        for e in b["scheduling_events.json"]:
            if e["kind"] in ("shadow_concept", "shadow_capture"):
                e["payload"]["mv"] = "secret"
                if e["kind"] == "shadow_concept":
                    e["payload"]["pv"] = "s3cr"
        text = json.dumps(run(b), default=str)
        self.assertNotIn("secret", text)
        self.assertNotIn("s3cr", text)

    def test_numeric_fields_need_exact_types(self):
        for k, v in (("sv", True), ("da", False), ("rf", 1300.0)):
            self.assertIn("concept." + k, C.concept_errors(dict(concept(), **{k: v})), k)
        self.assertIn("capture.sv", C.capture_errors(dict(capture(), sv=True)))
        b = build(days=1)
        next(e for e in b["scheduling_events.json"] if e["kind"] == "shadow_concept")["payloadVersion"] = 2.0
        self.assertIn("shadow_concept.payload_version", run(b)["failures"])

    def test_exit_codes(self):
        with tempfile.TemporaryDirectory() as d:
            for bundle, code in ((build(), 0), (dict(build(), **{"scheduling_ledger.json": None}), 3)):
                for k, v in bundle.items():
                    path = os.path.join(d, k)
                    if v is None:
                        if os.path.exists(path):
                            os.remove(path)
                        continue
                    with open(path, "w", encoding="utf-8") as f:
                        json.dump(v, f)
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(C.main([d]), code)

    def _cli(self, bundle, mutate=None):
        with tempfile.TemporaryDirectory() as d:
            for k, v in bundle.items():
                with open(os.path.join(d, k), "w", encoding="utf-8") as f:
                    json.dump(v, f)
            if mutate:
                mutate(d)
            out = io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                code = C.main([d])
            return code, out.getvalue(), d

    def test_invalid_event_instants_never_qualify(self):
        for kind in ("answered_attempt", "session_start", "shadow_capture"):
            for bad in (None, "SECRET", -1, True, 1.5):
                b = build()
                for e in b["scheduling_events.json"]:
                    if e["kind"] == kind:
                        e["atMs"] = bad
                r = run(b)
                self.assertTrue(r["failures"].get(kind + ".at_ms"), (kind, bad))
                self.assertNotEqual(r["qualification_status"], "pass_upper_bound")
                code, out, _ = self._cli(b)
                self.assertEqual(code, 1)
                self.assertNotIn("SECRET", out)

    def test_malformed_input_prints_only_a_code(self):
        b = build()
        b["scheduling_ledger.json"]["state"]["coverageStart"] = "SECRET-2026"
        code, out, _ = self._cli(b)
        self.assertNotIn("SECRET", out)
        self.assertNotIn("Traceback", out)
        self.assertEqual(code, 1)
        self.assertIn("input.ledger_state", out)
        for key in ("coverageStart", "prunedThrough"):
            for bad in ("PRIVATE_BAD_DATE", "", False, 0, [], {}, KeyError):
                b = build()
                if bad is KeyError:
                    del b["scheduling_ledger.json"]["state"][key]
                else:
                    b["scheduling_ledger.json"]["state"][key] = bad
                code, out, _ = self._cli(b)
                self.assertEqual(code, 1, (key, bad))
                self.assertIn("input.ledger_state", out)
                self.assertNotIn("PRIVATE", out)
        for broken in (lambda l: l["rows"].append("PRIVATE"), lambda l: l["rows"][0].update(date="PRIVATE")):
            b = build()
            broken(b["scheduling_ledger.json"])
            code, out, _ = self._cli(b)
            self.assertEqual(code, 1)
            self.assertIn("input.ledger", out)
            self.assertNotIn("PRIVATE", out)
        for name in ("scheduling_ledger.json", "scheduling_events.json", "review_log.json", "export_manifest.json"):
            b = build()
            b[name] = None      # a present file holding JSON null (the _cli helper writes it)
            code, out, _ = self._cli(b)
            self.assertEqual((code, "input.shape" in out), (1, True), name)
        b = build()
        b["scheduling_ledger.json"] = ["PRIVATE"]
        code, out, _ = self._cli(b)
        self.assertEqual((code, "input.ledger" in out, "PRIVATE" in out), (1, True, False))
        b = build()
        b["scheduling_ledger.json"]["rows"][40].update(ls=5, tl="PRIVATE")
        self.assertFails(b, "ledger.row")
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            self.assertEqual(C.main([os.path.join(tempfile.gettempdir(), "PRIVATE_absent_export")]), 2)
        self.assertNotIn("PRIVATE", buf.getvalue())

        def to_dir(d):
            os.remove(os.path.join(d, "review_log.json"))
            os.mkdir(os.path.join(d, "review_log.json"))
        code, out, d = self._cli(build(), to_dir)
        self.assertEqual(code, 1)
        self.assertIn("input.unreadable", out)
        self.assertNotIn(d, out)

        b = build()
        b["review_log.json"].append("SECRET")
        code, out, _ = self._cli(b)
        self.assertEqual((code, "input.shape" in out, "SECRET" in out), (1, True, False))

        b = build()
        next(e for e in b["scheduling_events.json"] if e["kind"] == "answered_attempt")["sessionId"] = ["SECRET"]
        code, out, _ = self._cli(b)
        self.assertEqual(code, 1)
        self.assertNotIn("SECRET", out)
        self.assertNotIn("Traceback", out)


if __name__ == "__main__":
    unittest.main()
