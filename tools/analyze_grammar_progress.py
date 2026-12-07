"""Local, aggregate-only readout of an Enso Nihongo progress ZIP (Python stdlib)."""

import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
import sys
import zipfile


MAX_JSON_BYTES = 16 * 1024 * 1024
MAX_SCHEDULING_BYTES = 32 * 1024 * 1024
MAX_TOTAL_BYTES = 64 * 1024 * 1024
SCHEDULING_EVENTS = "scheduling_events.json"
SCHEDULING_LEDGER = "scheduling_ledger.json"
SCHEDULING_PAYLOAD_VERSIONS = {1, 2}
SCHEDULING_KINDS = {"session_start", "answered_attempt", "queue_decision", "allowance_decision", "overflow"}
SHADOW_KINDS = {"shadow_concept", "shadow_capture"}
SCHEDULING_KINDS_BY_VERSION = {1: SCHEDULING_KINDS, 2: SCHEDULING_KINDS | SHADOW_KINDS}
# docs/C2-POLICIES.md section 9.1/9.2: registered shadow schema/policy versions and exact key sets.
SHADOW_SCHEMA_VERSIONS = {1}
SHADOW_POLICIES = {"c7d0"}
SHADOW_CONCEPT_KEYS = {
    "sv", "pv", "mv", "cid", "st", "rs", "hw", "pm", "ph", "pl", "vr", "sd", "bd", "dc", "da", "b", "fb", "a", "fa",
    "rf", "ef", "ne", "ni", "na", "nm", "ns", "nh", "nf", "nx", "nc", "np", "nk", "nd",
}
SHADOW_CAPTURE_KEYS = {"sv", "src", "rev", "dm", "fv", "fp", "mv", "fz", "fc", "tz", "ar", "br"}
SHADOW_STATUSES = set("vuasnwep")
SHADOW_REASONS = {"tr", "pm", "ck", "gr", "nr", "fr", "sd", "if", "tu", "tw", "up", "um", "am", "sm", "ne", "si", "cg", "fc", "el"}
MAX_SAFE = 2**53 - 1
LEGACY_ENTRIES = {"review_state.json", "review_log.json", "settings.json"}
V2_ENTRIES = LEGACY_ENTRIES | {"export_manifest.json", "grammar_responses.json"}
V3_ENTRIES = V2_ENTRIES | {"study_sessions.json"}
V5_ENTRIES = V3_ENTRIES | {"listening_encounters.json"}
V6_ENTRIES = V5_ENTRIES | {"listening_task_encounters.json", "listening_assessments.json", "listening_exposures.json"}
V7_ENTRIES = V6_ENTRIES | {"jlpt_transition_checks.json"}
V8_ENTRIES = V7_ENTRIES | {"reading_quizzes.json", "reading_progress.json"}
V9_ENTRIES = V8_ENTRIES | {SCHEDULING_EVENTS}
V10_ENTRIES = V9_ENTRIES | {SCHEDULING_LEDGER}
LIMITATIONS = [
    "These are recorded reviews, not all screen answers: successful practice confirmations are not logged.",
    "First-observed means first in this export for (source, stack, exercise), not first-ever learning.",
    "Construction and relationship views reuse the same events; do not add their sample sizes.",
    "Recorded IDs are not global concepts; an ID may be reused across sets within a source.",
    "An accepted-answer class does not demonstrate mastery of each individual form.",
    "Hard is a grade, not an exported guessed flag; empty responses are a give-up proxy.",
    "Choose/type, repeated exposure and visible English confound accuracy comparisons.",
    "Small, self-selected author/reviewer samples cannot establish learning effectiveness.",
    "Cached sync commits are export-time hints, not per-event content revisions; branches share source identity.",
    "The report omits response text and general settings, but still contains content/source IDs. Keep it private.",
    "Scheduling telemetry is pruned after 180 days or 40,000 rows and capped per day; partial sessions and overflow days are incomplete.",
]


