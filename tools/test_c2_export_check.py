"""Tests for c2_export_check on synthetic format-10 exports (no learner data)."""
import datetime as dt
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


def build(days=30, per_day=8, el_every=4, drop=None, truncated=False):
    logs, events, nid = [], [], [0]

    def ev(kind, sid, seq, day, at, payload, lid=None, pv=2):
        nid[0] += 1
        events.append({"id": nid[0], "sessionId": sid, "reviewLogId": lid, "decisionId": None, "seq": seq,
                       "atMs": at, "localDate": day.isoformat(), "zone": "UTC", "kind": kind,
                       "payloadVersion": pv, "payload": payload})

    lid = 0
    for d in range(days):
        day = DAY0 + dt.timedelta(days=d)
        sid = "00000000-0000-0000-0000-%012d" % d
        at = MS0 + d * 86400000
        ev("session_start", sid, 0, day, at, {}, pv=1)
        ev("shadow_capture", sid, 1, day, at, capture())
        seq = 2
        for i in range(per_day):
            lid += 1
            logs.append({"id": lid, "atMs": at + i, "grade": 3, "stack": "grammar", "mode": "Grammar",
                         "sessionId": sid, "sourceId": "stop-cran/learning-japanese", "kanji": "x"})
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
        self.assertEqual(q["qualifying_dates"], 9)  # windows D-23..D+1 containing day 10: D = 9..29

    def test_manifest_requires_boolean_marker(self):
        b = build()
        del b["export_manifest.json"]["eventsTruncated"]
        r = run(b)
        self.assertIn("manifest", r["failures"])
        self.assertEqual(r["qualification_status"], "inconclusive")
        b = build(truncated=True)
        b["export_manifest.json"]["truncatedBeforeId"] = b["scheduling_events.json"][0]["id"]
        self.assertNotIn("manifest", run(b)["failures"])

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


if __name__ == "__main__":
    unittest.main()
