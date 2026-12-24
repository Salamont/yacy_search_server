#!/usr/bin/env python3
"""Disposable check of chat sessions for accounts and agent tokens with a deterministic model stub. GPL-2.0-or-later.

Uses the stub model, the pages and the temporary offline peer of chat-rag-live-smoke.py (protected mode, collections
alpha-web and beta-web) and checks over HTTP: create, ask, read, rename and delete; what the model receives in a follow-up;
that sessions of other accounts and agents do not exist for a caller; the collection of a session; the answer as one JSON
object and as an event stream that arrives while it is written; a deletion during an answer; a client that goes away; the
grant chat.use and its audit; that revoking an agent and deleting an account remove their sessions; and that nothing is left
on disk after a deletion (docs/SCOUTRO_CHAT_SESSIONS.md). With --ui it runs test/scoutro-ui/chat-sessions-ui-test.mjs in a
browser instead (SCOUTRO_SHOTS: folder for screenshots). Peer and stub are stopped and the DATA removed in a finally block.

Requires a compiled repository and a JDK 17+. Optional: JAVA.
"""
import html
import http.client
import http.server
import importlib.util
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("chat_rag_smoke", HERE / "chat-rag-live-smoke.py")
rag = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rag)
smoke, check, Client, REQUESTS = rag.smoke, rag.check, rag.Client, rag.REQUESTS
ui = "--ui" in sys.argv
PEOPLE, AGENT = "/scoutro/api/v1/chat/sessions", "/scoutro/api/agent/v1/chat/sessions"


class SlowModel(rag.StubModel):
    """SLOW in the question: the answer arrives in ten parts over two seconds. BREAK: the stream ends before the answer does."""

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}"
        body = json.loads(raw)
        user = next((rag.content_text(m) for m in reversed(body.get("messages", [])) if m.get("role") == "user"), "")
        if "SLOW" not in user and "BREAK" not in user:
            self.rfile = __import__("io").BytesIO(raw)
            return super().do_POST()
        REQUESTS.append({"path": self.path, "body": body})
        if "BREAK" in user:
            self.wfile.write(b'HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n')
            event = b'data: {"choices": [{"index": 0, "delta": {"content": "half an ans"}}]}\n\n'
            self.wfile.write(b"%x\r\n%s\r\n" % (len(event), event))  # and no final chunk
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        try:
            for i in range(10):
                self.wfile.write(("data: " + json.dumps({"choices": [{"index": 0, "delta": {"content": f"part{i} "}}]}) + "\n\n").encode())
                self.wfile.flush()
                time.sleep(0.2)
            self.wfile.write(b'data: {"choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}]}\n\ndata: [DONE]\n\n')
        except OSError:
            pass


class Agent:
    def __init__(self, base, token):
        self.client, self.token = Client(base), token

    def call(self, method, path, body=None):
        return self.client.call(method, path, body, headers={"Authorization": "Bearer " + self.token})


def form(digest, path, fields):
    request = urllib.request.Request(digest.base + path, data=urllib.parse.urlencode(fields).encode() if fields is not None else None,
                                     headers={"Content-Type": "application/x-www-form-urlencoded"} if fields is not None else {})
    with digest.opener.open(request, timeout=60) as response:
        return response.read().decode("utf-8", "replace"), response.headers.get("X-YaCy-Transaction-Token", "")


def create_agent(digest, name, actions, collections):
    """The administrator's wizard (ScoutroAgentWizard_p.html); returns the token."""
    path, draft = "/ScoutroAgentWizard_p.html", ""
    text, token = form(digest, path, None)
    for step, fields in enumerate((
            {"name": name, "description": "chat sessions smoke", "kind": "external"},
            dict({"scopeForm": "1"}, **{"col_" + c: "on" for c in collections}),
            dict({"actionsForm": "1", "preset": "custom"}, **{"act_" + a: "on" for a in actions}),
            {"limitsForm": "1", "domains": "", "maxDepth": "1", "maxPages": "20", "maxParallelCrawls": "1",
             "requestsPerMinute": "600", "maxTaskSeconds": "300"},
            {"expiresInDays": "30"}), 1):
        text, new = form(digest, path, dict({"transactionToken": token, "draft": draft, "step": str(step), "next": "Next"}, **fields))
        token = new or token
        found = re.search(r'name="draft" value="([^"]*)"', text)
        draft = html.unescape(found.group(1)) if found else ""
    found = re.search(r'id="createdToken" readonly="readonly" size="70" value="([^"]+)"', text)
    assert found, text[-2000:]
    return html.unescape(found.group(1))


