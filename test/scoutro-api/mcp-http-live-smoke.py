#!/usr/bin/env python3
"""Disposable live harness for MCP over HTTP (/scoutro/api/agent/v1/mcp). GPL-2.0-or-later.

Starts a NEW temporary peer, indexes two invented pages into the collections mcpa and mcpb, creates an agent of mcpa in the
wizard and checks the transport with plain HTTP. With the official SDKs at hand it repeats the session with them, in the
current protocol revision and with the older handshake:

  MCP_PYTHON        interpreter with the package mcp 2.x
  MCP_NODE_MODULES  node_modules with @modelcontextprotocol/sdk 1.x, @modelcontextprotocol/client 2.x and, optionally,
                    @modelcontextprotocol/inspector
  MCP_CLAUDE        Claude Code executable; only its connection check runs, with a configuration of its own

Nothing leaves the machine; no existing peer or DATA directory is touched. Requires `ant compile` and a JDK. Optional: JAVA.
"""
import base64
import html
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

REPO = Path(__file__).resolve().parents[2]
CLIENTS = Path(__file__).resolve().parent / "mcp-clients"
JAVA = os.environ.get("JAVA", "java")
CLASSPATH = f"{REPO}/build/classes/java/main:{REPO}/lib/*"
MODERN = "2026-07-28"
MCP = "/scoutro/api/agent/v1/mcp"
META = "io.modelcontextprotocol/"

with socket.socket() as probe:
    probe.bind(("127.0.0.1", 0))
    PORT = probe.getsockname()[1]
BASE = f"http://127.0.0.1:{PORT}"
ANON = urllib.request.build_opener(urllib.request.ProxyHandler({}))
PAGES = [("https://jobs-a.example.org/java", "mcpa", "Java Entwicklung in Musterstadt"),
         ("https://jobs-b.example.org/java", "mcpb", "Java Geheimprojekt in Beispielhausen")]


def admin():
    passwords = urllib.request.HTTPPasswordMgrWithDefaultRealm()
    passwords.add_password(None, BASE, "admin", "yacy")
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPDigestAuthHandler(passwords))


def call(opener, method, path, body=None, headers=None):
    request = urllib.request.Request(BASE + path, method=method, headers=dict(headers or {}),
                                     data=None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode()))
    if body is not None and not request.has_header("Content-type"):
        request.add_header("Content-Type", "application/json")
    try:
        with opener.open(request, timeout=60) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def push(c, url, title, collection):
    boundary = f"----scoutro{time.time_ns()}"
    fields = {"count": "1", "synchronous": "true", "commit": "true", "url-0": url, "collection-0": collection,
              "contentType-0": "text/html", "lastModified-0": "Tue, 15 Nov 1994 12:45:26 GMT", "responseHeader-0": ""}
    body = b"".join(f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode() for k, v in fields.items())
    body += (f"--{boundary}\r\nContent-Disposition: form-data; name=\"data-0\"; filename=\"page.html\"\r\nContent-Type: text/html\r\n\r\n"
             f"<html><head><title>{title}</title></head><body><h1>{title}</h1><p>{title}, erfundene Stelle.</p></body></html>"
             f"\r\n--{boundary}--\r\n").encode()
    status, _, raw = call(c, "POST", "/api/push_p.json", body, {"Content-Type": f"multipart/form-data; boundary={boundary}"})
    assert status == 200 and json.loads(raw).get("countsuccess") == 1, (status, raw[:300])