class ExportError(ValueError):
    """An incomplete or inconsistent export, not an empty evidence set."""


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ExportError("Duplicate JSON object key")
        result[key] = value
    return result


def _nonfinite(_value):
    raise ExportError("Non-finite JSON number")


def _load(path):
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        names = {entry.filename for entry in entries}
        if len(names) != len(entries):
            raise ExportError("Duplicate ZIP entry")
        if names not in (LEGACY_ENTRIES, V2_ENTRIES, V3_ENTRIES, V5_ENTRIES, V6_ENTRIES, V7_ENTRIES, V8_ENTRIES,
                         V9_ENTRIES, V10_ENTRIES):
            raise ExportError("Expected a complete legacy or v2-v10 export")
        if sum(entry.file_size for entry in entries) > MAX_TOTAL_BYTES:
            raise ExportError("Export exceeds the 64 MiB total JSON limit")
        result = {}
        total = 0
        for entry in entries:
            if entry.flag_bits & 1 or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                raise ExportError("Encrypted or unsupported ZIP compression")
            limit = MAX_SCHEDULING_BYTES if entry.filename == SCHEDULING_EVENTS else MAX_JSON_BYTES
            if entry.file_size > limit:
                raise ExportError("Export exceeds its per-file JSON limit")
            with archive.open(entry) as member:
                raw = member.read(limit + 1)
            total += len(raw)
            if len(raw) > limit or total > MAX_TOTAL_BYTES:
                raise ExportError("Inflated JSON exceeds the export size limits")
            try:
                result[entry.filename] = json.loads(
                    raw.decode("utf-8"), object_pairs_hook=_unique_object, parse_constant=_nonfinite
                )
            except (UnicodeDecodeError, json.JSONDecodeError, RecursionError) as error:
                raise ExportError(f"{entry.filename}: invalid UTF-8 JSON") from error
        return result


def _integer(row, key, minimum=0, maximum=2**63 - 1):
    value = row.get(key)
    if type(value) is not int or not minimum <= value <= maximum:
        raise ExportError(f"Invalid integer field: {key}")
    return value


def _text(row, key, empty=False):
    value = row.get(key)
    if not isinstance(value, str) or (not empty and not value.strip()):
        raise ExportError(f"Invalid text field: {key}")
    return value


def _rows(bundle, name):
    value = bundle[name]
    if not isinstance(value, list) or any(not isinstance(row, dict) for row in value):
        raise ExportError(f"{name}: expected an array of objects")
    return value


def _sessions(bundle, version):
    sessions = {}
    for row in _rows(bundle, "study_sessions.json"):
        session_id = _text(row, "id")
        if session_id in sessions:
            raise ExportError("Duplicate study session ID")
        for key in ("sourceId", "stack", "mode"):
            _text(row, key)
        _integer(row, "startedAtMs")
        if type(row.get("extra")) is not bool:
            raise ExportError("Invalid session practice flag")
        ending = ("endedAtMs", "endReason", "answered", "correct")
        if any(key not in row for key in ending):
            raise ExportError("Missing session ending fields")
        if row["endedAtMs"] is None:
            if any(row[key] is not None for key in ending):
                raise ExportError("Unfinished session has final counts or an end reason")
        else:
            _integer(row, "endedAtMs")
            reasons = {"completed", "left"}
            if version >= 5 and row["mode"] == "Listening":
                reasons.add("discarded")
            if row["endReason"] not in reasons:
                raise ExportError("Invalid session end reason")
            _integer(row, "correct", maximum=_integer(row, "answered"))
        sessions[session_id] = row
    return sessions


