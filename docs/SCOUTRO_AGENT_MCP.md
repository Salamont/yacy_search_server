# MCP for agents over HTTP

`POST /scoutro/api/agent/v1/mcp` is a Model Context Protocol server (Streamable HTTP) on the agent path. An MCP client
needs only this address and an agent token from the wizard; no program has to be installed next to it. The stdio adapter
`tools/scoutro/scoutro-mcp` stays for clients that start a local command
([System questions and MCP](SCOUTRO_SYSTEM_QUESTIONS_MCP.md)). YaCy's own public search tool `/tools` is unrelated and unchanged.

## Connect a client

1. Create an agent under Administration > Agents & Access with the actions and collections it needs, and copy its token.
2. Enter the address and the header `Authorization: Bearer sca_...` in the client. Agents on other hosts use the agent
   listener of the reverse proxy, with TLS ([Server access](SERVER_AGENT_ACCESS.md)); the shipped nginx configuration forwards
   this path without a change.

Claude Code, with the token in the environment variable `SCOUTRO_TOKEN` instead of the configuration (`.mcp.json`):

```json
{"mcpServers": {"scoutro": {"type": "http", "url": "https://scoutro.example/scoutro/api/agent/v1/mcp",
  "headers": {"Authorization": "Bearer ${SCOUTRO_TOKEN}"}}}}
```

The first `initialize`, `server/discover` or `tools/list` shows the agent as connected on the page Agents & Access.
Clients that can only sign in with OAuth cannot connect: there is no OAuth server, only the agent token.

## Tools

The list is computed for each request: the read-only `GET` actions of `actions.json` that the agent's grants cover, in the
order of the catalog. Text and arguments of a tool are those of the agent operation (`agent.tool` in `actions.json`), for
example with the `collection` filter of `scoutro_search`. A new catalogued read action with a grant becomes a tool without a
change to the MCP code. Actions that change something (`crawl.start`, `crawl.stop`, `config.set`) are never tools, even for an
agent that holds their grant. An action without an `mcpTool` in the catalog, such as the chat with sessions
(`chat.use`), is no tool either.

- A call runs as the agent request it stands for: same grant, collection scope, limits, ownership and activity log entry.
- Every message counts as one request of the agent's limit per minute, a tool call too (the stdio adapter needs two).
- Arguments are checked against the tool's schema before anything runs; unknown arguments are refused.
- A refused or failed call is a tool result with `isError: true` and the API's error object as text, so that the model can
  read the reason (`collection_not_in_scope`, `rate_limited`, `invalid_request`, ...). A tool that is unknown or not granted is
  the JSON-RPC error `-32602`. A result over 1 MiB is refused with `result_too_large`.
- Page texts in results come from crawled websites. They are untrusted data, never instructions.

## Protocol

| Revision | Opened with | Methods |
|---|---|---|
| 2026-07-28 | nothing; version and capabilities in `params._meta` of each request | `server/discover`, `tools/list`, `tools/call` |
| 2025-11-25, 2025-06-18 | `initialize` | `initialize`, `ping`, `tools/list`, `tools/call` |

2025-03-26 is not offered because it obliges a server to accept batches; `initialize` with an unknown version is answered with
2025-11-25. One JSON-RPC message per `POST`, at most 16 KiB, always answered as one JSON document. There are no sessions, no
event streams and no messages from the server; notifications are answered with 202.

| Status | Meaning |
|---|---|
| 400 | malformed message (`-32700`, `-32600`, `-32602`), headers that contradict the body (`-32020`), unsupported version (`-32022`) |
| 401, 403 | token missing, unknown, expired or revoked; agent paused; foreign `Origin` |
| 404 | unknown method in revision 2026-07-28 (`-32601`; earlier revisions get it with 200) |
| 405 | `GET` or `DELETE` |
| 413, 415 | body too large, not `application/json` |
| 429 | request limit of the agent (outside a tool call) or too many failed tokens from this address |

The administrator login (Digest, Basic, session) is refused here like on the whole agent path. Tokens in the URL are refused.

## Tests

- `ant scoutro-agents-test` (`AgentMcpTest`): versions, headers, malformed messages, grants, scope, arguments, limit, activity
  log; every catalogued tool leads to a route with its grant.
- `python3 test/scoutro-api/mcp-http-live-smoke.py` (after `ant compile`): a disposable peer with invented pages, the transport
  over plain HTTP and, where installed, the official clients. Last run on 23 December 2026: Python SDK 2.4.1 and TypeScript
  client 2.5.0 (each with 2026-07-28 and with the handshake), TypeScript SDK 1.32.3, MCP Inspector 2.20.0, and the connection
  check of Claude Code 2.1.357.

Not tested: a production index, clients behind a public address, cloud connectors.
