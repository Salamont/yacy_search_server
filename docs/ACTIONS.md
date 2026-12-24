# Scoutro actions

Scoutro offers a small, stable set of **actions** so that agents (for example
OpenCode on Olares) and scripts can operate Scoutro without browser
automation. Every action is one call of the Scoutro API (`docs/API.md`), one
`scoutroctl` command and, for read actions, one MCP tool.

The machine-readable catalog is served at `/scoutro/api/actions.json` (public);
the full OpenAPI 3.1 description is at `/scoutro/api/openapi.json`. Both are
generated from one set of definitions by
`tools/scoutro/generate_api_description.py`.

## Analysis: YaCy mechanisms behind each action

Checked against the YaCy 1.942 sources (commit `b50b76b`) and a running
instance.

| Scoutro action | Existing YaCy mechanism | YaCy endpoint used internally | YaCy auth | Transaction token | YaCy answer format | Effort | Risk |
|---|---|---|---|---|---|---|---|
| `search` | Search servlet `yacysearch` | `GET yacysearch.json` (query, maximumRecords, startRecord, resource, lr) | public (if `publicSearchpage=true`); called as admin | no | JSON (OpenSearch-like, HTML in snippets) | low | low: long-standing public API |
| `crawl.start` | `Crawler_p` (the servlet behind all crawl start pages; records an Automation entry) | `POST Crawler_p.json` (crawlingstart, crawlingURL, crawlingDepth, range, crawlingDomMaxPages, …) | admin | **no** (Crawler_p does not check tokens) | JSON `{success, comment}`; new crawl found by diffing the profile list | medium | medium: many historic form parameters, translated in one place |
| `crawl.list` | `CrawlProfileEditor_p` (active + terminated profiles) and `api/status_p` (per-crawl counters) | `GET CrawlProfileEditor_p.xml`, `GET api/status_p.xml` | admin | no | XML | low | low |
| `crawl.status` | same as `crawl.list`, filtered by profile handle | same | admin | no | XML | low | low |
| `crawl.stop` | `Crawler_p` `terminate` (same as the stop button) | `POST Crawler_p.json` (terminate, handle) | admin | no | JSON | low | low: YaCy removes the profile, so the crawl disappears afterwards |
| `crawl.pause` / `crawl.resume` | only for the **whole** local crawler queue (`Crawler_p` pause/continue=localcrawler), not per crawl | – | – | – | – | – | not offered in v1 (not per crawl) |
| `index.status` | `api/status_p` (dbsize, queues, postprocessing) | `GET api/status_p.xml` | admin | no | XML | low | low |
| `index.lookup` | embedded Solr (`/solr/select`) | `GET solr/select?q=sku:"…"` / `host_s:"…"` | admin (public if `publicSearchpage`) | no | JSON (Solr) | low | low: stable Solr fields `sku`, `host_s` |
| `index.evidence` | embedded Solr (`/solr/select`) | `GET solr/select?q=host_s:"…" OR host_s:"www.…"&fq=httpstatus_i:200 [AND collection_sxt:"…"]&fl=sku,title,text_t` | admin | no | JSON (Solr) | low | low: stable Solr fields `sku`, `title`, `text_t`, `host_s`, `httpstatus_i`, `collection_sxt` |
| `index.document` | embedded Solr (`/solr/select`) | `GET solr/select?q=sku:"…"` with `text_t` and the collection filter | admin | no | JSON (Solr) | low | low: stable Solr fields, as `index.evidence` |
| `jobs.search`, `providers.search` | in-process: the knowledge graph (read leases) and the local index, as the chat's tools | none | admin | no | – | medium: reads the whole stock of a collection, one search at a time | low: Scoutro's own code |
| `system.status` | `api/status_p`, `api/version` | `GET api/status_p.xml`, `GET api/version.xml` | admin / public | no | XML | low | low |
| `health` | `api/version` | `GET api/version.xml` | public | no | XML | low | low |
| `config.get` / `config.set` | YaCy configuration (`Switchboard.getConfig` / `setConfig`, as used by `ConfigPortal_p`) | in-process, **allowlist only** | admin | not needed (JSON API has its own CSRF protection) | – | low | low: two harmless settings |
| `ui.routes` / `ui.route` | static page map of the web interface | none | public | no | – | low | low |