def _session_link(log, sessions):
    if "sessionId" not in log:
        raise ExportError("Missing review session link")
    if log["sessionId"] is None:
        return
    session_id = _text(log, "sessionId")
    if session_id not in sessions:
        raise ExportError("Orphan review session link")
    session = sessions[session_id]
    modes = ("KanjiOn", "KanjiKun") if session["mode"] == "KanjiReadings" else (session["mode"],)
    if log["sourceId"] != session["sourceId"] or log["mode"] not in modes:
        raise ExportError("Review session source or mode mismatch")
    # Extra-practice padding may legitimately use a different owning stack.


def _optional_text(row, key):
    if key not in row:
        raise ExportError(f"Missing field: {key}")
    return None if row[key] is None else _text(row, key)


def _optional_int(payload, key, minimum, maximum):
    value = payload[key]
    if value is not None and (type(value) is not int or not minimum <= value <= maximum):
        raise ExportError(f"Invalid shadow field: {key}")
    return value


def _optional_code(payload, key, pattern):
    value = payload[key]
    if value is not None and (not isinstance(value, str) or not re.fullmatch(pattern, value)):
        raise ExportError(f"Invalid shadow field: {key}")
    return value


def _shadow_concept(payload):
    """Validates section 9.1 strictly; returns the status, or None for an unknown sv/pv."""
    if payload.get("sv") not in SHADOW_SCHEMA_VERSIONS or payload.get("pv") not in SHADOW_POLICIES:
        return None
    if set(payload) != SHADOW_CONCEPT_KEYS:
        raise ExportError("shadow_concept keys do not match its schema")
    status, reason = payload["st"], payload["rs"]
    if status not in SHADOW_STATUSES or reason not in SHADOW_REASONS:
        raise ExportError("Invalid shadow status or reason")
    _optional_code(payload, "mv", r"[a-z0-9]{1,6}")
    _optional_code(payload, "cid", r"[a-z0-9]{1,6}")
    if status in ("v", "u", "a") and payload["cid"] is not None:
        raise ExportError("Unbound shadow status carries a concept")
    row0 = payload["da"] is None
    for key, low, high, nullable in (
        ("hw", 0, 9_007_199_254_740_990, row0), ("pm", 0, 2, False), ("ph", 0, 2, True), ("pl", 0, MAX_SAFE, True),
        ("vr", -2**31, 2**31 - 1, False), ("sd", -2**31, 2**31 - 1, False), ("bd", 0, MAX_SAFE, row0), ("dc", 0, 36_499, row0),
        ("da", 0, 0, True), ("b", 1, 36_500, True), ("fb", 1, 36_500, True), ("a", 1, 36_500, True),
        ("fa", 1, 36_500, True), ("rf", 0, 10_000, False), ("ef", 1000, 1400, False),
        ("ne", 0, 9_007_199_254_740_991, False), ("ni", 0, 200, False), ("na", 0, 21, False), ("nm", 0, 5, False),
        ("ns", 0, 4200, False), ("nh", 0, 4200, False), ("nf", 0, 4200, False), ("nx", 0, 4200, False),
        ("nc", 0, 200, False), ("np", 0, 200, False), ("nk", 0, 200, False), ("nd", 0, 21, False),
    ):
        value = _optional_int(payload, key, low, high)
        if value is None and not nullable:
            raise ExportError(f"Missing shadow value: {key}")
    if row0 and any(payload[key] is not None for key in ("bd", "dc", "b", "fb", "a", "fa")):
        raise ExportError("Shadow row 0 carries time fields")
    return status


