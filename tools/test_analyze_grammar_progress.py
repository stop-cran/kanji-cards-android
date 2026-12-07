"""Synthetic-only regression cases; never use a learner's export as a fixture."""

from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from analyze_grammar_progress import analyze, ExportError


def fixture():
    logs = []
    details = []
    for log_id, source, exercise, prompt, correct, grade, at in (
        (1, "owner/repo", "a", "choose", False, 1, 100),
        (2, "owner/repo", "a", "type", True, 3, 200),
        (3, "owner/repo", "b", "choose", True, 2, 200),
        (4, "fork/repo", "a", "type", True, 3, 300),
    ):
        logs.append(dict(id=log_id, sourceId=source, stack="grammar", kanji=exercise,
                         mode="Grammar", reading="", grade=grade, atMs=at))
        details.append(dict(reviewLogId=log_id, sourceId=source, stack="grammar", exerciseId=exercise,
                            constructionId="class-" + exercise, relationshipId="contrast",
                            promptType=prompt, response="PRIVATE_TYPED_TEXT" if correct else "", correct=correct))
    return {
        "export_manifest.json": {"formatVersion": 2},
        "review_state.json": [],
        "review_log.json": logs,
        "grammar_responses.json": details,
        "settings.json": {"private-setting": "PRIVATE_SETTINGS_VALUE", "sha:owner/repo@main": "a" * 40},
    }


def session_fixture():
    bundle = fixture()
    bundle["export_manifest.json"]["formatVersion"] = 3
    for log in bundle["review_log.json"]:
        log["sessionId"] = "session-a" if log["sourceId"] == "owner/repo" else None
    bundle["study_sessions.json"] = [
        dict(id="session-a", sourceId="owner/repo", stack="grammar", mode="Grammar", extra=False,
             startedAtMs=50, endedAtMs=300, endReason="completed", answered=4, correct=3),
        dict(id="unfinished", sourceId="owner/repo", stack="grammar", mode="Grammar", extra=True,
             startedAtMs=400, endedAtMs=None, endReason=None, answered=None, correct=None),
    ]
    return bundle


def v9_fixture():
    bundle = session_fixture()
    bundle["export_manifest.json"]["formatVersion"] = 9
    for name in ("listening_encounters.json", "listening_task_encounters.json", "listening_assessments.json",
                 "listening_exposures.json", "jlpt_transition_checks.json", "reading_quizzes.json", "reading_progress.json"):
        bundle[name] = []

    def event(event_id, at, kind, payload, session="session-a", seq=0, log=None, version=1):
        return dict(id=event_id, sessionId=session, decisionId=None, seq=seq, atMs=at, localDate="2026-11-20",
                    zone="Asia/Tokyo", kind=kind, reviewLogId=log, payloadVersion=version, payload=payload)

    bundle["scheduling_events.json"] = [
        event(10, 50, "session_start", {"src": "owner/repo", "rt": "ordinary", "pol": {"q": "queue-v1"}}),
        event(11, 60, "queue_decision", {"t": "s", "n": 0}, seq=1),
        event(12, 100, "answered_attempt", {"it": "a", "g": 1, "og": "new"}, seq=2, log=1),
        event(13, 200, "answered_attempt", {"it": "a", "g": 3, "og": "relearn"}, seq=3, log=2),
        event(14, 250, "allowance_decision", {"pol": "pacing-v1"}, session=None, seq=0),
        event(15, 300, "overflow", {"n": 2, "k": {"answered_attempt": 2}}, session=None, seq=0),
    ]
    return bundle


def shadow_concept(**changes):
    payload = dict(sv=1, pv="c7d0", mv="m1", cid="ccc", st="e", rs="el", hw=5, pm=1, ph=2, pl=40, vr=1, sd=7,
                   bd=86_400_000, dc=3, da=0, b=4, fb=4, a=6, fa=6, rf=1300, ef=1300, ne=6, ni=3, na=2, nm=2,
                   ns=3, nh=0, nf=0, nx=0, nc=3, np=3, nk=4, nd=2)
    return payload | changes