How Scoutro reaches these endpoints: over the loopback interface with the
administrator user and the stored password hash as HTTP Basic credentials.
YaCy accepts this only from localhost. It is exactly the mechanism of
`bin/apicall.sh` and of YaCy's own scheduled API calls
(`WorkTables.execAPICalls`). No crawler, index or search logic is
re-implemented.

Other findings:

- YaCy already contains a small MCP server (`MCPSearchServlet` at `/tools`,
  JSON-RPC, public, search only). Scoutro does not change it. A Scoutro MCP
  server will build on the Scoutro API instead (see below).
- `Crawler_p` removes the start URL from the index when a crawl starts, so
  that it is loaded again. It also drops queued URLs of the same host from
  other crawls. This is upstream behaviour and the same as in the web
  interface. The API never sets `deleteold`, so other documents of the site
  are kept.
- YaCy enforces transaction tokens (CSRF protection) for configuration pages
  such as `ConfigBasic`, `ConfigPortal_p`, `ConfigAccounts_p` and
  `IndexDeletion_p`, but not for `Crawler_p`.

## Action catalog (v1)

| Action | HTTP | Mutating | Auth | `scoutroctl` | MCP tool |
|---|---|---|---|---|---|
| `health` | `GET /scoutro/api/v1/health` | no | public | `health` | `scoutro_health` |
| `system.status` | `GET /scoutro/api/v1/system` | no | admin | `system` | `scoutro_system_status` |
| `search` | `GET /scoutro/api/v1/search?q=…` | no | admin | `search QUERY` | `scoutro_search` |
| `index.status` | `GET /scoutro/api/v1/index` | no | admin | `index status` | `scoutro_index_status` |
| `index.lookup` | `GET /scoutro/api/v1/index/lookup?url=…\|host=…` | no | admin | `index lookup --url/--host` | `scoutro_index_lookup` |
| `index.evidence` | `GET /scoutro/api/v1/index/evidence?domain=…` | no | admin | `index evidence DOMAIN` | `scoutro_index_evidence` |
| `index.document` | `GET /scoutro/api/v1/index/document?url=…` | no | admin | `index document URL` | `scoutro_index_document` |
| `jobs.search` | `GET /scoutro/api/v1/search/jobs?q=…&collection=…` | no | admin | `jobs [SUBJECT] [--employer NAME] --collection NAME` | `scoutro_jobs_search` |
| `providers.search` | `GET /scoutro/api/v1/search/providers?q=…&place=…&collection=…` | no | admin | `providers SERVICE [--place PLACE] --collection NAME` | `scoutro_providers_search` |
| `crawl.list` | `GET /scoutro/api/v1/crawls` | no | admin | `crawl list` | `scoutro_crawl_list` |
| `crawl.start` | `POST /scoutro/api/v1/crawls` | **yes** | admin | `crawl start URL` | `scoutro_crawl_start` |
| `crawl.status` | `GET /scoutro/api/v1/crawls/{id}` | no | admin | `crawl status ID` | `scoutro_crawl_status` |
| `crawl.stop` | `POST /scoutro/api/v1/crawls/{id}/stop` | **yes** | admin | `crawl stop ID` | `scoutro_crawl_stop` |
| `collections.list` | `GET /scoutro/api/v1/collections` | no | admin | `collections` | `scoutro_collections_list` |
| `collections.create` | `POST /scoutro/api/v1/collections` | **yes** | admin | `collections create NAME [--id ID] [--description TEXT]` | `scoutro_collections_create` |
| `collections.reassign` | `POST /scoutro/api/v1/collections/reassign` | **yes** | admin | `collections reassign DOMAIN [--add NAME] [--remove NAME] [--confirm TOKEN]` | `scoutro_collections_reassign` |
| `collections.remove` | `DELETE /scoutro/api/v1/collections/{id}` | **yes** | admin | browser: Dashboard > Scoutro Collections "−" | – |
| `collections.hide` | `POST /scoutro/api/v1/collections/{id}/hide` | **yes** | admin | browser: Dashboard > Scoutro Collections "−" | – |
| `collections.show` | `POST /scoutro/api/v1/collections/{id}/show` | **yes** | admin | browser: Dashboard > Hidden collections > Show again | – |
| `collections.delete-pages` | `POST /scoutro/api/v1/collections/{id}/delete-pages` | **yes** | admin | browser: Dashboard > Scoutro Collections "−" > Also delete its pages | – |
| `config.get` | `GET /scoutro/api/v1/config` | no | admin | `config get` | `scoutro_config_get` |
| `config.set` | `PATCH /scoutro/api/v1/config` | **yes** | admin | `config set KEY VALUE` | `scoutro_config_set` |
| `ui.routes` | `GET /scoutro/api/v1/ui/routes` | no | public | `ui routes` | `scoutro_ui_routes` |
| `ui.route` | `GET /scoutro/api/v1/ui/routes/{name}` | no | public | `ui route NAME` | `scoutro_ui_route` |