def stream(caller, path, body, stop_after=None):
    """Asks with stream=true; returns status, content type, [(seconds, event)]. stop_after: closes the connection after n events."""
    headers = {"Content-Type": "application/json"}
    if isinstance(caller, Agent):
        base, headers["Authorization"] = caller.client.base, "Bearer " + caller.token
    else:
        base, headers["X-Scoutro-CSRF"] = caller.base, caller.csrf
        headers["Cookie"] = "; ".join(f"{c.name}={c.value}" for c in caller.jar)
    connection = http.client.HTTPConnection(base.split("//")[1], timeout=60)
    connection.request("POST", path, json.dumps(dict(body, stream=True)), headers)
    response = connection.getresponse()
    kind, start, events = response.headers.get("Content-Type", ""), time.monotonic(), []
    if "event-stream" not in kind:
        body = json.loads(response.read() or b"{}")
        connection.close()
        return response.status, kind, body
    while True:
        line = response.readline()
        if not line:
            break
        if line.startswith(b"data:") and b"[DONE]" not in line:
            events.append((time.monotonic() - start, json.loads(line[5:])))
            if stop_after and len(events) >= stop_after:
                break
    connection.close()
    response.close()
    return response.status, kind, events


def text_of(events):
    return "".join((c.get("delta") or {}).get("content") or "" for _, e in events for c in e.get("choices", []))


def meta(events, key):
    return next((e[key] for _, e in reversed(events) if key in e), None)


def code(body):
    return body.get("error", {}).get("code") if isinstance(body, dict) else None


def files(root):
    folder = root / "DATA/SCOUTRO/chat"
    return sorted(p.name for p in folder.iterdir() if p.name.startswith("cs_")) if folder.is_dir() else []


