"""Small local client for the FreeHand Desktop/Web 0.2.1 session API."""

import argparse
import http.client
import json
import math
import os
from pathlib import Path, PureWindowsPath
import re
import sys
import time
from urllib.parse import urlencode, urlsplit


REPO = Path(__file__).resolve().parents[1]
SESSION_ID = re.compile(r"[0-9]{8}-[0-9]{6}-[0-9a-f]{6}")
SEARCH_FIELDS = ("id", "title", "project", "branch", "busy", "question_count", "archived", "updated")


class FreeHandError(Exception):
    pass


class LocalFreeHand:
    def __init__(self):
        home = Path(os.environ.get("FREEHAND_HOME") or Path.home() / ".freehand")
        try:
            discovery = json.loads((home / "web.json").read_text(encoding="utf-8"))
            if not isinstance(discovery["url"], str):
                raise ValueError("invalid local service URL")
            url = urlsplit(discovery["url"])
            token = discovery["token"]
            if (url.scheme, url.netloc) != ("http", f"127.0.0.1:{url.port}") or not url.port:
                raise ValueError("expected an IPv4 loopback URL")
            if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_-]+", token):
                raise ValueError("invalid local service credential")
        except (OSError, ValueError, TypeError, KeyError) as exc:
            raise FreeHandError("No usable local web service discovery file. Open FreeHand Desktop first.") from exc
        self.port = url.port
        self.token = token

    def _open(self, path, body=None, timeout=10):
        # A direct loopback connection: no proxies, redirects, or URL query credentials.
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)
        headers = {"Authorization": "Bearer " + self.token}
        try:
            if body is None:
                connection.request("GET", path, headers=headers)
            else:
                headers["Content-Type"] = "application/json"
                connection.request("POST", path, json.dumps(body).encode("utf-8"), headers)
            response = connection.getresponse()
            if response.status != 200:
                # Do not echo arbitrary backend errors, which can contain private input.
                try:
                    code = json.loads(response.read(4096)).get("code")
                except (ValueError, AttributeError):
                    code = None
                hint = ("Approve this checkout in the FreeHand UI." if code == "needs_trust"
                        else "Inspect the operation in the FreeHand UI before retrying.")
                raise FreeHandError(f"FreeHand HTTP {response.status}: {hint}")
            return connection, response
        except BaseException:
            connection.close()
            raise

    def request(self, path, body=None):
        connection, response = self._open(path, body)
        try:
            return json.load(response)
        finally:
            connection.close()

    def watch(self, path, after, timeout):
        deadline = time.monotonic() + timeout
        connection, response = self._open(
            f"{path}/events?after={after}", timeout=timeout,
        )
        try:
            for line in response:
                if time.monotonic() >= deadline:
                    raise FreeHandError("Watch timed out; inspect state before retrying.")
                if not line.startswith(b"data: "):
                    continue
                event = json.loads(line[6:])
                if event["type"] == "hello":
                    if not event.get("resumed"):
                        raise FreeHandError("Event cursor has expired; inspect state --history.")
                    continue
                print_json(event)
                if event["type"] == "turn_end":
                    return
            raise FreeHandError("Event stream closed before turn_end; inspect state --history.")
        finally:
            connection.close()


def session_path(sid):
    if not isinstance(sid, str) or not SESSION_ID.fullmatch(sid):
        raise FreeHandError("Use a full FreeHand session ID, not a title or path.")
    return f"/api/sessions/{sid}"


def send(client, path, text, mode="queue", expect_model=None):
    snapshot = response_object(client.request(f"{path}?history=recent"), "session snapshot")
    after = snapshot.get("seq")
    if type(after) is not int or after < 0:
        raise FreeHandError("No valid event cursor; message was not sent.")
    if expect_model:
        model = response_object(snapshot.get("state"), "session state").get("model")
        if model != expect_model:
            raise FreeHandError("New session does not have the expected model; message was not sent.")
    reply = client.request(f"{path}/message", {"text": text, "mode": mode})
    if not isinstance(reply, dict) or reply.get("result") not in ("started", "queued"):
        raise FreeHandError("Message delivery is uncertain; inspect the session before retrying.")
    return {"result": reply["result"], "after": after}


