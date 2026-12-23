#!/usr/bin/env python3
"""Disposable live harness for the portal actions of agents: job and provider search, a page by its URL, the export by type.
GPL-2.0-or-later.

Starts a NEW temporary peer, indexes invented pages of two collections through YaCy's parser (api/push_p) and checks with
agent tokens created in the wizard, over HTTP: jobs.search, providers.search, index.document, kg/sources?url= and
kg/business; paging, one collection per call, the borders of grant and collection, the read right of the administrator
path, and the same calls through scoutroctl and the stdio MCP adapter.

No model, nothing leaves the machine; no existing peer or DATA directory is touched. Requires `ant compile` and a JDK.
"""
import hashlib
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
JAVA = os.environ.get("JAVA", "java")
CLASSPATH = f"{REPO}/build/classes/java/main:{REPO}/lib/*"


def free_port():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


PORT = free_port()
BASE = f"http://127.0.0.1:{PORT}"
JOBS, BUILD = "stack-web", "bau-web"
HOST_JOBS, HOST_BUILD = "www.muster-software-ag.de", "www.muster-sanierung-gmbh.de"


def admin():
    pw = urllib.request.HTTPPasswordMgrWithDefaultRealm()
    pw.add_password(None, BASE, "admin", "yacy")
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPDigestAuthHandler(pw))


ANON = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def call(opener, method, path, body=None, headers=None):
    request = urllib.request.Request(BASE + path, method=method, headers=dict(headers or {}),
                                     data=None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode()))
    if body is not None and not isinstance(body, bytes):
        request.add_header("Content-Type", "application/json")
    try:
        with opener.open(request, timeout=60) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def get(c, path):
    status, _, raw = call(c, "GET", path)
    assert status == 200, (path, status, raw[:500])
    return json.loads(raw)


def push(c, url, html_text, collection):
    boundary = f"----scoutro{time.time_ns()}"
    fields = {"count": "1", "synchronous": "true", "commit": "true", "url-0": url, "collection-0": collection,
              "contentType-0": "text/html", "lastModified-0": "Tue, 15 Nov 1994 12:45:26 GMT", "responseHeader-0": ""}
    body = b"".join(f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode()
                    for k, v in fields.items())
    body += (f"--{boundary}\r\nContent-Disposition: form-data; name=\"data-0\"; filename=\"page.html\"\r\n"
             "Content-Type: text/html\r\n\r\n").encode() + html_text.encode() + f"\r\n--{boundary}--\r\n".encode()
    status, _, raw = call(c, "POST", "/api/push_p.json", body, {"Content-Type": f"multipart/form-data; boundary={boundary}"})
    assert status == 200 and json.loads(raw).get("countsuccess") == 1, (status, raw[:300])


def wait(c, what, predicate, timeout=180):
    deadline = time.monotonic() + timeout
    while True:
        s = get(c, "/scoutro/api/v1/kg/status")
        if predicate(s):
            return s
        if time.monotonic() > deadline:
            raise AssertionError(f"timed out waiting for {what}: {json.dumps(s.get('sync', {}).get('processed'))} {json.dumps(s.get('llm'))[:600]}")
        time.sleep(0.5)


class Wizard:
    """Walks through ScoutroAgentWizard_p.html like a browser (as test/scoutro-api/test_agent_api.py)."""

    def __init__(self, c):
        self.c = c
        status, headers, raw = call(c, "GET", "/ScoutroAgentWizard_p.html")
        assert status == 200, status
        self.token = headers.get("X-YaCy-Transaction-Token")
        self.draft = ""

    def post(self, step, fields):
        form = {"transactionToken": self.token, "draft": self.draft, "step": str(step), "next": "Next"}
        form.update(fields)
        status, headers, raw = call(self.c, "POST", "/ScoutroAgentWizard_p.html", urllib.parse.urlencode(form).encode(),
                                    {"Content-Type": "application/x-www-form-urlencoded"})
        assert status == 200, status
        text = raw.decode()
        m = re.search(r'name="draft" value="([^"]*)"', text)
        self.draft = html.unescape(m.group(1)) if m else ""
        self.token = headers.get("X-YaCy-Transaction-Token", self.token)
        return text