ROW0 = dict(bd=None, dc=None, da=None, b=None, fb=None, a=None, fa=None, hw=None, cid=None, st="v", rs="tr",
            ne=0, ni=0, na=0, nm=0, ns=0, nc=0, np=0, nk=0, nd=0)


def v10_fixture():
    bundle = v9_fixture()
    bundle["export_manifest.json"].update(formatVersion=10, eventsTruncated=False)
    events = bundle["scheduling_events.json"]
    for row in events:
        row["payloadVersion"] = 2
    capture = dict(sv=1, src="owner/repo", rev="a" * 40, dm="g", fv="f1", fp="b" * 64, mv="m1", fz="f1", fc="c1",
                   tz="2026a", ar=1, br="main")
    events.insert(1, dict(events[0], id=16, atMs=55, seq=6, kind="shadow_capture", payload=capture))
    events.append(dict(events[3], id=17, atMs=310, seq=4, kind="shadow_concept", reviewLogId=2,
                       payload=shadow_concept()))
    events.append(dict(events[3], id=18, atMs=320, seq=5, kind="shadow_concept", reviewLogId=2,
                       payload=shadow_concept(**ROW0)))
    bundle["scheduling_ledger.json"] = {
        "state": {"coverageStart": "2026-11-18", "prunedThrough": None},
        "rows": [
            {"date": "2026-11-18", "zone": "Asia/Tokyo", "zc": False, "ev": 2, "of": {}, "late": 0, "idle": False,
             "ls": 0, "lb": 0, "tl": {}},
            {"gap": {"from": "2026-11-19", "to": "2026-11-19"}},
            {"date": "2026-11-20", "zone": "Asia/Tokyo", "zc": False, "ev": 8, "of": {"answered_attempt": {"e": 2}},
             "late": 1, "idle": False, "ls": 1, "lb": 0, "tl": {"g": 1}},
        ],
    }
    return bundle