def _shadow_capture(payload):
    """Validates section 9.2 strictly; returns False for an unknown sv."""
    if payload.get("sv") not in SHADOW_SCHEMA_VERSIONS:
        return False
    if set(payload) != SHADOW_CAPTURE_KEYS:
        raise ExportError("shadow_capture keys do not match its schema")
    _optional_code(payload, "src", r"[a-z0-9._-]{1,39}/[a-z0-9._-]{1,100}")
    _optional_code(payload, "rev", r"[0-9a-f]{40}")
    _optional_code(payload, "fp", r"[0-9a-f]{64}")
    _optional_code(payload, "mv", r"[a-z0-9]{1,6}")
    _optional_code(payload, "tz", r"[0-9a-z]{1,8}")
    _optional_code(payload, "br", r"[A-Za-z0-9._][A-Za-z0-9._/-]{0,16}")
    if payload["dm"] not in ("g", "c") or (payload["fv"] is None) != (payload["fp"] is None):
        raise ExportError("Invalid shadow capture domain or fingerprint")
    _optional_code(payload, "fv", r"f1")
    if not isinstance(payload["fz"], str) or not isinstance(payload["fc"], str):
        raise ExportError("Invalid shadow capture fuzz identity")
    _integer(payload, "ar", 1, 999_999)
    return True