Each entry in `actions.json` contains `name`, `description`, `mutating`,
`auth`, `http` (method, path, success status), `parameters` (JSON Schema per
parameter with `in`, `required`, `default`, `enum`, limits), `returns` (schema
name, defined under `schemas`), `errors` (possible HTTP status codes), `cli`,
`mcpTool` and `agent` (whether the action can be granted to an agent, its
risk, scope flag, presets and the agent path).

## Agent grants (`/scoutro/api/agent/v1`)

Agents created in Administration → Agents & Access call the agent path with
their own token (see `docs/API.md`, "Agent access"). `actions.json` lists the
grants under `agentAccess.grants`; `GET /scoutro/api/agent/v1/capabilities`
returns those of the calling agent. The list mirrors
`source/net/yacy/scoutro/agents/AgentActionRegistry.java`
(`AgentCatalogTest` checks both).

| Grant | Agent path | Risk | Limited to the data scope | Preset | `scoutroctl` with `SCOUTRO_TOKEN` |
|---|---|---|---|---|---|
| `search` | `GET /agent/v1/search` | read | yes | research, research_crawl | `search QUERY [--collection C]` |
| `chat.use` | `/agent/v1/chat/sessions*` (`docs/SCOUTRO_CHAT_SESSIONS.md`) | write | yes (one collection per session, own sessions only) | – | no command: HTTP, see `cli` of `chat.sessions.*` in `actions.json` |
| `index.evidence` | `GET /agent/v1/index/evidence` | read | yes | research, research_crawl | `index evidence DOMAIN` |
| `index.document` | `GET /agent/v1/index/document` | read | yes | – | `index document URL` |
| `jobs.search` | `GET /agent/v1/search/jobs` | read | yes, exactly one collection per call | – | `jobs [SUBJECT] [--employer NAME] [--collection C]` |
| `providers.search` | `GET /agent/v1/search/providers` | read | yes, exactly one collection per call | – | `providers SERVICE [--place PLACE] [--collection C]` |
| `index.lookup` | `GET /agent/v1/index/lookup` | read | yes | research, research_crawl | `index lookup --url/--host` |
| `index.status` | `GET /agent/v1/index` | read | yes (per collection) | research, research_crawl | `index status` |
| `crawl.start` | `POST /agent/v1/crawls` | write | yes (+ domains, limits) | research_crawl | `crawl start URL --collection C [--idempotency-key K]` |
| `crawl.list` / `crawl.status` | `GET /agent/v1/crawls[/{id}]` | read | own crawls only | research_crawl | `crawl list`, `crawl status ID` |
| `crawl.stop` | `POST /agent/v1/crawls/{id}/stop` | write | own crawls only | research_crawl | `crawl stop ID` |
| `search.network` | `GET /agent/v1/search?source=network` | admin | **no** | – | `search QUERY --network` |
| `index.status.global` | `GET /agent/v1/index?global=true` | admin | **no** | – | `index status --global` |
| `system.status` | `GET /agent/v1/system` | admin | **no** | – | `system` |
| `config.get` / `config.set` | `GET`/`PATCH /agent/v1/config` | admin | **no** | – | `config get`, `config set KEY VALUE` |
| `kg.read` | `GET /agent/v1/kg/{entities,statements,hosts,sources}/…`, `…/kg/entities/{id}/business`, `…/neighborhood`, `GET /agent/v1/kg/{compare,derived,facets,services}`, `GET /agent/v1/kg/services/providers`, `GET /agent/v1/kg/services/network` | read | yes (evidence of the granted collections only) | – | `kg entities [--industry C] [--category C] [--audience A]`, `kg entity ID`, `kg statements ID`, `kg statement ID`, `kg evidence ID`, `kg host HOST`, `kg source DOC_ID`, `kg business ID`, `kg neighborhood ID [--prices]`, `kg compare CATEGORY`, `kg derived`, `kg facets`, `kg services [--q TEXT]`, `kg service-providers NAME`, `kg service-network NAME` |
| `kg.export` | `GET /agent/v1/kg/export`, `GET /agent/v1/kg/changes`, `GET /agent/v1/kg/business` | read | yes (evidence of the granted collections only) | – | `kg export [--all] [--evidence]`, `kg changes [--cursor C] [--expand]`, `kg business-export --type T [--all]` |