def create_agent(c, name, actions, collection):
    """Walks through ScoutroAgentWizard_p.html like a browser (as kg-agents-live-smoke.py)."""
    status, headers, _ = call(c, "GET", "/ScoutroAgentWizard_p.html")
    assert status == 200, status
    state = {"token": headers.get("X-YaCy-Transaction-Token"), "draft": ""}

    def post(step, fields):
        form = {"transactionToken": state["token"], "draft": state["draft"], "step": str(step), "next": "Next", **fields}
        status, headers, raw = call(c, "POST", "/ScoutroAgentWizard_p.html", urllib.parse.urlencode(form).encode(),
                                    {"Content-Type": "application/x-www-form-urlencoded"})
        assert status == 200, status
        text = raw.decode()
        draft = re.search(r'name="draft" value="([^"]*)"', text)
        state["draft"] = html.unescape(draft.group(1)) if draft else ""
        state["token"] = headers.get("X-YaCy-Transaction-Token", state["token"])
        return text

    post(1, {"name": name, "description": "MCP smoke", "kind": "external"})
    post(2, {"scopeForm": "1", "col_" + collection: "on"})
    post(3, {"actionsForm": "1", "preset": "custom", **{"act_" + a: "on" for a in actions}})
    post(4, {"limitsForm": "1", "domains": "", "maxDepth": "1", "maxPages": "20", "maxParallelCrawls": "1",
             "requestsPerMinute": "600", "maxTaskSeconds": "300"})
    result = post(5, {"expiresInDays": "30"})
    token = re.search(r'id="createdToken" readonly="readonly" size="70" value="([^"]+)"', result)
    assert token, "no token:\n" + result[-1500:]
    return html.unescape(token.group(1))


def rpc(token, method, params=None, headers=None, modern=True, **extra):
    message = {"jsonrpc": "2.0", "id": 1, "method": method, "params": dict(params or {})}
    send = {"Authorization": "Bearer " + token, "Accept": "application/json, text/event-stream"}
    if modern:
        message["params"]["_meta"] = {META + "protocolVersion": MODERN, META + "clientCapabilities": {}}
        send.update({"MCP-Protocol-Version": MODERN, "Mcp-Method": method})
        if "name" in message["params"]:
            send["Mcp-Name"] = message["params"]["name"]
    message.update(extra)
    if message["id"] is None:
        del message["id"]
    status, received, raw = call(ANON, "POST", MCP, message, {**send, **(headers or {})})
    return status, received, json.loads(raw) if raw else None


def check_session(name, s, protocol):
    assert s["protocol"] == protocol, (name, s["protocol"])
    assert "scoutro_search" in s["tools"] and "scoutro_seo_hosts" in s["tools"], (name, s["tools"])
    assert not {"scoutro_crawl_start", "scoutro_config_set", "scoutro_kg_entities"} & set(s["tools"]), (name, s["tools"])
    assert not s["isError"] and "Musterstadt" in s["text"] and "Geheimprojekt" not in s["text"], (name, s["text"])
    assert s["foreignIsError"] and "collection_not_in_scope" in s["foreign"], (name, s["foreign"])
    print(f"  {name}: {s['protocol']}, {len(s['tools'])} tools")


def run(command, env, timeout=120):
    done = subprocess.run(command, env={**os.environ, "NO_PROXY": "127.0.0.1", "no_proxy": "127.0.0.1", **env}, capture_output=True,
                          text=True, timeout=timeout)
    assert done.returncode == 0, (command[0], done.stdout[-1500:], done.stderr[-3000:])
    return done.stdout