def _date(value):
    if not isinstance(value, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
        raise ExportError("Invalid ledger date")
    return value


def _counts(value):
    if not isinstance(value, dict) or len(value) > 9:
        raise ExportError("Invalid ledger attribution counts")
    for count in value.values():
        if type(count) is not int or count < 1:
            raise ExportError("Invalid ledger attribution count")
    return sum(value.values())


def _ledger(bundle):
    """Validates scheduling_ledger.json (section 10.4) and returns aggregate counts only."""
    ledger = bundle[SCHEDULING_LEDGER]
    if not isinstance(ledger, dict) or set(ledger) != {"state", "rows"} or not isinstance(ledger["rows"], list):
        raise ExportError("Invalid scheduling ledger")
    state = ledger["state"]
    if state is None and not ledger["rows"]:
        state = {"coverageStart": None, "prunedThrough": None}  # created lazily by the first ledger write
    if not isinstance(state, dict) or set(state) != {"coverageStart", "prunedThrough"}:
        raise ExportError("Scheduling ledger state row is missing")
    start = None if state["coverageStart"] is None else _date(state["coverageStart"])
    pruned = None if state["prunedThrough"] is None else _date(state["prunedThrough"])
    summary = defaultdict(int)
    previous = None
    for row in ledger["rows"]:
        if not isinstance(row, dict):
            raise ExportError("Invalid scheduling ledger row")
        if set(row) == {"gap"}:
            gap = row["gap"]
            if not isinstance(gap, dict) or set(gap) != {"from", "to"} or _date(gap["from"]) > _date(gap["to"]):
                raise ExportError("Invalid scheduling ledger gap")
            first, last = gap["from"], gap["to"]
            summary["gaps"] += 1
        else:
            if set(row) != {"date", "zone", "zc", "ev", "of", "late", "idle", "ls", "lb", "tl"}:
                raise ExportError("Invalid scheduling ledger date row")
            first = last = _date(row["date"])
            if row["zone"] is not None and (not isinstance(row["zone"], str) or len(row["zone"]) > 40):
                raise ExportError("Invalid scheduling ledger zone")
            if type(row["zc"]) is not bool or type(row["idle"]) is not bool:
                raise ExportError("Invalid scheduling ledger flag")
            for key in ("ev", "late", "ls", "lb"):
                summary[key] += _integer(row, key)
            if not isinstance(row["of"], dict) or len(row["of"]) > len(SCHEDULING_KINDS | SHADOW_KINDS):
                raise ExportError("Invalid scheduling ledger overflow")
            summary["overflow"] += sum(_counts(counts) for counts in row["of"].values())
            summary["target_lossy"] += _counts(row["tl"])
            summary["dates"] += 1
            summary["idle_dates"] += row["idle"]
            summary["zone_changes"] += row["zc"]
        if previous is not None and first <= previous:
            raise ExportError("Scheduling ledger rows overlap or are out of order")
        if start is None or first < start or (pruned is not None and first <= pruned):
            raise ExportError("Scheduling ledger row outside its coverage")
        previous = last
    return {
        "coverage_started": start is not None, "pruned": pruned is not None,
        "dates": summary["dates"], "gaps": summary["gaps"], "idle_dates": summary["idle_dates"],
        "zone_changes": summary["zone_changes"], "events": summary["ev"], "late_writes": summary["late"],
        "overflow": summary["overflow"], "lost_provenance_starts": summary["ls"], "lost_branches": summary["lb"],
        "target_lossy": summary["target_lossy"],
    }


def _scheduling(bundle, manifest, sessions, logs, export_version):
    """Strictly validates v9+ telemetry rows and returns aggregate counts only (no payload values)."""
    rows = _rows(bundle, SCHEDULING_EVENTS)
    ids = set()
    sequences = set()
    by_kind = defaultdict(int)
    by_status = defaultdict(int)
    skipped = 0
    skipped_shadow = 0
    started = set()
    seen_sessions = set()
    overflow_days = set()
    previous = None
    for row in rows:
        event_id = _integer(row, "id", 1)
        if event_id in ids:
            raise ExportError("Duplicate scheduling event ID")
        ids.add(event_id)
        at = _integer(row, "atMs")
        if previous is not None and (at, event_id) <= previous:
            raise ExportError("Scheduling events are not in (atMs, id) order")
        previous = (at, event_id)
        session_id = _optional_text(row, "sessionId")
        _optional_text(row, "decisionId")
        seq = _integer(row, "seq", 0, 2**31 - 1)
        for key in ("localDate", "zone", "kind"):
            _text(row, key)
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", row["localDate"]):
            raise ExportError("Invalid scheduling local date")
        if "reviewLogId" not in row:
            raise ExportError("Missing field: reviewLogId")
        log_id = row["reviewLogId"]
        if log_id is not None:
            log = logs.get(_integer(row, "reviewLogId", 1))
            if log is None:
                raise ExportError("Scheduling event linked to a missing review")
            if log.get("sessionId") != session_id:
                raise ExportError("Scheduling event and linked review disagree on the session")
        version = _integer(row, "payloadVersion", 1, 2**31 - 1)
        if "payload" not in row:
            raise ExportError("Missing field: payload")
        if session_id is not None:
            if session_id not in sessions:
                raise ExportError("Scheduling event linked to a missing study session")
            if (session_id, seq) in sequences:
                raise ExportError("Duplicate scheduling event sequence in a session")
            sequences.add((session_id, seq))
            seen_sessions.add(session_id)
        if version not in SCHEDULING_PAYLOAD_VERSIONS or row["kind"] not in SCHEDULING_KINDS_BY_VERSION[version]:
            skipped += 1
            continue
        if not isinstance(row["payload"], dict):
            raise ExportError("Scheduling payload is not an object")
        kind = row["kind"]
        if kind == "shadow_concept":
            status = _shadow_concept(row["payload"])
            if status is None:
                skipped_shadow += 1
                continue
            if session_id is None or log_id is None:
                raise ExportError("shadow_concept is not linked to a session answer")
            by_status[status] += 1
        if kind == "shadow_capture":
            if not _shadow_capture(row["payload"]):
                skipped_shadow += 1
                continue
            if session_id is None:
                raise ExportError("shadow_capture is not linked to a session")
        if kind == "overflow":
            if session_id is not None or row["localDate"] in overflow_days:
                raise ExportError("Invalid or duplicate daily overflow row")
            overflow_days.add(row["localDate"])
            _integer(row["payload"], "n")
        if kind == "session_start" and session_id is not None:
            started.add(session_id)
        by_kind[kind] += 1
    truncated = manifest.get("truncatedBeforeId")
    if export_version >= 10:
        marker = manifest.get("eventsTruncated")
        if type(marker) is not bool or marker != (truncated is not None):
            raise ExportError("eventsTruncated is missing or inconsistent with truncatedBeforeId")
    if truncated is not None:
        _integer(manifest, "truncatedBeforeId", 1)
        if not rows or rows[0].get("id") != truncated:
            raise ExportError("truncatedBeforeId does not name the first exported event")
    return {
        "rows": len(rows),
        "by_kind": dict(sorted(by_kind.items())),
        "skipped_unknown_payload_version_or_kind": skipped,
        "sessions": len(seen_sessions),
        "partial_sessions_without_start": len(seen_sessions - started),
        "overflow_days": len(overflow_days),
        "older_rows_omitted": truncated is not None,
    } | ({
        "skipped_unknown_shadow_schema": skipped_shadow,
        "shadow_concept_by_status": dict(sorted(by_status.items())),
    } if export_version >= 10 else {})


def _join(bundle, version):
    rows = _rows(bundle, "review_log.json")
    sessions = _sessions(bundle, version) if version >= 3 else {}
    session_counts = defaultdict(int)
    logs = {}
    for row in rows:
        for key in ("sourceId", "stack", "kanji", "mode"):
            _text(row, key)
        _text(row, "reading", empty=True)
        _integer(row, "grade", 1, 4)
        _integer(row, "atMs")
        if version >= 3:
            _session_link(row, sessions)
            if row["sessionId"] is not None:
                session_counts[row["sessionId"]] += 1
        if version == 1:
            if row["mode"] == "Grammar":
                raise ExportError("Legacy export contains Grammar reviews without their details")
            continue
        log_id = _integer(row, "id", 1)
        if log_id in logs:
            raise ExportError("Duplicate canonical review ID")
        logs[log_id] = row
    for session_id, count in session_counts.items():
        answered = sessions[session_id]["answered"]
        if answered is not None and count > answered:
            raise ExportError("Session has more recorded reviews than answered attempts")
    if version == 1:
        return len(rows), [], sessions, logs
    grammar_ids = {key for key, row in logs.items() if row["mode"] == "Grammar"}
    details = {}
    for row in _rows(bundle, "grammar_responses.json"):
        log_id = _integer(row, "reviewLogId", 1)
        if log_id in details:
            raise ExportError("Duplicate grammar response link")
        if log_id not in grammar_ids:
            raise ExportError("Orphan response or response linked to a non-Grammar review")
        log = logs[log_id]
        for detail_key, log_key in (("sourceId", "sourceId"), ("stack", "stack"), ("exerciseId", "kanji")):
            if _text(row, detail_key) != log[log_key]:
                raise ExportError(f"Grammar response identity mismatch: {detail_key}")
        if log["stack"] != "grammar" or log["reading"] != "":
            raise ExportError("Invalid Grammar stack or reading identity")
        for key in ("constructionId", "relationshipId"):
            _text(row, key)
        if row.get("promptType") not in ("choose", "type") or type(row.get("correct")) is not bool:
            raise ExportError("Invalid grammar prompt type or correctness")
        _text(row, "response", empty=True)
        if (log["grade"] == 1) == row["correct"]:
            raise ExportError("Grammar correctness contradicts the canonical grade")
        details[log_id] = row
    if set(details) != grammar_ids:
        raise ExportError("A canonical Grammar review is missing its response detail")
    seen = set()
    events = []
    for log_id in sorted(grammar_ids, key=lambda key: (logs[key]["atMs"], key)):
        log, detail = logs[log_id], details[log_id]
        identity = (log["sourceId"], log["stack"], log["kanji"])
        events.append({
            key: detail[key] for key in
            ("sourceId", "stack", "exerciseId", "constructionId", "relationshipId", "promptType", "correct")
        } | {
            "grade": log["grade"],
            "empty": detail["response"] == "",
            "exposure": "repeated" if identity in seen else "first_observed",
        })
        seen.add(identity)
    return len(logs), events, sessions, logs


def _metrics(events):
    total = len(events)
    correct = sum(event["correct"] for event in events)
    return {
        "answers": total, "correct": correct, "errors": total - correct,
        "correct_rate": round(correct / total, 6) if total else None,
        "hard": sum(event["grade"] == 2 for event in events),
        "correct_hard": sum(event["grade"] == 2 and event["correct"] for event in events),
        "empty_responses": sum(event["empty"] for event in events),
        "distinct_exercises": len({(e["sourceId"], e["stack"], e["exerciseId"]) for e in events}),
    }


def _view(events):
    return {
        "summary": _metrics(events),
        "strata": [
            {"prompt_type": prompt, "exposure": exposure, **_metrics([
                event for event in events if event["promptType"] == prompt and event["exposure"] == exposure
            ])}
            for prompt in ("choose", "type") for exposure in ("first_observed", "repeated")
        ],
    }


def _group(events, key):
    groups = defaultdict(list)
    for event in events:
        groups[event[key]].append(event)
    return [{"recorded_id": identity, **_view(rows)} for identity, rows in sorted(groups.items())]


def _commit_hints(settings, source):
    commits = set()
    for key, value in settings.items():
        if key == f"sha:{source}" or key.startswith(f"sha:{source}@"):
            if not isinstance(value, str) or not re.fullmatch(r"[0-9a-fA-F]{40}", value):
                raise ExportError("settings.json: invalid cached sync commit")
            commits.add(value.lower())
    return sorted(commits)


def analyze(path):
    bundle = _load(path)
    version = 1
    if "export_manifest.json" in bundle:
        manifest = bundle["export_manifest.json"]
        if not isinstance(manifest, dict):
            raise ExportError("Unsupported export manifest")
        version = _integer(manifest, "formatVersion", 2, 10)
        expected = (V10_ENTRIES if version == 10 else V9_ENTRIES if version == 9 else V8_ENTRIES if version == 8 else V7_ENTRIES if version == 7 else V6_ENTRIES if version == 6 else V5_ENTRIES if version == 5
                    else V2_ENTRIES if version == 2 else V3_ENTRIES)
        if set(bundle) != expected:
            raise ExportError("Export members do not match the declared format version")
    if version >= 5:
        _rows(bundle, "listening_encounters.json")
    if version >= 6:
        for name in V6_ENTRIES - V5_ENTRIES:
            _rows(bundle, name)
    if version >= 7:
        _rows(bundle, "jlpt_transition_checks.json")
    if version >= 8:
        for name in V8_ENTRIES - V7_ENTRIES:
            _rows(bundle, name)
    _rows(bundle, "review_state.json")
    settings = bundle["settings.json"]
    if not isinstance(settings, dict):
        raise ExportError("settings.json: expected an object")
    total, events, sessions, logs = _join(bundle, version)
    scheduling = _scheduling(bundle, bundle["export_manifest.json"], sessions, logs, version) if version >= 9 else None
    if version >= 10:
        scheduling["ledger"] = _ledger(bundle)
    scopes = defaultdict(list)
    for event in events:
        scopes[(event["sourceId"], event["stack"])].append(event)
    return {
        "export_format_version": version,
        "grammar_evidence": (
            "unavailable_in_legacy_export" if version == 1 else
            "recorded_reviews" if events else "no_recorded_grammar_reviews"
        ),
        "canonical_review_count": total,
        **_view(events),
        "scopes": [
            {
                "source_id": source, "stack": stack,
                "last_synced_commit_hints": _commit_hints(settings, source),
                **_view(rows),
                "by_construction": _group(rows, "constructionId"),
                "by_relationship": _group(rows, "relationshipId"),
            }
            for (source, stack), rows in sorted(scopes.items())
        ],
        "limitations": LIMITATIONS,
    } | ({"scheduling_telemetry": scheduling} if scheduling is not None else {})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path, help="Local progress ZIP; never extracted or uploaded")
    args = parser.parse_args()
    try:
        report = analyze(args.export)
    except (ExportError, OSError, zipfile.BadZipFile) as error:
        parser.exit(2, f"Cannot analyze export: {error}\n")
    print(json.dumps(report, indent=2, sort_keys=True, ensure_ascii=True))


if __name__ == "__main__":
    main()