def ensure_collections(c, names):
    """Package 6.1: a grant chooses existing collections only; a missing one is created first, as the administrator would."""
    have = {x["id"] for x in get(c, "/scoutro/api/v1/collections")["collections"]}
    for name in names:
        if name not in have:
            status, _, raw = call(c, "POST", "/scoutro/api/v1/collections", {"id": name, "name": name})
            assert status == 201, (name, status, raw[:300])


def create_agent(c, name, actions, collections, kind="external"):
    ensure_collections(c, collections)
    w = Wizard(c)
    w.post(1, {"name": name, "description": "portal smoke", "kind": kind})
    w.post(2, dict({"scopeForm": "1"}, **{"col_" + x: "on" for x in collections}))
    step3 = w.post(3, dict({"actionsForm": "1", "preset": "custom"}, **{"act_" + a: "on" for a in actions}))
    w.post(4, {"limitsForm": "1", "domains": "", "maxDepth": "1", "maxPages": "20", "maxParallelCrawls": "1",
               "requestsPerMinute": "600", "maxTaskSeconds": "300"})
    result = w.post(5, {"expiresInDays": "30"})
    m = re.search(r'id="createdToken" readonly="readonly" size="70" value="([^"]+)"', result)
    assert m, "no token for " + name + ":\n" + step3[-1500:] + result[-1500:]
    return html.unescape(m.group(1))


def agent(token, path, **query):
    url = "/scoutro/api/agent/v1" + path + ("?" + urllib.parse.urlencode(query) if query else "")
    status, _, raw = call(ANON, "GET", url, headers={"Authorization": "Bearer " + token})
    return status, json.loads(raw)


def error(answer, status, code, field=None):
    assert answer[0] == status and answer[1]["error"]["code"] == code, answer
    assert field is None or answer[1]["error"]["details"]["field"] == field, answer


def posting(number, title, text):
    data = {"@context": "https://schema.org", "@type": "JobPosting", "title": title, "datePosted": "2026-12-01",
            "validThrough": "2099-01-31", "employmentType": "FULL_TIME", "description": text,
            "hiringOrganization": {"@type": "Organization", "name": "Muster Software AG", "sameAs": f"https://{HOST_JOBS}/"},
            "jobLocation": {"@type": "Place", "address": {"@type": "PostalAddress", "addressLocality": "Musterstadt", "postalCode": "12345", "addressCountry": "DE"}}}
    return (f"https://{HOST_JOBS}/jobs/{number}", JOBS, f"""<html><head><title>{title}</title>
<script type="application/ld+json">{json.dumps(data, ensure_ascii=False)}</script></head><body><h1>{title}</h1><p>{text}</p></body></html>""")


COMPANY = {"@context": "https://schema.org", "@type": "Organization", "name": "Muster Sanierung GmbH", "url": f"https://{HOST_BUILD}/",
           "telephone": "030 1234567", "address": {"@type": "PostalAddress", "streetAddress": "Musterweg 1", "postalCode": "12345",
                                                   "addressLocality": "Musterstadt", "addressCountry": "DE"},
           "makesOffer": {"@type": "Offer", "itemOffered": {"@type": "Service", "name": "Schimmelsanierung"}}}
LONG = "Wir beseitigen Schimmel im Keller und in Wohnräumen. " * 60
PAGES = [posting(1, "Java Entwickler (m/w/d)", "Entwicklung mit Java und Spring."),
         posting(2, "Senior Java Architekt (m/w/d)", "Architektur großer Java Anwendungen."),
         posting(3, "Buchhalter (m/w/d)", "Verantwortung für die Finanzbuchhaltung."),
         (f"https://{HOST_BUILD}/impressum", BUILD, f"""<html><head><title>Schimmelsanierung in Musterstadt - Muster Sanierung GmbH</title>
<script type="application/ld+json">{json.dumps(COMPANY, ensure_ascii=False)}</script></head><body><h1>Schimmelsanierung</h1>
<p>Muster Sanierung GmbH, Musterweg 1, 12345 Musterstadt.</p><p>{LONG}</p></body></html>""")]