def people(root, digest, rita, rolf, anonymous):
    status, s, _ = rita.call("POST", PEOPLE, {})
    check(status == 201 and s["collection"] == "alpha-web" and s["questions"] == 0, "an account creates a session in its only collection", str(s))
    one = PEOPLE + "/" + s["id"]
    status, body, _ = rita.call("POST", PEOPLE, {}, csrf=False)
    check(status == 403, "no session without the page's CSRF value", f"{status} {body}")
    check(code(rolf.call("POST", PEOPLE, {})[1]) == "collection_required", "two collections need a choice")
    check(code(rita.call("POST", PEOPLE, {"collection": "beta-web"})[1]) == "collection_not_allowed", "a foreign collection is refused")
    check(anonymous.call("GET", PEOPLE)[0] == 401, "no sessions without signing in")

    before = len(REQUESTS)
    status, body, _ = rita.call("POST", one + "/messages", {"content": "Pflegeberatung Berlin"})
    answer = body.get("message", {})
    check(status == 200 and "STUB-ANSWER" in answer.get("content", "") and answer.get("sources"), "an answer as one JSON object with sources", str(body)[:400])
    check(all(rag.ALPHA_HOST in x.get("url", "") for x in answer.get("sources", [])), "sources of the session's collection only")
    check(rag.none_of(rag.model_saw(REQUESTS[before:]), rag.BETA_MARKERS), "the model sees the session's collection only")
    check(body["session"]["title"] == "Pflegeberatung Berlin" and body["session"]["questions"] == 1, "the first question is the title", str(body.get("session")))

    before = len(REQUESTS)
    status, kind, events = stream(rita, one + "/messages", {"content": "SLOW und am Mittwoch?", "search": "no"})
    check(status == 200 and "text/event-stream" in kind and text_of(events) == "".join(f"part{i} " for i in range(10)), "the answer as an event stream", str(events)[:300])
    check(events[0][0] < 1.0 and events[-1][0] - events[0][0] > 1.0, "the stream arrives while the model writes", f"{events[0][0]:.2f} {events[-1][0]:.2f}")
    saved = meta(events, "scoutro-session") or {}
    check(saved.get("saved") is True and saved.get("turn") == 2, "the stream says that the answer is saved", str(saved))
    sent = REQUESTS[before:][-1]["body"]["messages"]
    check([m["role"] for m in sent if m["role"] != "system"] == ["user", "assistant", "user"] and "Pflegeberatung Berlin" in rag.content_text(sent[-3]),
          "a follow-up carries the stored conversation", str([m["role"] for m in sent]))
    check("ALPHATEXT" in json.dumps(sent, ensure_ascii=False), "a follow-up without a search keeps the earlier search results")

    status, body, _ = rita.call("GET", one)
    check([m["role"] for m in body["messages"]] == ["user", "assistant"] * 2 and body.get("pending") is None, "the session is read back complete", str(body)[:300])
    check("search-text" not in json.dumps(body) and "searchText" not in json.dumps(body), "the complete search text stays on the server")
    check(rita.call("PATCH", one, {"title": "Mittwoch"})[1].get("title") == "Mittwoch", "rename")

    # nobody else: not another account, not the administrator
    admin = Client(rita.base)
    admin.login("admin", "yacy")
    for who, client in (("another account", rolf), ("the administrator", admin)):
        answers = [client.call("GET", one), client.call("PATCH", one, {"title": "x"}), client.call("DELETE", one),
                   client.call("POST", one + "/messages", {"content": "x"}), client.call("DELETE", one + "/messages/1")]
        check(all(a[0] == 404 and code(a[1]) == "session_not_found" for a in answers), "a session does not exist for " + who, str([a[0] for a in answers]))
        check(client.call("GET", PEOPLE)[1].get("total") == 0, "and is not listed for " + who)

    # one answer at a time; the client may go away
    status, kind, events = stream(rita, one + "/messages", {"content": "SLOW Abbruch", "search": "no"}, stop_after=2)
    status, body, _ = rita.call("GET", one)
    check(body.get("answering") and body.get("pending", {}).get("content") == "SLOW Abbruch", "an answer goes on without its client", str(body)[-300:])
    check(code(rita.call("POST", one + "/messages", {"content": "noch eine"})[1]) == "answer_running", "one answer at a time in a session")
    deadline = time.monotonic() + 15
    while body.get("answering") and time.monotonic() < deadline:
        time.sleep(0.2)
        body = rita.call("GET", one)[1]
    check(body["questions"] == 3 and body["messages"][-1]["content"].strip().endswith("part9"), "and is complete in the session", str(body["messages"][-1])[:200])

    # an answer that breaks off is not stored
    status, body, _ = rita.call("POST", one + "/messages", {"content": "BREAK bitte", "search": "no"})
    check(status == 502 and rita.call("GET", one)[1]["questions"] == 3, "a broken answer is an error and not stored", f"{status} {body}")
    status, kind, events = stream(rita, one + "/messages", {"content": "BREAK bitte", "search": "no"})
    check(events and "error" in events[-1][1] and not (meta(events, "scoutro-session") or {}).get("saved"), "in the stream the error is the last event", str(events)[-300:])

    # deletion: turns, then the session while it answers
    check(rita.call("DELETE", one + "/messages/2?following=true")[1].get("questions") == 1, "delete from a turn on")
    results = []
    thread = threading.Thread(target=lambda: results.append(stream(rita, one + "/messages", {"content": "SLOW wird gelöscht", "search": "no"})))
    thread.start()
    time.sleep(0.7)
    status, body, _ = rita.call("DELETE", one)
    check(status == 200 and body.get("deleted") == s["id"], "a session is deleted while it answers", str(body))
    thread.join(20)
    check(results and len(text_of(results[0][2]).split()) < 10 and code(results[0][2][-1][1]) == "session_not_found", "the running answer ends", str(results)[-300:])
    check(rita.call("GET", one)[0] == 404 and files(root) == [], "nothing of the session is left on disk", str(files(root)))


