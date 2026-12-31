import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from freehand_sessions import FreeHandError, LocalFreeHand, parser, run


SID = "20261231-123456-abcdef"
PATH = f"/api/sessions/{SID}"


class CommandHarness(unittest.TestCase):
    def setUp(self):
        self.client = Mock(spec=LocalFreeHand)

    def run_command(self, *args):
        return run(parser().parse_args(args), self.client)


class SessionCommandsTest(CommandHarness):
    def test_spawn_checks_model_before_creation_and_sets_cursor_before_prompt(self):
        self.client.request.side_effect = [
            {"model": "gpt-6.2-sol"}, {"id": SID}, {},
            {"seq": 8, "state": {"model": "gpt-6.2-sol"}}, {"result": "started"},
        ]
        result = self.run_command("spawn", "task", "--expect-model", "gpt-6.2-sol", "--title", "review")
        self.assertEqual(result, {"id": SID, "result": "started", "after": 8})
        calls = [c.args for c in self.client.request.call_args_list]
        self.assertTrue(calls[0][0].startswith("/api/state?cwd="))
        self.assertEqual(calls[1][0], "/api/sessions")
        self.assertEqual(calls[2:], [(f"{PATH}/title", {"title": "review"}), (f"{PATH}?history=recent",),
                                     (f"{PATH}/message", {"text": "task", "mode": "queue"})])

    def test_spawn_does_not_create_on_model_mismatch(self):
        self.client.request.return_value = {"model": "different"}
        with self.assertRaisesRegex(FreeHandError, "Expected desktop model"):
            self.run_command("spawn", "task", "--expect-model", "gpt-6.2-sol")
        self.assertEqual(self.client.request.call_count, 1)

    def test_spawn_reports_created_id_without_sending_if_model_changes(self):
        self.client.request.side_effect = [
            {"model": "gpt-6.2-sol"}, {"id": SID}, {"seq": 0, "state": {"model": "different"}},
        ]
        with self.assertRaisesRegex(FreeHandError, f"Created {SID}.*expected model"):
            self.run_command("spawn", "task", "--expect-model", "gpt-6.2-sol")
        self.assertEqual(self.client.request.call_count, 3)

    def test_lost_create_response_advises_checking_sidebar(self):
        self.client.request.side_effect = TimeoutError
        with self.assertRaisesRegex(FreeHandError, "No session ID received.*sidebar"):
            self.run_command("spawn", "task")
        self.client.request.assert_called_once()

    def test_find_encodes_query_and_excludes_snippets(self):
        self.client.request.return_value = {"hits": [{"id": SID, "line": "private", "extra": "private"}]}
        self.assertEqual(self.run_command("find", "review & notes"), {"hits": [{"id": SID}]})
        self.client.request.assert_called_once_with("/api/search?q=review+%26+notes")

    def test_whoami_reads_only_the_session_id_on_both_path_styles(self):
        for value in (SID, f"/private/sessions/{SID}", rf"C:\private\sessions\{SID}"):
            with self.subTest(value=value), patch.dict("os.environ", {"FREEHAND_SESSION": value}):
                self.assertEqual(self.run_command("whoami"), {"id": SID})
        with patch.dict("os.environ", {"FREEHAND_SESSION": "/private/path"}), self.assertRaises(FreeHandError):
            self.run_command("whoami")
        self.client.request.assert_not_called()

    def test_malformed_send_response_preserves_the_created_id(self):
        for response in (None, [], {"type": "unknown"}):
            with self.subTest(response=response):
                self.client.reset_mock()
                self.client.request.side_effect = [{"id": SID}, {"seq": 1}, response]
                with self.assertRaisesRegex(FreeHandError, f"Created {SID}.*delivery is uncertain"):
                    self.run_command("spawn", "task")
                self.assertEqual(self.client.request.call_count, 3)

    def test_send_defaults_to_queue_and_reports_cursor(self):
        self.client.request.side_effect = [{"seq": 19}, {"result": "queued"}]
        self.assertEqual(self.run_command("send", SID, "note"), {"result": "queued", "after": 19})
        self.client.request.assert_called_with(f"{PATH}/message", {"text": "note", "mode": "queue"})

    def test_send_does_not_post_without_a_cursor(self):
        self.client.request.return_value = {"seq": None}
        with self.assertRaisesRegex(FreeHandError, "message was not sent"):
            self.run_command("send", SID, "note")
        self.client.request.assert_called_once_with(f"{PATH}?history=recent")

    def test_state_does_not_leak_asset_ticket(self):
        self.client.request.return_value = {"state": {"busy": False}, "seq": 2, "asset_ticket": "private"}
        self.assertEqual(self.run_command("state", SID), {"state": {"busy": False}, "seq": 2})

    def test_answer_and_explicit_skip(self):
        self.run_command("answer", SID, "request", "first", "second")
        self.client.request.assert_called_with(f"{PATH}/answer", {"id": "request", "answers": ["first", "second"]})
        self.run_command("answer", SID, "request", "--skip")
        self.client.request.assert_called_with(f"{PATH}/answer", {"id": "request", "answers": None})
        with self.assertRaises(FreeHandError):
            self.run_command("answer", SID, "request")

    def test_session_id_must_not_be_a_path(self):
        with self.assertRaises(FreeHandError):
            self.run_command("state", "../other")
        self.client.request.assert_not_called()