def response_object(value, label):
    if not isinstance(value, dict):
        raise FreeHandError(f"Invalid {label} from FreeHand.")
    return value


def own_id():
    return PureWindowsPath(os.environ.get("FREEHAND_SESSION", "")).name


def whoami():
    sid = own_id()
    if not SESSION_ID.fullmatch(sid):
        raise FreeHandError("No FreeHand session ID is available in this shell.")
    return {"id": sid}


def archive(client, sid, project, on):
    path = session_path(sid)
    if on and sid == own_id():
        raise FreeHandError("Do not archive this running FreeHand session.")

    def session_state(reply):
        state = response_object(response_object(reply, "session response").get("state"), "session state")
        if state.get("id") != sid or type(state.get("archived")) is not bool:
            raise FreeHandError("FreeHand did not confirm the target session and archive state.")
        return state

    state = session_state(client.request(f"{path}?history=recent"))
    actual_project = state.get("project")
    if not isinstance(actual_project, str) or Path(actual_project).resolve() != project.resolve():
        raise FreeHandError("Session is not in the confirmed project; no change made.")
    if on:
        flags = ("busy", "elsewhere", "stopping", "pinned")
        lists = ("questions", "queued", "queued_messages")
        if any(type(state.get(key)) is not bool for key in flags) or any(
                not isinstance(state.get(key), list) for key in lists):
            raise FreeHandError("Archive requires complete live session state; no change made.")
        if state["archived"]:
            return {"id": sid, "archived": True}
        if any(state[key] for key in (*flags, *lists)):
            raise FreeHandError("Archive refused: session is pinned, active, or has pending work.")
    try:
        state = session_state(client.request(f"{path}/flag", {"name": "archived", "on": on}))
        if state["archived"] != on:
            raise FreeHandError("Unexpected archive flag.")
    except (FreeHandError, OSError, ValueError, http.client.HTTPException) as exc:
        raise FreeHandError(f"Archive status for {sid} not confirmed; inspect state before retrying.") from exc
    return {"id": sid, "archived": on}


def print_json(value):
    print(json.dumps(value, ensure_ascii=False), flush=True)


def parser():
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="action", required=True)
    listing = commands.add_parser("list", help="list non-archived desktop sessions for a project")
    listing.add_argument("--project", type=Path, default=REPO)
    listing.add_argument("--offset", type=int, default=0)
    listing.add_argument("--pages", type=int, default=1)
    commands.add_parser("whoami", help="print this shell's FreeHand session ID without contacting Desktop")
    find = commands.add_parser("find", help="search titles and text; show only session metadata")
    find.add_argument("query")
    state = commands.add_parser("state", help="show live state and latest event cursor")
    state.add_argument("id")
    state.add_argument("--history", action="store_true", help="also show recent conversation history")
    spawn = commands.add_parser("spawn", help="create and start a desktop session")
    spawn.add_argument("prompt", help="initial prompt, or - to read it from standard input")
    spawn.add_argument("--cwd", type=Path, default=REPO)
    spawn.add_argument("--title")
    spawn.add_argument("--expect-model", help="require this desktop default without changing settings")
    message = commands.add_parser("send", help="send a follow-up; queue a separate turn by default")
    message.add_argument("id")
    message.add_argument("prompt", help="message, or - to read it from standard input")
    message.add_argument("--steer", action="store_true", help="feed the message into a running turn")
    answer = commands.add_parser("answer", help="answer a pending question group in order")
    answer.add_argument("id")
    answer.add_argument("request_id")
    answer.add_argument("answers", nargs="*")
    answer.add_argument("--skip", action="store_true", help="explicitly skip the entire group")
    for action, help_text in (("archive", "archive one finished, unpinned session"),
                              ("unarchive", "restore one archived session to the sidebar")):
        command = commands.add_parser(action, help=help_text)
        command.add_argument("id")
        command.add_argument("--project", required=True, type=Path, help="verified project path from your assignment")
    watch = commands.add_parser("watch", help="stream JSON lines through the next turn_end")
    watch.add_argument("id")
    watch.add_argument("--after", type=int, required=True, help="cursor returned by spawn or send")
    watch.add_argument("--timeout", type=float, default=60, help="budget in seconds, checked between stream lines (default: 60)")
    return cli