class GrammarAnalysisTest(unittest.TestCase):
    def read(self, bundle, raw=None):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "synthetic.zip"
            with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
                for name, value in bundle.items():
                    archive.writestr(name, raw[name] if raw and name in raw else json.dumps(value))
            return analyze(path)

    def test_joined_views_keep_sources_modes_and_exposures_separate_without_private_text(self):
        report = self.read(fixture())
        self.assertEqual(4, report["canonical_review_count"])
        self.assertEqual(3, report["summary"]["distinct_exercises"])
        self.assertEqual(0.75, report["summary"]["correct_rate"])
        self.assertEqual(1, report["summary"]["errors"])
        self.assertEqual(1, report["summary"]["correct_hard"])
        self.assertEqual(1, report["summary"]["empty_responses"])
        owner = next(scope for scope in report["scopes"] if scope["source_id"] == "owner/repo")
        self.assertEqual(["a" * 40], owner["last_synced_commit_hints"])
        self.assertEqual(2, owner["by_construction"][0]["summary"]["answers"])
        self.assertEqual(3, owner["by_relationship"][0]["summary"]["answers"])
        strata = {(row["prompt_type"], row["exposure"]): row for row in report["strata"]}
        self.assertEqual(2, strata["choose", "first_observed"]["answers"])
        self.assertEqual(1, strata["type", "repeated"]["answers"])
        self.assertEqual(1, strata["type", "first_observed"]["answers"])
        self.assertIsNone(strata["choose", "repeated"]["correct_rate"])
        rendered = json.dumps(report)
        self.assertNotIn("PRIVATE_TYPED_TEXT", rendered)
        self.assertNotIn("PRIVATE_SETTINGS_VALUE", rendered)
        self.assertNotIn("private-setting", rendered)

    def test_canonical_time_then_id_order_not_array_order_decides_first_observed(self):
        bundle = fixture()
        expected = self.read(bundle)
        bundle["review_log.json"].reverse()
        bundle["grammar_responses.json"].reverse()
        self.assertEqual(expected, self.read(bundle))
        bundle = fixture()
        bundle["review_log.json"][1]["atMs"] = 100
        expected = self.read(bundle)
        bundle["review_log.json"].reverse()
        self.assertEqual(expected, self.read(bundle))

    def test_v3_sessions_preserve_review_metrics_and_allow_legacy_unassigned_reviews(self):
        expected = self.read(fixture())
        expected["export_format_version"] = 3
        self.assertEqual(expected, self.read(session_fixture()))

    def test_v3_rejects_missing_or_inconsistent_session_evidence(self):
        mutations = [
            lambda b: b.pop("study_sessions.json"),
            lambda b: b["export_manifest.json"].update(formatVersion=2),
            lambda b: b["study_sessions.json"].append(deepcopy(b["study_sessions.json"][0])),
            lambda b: b["review_log.json"][0].pop("sessionId"),
            lambda b: b["review_log.json"][0].update(sessionId="missing"),
            lambda b: b["review_log.json"][3].update(sessionId="session-a"),
            lambda b: b["study_sessions.json"][0].update(mode="WordJpEn"),
            lambda b: b["study_sessions.json"][0].update(extra=1),
            lambda b: b["study_sessions.json"][0].update(endReason="unknown"),
            lambda b: b["study_sessions.json"][0].update(answered=2, correct=2),
            lambda b: b["study_sessions.json"][0].update(correct=5),
            lambda b: b["study_sessions.json"][1].update(answered=0),
            lambda b: b["study_sessions.json"][1].pop("endedAtMs"),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                bundle = session_fixture()
                mutate(bundle)
                with self.assertRaises(ExportError):
                    self.read(bundle)

    def test_v5_listening_is_required_but_does_not_become_grammar_evidence(self):
        bundle = session_fixture()
        expected = self.read(bundle)
        expected["export_format_version"] = 5
        bundle["export_manifest.json"]["formatVersion"] = 5
        bundle["listening_encounters.json"] = [{"response": "PRIVATE_LISTENING_RESPONSE"}]
        bundle["study_sessions.json"].append(dict(
            id="listening", sourceId="owner/repo", stack="listening", mode="Listening", extra=False,
            startedAtMs=600, endedAtMs=700, endReason="discarded", answered=0, correct=0,
        ))
        self.assertEqual(expected, self.read(bundle))
        self.assertNotIn("PRIVATE_LISTENING_RESPONSE", json.dumps(self.read(bundle)))
        bundle["listening_encounters.json"] = {}
        with self.assertRaises(ExportError):
            self.read(bundle)
        bundle.pop("listening_encounters.json")
        with self.assertRaises(ExportError):
            self.read(bundle)

    def test_v6_requires_all_task_arrays_without_disclosing_or_counting_listening(self):
        bundle = session_fixture()
        expected = self.read(bundle)
        expected["export_format_version"] = 6
        bundle["export_manifest.json"]["formatVersion"] = 6
        names = ("listening_encounters.json", "listening_task_encounters.json",
                 "listening_assessments.json", "listening_exposures.json")
        for name in names:
            bundle[name] = [{"response": "PRIVATE_LISTENING_TASK"}]
        self.assertEqual(expected, self.read(bundle))
        self.assertNotIn("PRIVATE_LISTENING_TASK", json.dumps(self.read(bundle)))
        for name in names:
            original = bundle.pop(name)
            with self.assertRaises(ExportError):
                self.read(bundle)
            bundle[name] = {}
            with self.assertRaises(ExportError):
                self.read(bundle)
            bundle[name] = original

    def test_v7_requires_transition_checks_without_counting_or_disclosing_them(self):
        bundle = session_fixture()
        expected = self.read(bundle)
        expected["export_format_version"] = 7
        bundle["export_manifest.json"]["formatVersion"] = 7
        for name in ("listening_encounters.json", "listening_task_encounters.json",
                     "listening_assessments.json", "listening_exposures.json"):
            bundle[name] = []
        bundle["jlpt_transition_checks.json"] = [{"kanji": "PRIVATE_TRANSITION"}]
        self.assertEqual(expected, self.read(bundle))
        self.assertNotIn("PRIVATE_TRANSITION", json.dumps(self.read(bundle)))
        bundle["jlpt_transition_checks.json"] = {}
        with self.assertRaises(ExportError):
            self.read(bundle)
        bundle.pop("jlpt_transition_checks.json")
        with self.assertRaises(ExportError):
            self.read(bundle)
        bundle["jlpt_transition_checks.json"] = []
        bundle["export_manifest.json"]["formatVersion"] = 6
        with self.assertRaises(ExportError):
            self.read(bundle)

    def test_v8_requires_reading_arrays_without_disclosing_their_text(self):
        bundle = session_fixture()
        expected = self.read(bundle)
        expected["export_format_version"] = 8
        bundle["export_manifest.json"]["formatVersion"] = 8
        for name in ("listening_encounters.json", "listening_task_encounters.json",
                     "listening_assessments.json", "listening_exposures.json", "jlpt_transition_checks.json"):
            bundle[name] = []
        bundle["reading_quizzes.json"] = [{"content": "PRIVATE_READING_TEXT"}]
        bundle["reading_progress.json"] = []
        self.assertEqual(expected, self.read(bundle))
        self.assertNotIn("PRIVATE_READING_TEXT", json.dumps(self.read(bundle)))
        for name in ("reading_quizzes.json", "reading_progress.json"):
            original = bundle.pop(name)
            with self.assertRaises(ExportError):
                self.read(bundle)
            bundle[name] = {}
            with self.assertRaises(ExportError):
                self.read(bundle)
            bundle[name] = original

    def test_v7_shared_kanji_reviews_link_to_the_selected_level_session(self):
        bundle = session_fixture()
        bundle["export_manifest.json"]["formatVersion"] = 7
        for name in ("listening_encounters.json", "listening_task_encounters.json",
                     "listening_assessments.json", "listening_exposures.json", "jlpt_transition_checks.json"):
            bundle[name] = []
        bundle["grammar_responses.json"] = []
        bundle["study_sessions.json"] = [
            dict(id="kanji", sourceId="owner/repo", stack="jlpt-n4", mode="Quiz", extra=False,
                 startedAtMs=50, endedAtMs=300, endReason="completed", answered=1, correct=1),
        ]
        bundle["review_log.json"] = [
            dict(id=1, sourceId="owner/repo", stack="kanji-jlpt", kanji="x", mode="Quiz",
                 reading="", grade=3, atMs=100, sessionId="kanji"),
        ]
        report = self.read(bundle)
        self.assertEqual(1, report["canonical_review_count"])
        self.assertEqual("no_recorded_grammar_reviews", report["grammar_evidence"])

    def test_v4_choice_snapshots_do_not_duplicate_events_or_disclose_option_text(self):
        bundle = session_fixture()
        expected = self.read(bundle)
        expected["export_format_version"] = 4
        bundle["export_manifest.json"]["formatVersion"] = 4
        for row in bundle["grammar_responses.json"]:
            row["choiceSnapshot"] = None
        row = bundle["grammar_responses.json"][2]
        row["response"] = "alternate"
        row["choiceSnapshot"] = {
            "schemaVersion": 1, "interaction": "choose-any",
            "options": [dict(id=key, label="PRIVATE_OPTION_" + key, rationale="PRIVATE_RATIONALE")
                            for key in ("class-b", "alternate", "wrong")],
            "correctOptionIds": ["class-b", "alternate"],
        }
        report = self.read(bundle)
        self.assertEqual(expected, report)
        self.assertNotIn("PRIVATE_OPTION", json.dumps(report))
        self.assertNotIn("PRIVATE_RATIONALE", json.dumps(report))
        bundle["review_log.json"][0]["sessionId"] = "missing"
        with self.assertRaises(ExportError):
            self.read(bundle)

    def test_v3_mixed_readings_and_borrowed_stacks_share_a_session(self):
        bundle = session_fixture()
        bundle["grammar_responses.json"] = []
        bundle["study_sessions.json"] = [
            dict(id="readings", sourceId="owner/repo", stack="jlpt-n5", mode="KanjiReadings", extra=True,
                 startedAtMs=50, endedAtMs=300, endReason="completed", answered=2, correct=2),
        ]
        bundle["review_log.json"] = [
            dict(id=1, sourceId="owner/repo", stack="jlpt-n4", kanji="x", mode="KanjiOn",
                 reading="a", grade=3, atMs=100, sessionId="readings"),
            dict(id=2, sourceId="owner/repo", stack="jlpt-n5", kanji="x", mode="KanjiKun",
                 reading="b", grade=3, atMs=200, sessionId="readings"),
        ]
        report = self.read(bundle)
        self.assertEqual(2, report["canonical_review_count"])
        self.assertEqual("no_recorded_grammar_reviews", report["grammar_evidence"])

    def test_legacy_and_empty_v2_explicitly_have_no_grammar_evidence(self):
        legacy = {"review_state.json": [], "review_log.json": [], "settings.json": {}}
        report = self.read(legacy)
        self.assertEqual("unavailable_in_legacy_export", report["grammar_evidence"])
        self.assertIsNone(report["summary"]["correct_rate"])
        legacy["review_log.json"] = [dict(sourceId="owner/repo", stack="all", kanji="x",
                                         mode="Quiz", reading="", grade=3, atMs=100)]
        self.assertEqual(1, self.read(legacy)["canonical_review_count"])
        bundle = fixture()
        bundle["review_log.json"] = []
        bundle["grammar_responses.json"] = []
        self.assertEqual("no_recorded_grammar_reviews", self.read(bundle)["grammar_evidence"])

    def test_missing_duplicate_orphan_and_mismatched_links_fail_loudly(self):
        mutations = [
            lambda b: b.pop("grammar_responses.json"),
            lambda b: b["grammar_responses.json"].pop(),
            lambda b: b["review_log.json"].append(deepcopy(b["review_log.json"][0])),
            lambda b: b["grammar_responses.json"].append(deepcopy(b["grammar_responses.json"][0])),
            lambda b: b["grammar_responses.json"][0].update(reviewLogId=99),
            lambda b: b["review_log.json"][0].update(mode="Quiz"),
            lambda b: b["grammar_responses.json"][0].update(sourceId="other/repo"),
            lambda b: b["grammar_responses.json"][0].update(stack="other"),
            lambda b: b["grammar_responses.json"][0].update(exerciseId="other"),
            lambda b: b["review_log.json"][0].update(reading="unexpected"),
            lambda b: b.pop("export_manifest.json"),
            lambda b: (b.pop("export_manifest.json"), b.pop("grammar_responses.json")),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                bundle = fixture()
                mutate(bundle)
                with self.assertRaises(ExportError):
                    self.read(bundle)

    def test_malformed_shapes_types_and_grades_are_not_coerced(self):
        mutations = [
            lambda b: b["export_manifest.json"].update(formatVersion=True),
            lambda b: b["export_manifest.json"].update(formatVersion=3),
            lambda b: b.update({"review_log.json": {}}),
            lambda b: b.update({"review_state.json": [None]}),
            lambda b: b.update({"settings.json": []}),
            lambda b: b["review_log.json"][0].update(id=True),
            lambda b: b["review_log.json"][0].update(grade=0),
            lambda b: b["review_log.json"][0].update(atMs=1.5),
            lambda b: b["review_log.json"][0].update(atMs=-1),
            lambda b: b["grammar_responses.json"][0].update(correct="false"),
            lambda b: b["grammar_responses.json"][0].update(correct=True),
            lambda b: b["grammar_responses.json"][0].update(promptType="future-type"),
            lambda b: b["grammar_responses.json"][0].update(response=None),
            lambda b: b["grammar_responses.json"][0].update(constructionId=""),
            lambda b: b["settings.json"].update({"sha:owner/repo@main": "not-a-commit"}),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                bundle = fixture()
                mutate(bundle)
                with self.assertRaises(ExportError):
                    self.read(bundle)

    def test_duplicate_keys_invalid_json_and_oversize_input_fail(self):
        for raw in ('{"formatVersion":2,"formatVersion":2}', '{"formatVersion":NaN}', "{"):
            with self.subTest(raw=raw), self.assertRaises(ExportError):
                self.read(fixture(), {"export_manifest.json": raw})
        with patch("analyze_grammar_progress.MAX_JSON_BYTES", 10), self.assertRaises(ExportError):
            self.read(fixture())
        with patch("analyze_grammar_progress.MAX_TOTAL_BYTES", 10), self.assertRaises(ExportError):
            self.read(fixture())

    def test_v9_scheduling_events_are_strictly_joined_and_reported_only_as_counts(self):
        bundle = v9_fixture()
        v8 = deepcopy(bundle)
        v8["export_manifest.json"]["formatVersion"] = 8
        v8.pop("scheduling_events.json")
        expected = self.read(v8)
        self.assertNotIn("scheduling_telemetry", expected)
        report = self.read(bundle)
        telemetry = report.pop("scheduling_telemetry")
        expected["export_format_version"] = 9
        self.assertEqual(expected, report)
        self.assertEqual(6, telemetry["rows"])
        self.assertEqual({"allowance_decision": 1, "answered_attempt": 2, "overflow": 1, "queue_decision": 1,
                          "session_start": 1}, telemetry["by_kind"])
        self.assertEqual(0, telemetry["partial_sessions_without_start"])
        self.assertEqual(1, telemetry["overflow_days"])
        self.assertFalse(telemetry["older_rows_omitted"])
        self.assertNotIn("queue-v1", json.dumps(telemetry))

    def test_v9_requires_the_member_and_earlier_versions_must_not_have_it(self):
        bundle = v9_fixture()
        bundle.pop("scheduling_events.json")
        with self.assertRaises(ExportError):
            self.read(bundle)
        bundle = v9_fixture()
        bundle["export_manifest.json"]["formatVersion"] = 8
        with self.assertRaises(ExportError):
            self.read(bundle)

    def test_v9_tolerates_unknown_fields_and_skips_unknown_payload_versions(self):
        bundle = v9_fixture()
        bundle["scheduling_events.json"][2]["futureEnvelopeField"] = 1
        bundle["scheduling_events.json"][2]["payload"]["futurePayloadKey"] = {"nested": True}
        bundle["scheduling_events.json"][1]["payloadVersion"] = 3
        bundle["scheduling_events.json"][1]["payload"] = "a future payload shape"
        telemetry = self.read(bundle)["scheduling_telemetry"]
        self.assertEqual(1, telemetry["skipped_unknown_payload_version_or_kind"])
        self.assertNotIn("queue_decision", telemetry["by_kind"])

    def test_v9_pruned_partial_session_is_accepted_and_counted(self):
        bundle = v9_fixture()
        bundle["scheduling_events.json"] = bundle["scheduling_events.json"][2:]
        bundle["export_manifest.json"]["truncatedBeforeId"] = 12
        telemetry = self.read(bundle)["scheduling_telemetry"]
        self.assertEqual(1, telemetry["partial_sessions_without_start"])
        self.assertTrue(telemetry["older_rows_omitted"])

    def test_v9_corrupt_duplicate_and_mismatched_events_fail_loudly(self):
        mutations = [
            lambda e: e[3].update(seq=2),
            lambda e: e.append(deepcopy(e[0]) | {"atMs": 400, "seq": 9}),
            lambda e: e[2].update(reviewLogId=99),
            lambda e: e[2].update(reviewLogId=4),
            lambda e: e[2].update(sessionId="missing"),
            lambda e: e[2].update(payload="{\"it\":\"a\"}"),
            lambda e: e[2].update(atMs=10),
            lambda e: e[2].update(seq=-1),
            lambda e: e[2].update(seq=True),
            lambda e: e[2].update(localDate="20.11.2026"),
            lambda e: e[2].update(zone=""),
            lambda e: e[2].pop("payload"),
            lambda e: e[2].pop("reviewLogId"),
            lambda e: e[2].update(payloadVersion=0),
            lambda e: e.append(deepcopy(e[5]) | {"id": 16, "atMs": 400}),
            lambda e: e[5].update(payload={"k": {}}),
            lambda e: e.append(None),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                bundle = v9_fixture()
                mutate(bundle["scheduling_events.json"])
                with self.assertRaises(ExportError):
                    self.read(bundle)
        bundle = v9_fixture()
        bundle["export_manifest.json"]["truncatedBeforeId"] = 11
        with self.assertRaises(ExportError):
            self.read(bundle)
        with self.assertRaises(ExportError):
            self.read(v9_fixture(), {"scheduling_events.json": "[{"})

    def test_v10_shadow_rows_and_ledger_are_validated_and_reported_only_as_counts(self):
        report = self.read(v10_fixture())
        telemetry = report["scheduling_telemetry"]
        self.assertEqual(10, report["export_format_version"])
        self.assertEqual({"e": 1, "v": 1}, telemetry["shadow_concept_by_status"])
        self.assertEqual(1, telemetry["by_kind"]["shadow_capture"])
        self.assertEqual(0, telemetry["skipped_unknown_shadow_schema"])
        ledger = telemetry["ledger"]
        self.assertEqual((2, 1, 10, 1, 2, 1, 1), (ledger["dates"], ledger["gaps"], ledger["events"],
                                                    ledger["late_writes"], ledger["overflow"],
                                                    ledger["lost_provenance_starts"], ledger["target_lossy"]))
        self.assertNotIn("owner/repo", json.dumps(telemetry))
        self.assertNotIn("ccc", json.dumps(telemetry))

    def test_v10_maximal_row_round_trips_and_unknown_shadow_schemas_are_counted(self):
        bundle = v10_fixture()
        bundle["scheduling_events.json"][-2]["payload"] = shadow_concept(
            hw=9_007_199_254_740_990, pl=2**53 - 1, bd=2**53 - 1, dc=36_499, b=36_500, fb=36_500, a=36_500,
            fa=36_500, ef=1400, ne=9_007_199_254_740_991, ni=200, na=21, nm=5, ns=4200, nh=4200, nf=4200,
            nx=4200, nc=200, np=200, nk=200, nd=21, mv="abcdef", cid="abcdef", vr=-2**31, sd=-2**31)
        bundle["scheduling_events.json"][-1]["payload"] = shadow_concept(sv=2)
        bundle["scheduling_events.json"][1]["payload"]["sv"] = 9
        telemetry = self.read(bundle)["scheduling_telemetry"]
        self.assertEqual({"e": 1}, telemetry["shadow_concept_by_status"])
        self.assertEqual(2, telemetry["skipped_unknown_shadow_schema"])
        bundle = v10_fixture()
        bundle["scheduling_events.json"][-1]["payload"]["pv"] = "c9z9"
        self.assertEqual(1, self.read(bundle)["scheduling_telemetry"]["skipped_unknown_shadow_schema"])

    def test_v10_truncation_marker_is_mandatory_and_consistent(self):
        bundle = v10_fixture()
        bundle["scheduling_events.json"] = bundle["scheduling_events.json"][3:]
        bundle["export_manifest.json"].update(eventsTruncated=True, truncatedBeforeId=12)
        self.assertTrue(self.read(bundle)["scheduling_telemetry"]["older_rows_omitted"])
        for mutate in (
            lambda m: m.pop("eventsTruncated"),
            lambda m: m.update(eventsTruncated=True),
            lambda m: m.update(eventsTruncated=0),
            lambda m: m.update(truncatedBeforeId=10),
        ):
            with self.subTest(mutate=mutate):
                bundle = v10_fixture()
                mutate(bundle["export_manifest.json"])
                with self.assertRaises(ExportError):
                    self.read(bundle)

    def test_v10_invalid_shadow_rows_and_ledgers_fail_loudly(self):
        concept = [
            lambda p: p.pop("nd"),
            lambda p: p.update(extra=1),
            lambda p: p.update(st="x"),
            lambda p: p.update(rs="zz"),
            lambda p: p.update(st="v"),
            lambda p: p.update(da=1),
            lambda p: p.update(ef=999),
            lambda p: p.update(ni=201),
            lambda p: p.update(pm=None),
            lambda p: p.update(da=None),
            lambda p: p.update(mv="TOOLONG1"),
        ]
        for index, mutate in enumerate(concept):
            with self.subTest(concept=index):
                bundle = v10_fixture()
                mutate(bundle["scheduling_events.json"][-2]["payload"])
                with self.assertRaises(ExportError):
                    self.read(bundle)
        capture = [lambda p: p.update(ar=0), lambda p: p.update(fp=None), lambda p: p.update(br="x" * 18),
                   lambda p: p.pop("tz"), lambda p: p.update(dm="k")]
        for index, mutate in enumerate(capture):
            with self.subTest(capture=index):
                bundle = v10_fixture()
                mutate(bundle["scheduling_events.json"][1]["payload"])
                with self.assertRaises(ExportError):
                    self.read(bundle)
        ledger = [
            lambda l: l.update(state=None),
            lambda l: l["state"].update(coverageStart=None),
            lambda l: l["state"].update(prunedThrough="2026-11-18"),
            lambda l: l["rows"].reverse(),
            lambda l: l["rows"][1]["gap"].update(to="2026-11-20"),
            lambda l: l["rows"][0].update(zone="x" * 41),
            lambda l: l["rows"][0].pop("tl"),
            lambda l: l["rows"][2]["of"]["answered_attempt"].update(e=0),
        ]
        for index, mutate in enumerate(ledger):
            with self.subTest(ledger=index):
                bundle = v10_fixture()
                mutate(bundle["scheduling_ledger.json"])
                with self.assertRaises(ExportError):
                    self.read(bundle)
        bundle = v10_fixture()
        bundle["scheduling_ledger.json"] = {"state": None, "rows": []}
        self.assertFalse(self.read(bundle)["scheduling_telemetry"]["ledger"]["coverage_started"])
        bundle = v10_fixture()
        bundle.pop("scheduling_ledger.json")
        with self.assertRaises(ExportError):
            self.read(bundle)

    def test_scheduling_member_has_its_own_size_limit(self):
        with patch("analyze_grammar_progress.MAX_JSON_BYTES", 2000):
            self.read(v9_fixture())
        with patch("analyze_grammar_progress.MAX_SCHEDULING_BYTES", 100), self.assertRaises(ExportError):
            self.read(v9_fixture())

    def test_duplicate_archive_member_is_not_silently_collapsed(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "duplicate.zip"
            with zipfile.ZipFile(path, "w") as archive:
                for name, value in fixture().items():
                    archive.writestr(name, json.dumps(value))
                with self.assertWarns(UserWarning):
                    archive.writestr("review_log.json", "[]")
            with self.assertRaisesRegex(ExportError, "Duplicate ZIP"):
                analyze(path)


if __name__ == "__main__":
    unittest.main()