with tempfile.TemporaryDirectory(prefix="scoutro-mcp-http-") as temporary:
    root = Path(temporary)
    config = root / "DATA/SETTINGS/yacy.conf"
    config.parent.mkdir(parents=True)
    (root / "DATA/DICTIONARIES/harvesting").mkdir(parents=True)
    for friends in ("export_roar_ROAR_ListFriends.xml", "ListFriends.xml"):
        (root / "DATA/DICTIONARIES/harvesting" / friends).write_text('<?xml version="1.0" encoding="UTF-8"?>\n<BaseURLs/>\n')
    config.write_text("\n".join([
        f"port={PORT}", "adminAccountForLocalhost=false", "adminAccountAllPages=false",
        "adminAccountUserName=admin", "adminAccountBase64MD5=MD5:8cffbc0d66567a0987a4aba1ec46d63c",
        "network.unit.definition=defaults/yacy.network.webportal.unit", "browserPopUpTrigger=false",
        "autocrawl=false", "server.https=false", "locale.language=browser", "upnp.enabled=false", "donation.iframesource=",
        "resource.disk.free.min.steadystate=1", "resource.disk.free.min.undershot=1",
        "resource.disk.used.max.steadystate=1000000000000", "resource.disk.used.max.overshot=1000000000000"]) + "\n")
    (root / "DATA/LOCALE/htroot/de").mkdir(parents=True)
    process = None
    with (root / "peer.log").open("w") as log:
        try:
            process = subprocess.Popen([JAVA, "-Xmx768m", "-Djava.awt.headless=true", "-cp", CLASSPATH, "net.yacy.yacy",
                                        "-startup", str(root)], cwd=REPO, stdout=log, stderr=log)
            c = admin()
            deadline = time.monotonic() + 90
            while True:
                if process.poll() is not None:
                    raise RuntimeError((root / "peer.log").read_text()[-5000:])
                try:
                    if call(c, "GET", "/scoutro/api/v1/index")[0] == 200:
                        break
                except OSError:
                    pass
                if time.monotonic() > deadline:
                    raise RuntimeError("the peer did not start: " + (root / "peer.log").read_text()[-3000:])
                time.sleep(0.5)
            for _, collection, _ in PAGES:
                status, _, raw = call(c, "POST", "/scoutro/api/v1/collections", {"id": collection, "name": collection})
                assert status == 201, (status, raw[:300])
            for url, collection, title in PAGES:
                push(c, url, title, collection)
            token = create_agent(c, "mcp smoke", ["search", "index.lookup", "index.evidence", "index.metrics", "seo.read"], "mcpa")

            # ---- transport
            assert call(ANON, "POST", MCP, {"jsonrpc": "2.0", "id": 1, "method": "ping"})[0] == 401
            login = {"Authorization": "Basic " + base64.b64encode(b"admin:yacy").decode()}
            assert call(ANON, "POST", MCP, {"jsonrpc": "2.0", "id": 1, "method": "ping"}, login)[0] == 401, "no administrator login here"
            bearer = {"Authorization": "Bearer " + token}
            status, headers, _ = call(ANON, "GET", MCP, headers={**bearer, "Accept": "text/event-stream"})
            assert status == 405 and headers.get("Allow") == "POST", (status, headers)
            assert call(ANON, "DELETE", MCP, headers=bearer)[0] == 405
            for origin, wanted in [("https://evil.example", 403), ("null", 403), (BASE, 200)]:
                assert rpc(token, "tools/list", headers={"Origin": origin})[0] == wanted, origin
            assert call(ANON, "POST", MCP + "?token=" + "x", {}, bearer)[0] == 400
            assert call(ANON, "POST", MCP, b"{}", {**bearer, "Content-Type": "text/plain"})[0] == 415
            assert call(ANON, "POST", MCP, b'{"x":"' + b"x" * 20000 + b'"}', bearer)[0] == 413
            status, _, body = call(ANON, "POST", MCP, b"[]", bearer)
            assert status == 400 and json.loads(body)["error"]["code"] == -32700, (status, body)
            status, headers, body = rpc(token, "notifications/initialized", modern=False, id=None)
            assert status == 202 and body is None and "Mcp-Session-Id" not in headers, (status, headers, body)

            # ---- protocol and tools
            status, headers, body = rpc(token, "server/discover")
            assert status == 200 and headers["Content-Type"].startswith("application/json"), (status, headers)
            assert body["result"]["supportedVersions"] == [MODERN] and body["result"]["resultType"] == "complete", body
            status, _, body = rpc(token, "tools/list", headers={"Mcp-Method": "tools/call"})
            assert status == 400 and body["error"]["code"] == -32020, body
            status, _, body = rpc(token, "initialize", {"protocolVersion": "2025-11-25"}, modern=False)
            assert status == 200 and body["result"]["protocolVersion"] == "2025-11-25", body
            for tool, arguments, inside in [
                    ("scoutro_search", {"q": "Java"}, "Musterstadt"), ("scoutro_index_lookup", {"host": "jobs-a.example.org"}, '"documents"'),
                    ("scoutro_index_evidence", {"domain": "jobs-a.example.org"}, "erfundene Stelle"), ("scoutro_seo_hosts", {}, "jobs-a.example.org"),
                    ("scoutro_seo_host", {"host": "jobs-a.example.org"}, "jobs-a.example.org"),
                    ("scoutro_system_questions", {"q": "Wie viele Seiten?"}, "Dokumente")]:
                status, _, body = rpc(token, "tools/call", {"name": tool, "arguments": arguments})
                text = body["result"]["content"][0]["text"]
                assert status == 200 and not body["result"]["isError"] and inside in text, (tool, body)
                assert "jobs-b" not in text and "Geheimprojekt" not in text, (tool, text)
            page = call(c, "GET", "/ScoutroAgents_p.html")[2].decode()
            assert "mcp smoke" in page, page[:500]
            print("plain HTTP: transport, protocol, tools and scope")

            # ---- official clients
            clients = {"SCOUTRO_TOKEN": token}
            if os.environ.get("MCP_PYTHON"):
                sessions = [json.loads(line) for line in run([os.environ["MCP_PYTHON"], str(CLIENTS / "python_client.py"), BASE + MCP],
                                                             clients).splitlines()]
                check_session("Python SDK 2.x", sessions[0], MODERN)
                check_session("Python SDK 2.x, handshake", sessions[1], "2025-11-25")
            if os.environ.get("MCP_NODE_MODULES"):
                script = str(CLIENTS / "typescript_client.mjs")
                check_session("TypeScript SDK 1.x", json.loads(run(["node", script, BASE + MCP, "v1"], clients)), "2025-11-25")
                sessions = [json.loads(line) for line in run(["node", script, BASE + MCP, "v2"], clients).splitlines()]
                check_session("TypeScript SDK 2.x", sessions[0], MODERN)
                check_session("TypeScript SDK 2.x, handshake", sessions[1], "2025-11-25")
                inspector = Path(os.environ["MCP_NODE_MODULES"]) / ".bin/mcp-inspector"
                if inspector.exists():
                    out = run([str(inspector), "--cli", BASE + MCP, "--transport", "http", "--method", "tools/call", "--tool-name",
                               "scoutro_search", "--tool-arg", "q=Java", "--header", "Authorization: Bearer " + token], {})
                    assert "Musterstadt" in out and "Geheimprojekt" not in out, out[-1500:]
                    print("  MCP Inspector: tools/call")
            if os.environ.get("MCP_CLAUDE"):
                own = {**clients, "CLAUDE_CONFIG_DIR": str(root / "claude"), "HOME": str(root)}
                run([os.environ["MCP_CLAUDE"], "mcp", "add", "--scope", "user", "--transport", "http", "scoutro", BASE + MCP,
                     "--header", "Authorization: Bearer ${SCOUTRO_TOKEN}"], own)
                out = run([os.environ["MCP_CLAUDE"], "mcp", "list"], own)
                assert re.search(r"scoutro:.*Connected", out), out.replace(token, "<token>")
                print("  Claude Code: connected")

            # ---- the token never reaches the log
            assert token.split(".")[1] not in (root / "peer.log").read_text()
            print("ALL MCP HTTP CHECKS PASSED")
        finally:
            if process is not None and process.poll() is None:
                process.terminate()
                try:
                    process.wait(30)
                except subprocess.TimeoutExpired:
                    process.kill()