class ArchiveTest(CommandHarness):
    def run_command(self, *args):
        return super().run_command(*args, "--project", ".")

    def state(self, **overrides):
        return {"state": {**dict(id=SID, archived=False, busy=False, elsewhere=False, stopping=False, pinned=False,
                                 questions=[], queued=[], queued_messages=[], project=str(Path.cwd())), **overrides}}

    def test_archive_preflights_and_posts_only_the_flag(self):
        self.client.request.side_effect = [self.state(), self.state(archived=True)]
        self.assertEqual(self.run_command("archive", SID), {"id": SID, "archived": True})
        self.assertEqual([c.args for c in self.client.request.call_args_list], [
            (f"{PATH}?history=recent",), (f"{PATH}/flag", {"name": "archived", "on": True}),
        ])

    def test_archive_does_not_post_for_active_pinned_or_incomplete_state(self):
        for key, value in (("busy", True), ("elsewhere", True), ("stopping", True), ("pinned", True),
                           ("questions", [{}]), ("queued", ["pending"]), ("queued_messages", [{}]), ("busy", None),
                           ("id", "unexpected"), ("archived", None), ("project", "different")):
            with self.subTest(key=key, value=value):
                self.client.reset_mock()
                self.client.request.return_value = self.state(**{key: value})
                with self.assertRaises(FreeHandError):
                    self.run_command("archive", SID)
                self.client.request.assert_called_once_with(f"{PATH}?history=recent")

    def test_already_archived_is_a_no_op(self):
        self.client.request.return_value = self.state(archived=True)
        self.assertEqual(self.run_command("archive", SID), {"id": SID, "archived": True})
        self.client.request.assert_called_once()

    def test_does_not_archive_own_session(self):
        with patch.dict("os.environ", {"FREEHAND_SESSION": SID}), self.assertRaisesRegex(FreeHandError, "running"):
            self.run_command("archive", SID)
        self.client.request.assert_not_called()

    def test_unarchive_does_not_post_for_another_project(self):
        self.client.request.return_value = self.state(archived=True, project="different")
        with self.assertRaisesRegex(FreeHandError, "confirmed project"):
            self.run_command("unarchive", SID)
        self.client.request.assert_called_once_with(f"{PATH}?history=recent")

    def test_unarchive_and_ambiguous_flag_response(self):
        self.client.request.side_effect = [self.state(archived=True), self.state()]
        self.assertEqual(self.run_command("unarchive", SID), {"id": SID, "archived": False})
        self.client.request.assert_called_with(f"{PATH}/flag", {"name": "archived", "on": False})
        self.client.request.side_effect = [self.state(archived=True), None]
        with self.assertRaisesRegex(FreeHandError, f"Archive status for {SID} not confirmed"):
            self.run_command("unarchive", SID)


class DiscoveryTest(unittest.TestCase):
    def test_accepts_only_the_local_desktop_address(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict("os.environ", {"FREEHAND_HOME": temp}):
            path = Path(temp) / "web.json"
            good = "http://127.0.0.1:20123/?token=fake"
            path.write_text(json.dumps({"url": good, "token": "fake"}), encoding="utf-8")
            self.assertEqual(LocalFreeHand().port, 20123)
            for invalid in ("http://example.com:20123/", "http://user@127.0.0.1:20123/", 123):
                with self.subTest(invalid=invalid):
                    path.write_text(json.dumps({"url": invalid, "token": "fake"}), encoding="utf-8")
                    with self.assertRaises(FreeHandError):
                        LocalFreeHand()


class TransportTest(unittest.TestCase):
    def test_backend_error_body_is_not_echoed(self):
        client = LocalFreeHand.__new__(LocalFreeHand)
        client.port, client.token = 20123, "fake"
        with patch("freehand_sessions.http.client.HTTPConnection") as connect:
            connection = connect.return_value
            response = connection.getresponse.return_value
            response.status = 409
            response.read.return_value = b'{"code":"needs_trust","error":"private diagnostic"}'
            with self.assertRaises(FreeHandError) as error:
                client.request("/api/sessions", {"cwd": "folder"})
            self.assertEqual(str(error.exception), "FreeHand HTTP 409: Approve this checkout in the FreeHand UI.")
            connection.close.assert_called_once()


class WatchTest(unittest.TestCase):
    def watch(self, resumed):
        client = LocalFreeHand.__new__(LocalFreeHand)
        conn = Mock()
        stream = io.BytesIO(b'data: {"type":"hello","resumed":' + resumed + b'}\n\n: ping\n\n'
                            b'data: {"type":"text","delta":"reply"}\n\n'
                            b'data: {"type":"turn_end","status":"replied"}\n\n'
                            b'data: {"type":"text","delta":"a later turn"}\n\n')
        with patch.object(client, "_open", return_value=(conn, stream)), patch("freehand_sessions.print_json") as emit:
            try:
                client.watch(PATH, 3, 60)
                return [c.args[0] for c in emit.call_args_list]
            finally:
                conn.close.assert_called_once()

    def test_watch_stops_at_first_turn_end(self):
        self.assertEqual([e["type"] for e in self.watch(b"true")], ["text", "turn_end"])

    def test_watch_rejects_expired_cursor(self):
        with self.assertRaisesRegex(FreeHandError, "cursor has expired"):
            self.watch(b"false")


if __name__ == "__main__":
    unittest.main()
