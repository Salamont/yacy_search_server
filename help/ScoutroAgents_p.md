---
page: htroot/ScoutroAgents_p.html
help: help/ScoutroAgents_p.md
title: Agents & Access
package: configuration-administration
access: admin
kind: admin-page
backend_java: source/net/yacy/htroot/ScoutroAgents_p.java
---

# Agents & Access

## Purpose

This page manages the agents that may use Scoutro without the administrator account. Every agent has its own token, a fixed list of actions, a data scope of collections and limits. Agents call the agent API `/scoutro/api/agent/v1` (see `docs/API.md`, section "Agent access"); the administrator API `/scoutro/api/v1` and all administration pages stay reserved for the administrator.

New agents are created with the wizard ([New Agent](ScoutroAgentWizard_p.md)).

## What You Can Do Here

- See all agents with kind, status, computed connection state, data scope, actions, token expiry and last use.
- Open one agent and change its name, description, collections, actions and limits. Changes apply to the next request of the agent.
- Pause and resume an agent, or revoke it permanently.
- Rotate the token (optionally keeping the old token valid for 15 or 60 minutes) or revoke a single token.
- For a Scoutro research worker: see whether the worker reports, whether it confirmed a Clustro connection, and edit its Clustro settings.
- Read the activity log: every agent request with action, decision, reason code and HTTP status, plus administrative changes.

## Page Architecture

Without the `agent` parameter the page shows the list and the recent activity of all agents. With `agent=<id>` it shows one agent. All changes are POST requests with the field `op` and a transaction token.

| Control | Meaning | Values or examples |
| --- | --- | --- |
| `agent` | Agent id. | `agt_` followed by 12 characters. |
| `op` | Operation. | `update`, `pause`, `resume`, `revoke`, `rotate`, `revokeToken`, `clustro`, `abandonCrawlStart`. |
| `name`, `description` | Identity (with `op=update`). | 1–80 and at most 500 characters. |
| `col_<collection>` | Data scope (with `op=update`). | Checkbox per collection of the catalog or already granted to the agent; a new collection is created first (New collection). `extraCollections` (free text) is refused. |
| `allCollections`, `confirmAllCollections` | Complete local index (with `op=update`). | Both checkboxes are required together. |
| `act_<action>` | Granted actions (with `op=update`). | Checkbox per action, e.g. `act_search`. |
| `domains`, `maxDepth`, `maxPages`, `maxParallelCrawls`, `requestsPerMinute`, `maxTaskSeconds`, `modelAllowed` | Limits (with `op=update`). | Depth 0–3, pages 1–1000, parallel 1–5, requests 1–600 per minute, task 30–3600 seconds. |
| `confirmRevoke` | Confirmation for `op=revoke`. | Checkbox. |
| `expiresInDays`, `graceMinutes` | New token lifetime and grace period of old tokens (with `op=rotate`). | 30/90/180/365 days; 0/15/60 minutes. |
| `token` | Public token id (with `op=revokeToken`). | 16 characters. |
| `startMarker`, `confirmAbandon` | Unconfirmed crawl start to mark as not started (with `op=abandonCrawlStart`). | 32 hex characters; the checkbox is required. |
| `clustroBaseUrl`, `clustroWorkspaceId`, `clustroConnectionId`, `clustroAgentKey` | Clustro settings of a research worker (with `op=clustro`). | An empty key keeps the stored key. |

## Correct Use

- Grant the smallest set of actions and collections an agent needs. The presets in the wizard cover research (search, text evidence, lookup, index size) and research with crawls.
- Actions marked "not limited to the data scope" (`search.network`, `index.status.global`, `system.status`, `config.get`, `config.set`) are never part of a preset. Grant them only deliberately.
- A stored grant is a fixed list. Actions added to Scoutro later are never granted automatically.
- The connection state is computed: `connected` means that a usable token fetched `/capabilities` (or, over MCP, the tool list) of the current grant within the last 24 hours. After any change of the grant the state is `stale` until the agent fetches its capabilities again. `never_connected`, `paused`, `revoked`, `expired` and `no_token` are shown as such.
- "Unconfirmed crawl starts" lists starts that were recorded before YaCy was asked but whose crawl profile cannot be found (a crash or storage fault between the start and storing the crawl id, followed by the end and removal of the crawl). Scoutro never repeats them. Check the Crawler monitor and the index; "Mark as not started" frees the agent's Idempotency-Key for a new start. Details: `docs/API.md`, "Crawl starts and crashes".
- For a research worker, "Clustro reachable" is only shown when the worker itself reported a successful Clustro call within the last five minutes. A stored Clustro URL is not a proof of a connection.

## Access And Safety

Administrator access is required (`_p` page). Every POST needs a transaction token.