def agents(root, digest, rita):
    chat = Agent(rita.base, create_agent(digest, "Portal", ["chat.use"], ["alpha-web"]))
    other = Agent(rita.base, create_agent(digest, "Portal zwei", ["chat.use"], ["alpha-web", "beta-web"]))
    searcher = Agent(rita.base, create_agent(digest, "Nur Suche", ["search"], ["alpha-web"]))
    status, body, _ = searcher.call("POST", AGENT, {})
    check(status == 403, "an agent without chat.use is refused", f"{status} {body}")
    status, s, _ = chat.call("POST", AGENT, {"title": "Vorgang 17"})
    check(status == 201 and s["collection"] == "alpha-web" and s.get("expiresAt"), "an agent creates a session with an expiry", str(s))
    one = AGENT + "/" + s["id"]
    before = len(REQUESTS)
    status, body, _ = chat.call("POST", one + "/messages", {"content": "Pflegeberatung Berlin"})
    check(status == 200 and body["message"]["sources"], "an agent gets an answer with sources", str(body)[:300])
    check(rag.none_of(rag.model_saw(REQUESTS[before:]), rag.BETA_MARKERS), "from its collection only")
    check("knowledge graph recorded" not in rag.model_saw(REQUESTS[before:]), "without kg.read no graph facts reach the model")
    status, kind, events = stream(chat, one + "/messages", {"content": "SLOW weiter", "search": "no"})
    check(status == 200 and "text/event-stream" in kind and events[-1][0] - events[0][0] > 1.0 and meta(events, "scoutro-session").get("saved"),
          "an agent reads the answer as a stream", str(events)[-200:])
    for fields, expected in (({"content": "x", "search": "global"}, 403), ({"content": "x" * 4001}, 400),
                             ({"content": "x", "attachment": {"name": "a.txt", "dataUrl": "data:text/plain;base64,eA=="}}, 400),
                             ({"content": "Wie viele Dokumente hat der Index?"}, 403)):
        status, body, _ = chat.call("POST", one + "/messages", fields)
        check(status == expected, "refused for an agent: " + str(fields)[:60], f"{status} {body}")
    check(other.call("GET", one)[0] == 404 and rita.call("GET", PEOPLE + "/" + s["id"])[0] == 404, "neither another agent nor an account sees it")
    check(code(other.call("POST", AGENT, {})[1]) == "collection_required", "an agent with two collections names one")
    status, body, _ = other.call("POST", AGENT, {"collection": "beta-web"})
    check(status == 201 and len(files(root)) == 2, "two agents, two sessions", str(files(root)))
    check(chat.call("DELETE", one)[0] == 200 and len(files(root)) == 1, "an agent deletes its session")
    log = "".join(p.read_text("utf-8", "replace") for p in (root / "DATA/SETTINGS").glob("*audit*") if p.is_file())
    check("chat.use" in log and "Pflegeberatung Berlin" not in log, "the audit names the action, not the question", log[-300:])
    # revoke the second agent: its sessions go with it
    store = json.loads((root / "DATA/SETTINGS/scoutro-agents.json").read_text("utf-8"))
    agent_id = next(a["id"] for a in store["agents"] if a["name"] == "Portal zwei")
    page, token = form(digest, "/ScoutroAgents_p.html?agent=" + agent_id, None)
    form(digest, "/ScoutroAgents_p.html", {"transactionToken": token, "agent": agent_id, "op": "revoke", "confirmRevoke": "on"})
    check(files(root) == [], "revoking an agent deletes its sessions", str(files(root)))