def run(args, client=None):
    action = args.action
    if action == "whoami":
        return whoami()
    if client is None:
        client = LocalFreeHand()
    if action == "list":
        query = urlencode(dict(kind="sessions", path=str(args.project.resolve()),
                               offset=args.offset, pages=args.pages))
        return client.request(f"/api/sidebar?{query}")
    if action == "find":
        data = response_object(client.request("/api/search?" + urlencode({"q": args.query})), "search response")
        if not isinstance(data.get("hits"), list) or not all(isinstance(hit, dict) for hit in data["hits"]):
            raise FreeHandError("Invalid search hits from FreeHand.")
        return {"hits": [{key: hit[key] for key in SEARCH_FIELDS if key in hit} for hit in data["hits"]]}
    if action in ("spawn", "send"):
        prompt = (sys.stdin.read() if args.prompt == "-" else args.prompt).strip()
        if not prompt:
            raise FreeHandError("The prompt is empty.")
    if action == "spawn":
        cwd = str(args.cwd.resolve())
        if args.expect_model:
            model = client.request("/api/state?" + urlencode({"cwd": cwd}))["model"]
            if model != args.expect_model:
                raise FreeHandError(f"Expected desktop model {args.expect_model}, got {model}.")
        try:
            sid = client.request("/api/sessions", {"cwd": cwd})["id"]
        except (OSError, http.client.HTTPException, ValueError, TypeError, KeyError) as exc:
            raise FreeHandError("No session ID received; check the Desktop sidebar before retrying spawn.") from exc
        if not isinstance(sid, str) or not SESSION_ID.fullmatch(sid):
            raise FreeHandError("No valid session ID received; check the Desktop sidebar before retrying spawn.")
        path = session_path(sid)
        try:
            if args.title:
                client.request(f"{path}/title", {"title": args.title})
            return {"id": sid, **send(client, path, prompt, expect_model=args.expect_model)}
        except (FreeHandError, OSError, http.client.HTTPException, ValueError, KeyError, TypeError) as exc:
            raise FreeHandError(f"Created {sid}; inspect its state/history before retrying: {exc}") from exc
    if action in ("archive", "unarchive"):
        return archive(client, args.id, args.project, action == "archive")
    path = session_path(args.id)
    if action == "state":
        data = client.request(f"{path}?history=recent")
        # Never return the backend's asset ticket.
        fields = ("state", "seq", "history", "said") if args.history else ("state", "seq")
        return {key: data[key] for key in fields if key in data}
    if action == "send":
        return send(client, path, prompt, "steer" if args.steer else "queue")
    if action == "answer":
        if args.skip == bool(args.answers):
            raise FreeHandError("Supply one answer per question, or --skip, not both.")
        return client.request(f"{path}/answer", {"id": args.request_id,
                                                "answers": None if args.skip else args.answers})
    if args.after < 0 or not math.isfinite(args.timeout) or args.timeout <= 0:
        raise FreeHandError("Use a nonnegative event cursor and a positive finite timeout.")
    client.watch(path, args.after, args.timeout)
    return None


def main():
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    args = parser().parse_args()
    try:
        value = run(args)
        if value is not None:
            print_json(value)
    except TimeoutError:
        print("FreeHand timed out. Inspect session state before retrying a write.", file=sys.stderr)
        return 1
    except (FreeHandError, OSError, ValueError, KeyError, http.client.HTTPException) as exc:
        print(f"FreeHand: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