- Tokens are shown exactly once, in the answer to the POST that created them. These answers are sent with `Cache-Control: no-store`, `Pragma: no-cache` and `Referrer-Policy: no-referrer`. Scoutro stores only a public token id and `HMAC-SHA256(pepper, secret)`.
- Storage: `DATA/SETTINGS/scoutro-agents.json` (agents, token hashes, crawl ownership, connection state), `DATA/SETTINGS/scoutro-agent-pepper` (keep it with the backup; without it all tokens become invalid) and `DATA/SETTINGS/scoutro-agent-audit.jsonl` (activity, newest 20 000 entries). All files are owner-only (0600). Nothing is stored in `yacy.conf`.
- A research worker's own Scoutro token and its Clustro agent key are kept in `DATA/SETTINGS/agent-runtime/<agent>.secret` (directory 0700, file 0600) because a stored hash cannot authenticate the worker's outgoing calls. Revoking the agent deletes this file.
- Revocation is final: a revoked agent cannot be resumed or edited, and all its tokens stop working immediately.

## Automation And API

Page backend: `source/net/yacy/htroot/ScoutroAgents_p.java` (logic in `source/net/yacy/scoutro/api/AgentAdmin.java`, storage in `source/net/yacy/scoutro/agents/`).

| Endpoint | Method | Access | Backend |
| --- | --- | --- | --- |
| `/ScoutroAgents_p.html` | `GET` | admin | list or one agent (`agent=<id>`) |
| `/ScoutroAgents_p.html` | `POST` | admin + transaction token | operations (`op=...`) |

Agents themselves never use this page. They authenticate on `/scoutro/api/agent/v1/*` with `Authorization: Bearer sca_...` and discover their rights with `GET /scoutro/api/agent/v1/capabilities`. The UI route of this page is `config.agents` (`/scoutro/api/v1/ui/routes/config.agents`).

MCP clients connect with the same token to `POST /scoutro/api/agent/v1/mcp` (Streamable HTTP, header `Authorization: Bearer sca_...`). Their tools are the read actions granted here; actions that change something are never tools. Each tool call appears in the activity log under its action, other MCP messages under `agent.capabilities` (failed ones with the JSON-RPC code, e.g. `mcp-32602`). Listing the tools sets the connection state to `connected`. Side effects: none beyond log, last use and connection state. Set-up and protocol: `docs/SCOUTRO_AGENT_MCP.md`.

## Chat grant

`chat.use` ("Chat with sessions") lets an external agent, for example a portal, ask questions in own chat sessions over
`/scoutro/api/agent/v1/chat/sessions`, each limited to one of its collections. It uses the chat model of this instance and is in no
preset. Facts of the knowledge graph are used only with `kg.read`. Sessions unused for 30 days are deleted; revoking the agent
deletes all of them. Details: `docs/SCOUTRO_CHAT_SESSIONS.md`.

## Knowledge graph grants

`kg.read` (entities, facts, relations, evidence, sources) and `kg.export`
(export pages, change feed and the export by type) are separate grants, absent from every preset;
`kg.export` is offered for external agents only. Both answer only from the
documents of the agent's collections: an agent of one collection never sees
names, values, counts or evidence of another, and asking for a collection
outside its scope is refused (403). Status, controls and the file download of
the knowledge graph stay administrator functions.

## Grants for a marketplace portal

`jobs.search` (job postings by subject or employer), `providers.search` (providers of a service, optionally for a place) and `index.document` (one indexed page by its URL) let a portal ask Scoutro directly, without a model. They are absent from every preset; tick them one by one. A search always runs in exactly one collection. Give each portal an external agent of its own with only its own collection, so that its token reads nothing else. A portal that imports entities of the knowledge graph also needs `kg.read` and `kg.export`. Parameters and answers: [Job and provider search](../docs/API.md#job-and-provider-search).

## New optional read grants

`host.resolve` and `collections.list` are collection-scoped. `discovery.status` is a global admin-risk read grant for external agents. All are absent from presets; existing agents receive no new rights automatically. Crawl start always requires a granted explicit Collection.

## Granted collections

The collections of an agent are ticked in a list of existing collections (the collection catalog, as on the crawl page; internal `robot_*` collections are not offered); no name is typed. **New collection** creates one with display name, ID and optional description and adds it to the list, ticked. The server accepts only listed collections and those the agent already holds, so a collection the index no longer has is kept until it is unticked.

Contract, endpoints, permissions, errors, persistence and CLI: [Scoutro crawl flow](../docs/SCOUTRO_CRAWL_FLOW.md).

Scoutro responsive layout: existing navigation and controls are reused at 360/390/412/768 pixels and desktop. Tables display the original rows as labelled cards on narrow screens; control names, values, events and save paths are unchanged.