JOBS_CONTACT = "<html><head><title>Kontakt</title></head><body><p>So erreichen Sie uns.</p></body></html>"


def tool(token, name, arguments):
    lines = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
             {"jsonrpc": "2.0", "method": "notifications/initialized"},
             {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": name, "arguments": arguments}}]
    p = subprocess.run([sys.executable, str(REPO / "tools/scoutro/scoutro-mcp")], input="".join(json.dumps(x) + "\n" for x in lines),
                       env=dict(os.environ, SCOUTRO_URL=BASE, SCOUTRO_TOKEN=token), text=True, capture_output=True, timeout=60)
    return json.loads(p.stdout.splitlines()[-1])


def ctl(token, *arguments):
    p = subprocess.run([sys.executable, str(REPO / "tools/scoutro/scoutroctl"), *arguments],
                       env=dict(os.environ, SCOUTRO_URL=BASE, SCOUTRO_TOKEN=token), text=True, capture_output=True, timeout=60)
    assert p.returncode == 0, (arguments, p.stdout, p.stderr)
    return p.stdout


with tempfile.TemporaryDirectory(prefix="scoutro-portal-") as temporary:
    root = Path(temporary)
    config = root / "DATA/SETTINGS/yacy.conf"
    config.parent.mkdir(parents=True)
    (root / "DATA/DICTIONARIES/harvesting").mkdir(parents=True, exist_ok=True)
    for friends in ("export_roar_ROAR_ListFriends.xml", "ListFriends.xml"):
        (root / "DATA/DICTIONARIES/harvesting" / friends).write_text('<?xml version="1.0" encoding="UTF-8"?>\n<BaseURLs/>\n')
    config.write_text("\n".join([
        f"port={PORT}", "adminAccountForLocalhost=false", "adminAccountAllPages=false",
        "adminAccountUserName=admin", "adminAccountBase64MD5=MD5:8cffbc0d66567a0987a4aba1ec46d63c",
        "network.unit.definition=defaults/yacy.network.webportal.unit", "browserPopUpTrigger=false",
        "autocrawl=false", "server.https=false", "locale.language=browser", "upnp.enabled=false", "donation.iframesource=",
        "resource.disk.free.min.steadystate=1", "resource.disk.free.min.undershot=1",
        "resource.disk.used.max.steadystate=1000000000000", "resource.disk.used.max.overshot=1000000000000",
        "scoutro.kg.enabled=true", f"scoutro.kg.collections={JOBS},{BUILD}", "scoutro.kg.jsonld.enabled=true",
        f"scoutro.kg.jobs.collections={JOBS}"]) + "\n")
    (root / "DATA/LOCALE/htroot/de").mkdir(parents=True)
    process = None
    with (root / "peer.log").open("w") as log:
        try:
            process = subprocess.Popen([JAVA, "-Xmx768m", "-Djava.awt.headless=true", "-cp", CLASSPATH,
                                        "net.yacy.yacy", "-startup", str(root)], cwd=REPO, stdout=log, stderr=log)
            c = admin()
            deadline = time.monotonic() + 90
            while True:
                if process.poll() is not None:
                    raise RuntimeError((root / "peer.log").read_text()[-5000:])
                try:
                    get(c, "/scoutro/api/v1/kg/status")
                    break
                except (OSError, urllib.error.URLError, AssertionError):
                    if time.monotonic() > deadline:
                        raise
                    time.sleep(0.5)
            wait(c, "the start backfill", lambda s: s.get("sync", {}).get("reconcile", {}).get("last") is not None)
            for url, collection, text in PAGES:
                push(c, url, text, collection)
            wait(c, "the published pages", lambda s: s["sync"]["processed"]["published"] >= len(PAGES))
            # a push commits before its own page is stored: one more push makes the pages before it visible in the index
            push(c, f"https://{HOST_JOBS}/kontakt", JOBS_CONTACT, JOBS)
            deadline = time.monotonic() + 60
            while not all(get(c, "/scoutro/api/v1/index/lookup?" + urllib.parse.urlencode({"url": p[0]}))["indexed"] for p in PAGES):
                assert time.monotonic() < deadline, "the pages are not in the index"
                time.sleep(0.5)
            portal = create_agent(c, "portal jobs", ["jobs.search", "providers.search", "index.document"], (JOBS,))
            build = create_agent(c, "portal build", ["providers.search", "index.document", "kg.read", "kg.export"], (BUILD,))
            both = create_agent(c, "two collections", ["jobs.search", "index.lookup"], (JOBS, BUILD))

            # ---- jobs.search: the only collection of the agent, paged
            status, first = agent(portal, "/search/jobs", q="Java", limit=1)
            assert status == 200 and first["schema"] == "scoutro.jobs.search.v1", first
            assert first["found"] == 2 and first["complete"] and first["gaps"] == [] and first["next_offset"] == 1, first
            status, second = agent(portal, "/search/jobs", q="Java", limit=1, offset=1)
            assert status == 200 and second["next_offset"] is None, second
            items = first["items"] + second["items"]
            assert {i["title"] for i in items} == {"Java Entwickler (m/w/d)", "Senior Java Architekt (m/w/d)"}, items
            assert all(i["employer"] == "Muster Software AG" and i["place"] == "Musterstadt" and i["collection"] == JOBS for i in items), items
            assert all(i["matches"][0]["shown_by"] == "title" for i in items), items
            status, everyone = agent(portal, "/search/jobs", employer="Muster Software")
            assert status == 200 and everyone["found"] == 3, everyone
            print("ok   jobs.search: matches, pages, employer")
            error(agent(portal, "/search/jobs", q="Java", collection=BUILD), 403, "collection_not_in_scope")
            error(agent(both, "/search/jobs", q="Java"), 400, "invalid_request", "collection")
            error(agent(both, "/search/jobs", q="Java", collection=BUILD), 409, "jobs_display_off")
            error(agent(build, "/search/jobs", q="Java"), 403, "action_not_granted")
            error(agent(portal, "/search/jobs", q="Java", place="Musterstadt"), 400, "invalid_request", "place")
            print("ok   jobs.search: collection, grant, display switch, parameters")

            # ---- providers.search
            status, found = agent(build, "/search/providers", q="Schimmelsanierung", place="Musterstadt")
            assert status == 200 and found["found"] == 1 and found["complete"], found
            provider = found["items"][0]
            assert provider["host"] == HOST_BUILD.removeprefix("www.") and provider["place"]["relation"] == "location", found
            status, none = agent(portal, "/search/providers", q="Schimmelsanierung")
            assert status == 200 and none["found"] == 0 and "muster-sanierung" not in json.dumps(none), none
            print("ok   providers.search: service, place, other collection")

            # ---- index.document, index.lookup, kg/sources?url=
            url = PAGES[3][0]
            text, offset, document = "", 0, None
            while offset is not None:
                status, part = agent(build, "/index/document", url=url, offset=offset, maxChars=1000)
                assert status == 200 and part["indexed"], part
                document = part["document"]
                text, offset = text + document["text"], document["nextOffset"]
            assert len(text) == document["textLength"] > 2000 and hashlib.sha256(text.encode()).hexdigest() == document["contentHash"], document
            status, hidden = agent(portal, "/index/document", url=url)
            assert status == 200 and hidden == {"url": url, "indexed": False, "document": None}, hidden
            status, looked = agent(both, "/index/lookup", url=url)
            assert status == 200 and looked["document"]["id"] == document["id"] and looked["document"]["loadDate"], looked
            status, source = agent(build, "/kg/sources", url=url)
            assert status == 200 and source["source"]["doc_id"] == document["id"] and source["total"] > 0, source
            error(agent(build, "/kg/sources", url=PAGES[0][0]), 404, "not_found")
            print("ok   index.document, index.lookup, kg/sources?url=: text in parts, hash, ids, other collection")

            # ---- kg/business
            status, page = agent(build, "/kg/business", type="organization")
            assert status == 200 and page["schema"] == "scoutro.kg.business_export.v1" and page["complete"], page
            company = next(i for i in page["items"] if i["name"] == "Muster Sanierung GmbH")
            assert company["contacts"]["phone"][0]["evidence"][0]["url"] == url and company["main_source"]["doc_id"] == document["id"], company
            assert "Schimmelsanierung" in [s["name"] for s in company["services"]], company
            assert HOST_JOBS not in json.dumps(page) and "Muster Software" not in json.dumps(page), page
            error(agent(portal, "/kg/business", type="job"), 403, "action_not_granted")
            jobs = get(c, "/scoutro/api/v1/kg/business?type=job&limit=2")
            assert len(jobs["items"]) == 2 and not jobs["complete"] and jobs["items"][0]["employer"]["entity"]["name"] == "Muster Software AG", jobs
            assert jobs["items"][0]["locations"][0]["locality"] == "Musterstadt" and jobs["items"][0]["locations"][0]["postal_code"] == "12345", jobs
            rest = get(c, "/scoutro/api/v1/kg/business?type=job&limit=2&cursor=" + jobs["next"])
            assert len(rest["items"]) == 1 and rest["complete"], rest
            print("ok   kg/business: records, pages, grant, other collection")

            # ---- administrator path: the same searches, the collection always named, never without the login
            assert get(c, f"/scoutro/api/v1/search/jobs?q=Java&collection={JOBS}")["found"] == 2
            assert get(c, f"/scoutro/api/v1/search/providers?q=Schimmelsanierung&collection={BUILD}")["found"] == 1
            assert get(c, "/scoutro/api/v1/index/document?" + urllib.parse.urlencode({"url": url}))["indexed"]
            assert call(c, "GET", "/scoutro/api/v1/search/jobs?q=Java")[0] == 400
            for path in (f"/search/jobs?q=Java&collection={JOBS}", "/kg/business?type=job", "/index/document?url=" + urllib.parse.quote(url)):
                assert call(ANON, "GET", "/scoutro/api/v1" + path)[0] == 401, path
            print("ok   administrator path")

            # ---- scoutroctl and the MCP adapter with the agents' tokens
            assert json.loads(ctl(portal, "jobs", "Java"))["found"] == 2
            assert json.loads(ctl(build, "providers", "Schimmelsanierung", "--place", "Musterstadt"))["found"] == 1
            assert json.loads(ctl(build, "index", "document", url, "--max-chars", "200"))["document"]["id"] == document["id"]
            assert json.loads(ctl(build, "kg", "source", "--url", url))["source"]["doc_id"] == document["id"]
            lines = [json.loads(x) for x in ctl(build, "kg", "business-export", "--type", "organization", "--limit", "1", "--all").splitlines()]
            assert lines[-1]["record"] == "end" and company["id"] in [x.get("id") for x in lines], lines
            answer = tool(portal, "scoutro_jobs_search", {"q": "Java", "collection": JOBS})
            assert "Senior Java Architekt" in json.dumps(answer) and not answer["result"].get("isError"), answer
            print("ok   scoutroctl, MCP adapter")
            print("ALL PORTAL CHECKS PASSED")
        except BaseException:
            log.flush()
            print((root / "peer.log").read_text()[-3000:], file=sys.stderr)
            raise
        finally:
            if process is not None:
                process.terminate()
                try:
                    process.wait(30)
                except subprocess.TimeoutExpired:
                    process.kill()