def accounts(root, digest, rolf):
    admin = Client(rolf.base)
    admin.login("admin", "yacy")
    status, s, _ = rolf.call("POST", PEOPLE, {"collection": "beta-web"})
    check(rolf.call("POST", PEOPLE + "/" + s["id"] + "/messages", {"content": "Pflegeberatung Hamburg"})[0] == 200, "a question in beta-web")
    status, body, _ = admin.call("PATCH", "/scoutro/api/v1/users/rolf", {"collections": ["alpha-web"]})
    check(status == 200, "beta-web is withdrawn", str(body)[:200])
    if rolf.call("GET", PEOPLE)[0] == 401:
        rolf.login("rolf", "rolf-password-1")
    status, body, _ = rolf.call("GET", PEOPLE + "/" + s["id"])
    check(code(body) == "collection_not_allowed" and "BETATEXT" not in json.dumps(body), "the answers of a withdrawn collection are hidden", f"{status} {body}")
    listed = rolf.call("GET", PEOPLE)[1]["sessions"]
    check(listed and listed[0]["available"] is False, "the list marks the session", str(listed))
    status, body, _ = admin.call("DELETE", "/scoutro/api/v1/users/rolf")
    check(status == 200 and body.get("chatSessionsDeleted") == 1 and files(root) == [], "deleting an account deletes its sessions", f"{status} {body} {files(root)}")


def run(root, base):
    digest = Client(base, digest=("admin", "yacy"))
    for url, collection, page in rag.PAGES:
        check(rag.push(digest, url, page, collection), "push " + url)
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        found = [digest.call("GET", f"/solr/select?wt=json&rows=0&q=collection_sxt:{c}")[1] for c in ("alpha-web", "beta-web")]
        kg = digest.call("GET", "/scoutro/api/v1/kg/status")[1]
        if all(isinstance(v, dict) and v.get("response", {}).get("numFound") for v in found) \
                and (kg.get("sync", {}).get("processed", {}) if isinstance(kg, dict) else {}).get("published", 0) >= 2:
            break
        time.sleep(0.5)
    admin = Client(base)
    admin.login("admin", "yacy")
    accounts_ = {}
    for user, collections in (("rita", ["alpha-web"]), ("rolf", ["alpha-web", "beta-web"])):
        status, body, _ = admin.call("POST", "/scoutro/api/v1/users", {"username": user, "role": "research", "collections": collections,
                                                                      "password": user + "-password-1", "mustChangePassword": False})
        check(status == 201, "create " + user, str(body)[:200])
        accounts_[user] = Client(base)
        accounts_[user].login(user, user + "-password-1")
    if ui:
        script = smoke.REPO / "test/scoutro-ui/chat-sessions-ui-test.mjs"
        done = subprocess.run(["node", str(script)], env=dict(os.environ, SCOUTRO_URL=base), timeout=300)
        check(done.returncode == 0, "browser checks")
        return
    people(root, digest, accounts_["rita"], accounts_["rolf"], Client(base))
    agents(root, digest, accounts_["rita"])
    accounts(root, digest, accounts_["rolf"])


def main():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
    stub = http.server.ThreadingHTTPServer(("127.0.0.1", 0), SlowModel)
    threading.Thread(target=stub.serve_forever, daemon=True).start()
    models = [{"service": "OLLAMA", "model": "stub", "hoststub": f"http://127.0.0.1:{stub.server_address[1]}", "api_key": "", "max_tokens": "512",
               "chat": True, "tooling": True, "tldr": True, "logreport": False, "knowledge": False}]
    root = Path(tempfile.mkdtemp(prefix="scoutro-chat-sessions-"))
    process = None
    try:
        process, base = smoke.start_peer(root, port, extra=[
            "scoutro.access.protected=true", "ai.production_models=" + json.dumps(models, separators=(",", ":")),
            "scoutro.kg.enabled=true", "scoutro.kg.collections=alpha-web,beta-web", "scoutro.kg.jsonld.enabled=true",
            "locale.language=browser" if ui else "locale.language=default"], languages=["de"] if ui else [])
        run(root, base)
    finally:
        if process is not None and process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=30)
            except Exception:
                process.kill()
                process.wait()
        stub.shutdown()
        shutil.rmtree(root, ignore_errors=True)
    print(f"{smoke.RESULTS['pass']} passed, {len(smoke.RESULTS['fail'])} failed; the stub model received {len(REQUESTS)} requests", flush=True)
    return 1 if smoke.RESULTS["fail"] else 0


if __name__ == "__main__":
    sys.exit(main())
