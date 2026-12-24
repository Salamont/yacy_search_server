# Chat sessions

A chat can be kept on the server as a session: created, continued, renamed and deleted. People use sessions on the chat
page, portals and other programs over HTTP with an agent token. Questions are answered by the same answer flow as
`POST /v1/chat/completions` (search, knowledge graph, tools, citation check; `docs/SCOUTRO_RAG_QUALITY.md`), which itself
is unchanged and keeps nothing.

## Who owns a session

| Identity | Sessions | Collections | Path |
|---|---|---|---|
| Account with the permission `chat` | its own | those of the account; every one for administrators | `/scoutro/api/v1/chat/sessions` |
| Administrator without an account (built-in, HTTP Digest) | one shared list of this administrator access | every one, or the whole index | the same |
| Agent with the grant `chat.use` | its own; a rotated token keeps them | those of the agent's data scope, always exactly one per session | `/scoutro/api/agent/v1/chat/sessions` |
| Guest | none; the chat stays in the browser | released ones | `/v1/chat/completions` |

The server takes the owner from the authenticated identity. A foreign, a deleted and an unknown id all answer
`404 session_not_found`, also for administrators: they have no view of other people's chats.

The collection is chosen when the session is created and never changes. When it is withdrawn from the identity later, the
session is listed with `available: false`, answers `403 collection_not_allowed` and can only be deleted.

## For portals

An agent token identifies the portal, not its visitors: all sessions of a token belong to the portal's agent. The token stays
on the portal's server and is never given to a browser. A portal that lets several of its users chat keeps the assignment
"user → session id" itself and checks it before every call; `title` can carry its own reference, no personal data needed.

```sh
API=https://scoutro.example/scoutro/api/agent/v1; AUTH="Authorization: Bearer $SCOUTRO_TOKEN"
curl -H "$AUTH" -H 'Content-Type: application/json' -d '{"collection":"jobs-web","title":"Case 17"}' $API/chat/sessions
curl -H "$AUTH" -H 'Content-Type: application/json' -d '{"content":"Which postings ask for Java in Musterstadt?"}' $API/chat/sessions/cs_…/messages
curl -N -H "$AUTH" -H 'Content-Type: application/json' -d '{"content":"And with ML?","stream":true}' $API/chat/sessions/cs_…/messages
curl -H "$AUTH" $API/chat/sessions/cs_…
curl -H "$AUTH" -X DELETE $API/chat/sessions/cs_…
```

The grant "Chat with sessions" (`chat.use`) is chosen one by one in the wizard under "Custom"; no preset and no existing
agent has it. Facts of the knowledge graph reach the answers of an agent only when it also has `kg.read`.
Tools released for the chat on the Tools page work in an agent's sessions too: with "Fetch web page" or "Query JSON API"
released, its questions can make the server load public pages, which no other agent action does. nginx in front of the
agent path must admit `DELETE` (`tools/scoutro/server/nginx-scoutro.conf`).

## Routes

Relative to `/scoutro/api/v1` (people) or `/scoutro/api/agent/v1` (agents). Fields and answers: `/scoutro/api/openapi.json`,
operations `chat.sessions.*`.

| Route | |
|---|---|
| `GET /chat/sessions?limit=&offset=&collection=` | own sessions, the latest first |
| `POST /chat/sessions` | `collection` (may be left out with a single one), `title`; people also `messages`: a downloaded chat or a conversation of an earlier version |
| `GET /chat/sessions/{id}` | with `messages` and, while an answer is written, `pending` |
| `PATCH /chat/sessions/{id}` | `title`; an empty one restores the first question |
| `DELETE /chat/sessions/{id}` | with everything in it, at once |
| `POST /chat/sessions/{id}/messages` | a question: `content`, `search` (`local` by default, `no`, `auto` as the chat page's follow-ups, `global` for administrators), `stream`; people also `attachment` |
| `DELETE /chat/sessions/{id}/messages/{turn}?following=true` | one question with its answer, with `following=true` also all after it |

Without `stream` the answer is one JSON object: `session` and `message` (`content`, `sources`, `citations`). With
`stream: true` it is the event stream of `/v1/chat/completions`; its last metadata line has `scoutro-session` with `saved`,
`turn`, `title`, `questions`. An answer that fails after the stream has begun ends with `data: {"error":{…}}`. **A client
counts an answer as given only with `saved: true`.**

Changing calls of a browser session need `X-Scoutro-CSRF` like every other call of a person.

| Code | |
|---|---|
| `404 session_not_found` | unknown, foreign or deleted |
| `403 collection_not_allowed`, `400 collection_required` | the collection is not the identity's; several to choose from |
| `403 system_forbidden` | system questions are for administrators |
| `409 answer_running` | one answer at a time in a session |
| `409 session_full` | 200 questions in a session |
| `409 too_many_sessions` | see the settings below |
| `429 too_many_answers` | three answers at a time for one identity |
| `429 daily_limit` | the agent's questions of the last 24 hours |
| `429 ai_shield_rate_limited` | the AI Shield's limit, which counts these questions too |
| `502 llm_…`, `503 no_chat_model` | as in the chat; nothing is stored |

## What is stored, and until when

`DATA/SCOUTRO/chat/<session>/` holds `session.jsonl` (owner, collection, title, questions, answers, sources, the search text of
a question for its follow-ups) and one file per attachment, readable by the server's user only. A question and its answer
are written together when the answer is complete: a broken answer leaves nothing. When a client disconnects, the answer is
finished and saved. No question or answer is written to the audit or the server log; the audit of an agent names the action
and the collection.

- Deleting removes the directory at once and stops an answer that is being written. Files are unlinked, not overwritten, and a
  backup of `DATA` made earlier still contains them.
- Sessions of accounts and administrators stay until they are deleted. Deleting the account deletes them.
- Sessions of an agent are deleted when they have not been used for 30 days (`expiresAt`), and when the agent is revoked.

Files were preferred to SQLite: SQLite's temporary directory is one per process and belongs to the knowledge graph, and a
deleted file leaves no pages behind in a shared database.

| Setting (`yacy.conf`) | Default | |
|---|---|---|
| `scoutro.chat.sessions.account.max` | 200 | sessions of one account, and of the administrator access |
| `scoutro.chat.sessions.agent.max` | 1000 | sessions of one agent |
| `scoutro.chat.sessions.agent.days` | 30 | days without use until an agent's session is deleted, 1 to 3650 |
| `scoutro.chat.agent.questions.day` | 500 | questions of one agent in 24 hours, counted since the server started |

Questions have at most 32 000 characters (agents 4 000), attachments about 7 MB (people only).

## The chat page

Signed-in people get the list of their chats beside the conversation (above it on narrow screens), with *New chat*, rename and
delete. The first question creates the chat; the address then ends with `#chat=<id>`, so a reload shows it again. "Reuse from
here" and "Delete this turn" delete on the server. A conversation that an earlier version left in the browser is offered once
for import. Guests keep the chat in their browser as before.

## Tests

- `ChatSessionsTest`, `ChatSessionApiTest`, `AgentCatalogTest`, `AgentApiTest` (`ant scoutro-agents-test`).
- `python3 test/scoutro-access/chat-sessions-live-smoke.py` after `ant compile`: a disposable peer with a simulated model; accounts
  and agent tokens, streaming, separation, deletion during an answer, a lost client, nothing left on disk. With `--ui` the chat page
  in Chromium, English on a desktop and German on a phone width (`test/scoutro-ui/chat-sessions-ui-test.mjs`).