Always available with a valid token: `agent.capabilities`
(`scoutroctl capabilities`) and `agent.heartbeat`. Research workers can only
be granted the scoped grants.

**Knowledge graph** (`docs/SCOUTRO_KNOWLEDGE_GRAPH.md`, 8.2, 8.3 and 21):
`kg.read` and `kg.export` are separate grants, never part of a preset, and
must be granted one by one. `kg.export` is for external integrations only, not
for research workers. The server sets the viewer: the requested `collection`
(403 `collection_not_in_scope` outside the scope) or the agent's whole scope.
Names, values, counts, quality and the evidence of every answer come only from
documents of those collections; an object without evidence there is 404 like
an unknown one. Evidence names the extractor (`llm/1`) but not the configured
model, and the agent answers carry no graph-wide backlog (`lag`). The
administrator routes `kg/status`, `kg/control` (including backup, restore,
deleting a backup and the identity rebuild), `kg/backups`, the collection
settings `kg/collections` (package 6.2, with the LLM enrichment per collection
since 6.3) and the download `kg/export/download` do not exist on the agent
path (404). The MCP adapter
offers the read tools with `kg.read` and `scoutro_kg_export` /
`scoutro_kg_changes` / `scoutro_kg_business` with `kg.export`.

**A marketplace portal** gets one agent of its own (external) with exactly one
collection and the grants `jobs.search`, `providers.search` and
`index.document`; add `kg.read` and `kg.export` for a portal that imports the
graph's entities. No existing agent and no preset gains any of them.

## Not offered in v1 (on purpose)

Deleting the index or DATA, factory reset, account changes, arbitrary
configuration, shutdown/restart, file changes in the container, and per-crawl
pause/resume. `config.set` only accepts the allowlist
(`search.greeting`, `search.itemsPerPage`).

## Example tasks for an agent

| Task | Action(s) |
|---|---|
| "Start a crawl of https://example.com with depth 2." | `crawl.start {"url": "https://example.com", "depth": 2}` |
| "How many pages have been indexed?" | `index.status` → `documents` (per site: `index.lookup?host=example.com`) |
| "Stop the crawl of example.com." | `crawl.list` → pick the running crawl with `name` = `example.com` → `crawl.stop {id}` |
| "Search Scoutro for SAP Analytics." | `search?q=SAP Analytics` |
| "Which crawls are running right now?" | `crawl.list` → `state` = `running` |
| "Which URL is the Accounts page?" | `ui.route config.accounts` → `path` |

## MCP

Every read-only `GET` action that an agent may be granted is an MCP tool
(`mcpTool`), over HTTP at `POST /scoutro/api/agent/v1/mcp` and through the stdio
adapter `tools/scoutro/scoutro-mcp`. Text and input schema come from
`agent.tool` (`parameters` of the action where it names none), the result is the
JSON answer, errors are the `error` objects. Both use the agent path with an
agent token, so the same authorization and data scope apply as for every other
agent. The names of mutating and administrator actions are mappings only.
Set-up, protocol and limits: [MCP for agents](SCOUTRO_AGENT_MCP.md).

## Discovery administration

The action catalog now describes `discovery.catalog`, `discovery.status`, `discovery.export`, `discovery.jobs.list/create/get/update/delete/run`, `discovery.enable/disable/pause/resume`. All require administrator Digest authentication and are **not grantable to agents**. Job paths/commands/secrets/collection overrides/force are rejected. See [Discovery help](../help/ScoutroDiscovery_p.md) for revisions, dynamic source regions, persisted backlog and unknown-start recovery. No CLI/MCP wrapper is advertised for these new actions in V1.
