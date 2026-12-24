# Scoutro changelog

Scoutro is an independent community project based on YaCy (GPL-2.0-or-later).

## Unreleased

### For agents and portals: searches, exports and MCP

- Job and provider search for programs such as a marketplace portal, without a model: `GET /search/jobs` (grant
  `jobs.search`) and `GET /search/providers` (grant `providers.search`) give the chat's searches as structured pages, in
  exactly one collection per call and one search at a time. docs/API.md, "Job and provider search".
- One page by its URL: `GET /index/document` (grant `index.document`) with the text in parts, a content hash and the load
  date; `index.lookup` also returns `id` and `loadDate`; `GET /kg/sources?url=` (grant `kg.read`).
- Export by entity type: `GET /kg/business?type=facility|organization|job` (grant `kg.export`), one record per entity with
  contacts, operators, services, main source and evidence.
- The business view of an entity (`GET /kg/entities/{id}/business`) no longer reads every page of the collection for a caller
  limited to collections; on a large collection each call took seconds.
- The three new grants are in no preset; existing agents get none of them. Agents with `kg.read` or `kg.export` can use the
  new routes of these grants. No change to the chat, the stored data or the extraction.
- MCP for agents over HTTP: `POST /scoutro/api/agent/v1/mcp` (Streamable HTTP, protocol revisions 2026-07-28, 2025-11-25 and
  2025-06-18) offers the read actions of the agent's grant as tools, with the agent token and without a local program. A tool
  call is the agent request it stands for: same grant, collections, request limit and activity log. No write tools, no new
  grants, no change to existing agents. Set-up and limits: docs/SCOUTRO_AGENT_MCP.md.
- `actions.json` names text and parameters of a tool as the agent sees them (`agent.tool`). `scoutro_search` and
  `scoutro_index_lookup` thereby gain the `collection` filter, `scoutro_index_status` gains `global`, and tool texts no longer
  say "Administrator only"; this applies to the stdio adapter too.

### Chats are sessions that can be kept, renamed and deleted

- Signed-in people see their chats beside the conversation; a chat is created by its first question, stays in its collection
  and is deleted with everything in it. Guests keep the chat in their browser as before.
- New routes `/scoutro/api/v1/chat/sessions*` and, with the new grant `chat.use`, `/scoutro/api/agent/v1/chat/sessions*` for
  portals; answers as JSON or as an event stream. No existing agent has the grant. nginx in front of the agent path must admit
  `DELETE`.
- Stored in `DATA/SCOUTRO/chat`; `/v1/chat/completions` is unchanged and keeps nothing. docs/SCOUTRO_CHAT_SESSIONS.md.

## 0.14.3-rc.7 / 1.942-scoutro.52-rc.7 — test candidate: a hit belongs to the posting, the employer and the company it is evidenced for (not a release)

On 0.14.3-rc.6, application code `bb6a9cc`. Tool releases are kept; schemas, extractors and stored data unchanged: no
re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.7.md.

### Service and place of one company, not of two on one domain

- Provider search, place: a provider known by pages of its host that name the service is local only when its address or
  service area is evidenced for the same company. Three cases counted the address of one company for the service of
  another one on the same domain before: the site's operator with its address in the graph, an imprint of another
  company, and a service area stated by another company. Now the pages naming the service (at most three per located
  provider) are asked whom they speak for (`ProviderPlace.speaker`: the company of the title, else the company a
  sentence names as doing the service); another company's address is named, not counted, a company of a similar name
  is open, and of two companies the one that has the address and offers the service is the provider. The count answer,
  what a recommendation is given, and `provider_search` follow.
- The answer's metadata lists the whole result for a comparison with another count of the same stock:
  `scoutro-jobsearch` the graph IDs of every posting found (`ids`, at most 500; `idsComplete`) and the addresses of the
  pages that are hits of a page only (`pageOnlyPages`); `scoutro-servicesearch` the hosts of every provider with a
  relation to the place, per relation (`placeHosts`, at most 200 each). The model is not given these lists.
- The measurement stock has pages of several postings (60 pages of eight postings, 20 KB each), added to an existing
  stock with `SearchScaleFixture <directory> shared`; `SearchScaleBench check` covers them.

### A hit belongs to the posting, the employer and the provider it is evidenced for (134209b)

Found with 0.14.3-rc.6 on a production stock: a page of several postings gave its text hit to its first posting only (and
an independent count gave it to all of them); "Stellenanzeigen von X" counted a posting of another employer whose page
named a similar word; five providers counted as located in a town by the address of a plot, of reference projects, of
companies a directory lists and of another company of a group.

- Job search, text: a text hit belongs to the posting whose part of the page shows the subject (the text after its
  title up to the next posting's title). Several postings of one address stay apart, records of one posting on its page
  and the same posting on two addresses count once, and a hit of a page that belongs to no posting is reported apart
  (`pageOnly`) and raises no count.
- Job search, employer: "Stellenanzeigen von X" (and the tool's new argument `employer`) counts the postings the graph
  records X as the employer of; a posting that only names X is a mention (`mentions`), not counted. "Stellen zu X" stays
  the search by subject.
- Provider search, place: service and place by the same provider's identity (the entity of the graph, or the declared
  operator of a host; a facility it operates counts for it). An address on a provider's site is its location only when
  it is its own (`ProviderPlace`): not a listed company's, a plot's, a project's or a group company's; what cannot be
  attributed is open (`undecided`). The page that evidences the place is given beside the page naming the service
  (`place_source`).
- The server's count answers, `job_search`, `provider_search` and the model's notes say what was not counted.
- New read-only graph queries (`KgReader.siteOperators`, `factsInto`, `statementPages`); no schema, graph or index change.

## 0.14.3-rc.6 / 1.942-scoutro.52-rc.6 — test candidate: the job and provider search by the indexes first, the server's count answer, the open relation to the place (not a release)

On 0.14.3-rc.5, application code `82997f8`. Tool releases are kept; schemas, extractors and stored data unchanged: no
re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.6.md.

### The provider search keeps an open relation to the place apart

- When more providers name the place than the search reads (120 providers, 3 pages each) or its time budget runs out in
  the place step, a provider whose pages naming the place were not all read is now **open** (`undecided`) instead of
  "only mentions the place". The count of providers stays complete (`lowerBound` concerns it alone); the relation to
  the place has its own reasons (`placeGaps`, `placeComplete`), and the numbers located and serving are then lower
  bounds. The server's count answer, `provider_search` (`place_complete`, `place_gaps`) and the model's note say this
  apart. Providers of the graph and those with the most pages naming the service are read first.

### The job and provider search find the matching entries by the indexes first

Found on a production-size stock with rc.5 (6,844 postings, 275,134 pages): every search ended at its 6 s budget. The job
search had read 1,250 postings with all their facts and evidence excerpts and no longer loaded the name hits it had
found; the provider search loaded the full text of every page naming the service, 100 a page.

- Job search: every posting of the scope is read in chunks by the graph's indexes (title, a current page, the
  statements; no evidence text, no check per statement), only the facts that alone show a subject are checked, and the
  direct index answers which of the posting pages match a subject with addresses only. Found (each posting once) and the
  matching records are counted before the selection; only the postings shown are read in full.
- Provider search: the providers of the graph by rows (name index, offers), the hosts with pages naming the service
  counted by a facet in one query, the place by the same provider's address or service area in the graph or a page of
  its own host; located, serving, mentioning and unrelated counted apart. The count no longer depends on how far a
  paging came.
- The direct index (`SolrIndex`): a filter on the pages' addresses, a facet on their hosts, texts only for the entries
  shown. The join order of the new graph reads is fixed.
- Kinds of questions: a plain count question ("Wie viele Stellenanzeigen zu X gibt es?") is answered by the server itself,
  without a model request (`scoutro.chat.count.direct`, default on); a count, list or recommendation the search answered
  gets only the entries shown as its sources.
- One search per request: a tool call for the same subjects or the same services and place returns the result already
  computed (`reused`).
- The milliseconds of each step are in the metadata and the log (`phases`); the model requests of an answer and their
  tokens (reported by the endpoint, else an estimate marked as one) in `scoutro-usage` (`ai.stream.usage` asks an
  endpoint for them, default off).
- No schema, graph or index change; the budget of 6 s and the lower bound with its reason stay.

Details and the measurement: docs/SCOUTRO_RAG_QUALITY.md, sections 12 to 14.

## 0.14.3-rc.5 / 1.942-scoutro.52-rc.5 — test candidate: three corrections of the job and provider search found in 0.14.3-rc.4 (not a release)

On 0.14.3-rc.4, application code `5f438c9`. Tool releases are kept; schemas, extractors and stored data unchanged: no
re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.5.md.

- A count question has no subject of its own: "Wie viele Stellenanzeigen zu X gibt es?" and "Zeige alle Stellenanzeigen
  zu X" search X only and count the same unique postings; words of a question for all results or their number
  ("wie viele", "alle", "Anzahl", "insgesamt" …) are never a subject (before, "viele" was one, and postings with "vielen"
  or "vielseitige" in their text were counted). The full search still runs for such questions. Also for the services of
  a provider question.
- `provider_search` and `job_search` fit their result into the tool room of the answer (a third of the model's context,
  at most 16,000 characters): texts shortened first, then entries left out; found, lower bound, the place categories and
  shown kept, `shortened`/`not_shown` added, only the entries given become numbered sources. Before, a result with a place
  was refused as `too_large` with a 4,096-token context.
- `provider_search` takes the place without "in" at the end of its request ("Tragwerksplanung Musterstadt" is the same
  search as "Tragwerksplanung in Musterstadt"; also places of several words), and an optional argument `place`; existing
  calls with `query` alone work as before.

## 0.14.3-rc.4 / 1.942-scoutro.52-rc.4 — test candidate: the job and provider search read the whole released stock (not a release)

On 0.14.3-rc.3, application code `3ffcfce`. Tool releases are kept; schemas, extractors and stored data unchanged: no
re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.4.md.


Second step: the job search reads every posting of the scope to the end of the stock (no stop after 5,000) and asks the
text of every posting's own page through the direct index (Solr read directly, by the postings' known addresses, the
request's collection as a filter), so a posting's text counts whichever page of its host ranks first; the provider search
determines its providers in the graph (offered services, provider names, the organisation of a page's host) and in every
page of the index that names the service (no stop after eight pages), counts each provider once over its pages, and tells
apart a location in the place, a service area and a mere mention. A question for all results or their number runs the
full search also after strong first hits. Both report found and shown, and a lower bound with its reason; the automatic
paths and the tools `job_search` and `provider_search` share their search.

First step:

The job search (automatic and `job_search`, one search) determines the matching postings of the request's scope before
the answer's limit: the name index for the title variants, every posting of the scope with its facts and the excerpts of
their evidence (a new read-only query of the graph's reader, `KgReader.jobDigests`; no schema change), and the indexed
text of the postings' own pages (a company page alone is no posting; a host with several postings is searched again by
`site:`). Duplicates count once. The answer and the tool report how many postings were found (per subject) and how many
are shown; when the time (6 s) or a reading limit ran out the count is a lower bound and nothing is said about the whole
index. An or-question shows the subjects in turn. The stock of the graph counts as current: missing dates neither
exclude nor rank a posting, and no remark about the state of a posting is made. Details and the limits of the available
queries: docs/SCOUTRO_RAG_QUALITY.md, section 12.

## 0.14.3-rc.3 / 1.942-scoutro.52-rc.3 — test candidate: follow-up search and job selection (not a release)

On 0.14.3-rc.2, application code `e43e0ba`. Tool releases are kept; schemas, extractors and stored data unchanged: no
re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.3.md.

A follow-up that asks to search again and names no search mode (the chat page's magnifier was on for the first question
only) searches the local index with the goal of the chat (`ragMode=local`, `followUp=true`), in the collection and with
the rights of the request. The magnifier switched off for a message sends `search: "no"`, which the server respects; a
retry as the first message and an ordinary message without a search mode still run without a search. Before, such a
follow-up ran with `ragMode=no` and skipped the search. Regression test: `test/scoutro-ui/chat-followup-ui-test.mjs`
(`chat-jobsearch-live-smoke.py --ui`).

Job search: with several subjects in the question, the candidate places are shared by the subjects, so many postings of
the first subject no longer keep a later subject from being searched; hits are merged without duplicates and sorted by
relevance, and the postings shown include the most relevant one of every subject that has a hit. Limits unchanged (6
name searches, 12 candidates, 6 postings, 4 s).

## 0.14.3-rc.2 / 1.942-scoutro.52-rc.2 — test candidate: job and provider search of the chat (not a release)

On 0.14.3-rc.1, application code `16f2c8ec`. Tool releases of rc.1 are kept; schemas, extractors and stored data
unchanged: no re-extraction. Candidate notes: docs/SCOUTRO_CANDIDATE_0.14.3-rc.2.md.

A question about jobs whose automatic search matches weakly (or finds no job page) gets the job postings of the knowledge
graph as its first sources, searched by the server before the model answers: the release of `kg_search` and the scope of
the request, a few short title variants (each subject also separately; synonym groups configurable with
`scoutro.chat.jobs.subjects`, empty by default), partial matches marked, the application status a separate question. A
question for a provider of a service ("Wer hilft in Musterstadt bei Schimmel im Keller?") whose automatic search finds no
page naming the service is searched again for the derived service and place ("Schimmelsanierung Musterstadt"). Both searches are named tools with descriptions on the Tools page: `job_search` ("Job search",
follows `kg_search`) and `provider_search` ("Provider search", follows `search`); the Tools page also names and describes
the knowledge graph tools. A follow-up such as "Such noch mal" searches with the goal of the conversation. Details:
docs/SCOUTRO_RAG_QUALITY.md, sections 12 and 13.

## 0.14.3-rc.1 / 1.942-scoutro.52-rc.1 — test candidate: tools of the chat (not a release)

On 0.14.2 (`71fb2b8`): with released tools the chat model searches the local index again and reads the knowledge graph
(`search`, `kg_search`, `kg_entity`, `kg_evidence`) within the scope of the chat session; pages of tool results become
numbered sources, and the citation check reports per cited source whether its text contains the statement. Tools stay off
until released. Schemas, extractors and settings unchanged: no re-extraction. Details: docs/SCOUTRO_CANDIDATE_0.14.3-rc.1.md.

## 0.14.2 / 1.942-scoutro.51 — facilities, stage 1: addresses, facility pages and identities

On 0.14.1: knowledge graph schema 9 unchanged, no new table, predicate or API route; one re-extraction of tiers 1 and 2 of every
tracked page (`rule/12`, was 10; `jsonld/8`, `metadata/1` and the vocabularies unchanged) and one replay of the LLM tier's stored
answers **without a model request** (`llm/8`, was 6; `REPLAYS` = {4, 5, 6, 7}). The update merges entities (facilities of one
address, organisations of one name or identifier), so **a backup before the update is mandatory**; it is the only way back.
Application code exactly that of pull request #102 at `ecdf0ff32e14` (validated with five full before/after runs on archived
production data); this release adds only the version metadata, the release notes and the publication workflow's tags.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.14.2.md); details: docs/SCOUTRO_KG_FACILITIES.md.

- **Addresses:** a dot or a footer's `·`, `•`, `|` between house number and postal code; streets named by a preposition and
  their square ("Am Markt 5"); towns of two words ("Bad Rappenau", "Frankfurt am Main"); the sentence after a town is none of it.
- **Facility pages (`FacilityPage`):** a page of one of a site's places (a care home, a branch, an office named by its town)
  gives the facility its own address, postal code, town, phone and role mailbox; never a service, project, article, team or
  directions page.
- **The imprint and the operator:** a menu or footer link "Impressum" no longer makes a page an imprint; the operator after such
  a link is named only with evidence (the site's own name, title or copyright, its own contact block) and gets that block, never
  on a facility's page. Providers of hosting, newsletters, cookies, payment, data protection officers, dispute resolution bodies
  and image credits are another party's section. Privacy notices name their controller, never a processor.
- **LLM tier (`llm/8`):** a named facility's full address written right after its name becomes its address, read from the
  page's text, never from the model; only for a proven place, never on imprint pages or at the operator's address.
- **Identities:** a guessed facility kind keys nothing and blocks no merge (a difference is the event `identity_review`);
  nothing is merged by name alone; a document-local key of another name is a conflict, not a merge; a VAT id, register entry or
  IK of another domain's organisation joins only where a word of the names or the place agrees, else `identity_review`.
- **Change feed (M7):** a merged entity's `redirect` carries the survivor's collections; moved statements stay `upsert`s, so a
  consumer limited to collections (an agent) gets the redirect instead of a `delete`. After the update agents run a full sync.
- **Opening hours:** "Öffnungszeiten:" is read again (no `\b` before an umlaut in `BusinessRules.HOURS`).

## 0.14.1 / 1.942-scoutro.50 — the matching of website technology, offers to the reader and competitors

On 0.14.0: no schema change, no extractor version, no re-extraction, no model request; three rules of the matching at reading
(`BusinessSignals.VERSION` 7, `MatchingRules.VERSION` stays 1). [Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.14.1.md).

- **The role of a product** (docs/SCOUTRO_KNOWLEDGE_GRAPH.md section 45): `product-roles.json`, read by the matching only and no
  part of the vocabulary's identity (`products.json` unchanged).
- **R1:** a privacy or cookie notice names no use and no offer of website technology (a CMS, a shop system, a CDN; a cloud
  platform only where it names the website's delivery, also as "unserer Seite"); a business system there (a CRM) stays a use.
  The notices by their path, also with two marks ("-eu-2"), without the umlaut and of a cookie management.
- **R2:** an offer with the reader or others as the user of a product is the provider's offer, no use of its own.
- **R3:** a candidate offering the product with an overlapping kind of service (the axis of 0.13.0, plus hosting) is a
  competitor, no customer; another kind leaves it a candidate; a provider of the product stays a customer where it buys, seeks
  or explicitly uses it itself.
- **A candidate that is a provider too keeps its own suggestions:** the checks of R3 and of an employer's delivery roles read a
  candidate's offers without the memo the matching and the read share (an offer memoized from that reading, without
  collections, made the candidate's own offers inaccessible).
- The notes of 0.14.0 give its merge and image digest.
- Merge `c6794d24fc9f`; image `ghcr.io/salamont/scoutro:1.942-scoutro.50@sha256:76075e6386c0e19ba43774bee133d570b9689d8f5d70d104bacfc38697463e32` (alias `0.14.1`).

## 0.14.0 / 1.942-scoutro.49 — names, clients, facilities by their kind, the matching's follow-ups and the clean-up

On 0.13.2: no schema change; one re-extraction of tiers 1 and 2 (`rule/10`, `jsonld/8`, `Vocabulary.VERSION` 6, vocabulary
package 8); the LLM tier's stored answers are replayed without a model request (`LlmExtractor.VERSION` 6, `REPLAYS` = {4, 5});
`BusinessSignals.VERSION` 6, `Audiences.VERSION` 3; `MatchingRules.VERSION` stays 1. A backup before the update is mandatory.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.14.0.md).

- **Names** (docs/SCOUTRO_KNOWLEDGE_GRAPH.md section 44): a word of the vocabularies alone names no organisation, client,
  partner, supplier or region (rules, JSON-LD, LLM tier); the brands of `products.json` version 3 and the products' vendors are
  names, and the comparison keeps the umlauts. One name is never split at "und" or a comma; a client field ends with its name;
  placeholders are no client; a project's name keeps no markdown marks.
- **"… bei X"** names a client only as a name (a legal form or a proper name), on a reference page or below a heading of
  references, cut before the words after it.
- **Clients named by a description** are values of the provider (`client_description`, `audiences.client_descriptions` of the
  business view), never organisations or candidates of the matching; public bodies stay clients.
- **Facilities named only by their kind** are kept only with their place and shown as "kind (provider, place)", one per
  provider, kind and address (scheme `facility_kind`); only white space joins the words of a place's name.
- **Matching:** the provider's work for others is its offer, a product an offer replaces is no use, the source of a planned
  migration no need, the vendor of a product no client of it, an FAQ section no use, plan or need.
- **Audiences:** an audience phrase gives the provider no category; the provider naming itself in the third person is no
  target; `categories.json` `exclude` lists words of another sense.
- **Clean-up:** rows and contributions naming a merged entity are removed in every pass, also an incomplete one.
- The notes of 0.13.2 give its merge and image digest.

## 0.13.2 / 1.942-scoutro.48 — the speaker's own business, a topic and a referral are no declared audience

On 0.13.1: no schema change, no new extractor version (`rule/9`, `jsonld/7`, `llm/5`), no re-extraction. [Release, upgrade and
rollback](docs/SCOUTRO_RELEASE_0.13.2.md).

- **A provider's own word for itself was its declared audience** (docs/SCOUTRO_KNOWLEDGE_GRAPH.md section 43): since 0.13.0
  reads every vocabulary, "unser Pflegedienst", "Ihnen als ambulanter Pflegedienst" or "Leistungen im Pflegedienst" gave a care
  service the target category of care services, and the older path offered other care services to it as customers. For a target
  category or industry, the speaker's own business in the first person, its identity, a place after "im", a topic and a referral
  or comparison are no audience now; an offer for the speaker's business stays (a client's voice), customer types, segments and
  sizes keep their reading.
- **Effective at once:** stored evidence is read again with the current reader; the older suggestions resting on the own
  business are no longer shown, and a derivation pass computes them again where the confirmed rest of their basis still meets.
- The notes of 0.13.1 give its image digest.

## 0.13.1 / 1.942-scoutro.47 — a re-extraction reads every page, also beyond the work queue

On 0.13.0: no schema change, no new extractor version (`rule/9`, `jsonld/7`, `llm/5`). [Release, upgrade and
rollback](docs/SCOUTRO_RELEASE_0.13.1.md).

- **The re-extraction of every page lost pages on a large graph** (docs/SCOUTRO_KNOWLEDGE_GRAPH.md section 42): with more tracked
  pages than `queue.maxItems`, the scan dropped the pages that did not fit the work queue and the run ended the re-extraction
  anyway; those pages kept the former rules, and the replay of the LLM tier waited for them without end. Now the scan waits for
  room instead of dropping a page to re-extract, a run that still lost one keeps the re-extraction ordered, and a completed full
  reading is recorded (`kg_meta.reextracted_extractors`).
- **The update checks every page once:** a graph without that record (a graph of 0.13.0) checks every page at the first start;
  a page whose input is unchanged is only read from Solr, a page left out is extracted again, and the replay ends.
- The notes of 0.13.0 give its final gate status, its image digest and its known limitations.

## 0.13.0 / 1.942-scoutro.46 — declared audiences, clients, places of the LLM tier and its replay

On 0.12.2: no schema change; one re-extraction of tiers 1 and 2 (`rule/9`, `jsonld/7`, `Vocabulary.VERSION` 5, vocabulary package
7); the LLM tier's stored answers are replayed without a model request (`LlmExtractor.VERSION` 5, `REPLAYS` = {4});
`BusinessSignals.VERSION` 5; `MatchingRules.VERSION` stays 1. [Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.13.0.md).

- **Declared audience** (`Audiences`, docs/SCOUTRO_KNOWLEDGE_GRAPH.md section 39): only a phrase that names organisations
  ("Pflegeeinrichtungen", "WordPress-Agenturen", "Softwareunternehmen", "Unternehmen aus dem E-Commerce"), in the clause of the
  address or of a goal that names whom the provider serves ("Zufriedene Eigentümer sind unser Anliegen"); the reader's address
  ("wir beraten Sie gern"), service words (Netzwerk, Cloud, Sanierung) and a footer are no audience; every vocabulary is read, the
  page's own too; the vocabularies' optional `organisations` give a target industry. Stored audience facts take effect only while
  the reader confirms their quote. The older suggestions are labelled *audience fit* (`legacy-2`, `declared_audience`), ranked
  below the matching, and hidden when their basis is stale or unconfirmed.
- **Clients:** one client per provider site (`client_name`), the names of project profiles written on one line, `& Co. KG` in a
  legal form, anonymised clients are none.
- **Providers** (section 41, `OrganisationIds`): the organisation of the structured data known by the root `@id` of its own domain,
  without a `url`, is the domain's operator (if it is the page's only organisation of a root `@id`); two `@id`s of one organisation on one host (language segments, a fragment of the organisation's node) are one if
  a name agrees (a legal name or alias in common is not enough) and no legal name, legal form or strong identifier differs; a
  fragment of another node (`#brand`, a partner's, a contact record) names another. A provider split in two before is joined at the
  next reading of its page. In doubt two; an `@id` below the root (a portal's company profile) is no operator.
- **Signals:** a planned migration in the clause of its verb (the correction of the 0.12.2 notes); the product tree (vendor →
  product → module) and the kinds of service.
- **Offers:** an item of an offer list without a category is a service *without a category* (hedged; the matching ignores it;
  quality metric `uncategorized_service_names`). The name of a section (Kontakt, Über uns, Referenzen, Jobs) is no service.
- **LLM tier** (section 40): a facility or site needs a place in its context (`PlaceEvidence`): no menu item, page label, generic
  noun, activity or project building; an unclear proper name is kept and marked `type_unconfirmed` (left out of the type filter
  and its count; `review=type_unconfirmed`; the mark takes none of the page's limit of statements); a name only a menu lists is kept unclear, a quote with the place's full address is a place, as are care's places by their kind (Wohngruppe, WG, Pflegedienst, Beratungsstelle, Tagesgruppe), a person's name joined to a place word and an activity's name with its street and number; on a project page the operator's establishments and the names beginning with the operator's name (its branches) stay its own, and in a field whose providers run the places they name (the vocabulary's `operates_places`: care) a project page is no sign of a project; a name is found across a heading's marks and without the soft hyphens of the page; a name heading an address on the next lines is a place; a name with its number in a menu is kept unclear. Every accepted answer is checked again, cached ones too; the stored answers of
  `llm/4` are replayed from their evidence, with the model and prompt hash of the answer, without a request; the replay checks
  the places and the names of sections, services and offers keep the evidence they were published with. A name that is an
  address, or a place word with a proper name, is a place; a name is found as the page writes it (lines, commas); a list of a
  site's places or an imprint's line is no menu (only short labels beside a section's label are); an entry of a list on a page of
  the site's places is a place.
- **Reading:** lists and counts hold the current entities (`include_stale`); every fact shows *Source read* and *Evaluated* (with
  extractor and model); repeated text counts once ("1 piece of evidence on 7 pages").
- **Rollback** to 0.12.2 on the updated graph would extract every page again (about 6 hours) and examine every document again
  by the model (a version outside its own): set `scoutro.kg.llm.maxRequestsPerDay` to a small value before 0.12.2 starts (note
  the old one), then restore the backup taken before the update in 0.12.2 (mandatory before the update: only the restore undoes
  its merges); see `docs/SCOUTRO_RELEASE_0.13.0.md`.

## 0.12.2 / 1.942-scoutro.45 — own use in the clause of its verb

On 0.12.1: no schema change, no re-extraction; `BusinessSignals.VERSION` 4 (no extractor identity), `MatchingRules.VERSION`
stays 1. [Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.12.2.md).

- The shared reader of system signals reads own use only where the use verb, the product and "wir"/"unser" or the company's
  name stand in one clause, or where the company names its own systems or data of the product ("unsere SAP-Daten"). A
  question, advice to the reader ("Wir empfehlen …"), a row of delivery verbs ("Wir entwickeln, modernisieren und betreiben
  …"), the noun "Nutzen", a product or others as the subject, "lässt sich … nutzen", a product's technology, examples of
  models and services and a list of platforms worked with are none; "don’t" is a negation. The matching re-reads stored quotes
  with it, so suggestions resting on such readings disappear without re-extraction (production: one sentence had made
  STELLWERK the customer of 214 SAP providers).

## 0.12.1 / 1.942-scoutro.44 — the current reading in the matching, one offer per service, the LLM tier's places

On 0.12.0: no schema change, no re-extraction, no vocabulary change; `MatchingRules.VERSION` stays 1.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.12.1.md).

- Matching: only the current reading of a page is an input. An observation of an active page that was processed after it
  and carries no evidence of its tier from its extractor any more is history (a provider's menu item read as its own system
  by an earlier rule version); a page gone from the index keeps its observations. One offer per rule, product and service
  of a provider instead of one per page naming it. Offers written with verbs ("führen SAP DRC … ein", "wir beraten",
  "begleiten") and a service named or categorized as the product itself are offers; products stay exact.
- LLM tier: technical resources (wp-json, scripts, images, feeds) are no candidates and take no place of their host; pages of
  the services, of one service and of the references keep a place up to twice the per-host cap; the pages skipped at the cap
  are decided once more, once per graph.
- Crawl: every crawl start leaves out technical resources and documents (PDF, office files, e-books). No crawl is repeated.

## 0.12.0 / 1.942-scoutro.43 — services back, customers and competitors apart (one update from 0.11.7, including 0.11.8)

On 0.11.8 (published, not installed in production): no schema change (knowledge graph schema 9; a partial index created
at the start), a one-time re-extraction of every tracked page by the rules (`rule/8`, no model) and a bounded, targeted
re-read of some pages by the LLM tier within its schedule and budget. `LlmExtractor.VERSION`, the prompt hash and
`MatchingRules.VERSION` are unchanged. Production updates directly from 0.11.7; the changes of 0.11.8 are included.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.12.0.md).

- Offer proof `rule/8`: consulting and delivery sentences with the provider as subject are explicit offers; the site's
  title or brand line, an item of a bulleted list, a short heading in a row of headings and the page of one service are
  structural evidence (confidence 0.4, marked in the company view). Tools, own use, denials, news, vacancies, events, a
  client's system and list items linking to other sites stay topics. A page whose structured data name its operator twice
  is read instead of skipped. After the owner's review of the reference (gate T0): an item under an application area or a
  market, a network of partners, a past participle before "into/in" and an English word form of another word ("Laminating")
  offer nothing; a news, article, event or careers page is no services page by its title; the software vocabulary no longer
  has the bare "quality assurance" (the vocabulary's version changes; the same re-extraction covers it).
- LLM tier: a service named by the title of its own page is accepted with the title as its quote; pages of single
  services are candidates; pages skipped as no candidate are decided once more; services pages read without an accepted
  service are asked once more without the cache, once per graph.
- Possible competitors: read on demand per category the company offers itself (`…/kg/entities/{id}/competitors`, grant
  `kg.read`), one line per offer with its service and sources, through a partial index; no fact, no matching input, not
  part of the export or the change feed.
- Matching: every reason names its kind of evidence (need, use, job requirement); support sought for an own migration is
  a need; customer and competitor are not exclusive. A provider of a product can be a customer of other providers; its
  clients' voices, others' use and its offer to the reader are no own use; only the delivery role of an employer that
  offers the product itself is its capacity, a title alone excludes nothing; an employer named as the site of its posting
  offers what the site's operator offers, also where the graph keeps the two apart; the delivery role is the posting's, not
  one sentence's. A provider's offer worded with the words of a building need ("Wir planen gemeinsam mit Ihnen den Umbau")
  is no need.
- Documented business relations: the rules read the clients a page documents for its operator (a project profile's client
  field, the heading of a reference naming the client, a customer's voice with its company, before or after the quoted
  words, a project's client field "Auftraggeber:"/"Kunde:", the title of a reference's page) as `customer_of` with source,
  project and state; several clients of one heading are each a client, an unclear role or a place makes no relation, and
  a bare "unsere Kunden"/"Referenzen" in a sentence or a menu names nobody. The project's
  products are a documented purchase (`purchased_service`, a team or leadership program `purchased_need`): a matching reason
  of the new evidence kind `reference` ("documented purchase") for every other provider of the service, none for the
  documenting provider itself.

## 0.11.8 / 1.942-scoutro.42 — object views without a timeout, the topics of a website, consultant titles as own capacity (one update from 0.11.7)

A small release on the published 0.11.7 (`546c701022e6b562095d61830b04fac8a87fec68`): no schema change, no re-read, no
model call by the update, no setting changed; `MatchingRules.VERSION` stays 1.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.11.8.md).

- Suggestion read path: every contribution is still validated, but only the shown page is built with its evidence; the
  observations, posting pages, system shutdowns and live rows a read needs are loaded in a few queries, a memo answers
  repeated rule checks and statements are reused within the read. The answer is unchanged (tested against the former
  path). Local, with the production read budget of 5,000 ms: 40,000 contributions sharing signals 1.4–2.4 s; with a
  different signal each 1.6–3.6 s at 20,000 and 3.4–5.1 s at 40,000, where 2 of 12 reads still ended with
  `read_timeout`; the target of 3 s is not met from about 20,000 such contributions. Approved on these local measurements,
  not measured on Olares. docs/SCOUTRO_RELEASE_0.11.8.md.
- Business view: the website's topics (categories it names without an offer cue) in a section of their own with their
  sources and the mark "no proof of an offer"; additive API field `website_topics`; never a matching input. Help and
  German translation.
- Matching: a posting whose title names a consulting or training role for the product counts as the employer's delivery
  capacity also with words between product and role ("SAP Senior Berater", "Freiberuflicher SAP Consultant"); in-house
  and key-user titles stay customer needs. Applies when contributions are read.

## 0.11.7 / 1.942-scoutro.41 — the collection fit question of a home page, corrected (one update from 0.11.6)

A minimal correction on the published 0.11.6 (`f431c981c3c06c7acabd9314487813c7bc39b8cc`): no schema change, no re-read,
no model call by the update; `scoutro.kg.llm.collectionFit` keeps its value (off by default).
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.11.7.md).

- Home page reading of the knowledge graph's LLM tier: the question (version 2) shows the answer's shape as valid JSON
  with the real assigned ids; the question of 0.11.6 showed invalid JSON with a placeholder key `id`, and every answer of
  the production model was `fit_invalid`. Still at most 500 characters. A reading recorded with the former question is
  outdated (criteria `<criteria_version>/q2`) and asked again when its home page is read again. New counters
  `llm.processed.collectionFit.questionVersion` and `invalidReasons` (`not_object`, `verdicts_not_object`,
  `unknown_key`). docs/SCOUTRO_COLLECTION_AUTOCORRECT.md.

## 0.11.6 / 1.942-scoutro.40 — plausibility of a domain's collection (one update from 0.11.5)

One update on the published 0.11.5 (`e45d21dabe203adae92abe7bdeda28ddaaa5b33f`): no schema change (knowledge graph 9,
Discovery job store 1, Solr fields unchanged), no re-read of stored pages, no model call by the update; the correction
automation stays `off` and the new home page question stays off until switched on.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.11.6.md).

- Correction automation of collection assignments (WP-H), rules without a model: the text fit no longer counts role
  words ("Hersteller", "Händler", ...) for a vocabulary (`text_fit/2`); a new website signal `plausibility`
  (`plausibility/1`) speaks against the current collection only when the domain offers at least three services on at
  least two pages with structured or quoted evidence, none of them in the current vocabulary, and no offer or topic of
  that vocabulary is on the pages; it is never enough for a correction, only for a case. A case for review names a
  **suggested target** (preselected on the review page, a hint only). Rules version 3: an acceptance of the former rules
  is outdated. docs/SCOUTRO_COLLECTION_AUTOCORRECT.md.
- Plausibility scan of the domains indexed before (administrator, API only, no model, no write to the graph):
  `POST /scoutro/api/v1/collections/autocorrect/scan` in steps of up to 200 domains while the graph allows it
  (`503 scan_busy` otherwise), with a cursor kept across restarts, two fingerprints per domain and collection (the rules'
  input and the whole input with the stored Discovery classifications, the home page's reading and the OSM signals), one
  submission per domain and a targeted run (`"domains"`). `GET .../assessments` lists the assessments per domain,
  collection and source (`rules`, `discovery`, `kg_home`; `stale` when a collection is gone, never deleted).
  `scoutro-discovery classify --domain-file` classifies exactly the uncertain domains of a list.
- Collection fit of home pages in the knowledge graph's LLM request (`scoutro.kg.llm.collectionFit`, **off by default**,
  only with `scoutro.kg.llm.structuredOutput` `none` or `json_object`): the first request of a home page also asks, in at
  most 500 characters, whether the website fits its collections; no request of its own, system prompt, schema, extractor
  version and prompt hash unchanged, every other request byte for byte as before. A verdict per assigned collection
  counts only with a verbatim quote of the page and only while the page is unchanged (the best fitting collection the
  model names is a hint only, never a signal); it is recorded as the source
  `kg_home`, never a statement of the graph, and makes at most a case for review. Counters
  `llm.processed.collectionFit` of `GET /scoutro/api/v1/kg/status`.

## 0.11.5 / 1.942-scoutro.39 — corrections: Discovery, knowledge graph, Anthropic, phone UI (one update from 0.11.4)

One correction release on the published 0.11.4 (`8b8948958ab79b3ad8b2ddffd369f2fbd782db0e`): no schema change
(knowledge graph 9, Discovery job store 1, Solr fields unchanged), no re-read of stored pages, no model call, no change
to model configurations or the paused LLM queue. [Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.11.5.md).

- LLM service `ANTHROPIC` (Anthropic) on its OpenAI-compatible Chat Completions, default hoststub
  `https://api.anthropic.com`. Every request (chat, streaming, RAG chat, model list and capability tests) carries
  `anthropic-version: 2023-06-01` and the existing Bearer key; an optional `ai.anthropic.workspace_id` is sent as
  `anthropic-workspace-id`. No `temperature` is sent to Anthropic; Anthropic ignores `response_format`, so its format
  capability is never shown as supported and the knowledge graph keeps the validator. Other services unchanged; not
  activated, released or deployed.
- Anthropic requests carry no `num_ctx`, no llama-style `stop` tokens, no `reasoning_effort` and no `enable_thinking`
  (chat, streaming, RAG tool chat; ones a client sends are removed), every other service as before. An HTTP error of a
  model endpoint names its kind (`auth`, `quota`, `rate_limit` with `Retry-After`, `overloaded`, `server`, `request`)
  beside its status, code and message, never the key; the transport never retries. The knowledge graph's LLM breaker
  opens at once on a refused key or spent credits (maximum backoff) and on a rate limit or overload (the `Retry-After`,
  at most one hour). The admin proxy mirrors an endpoint's error as that cleaned object, and the LLM selection page says
  what it means. The limits that bound a paid service before activation are listed in `help/LLMSelection_p.md`.
  Nothing is activated: no key, no model switch, no resumed queue.
- Knowledge graph page on a phone (no redesign): the network diagram measures its node names against the card width
  (two lines on a phone) instead of cutting them by a character count, its filters fold away on a phone for the default
  view; the sections of the object view fold (open by default, all at once from the ToC on a phone); statements and
  sources are paged by 25 on a phone; quotes, stats and tabs are sized for small screens; help popups never exceed the
  screen; `supported` reads "stated by sources". LLM selection page: the hints of a local service (install Ollama or
  LM Studio, no key needed, Ollama's `num_predict` and context length) show only for Ollama or LM Studio; no delete
  button for LM Studio or a hosted service (OpenAI, Open Router, Anthropic); fieldsets no longer widen the page beyond
  the screen; the German page translates the script's status, button, table and dialog texts and the endpoint's error
  kinds. Offline UI tests `knowledge-mobile-ui-test.mjs`, `llm-selection-offline-ui-test.mjs`.
- Knowledge graph, extraction rules for pages read from now on (schema stays 9, extractor versions `jsonld/6` and
  `rule/7` and the vocabulary hash unchanged, no re-read of stored pages, `RELATION_RULES` stays 5): a navigation or
  footer label ("Bildergalerie", "Showroom", "Kontakt"), a kind of organisation ("Banken", "Versicherungen") and a
  plural noun are no organisation in a partner, reference or customer list; a list on lines without a legal name or
  an institution keeps only marked brands ("DHL", "PayPal", "3M"); a role word of the vocabulary ("Hersteller") is a
  topic of the page, never an offered service (the text-fit signal of the correction automation counts topics as it
  counts categories). JSON-LD: a node under `brand` or `manufacturer` is never the site's operator by its own `url`,
  gets no social profiles and, without an `@id`, one identity per host by its name (`ld_id` `brand:<name>`); a brand
  under an organisation's `brand` that is not the organisation's own (no shared name, no own domain) supplies the
  organisation (`supplier_of`) instead of being its brand. Production cases of 19 October 2026 as regression tests
  with their host names (`KgProductionCasesTest`).
- Knowledge graph, read side (no data change): every organisation carries a `role` (`operator`, `brand`,
  `manufacturer`, `generic`) in the object list, the object view and relation items; the business view lists brands
  and manufacturers apart from partners and customers, hides relations to entries without a proper name
  (`relations.hidden_generic` counts them; their own object view keeps every statement) and the quality
  `supported` is shown as "stated by sources" with a tooltip that nobody verified it; `brand_of` reads "is listed
  as a brand of". Errors already stored (the organisations "Bildergalerie", "Showroom", "Banken", the service
  "Hersteller", the brand "SCHIMMEL" as a brand of the dealer) stay physically in the graph until their pages are
  crawled again; a targeted cleanup is documented, not run (docs/SCOUTRO_KNOWLEDGE_GRAPH.md, section 35).

## 0.11.4 / 1.942-scoutro.38 — data quality programme (R1–R4) and website technologies (R5), one update from 0.10.9

Release candidate on `eac0d2e97`; not published. One update from 0.10.9: knowledge graph schema 6 → 9 at the first
start with one copy, then one rule-based re-read of every page without a model. 0.11.0–0.11.3 are not released
separately; the entries below marked "not released" are all part of this release.
[Release, upgrade and rollback](docs/SCOUTRO_RELEASE_0.11.4.md).

- Website technologies (Scoutro R5, not released; knowledge graph schema 9): the signatures of
  `defaults/parser.tech.properties` (WordPress, Elementor, Elementor Pro, Yoast SEO, Yoast SEO Premium, WP Rocket, Google
  Tag Manager, Pardot; Google Analytics for comparison) read a page's technical markup - generator, script and stylesheet
  paths, iframes, inline code, comments; never its text, links or code shown as text - through YaCy's HTML evaluation
  into the new index field `website_technology_sxt` (rule version, element, excerpt). The graph keeps them as
  `website_technology` statements about the site's operator (tier 1, extractor `technology/1`): a website observation,
  never internal use, an offer or a collection; an edition only from its own signature, a version only from a generator
  or the product's comment. A changed plugin with the same text is read again; pages without technologies keep their
  hash (no re-extraction at the upgrade), the LLM tier never sees the markup. Archived as observations when they
  change (schema 9; the matching ignores them); WP-E assessments apply unchanged. The business view lists them in a
  section of their own. No backfill: technologies appear with future crawls. Switch `scoutro.kg.technology.enabled`
  (default on). `Evaluation` names a rule version, keeps where a subject matched, skips an unknown element instead of
  failing and lets DATA/SETTINGS replace a default model. See [website technologies](docs/SCOUTRO_WEBSITE_TECHNOLOGY.md).
- Correction automation of collection assignments (data quality programme WP-H, not released, **off by
  default**): modes off/simulate/propose/apply (`scoutro.collections.autocorrect.mode`). A correction needs two
  independent origins against the current collection, one with a structured or text-fit signal; the website's own
  signals are one origin, OSM or an LLM verdict never suffice, absences and crawl errors are no signals; manual
  decisions always win. Fingerprint, hysteresis, daily limit, breaker. The knowledge graph computes the structured
  and the text-fit signals (the categories the rules read as offered on the domain's pages, through every
  collection's vocabulary, no model); Discovery reports its stored LLM classifications and OSM matches while the
  automation is on; signals count by their source (one source system, copies with their origin). Apply acts only
  after a statistical acceptance on a random sample: every drawn case reviewed, 299 reviews and a one-sided 95 %
  Clopper-Pearson bound of 0.99 by default (the 95 % level is an interim stage only), then an audit of the
  automatic corrections. Review page under Settings > Collections. Routes `/v1/collections/autocorrect*`
  (administrator). See [autocorrect](docs/SCOUTRO_COLLECTION_AUTOCORRECT.md).

- Rule-based review of stored LLM facts (data quality programme WP-G, not released): `GET|POST /v1/kg/tier3-review`
  applies the current rules to tier-3 evidence without any model request (prices quoted as benefits, donations,
  subsidies or unclear amounts; prices without an amount; vocabulary facts the page's vocabularies do not contain).
  Dry run by default, resumable steps; applied findings are automatic assessments (revocable). See
  [tier-3 review](docs/SCOUTRO_KG_TIER3_REVIEW.md).

- Extraction semantics (data quality programme WP-F, not released; knowledge graph schema 8, vocabulary 4,
  extractors jsonld 6 and rule 7): `price` is only an offer price; statutory benefits, donations, subsidies and
  unclear amounts are `monetary_amount` with a `role` (one deterministic classifier for JSON-LD, rules and the LLM
  tier, applied to cached LLM answers too, LLM extractor version unchanged). A price valid from a later date is
  `not_yet_valid`. JSON-LD `seller`/`offeredBy` offer a product, `manufacturer` is `manufacturer_of`, a product's
  `brand` is `has_brand`; a priced product without seller is the declared operator's own offer (confidence 0.6).
  Outside services and prices pages a category needs an offer cue, otherwise it is a `topic`. Prices and amounts are
  archived observations; an identity merge keeps the evidence's source revision. The new versions re-read tiers 1
  and 2 once (no model). The business view shows the amounts that are no price with their role (`amounts`). Two
  identity changes are switched, **off by default**: `scoutro.kg.identity.productUrl` (a service joins the one with
  the same own product page and the same name) and `scoutro.kg.identity.providerServiceKey` (the service of a
  provider named by JSON-LD `provider` or the LLM tier joins that provider's service); switched on, every page is
  read again once with the rules. `POST /v1/kg/identity-preview` shows their effect on one domain in a rolled-back
  transaction (nothing written, no model). See [extraction semantics](docs/SCOUTRO_KG_EXTRACTION_SEMANTICS.md).
  Fix: the order to re-read every page after new extractor versions is stored (`kg_meta.reextract_pending`) until
  that re-extraction completed; a stop before (an upgrade whose first start ended early) lost it before, and the
  pages kept their old reading.

- Fix: a start killed during the copy before a schema upgrade left `backup/graph-*-before-upgrade.db.partial` (as large
  as the graph) until the next regular backup; the next upgrade start now removes it (`upgrade.removedPartial`).
- Assessments of graph facts (data quality programme WP-E, not released; knowledge graph schema 7): an
  administrator withdraws or reclassifies the evidence of one source, host or domain for a predicate (optionally
  value, subject, tier) after a preview; the same fact from an independent source stays. Withdrawn evidence is copied
  field by field, dependent derived industries go along, archived observations become `withdrawn`/`corrected`. The
  publisher holds covered claims back across re-extraction, the LLM cache and recrawls; a new source revision marks
  the assessment for review. Revoke restores the evidence exactly. Rebuilds carry assessments, backups contain them,
  a full reset keeps them. An operator statement (`assert`) adds a missing fact for one source with a quote that must
  be in the indexed text: evidence of tier 4 (kind `operator`) that counts as stated, survives re-extraction, purges
  and rebuilds, is never withdrawn by a rule and marks itself for review when the source changes (`kg_evidence` is
  rebuilt once by the schema step to allow tier 4). New routes `/v1/kg/assessments*` (administrator only) and an
  **Assessments** view on the knowledge graph page. Rollback to an earlier build needs the upgrade copy taken before
  schema 7. See [assessments](docs/SCOUTRO_KG_ASSESSMENTS.md).

- Knowledge graph on a collection move (data quality programme WP-D, not released): when only a page's collections
  change and with them the vocabulary context, tiers 1 and 2 read that page again (rules, no model) and the LLM's
  categories, industries and audience segments the new vocabularies do not contain are withdrawn (history kept);
  relations, names and identities stay. A page skipped as `not_selected` gets its first enrichment when it enters an
  LLM collection; a move alone never asks the model. New settings `scoutro.kg.llm.maxRequestsPerDay` (daily request
  cap, off by default) and `scoutro.kg.llm.weight.<collection>` (scan share); status `llm.dailyRequests`,
  `llm.weights`, `sync.processed.rescopedExtractions`. No schema change, no global re-extraction.
  See [collection move](docs/SCOUTRO_KG_COLLECTION_MOVE.md).

- Discovery and collection decisions (data quality programme WP-C, not released): a pair refused by a decision or a
  collection conflict waits (`deferred`) instead of being tried in every batch; such refusals are definite outcomes,
  never unknown starts; OSM candidates keep the matching rule and tags (`osm_match`); `classify` finds the pages of a
  moved domain; the agent bridge reads the runtime profiles. No change to the state file version.

- Durable collection decisions (data quality programme WP-A, not released): a decision fixes the collections of a
  domain, host or path; every index write (all crawl paths, WorkTables replays, the recrawl job, error documents)
  follows it, so a corrected wrong assignment is never restored by a crawl. The fallback collection `sonstige`
  (`scoutro.collections.fallback`) takes already crawled pages only through a decision, never a new crawl. Fail-safe
  files (checksums, backups, journal, marker): with unreadable decisions index writes and crawl starts are refused
  until an administrator recovers them. New routes `/v1/collections/decisions*`; reassign records its moves as
  decisions; crawl starts answer `collection_decided` / `collection_fallback_only`; Discovery no longer refuses a
  decided multiple assignment. No schema change, no re-extraction, no LLM request.
  See [collection decisions](docs/SCOUTRO_COLLECTION_DECISIONS.md) and the
  [programme](docs/SCOUTRO_DATA_QUALITY_PROGRAM.md).

- Knowledge graph quality metrics and a derived facet without `read_timeout` (data quality programme WP-B, not
  released): new administrator route `GET /v1/kg/quality` with counting units (names, explicit/derived/missing
  industries, providers, prices without provider, duplicate candidates, frequent service names, evidence by tier,
  empty excerpts; merged entities excluded). The derived projection reads in chunked read transactions with SQL
  filters and computes an origin's suggestion groups once; facet counts are cached per data version. Same results,
  no schema change. See [quality metrics](docs/SCOUTRO_KG_QUALITY_METRICS.md).

## 0.10.9 / 1.942-scoutro.33 — patch: service offer evidence before publication

Release candidate stacked on application PR #73; not published.
[Release, upgrade, rollback and acceptance](docs/SCOUTRO_RELEASE_0.10.9.md).
The original heading/list review findings are closed. The additional standalone
price/provider finding remains **open and explicitly deferred**; no further
price-evidence or provider-check change is included.

- Service names proposed by the LLM need independent source offer evidence;
  flat navigation and boilerplate no longer inherit arbitrary earlier offer
  headings or type themselves through words in their names. Explicit menu
  offer lists and services supported by content remain valid.
- `offers` additionally checks the named provider's offer. Publication
  preparation applies the same checks to cached subsets and omits dependents
  of rejected services. New diagnostic: `claim_offer_not_stated`.
  See [service offer evidence](docs/SCOUTRO_SERVICE_OFFER_EVIDENCE.md).
  Prompt, model selection, extractor version and existing graph data are unchanged;
  no automatic re-examination or rollout is included.
- Offer lists require the heading's provider binding and inherit its negation;
  mentions of third-party offers and denied lists cannot publish a positive
  operator offer. Prices in a denied list cannot bypass the check. Genuine
  positive lists remain supported. This is not included in published 0.10.8;
  see the [next release/package handoff](docs/SCOUTRO_SERVICE_OFFER_RELEASE_HANDOFF.md).

## 0.10.8 / 1.942-scoutro.32 — patch: the quality check with a fixed baseline and a diagnosis of each reference page

Patch of the installed 0.10.7. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.8.md).
Only the quality check of the LLM selection changes (evaluation 3, diagnosis
1). Knowledge graph schema stays **6**, the extractor identity of tiers 1 and 2
(JSON-LD 5, rules 6), the relation rules 5, the LLM extractor version
(`llm/4`), the default prompt and every setting stay: no re-check, no
re-extraction, no LLM request by the upgrade. Results of evaluation 2 are kept
unchanged and shown as stale. Integrates #71.

### fix: a fixed baseline of the quality check, and a diagnosis of each reference page (evaluation 3)

- **Baseline.** Which expected statements the rules give is decided from tiers 1 and 2 alone, before the answer is
  read. Evaluation 2 looked at the rules only when the model had no hit, so a model that repeated a rule statement
  had it counted as its own (stored runs: the own job advertisement's `employment_type full_time`, expected 1 / given
  2 in one run, 2 / 1 in the other). A repetition is now counted on its own (`repeatsRules`), not rated.
  `QualityBaselineTest` was red before (expected 2, given 1 with the repetition).
- **Diagnosis (version 1).** Each reference page keeps, bounded and without keys, the model's answer, what the
  validator accepted and every item it dropped with its reason, and what the publication would take; cut or
  omitted parts are marked. Only the check's own result holds it; the knowledge graph stores no answer.
- **Where a missing statement went.** The reason of exactly that item (never the answer's other reasons); the
  statement, the verbatim quote, the names in it, the types and the assignment checked apart; *stated otherwise*;
  *not stated* only when every answer was read and none was cut off, otherwise *cause not traceable*.
- **Earlier results** are kept unchanged in `archive/` and listed; a result of evaluation 2 shows its *not stated*
  as *cause not traceable*.
- **The reason of exactly this item.** The validator carries each item's position in the answer into its sample; a
  drop is attributed only by that position, never by kind, predicate and quote (two items can share them, and a
  sample keeps only the start of a quote). Unclear: `reasonAttributed` false.
- **No key in any field.** Every string of a result, field names included, is scrubbed before it is stored, and
  again when the API shows a stored or an earlier result; archived files are only read.
- **Counter-checks** of the stored runs' deviations with mock answers (`QualityDiagnosisTest`): the job portal's
  employer, the agency's position, software used internally as a facility, offers and prices. No validator or model
  rule changed.

## 0.10.7 / 1.942-scoutro.31 — patch: the end of the re-check, the advertisement of a position's page, LLM entity types, the log report's window, a quality check of models

Patch of the installed 0.10.6. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.7.md).
Knowledge graph schema stays **6**, the extractor identity of tiers 1 and 2
(JSON-LD 5, rules 6), the LLM extractor version (`llm/4`) and every setting
stay: no global re-extraction. The upgrade closes the re-check of the rules 4
that 0.10.6 left without its end, without extracting a page for it, and then
extracts again, once, only the pages with a job or an advertisement hint
(relation rules 5, scope `jobs`). The compiled-in default prompt has a new
hash; done documents are not read again. Integrates #67, #68 and #69.

### fix: the end of the relation re-check (C29) and the advertisement of a position's page (C32, relation rules 5)

- **The end of the check (C29).** Production ran 0.10.6 without a restart; the
  full check published all its pages, nothing was open or failed, and its end
  (`sync.relationRecheckInfo.done`) was never written. A job the LLM tier read
  on an old page while the check ran put that page into the check's selection
  (the LLM tier does not touch `processed_at`), so the last page did not end
  it. The selection now counts only evidence published before the check
  started: fixed at the start, it only shrinks. The running process also ends
  a check whose selection empties without a page of it (looked at every five
  minutes while that is so). A check whose pages were all published while its
  end is missing — the graph 0.10.6 leaves — ends at the first start without
  extracting any page again; start, scope and page count stay; the end and its
  event are written once. No rules version change, no new check, no LLM
  request, no crawl; refused writes, failed pages and crashes keep the check
  open as before.
- **Correction (C32).** "Zur Verstärkung unseres Teams suchen wir Dich" is a
  neutral phrase of the tests, never the wording of the reported pages; they
  say "Bei uns wirst Du." and "Bei uns gestaltest Du …", which the rules read
  ("bei uns"). Their employment type stays unknown, as is correct.
- **The advertisement of a position's page (C32, relation rules 5).** The
  measured page of a position has its title line at 18, a long navigation and
  the menu of the positions, the advertisement's headings at 6,308 and 6,426,
  "Bei uns wirst Du." at 7,075 and the application call at 11,328. The rules
  read the title line as the advertisement: its window ended at the menu, so
  the job had no employer. Two causes: only the first 30 occurrences of a
  title were read, and a breadcrumb right before the heading made the heading
  an entry of a list. Now every occurrence is read (at most 400). The
  advertisement is the occurrence followed by sentences of its own text, not
  the longest one, and its evidence starts at its heading. A repetition of
  the title without its specialisation is the same position. The
  advertisement ends at the next title of another position or of a list,
  without the navigation labels before it; the bound of 6,000 characters is
  unchanged. A menu or footer label ("Unser Team", "Karriere bei uns")
  declares no employer, and a company named as the hirer that is not the
  operator (a job portal) makes the operator neither employer nor recruiter.
  The lead of a list is read after its menu. The operator's identity is
  unchanged: the company's name inside the advertisement does not make it.
  The upgrade closes the check of the rules 4 that 0.10.6 left without its
  end, without extracting its pages again
  (`sync.relationRecheckInfoBefore`). It then extracts again, once, the pages
  with a job or an advertisement hint (rules 5, scope `jobs`). No global
  re-extraction, no LLM request, no crawl. Details:
  [docs/SCOUTRO_KNOWLEDGE_GRAPH.md, 31.6 and 32](docs/SCOUTRO_KNOWLEDGE_GRAPH.md).

### fix: the type of an LLM entity, the log report's HTTP 400, the provenance of LLM evidence

- **A service needs an offer, a job an advertisement.** The LLM tier accepted every entity whose quote held its name. So:
  - a page's sidebar tools ("Rechtschreibprüfung", an image list) became services;
  - a team in a contact text ("Our service team …") became the service "Service team";
  - a team member's role became a job.

  The validator now refuses three kinds of entity, each counted under its own reason:
  - a service named as a team, a department or staff;
  - a service without an offer in its quote, its heading, an offer statement or a price;
  - a job without an advertisement.

  Kept: services listed under their heading in a navigation, an offered spell check, a job advertisement and a software
  product sold. The integration with the quality check found that only the infinitive "verkaufen" counted as an offer, so
  "Die … GmbH verkauft MusterText Pro" lost its product; "verkauft", "vertreibt", "vermietet", "sells", "selling" and
  "sold" are offers too.

  The default prompt says so too. A new prompt reads no document again. Evidence accepted before stays; a reviewable cleanup
  plan is documented. Details:
  [docs/SCOUTRO_KNOWLEDGE_GRAPH.md, 33.1](docs/SCOUTRO_KNOWLEDGE_GRAPH.md).
- **The log report's call fits the model's window.** The log lines alone used to be sized to the window minus the output cap
  at four characters per token. With `num_ctx` 131,072 and `max_tokens` 65,536 that made about 263,600 characters, which a
  strict endpoint refuses together with the cap; this is the likely cause of the production HTTP 400s, still a hypothesis.
  - The whole call is now planned: template and instructions included, log lines at 2.5 characters per token, a margin of
    5 %, the configured cap (lowered only where a configured window cannot hold it).
  - Lines that do not fit are omitted visibly: warnings and errors first, then the newest lines, with the count in the prompt,
    the report and the log line.
  - A call that cannot fit is not sent.
  - No model-specific rule, no retry.
- **HTTP errors of a model endpoint name their reason.** The error body is read, at most 16 KiB. The message adds the
  provider's code, the rejected parameter, a router's upstream provider and up to 300 characters of the provider's message. It
  never includes the prompt, the request, a router's raw answer or a key.
  - The log report's lines name the function, service, model, prompt size, estimated tokens, output cap, the window Scoutro
    assumes and whether they exceed it.
  - The knowledge graph's `lastError` names the status and the provider code.
  - No parameter was removed and no fallback was added.
  - A provider's message on the next failure confirms or refutes the context overflow (33.2).
- **Provenance.** The time axes of evidence and observations are documented: which time says what, and that no time names a
  model (33.3).
  - A model switch between reading the selection and admitting a request now defers it.
  - The model and provider an endpoint says it served are counted in `llm.context.measured`.

### feat: quality check of a candidate model for the knowledge graph

- **Quality check of a model for the knowledge graph** (LLM selection, docs/SCOUTRO_LLM_QUALITY_CHECK.md).
  A candidate is checked explicitly against ten versioned, invented reference pages, read exactly as the
  LLM tier reads a page (its client, active prompt, chunks, budget, validator and publication preparation)
  but without publishing: correct, missing and wrong statements, wrong types and relations, unfitting
  evidence, API, schema and validator errors, cut answers, calls with retries, duration, tokens and an
  estimated cost, each deviation with its passage, expectation and actual statement; no overall score.
  Each page lists what a correct reading must state, may state besides (allowed) and must not state. A
  statement the validator accepted that the test set neither expects, allows nor forbids is listed as not
  rated, and the result is then `passed_with_unrated` ("No deviation, but accepted statements not rated"),
  never a plain pass. Scope and an estimate of the cost are shown before the start; every cost is an
  estimate (2 characters per token, `max_tokens`, the price as given), no guaranteed maximum. Calls
  (retries included), tokens and the estimated cost are capped; an unknown cost must be accepted
  explicitly; a run can be cancelled. Results keep their provenance (model, served
  model and provider, parameters, prompt, schema, validator, rules, test set) and become stale on a change,
  without a new run. Choosing or checking a model activates nothing: the knowledge model changes only after
  a confirmation. The check writes only its own result (`DATA/SCOUTRO/llm-quality/`).

## 0.10.6 / 1.942-scoutro.30 — patch: the employer an advertisement declares, the employment type it states, one job per position page

Patch of the installed 0.10.5. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.6.md).
Knowledge graph schema stays **6**, the extractor identity (JSON-LD 5, rules 6)
and every setting stay: no global re-extraction. The upgrade extracts again,
once, the pages with a job of any tier or a job-ad hint (rules version 4,
scope `jobs`) where the check of 0.10.5 is recorded as complete; otherwise the
full check of relations, jobs and hints, once. No LLM request, no crawl.

- **The employer an advertisement declares.** Declarations such as "wir
  suchen", "bei uns", "Werde Teil unseres Teams" or "wir stellen ein" (phrases
  of the tests, not the wording of the reported pages; correction above)
  in the advertisement's own text make the site's operator the
  job's employer, with that sentence as evidence. Menu, footer ("Jobs bei
  uns") and the domain declare nothing; another organisation of the page is
  not who "wir" is. "Für unseren Kunden/Mandanten …": the operator recruits
  (`recruiting_organization`), the employer stays unknown.
- **The employment type the advertisement states.** Not from requirements
  ("Erfahrung als Freelancer", "abgeschlossene Ausbildung"), compounds or
  neighbouring positions; a type stated anywhere in the advertisement ("Wir
  bieten: … in Vollzeit") counts. No default: an unstated type stays unknown.
- **One job per position page.** The JSON-LD posting of a position's page and
  its advertisement are one job when nothing contradicts it (another page,
  employer or place keeps it apart); a posting title that is the company's
  name is no job title. Contradicting statements stay side by side with their
  own sources (`full_time` from JSON-LD and `freelance` from the text); none is
  chosen. A short company name that links the site's own domain (`url` or
  `sameAs`) is the operator, one organisation with its full name.
- **JSON-LD references keep their kinds:** nodes that share an `@id` are no
  longer lost or mixed up.
- **The re-check ends in the running process.** Status
  `sync.relationRecheckInfo` (`rules`, `scope`, `pages`, `since`, `done`,
  `open`, `failed`, `failedPages`) is readable without the event log; `done` is
  set with the last page, without a restart; a refused write or a failed page
  keeps the check open. The LLM count of the check before stays readable
  (`sync.relationRecheckLlmJobsBefore`); the LLM tier's evidence is unchanged.

## 0.10.5 / 1.942-scoutro.29 — patch: derived/matching no longer refused at the WAL limit; a careers page has the jobs it advertises

Patch of the installed 0.10.4. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.5.md).
Knowledge graph schema stays **6**, the extractor identity, the WAL limit and
every setting stay. The upgrade publishes the pending matching-policy notices
in bounded writes and extracts again, once, only the pages with relations,
jobs or job-ad hints of the rule tier and those with LLM-tier jobs (event
`relation_rules_recheck`, rules version 3); no LLM request, no other page.

- **Derived/matching runs again.** A changed matching policy wrote one feed
  notice per stored contribution in a single write whose estimate exceeded the
  WAL limit (87,764 contributions ≈ 85.7 MiB > 64 MiB), so it was refused about
  twice a second and every derived pass ended with `write_refused`. The notices
  are now published 2,000 contributions per write, resumable.
- **A careers page has the positions it advertises as jobs, not its menu.**
  The culture or benefits page of a careers section no longer has the open
  positions of its menu as jobs (nor their employer or application route); a
  position is one job from its advertisement, with its full title including
  the specialisation ("… (m/w/d) Finance"); a changed menu keeps the job.
- **Employment types and memberships.** "Internationale" or "Internet" name no
  internship; "Freiberufliche …" in a title is freelance. A department
  ("Mitglied des Einkaufs") or a person in a role ("eines Beraters als Mitglied
  des …") is no membership of the page's organisation.
- **Status "Extracted from source"** (*Aus Quelle extrahiert*) instead of
  "confirmed" in the network and service lists, with the note that no human
  review is implied; confidence and number of sources stay separate.
- The LLM tier's job evidence of the re-checked pages is counted
  (`sync.relationRecheckLlmJobs`), not changed.

## 0.10.4 / 1.942-scoutro.28 — patch: a list of relations ends with its sentence

Patch of the installed 0.10.2 that contains 0.10.3 (published, not rolled out).
See the [release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.4.md).
Knowledge graph schema stays **6**, the extractor identity and every setting
stay. The upgrade extracts again only the pages that carry a relation of the
rule tier, once (event `relation_rules_recheck`); no other page.

- **A list of relations ends with its sentence.** After "Unsere Partner: Alpha
  Systeme GmbH und Beta Logistik AG." the next sentence "Muster Software GmbH,
  Musterstraße 1" (the imprint) was read as a third partner, so a company
  could become a partner of itself; the same for customers, references,
  memberships and the other lists. A full stop now ends the list; a list on
  lines goes on, and the full stop of `Inc.`, `Ltd.` and other abbreviated
  legal forms ends no sentence.
- **The relation re-check of 0.10.3 knows the version of the rules**
  (`kg_meta.relation_recheck_rules`): an upgrade from 0.10.2 checks the pages
  with relations of the rule tier once with all fixes; an installation of
  0.10.3 checks them once more.

## 0.10.3 / 1.942-scoutro.27 — patch: the knowledge graph sync no longer stalls; no partners from consent banners; hide a collection or delete its pages

Patch of the installed 0.10.2. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.3.md). Knowledge
graph schema stays **6**, the extractor identity and every setting stay. The
upgrade extracts again only the pages that carry a relation of the rule tier
(event `relation_rules_recheck`, once, at low priority); no other page.

- **The knowledge graph sync no longer stalls (0.10.2 regression).** Two
  gender markers in one sentence of a careers page ("Buchhalter (m/w/d) oder
  Controller (m/w/d)", page text without line breaks) gave the second job
  title a start before the end of the first, so the text of the first
  advertisement had a negative length: `IndexOutOfBoundsException: start > end`
  and `StringIndexOutOfBoundsException: Range [x, y)`. A job title now never
  reaches back over the marker before it, and a joining word (und, oder, bzw.,
  sowie, a slash, comma, & or +) is no part of it.
- **One failing page no longer holds up the others.** A runtime error while
  extracting a page left it at the head of the sync queue without counting an
  attempt, so every step took it again and nothing behind it was published
  (`sync.processed.published` stood still while `extractions` rose). Such a
  failure now counts against the page alone: retried with backoff, after five
  tries dropped with event `doc_failed` (`<id>: extract_failed`, logged once with
  its trace) and read again with its next change, as other failures of a single
  page already were.
- **No partners from consent banners.** The banner text "Wir geben
  Informationen zu Ihrer Verwendung unserer Website an unsere Partner für
  soziale Medien, Werbung und Analysen weiter" made *Werbung* and *Analysen*
  partner organisations of the site, on every page of a site with that banner.
  A relation marker in a consent sentence (cookies, consent, tracking, social
  media, "Werbung und Analysen", "use of our website") gives no relation; a
  list marker followed by a preposition ("an unsere Partner für …", "im Raum
  …") opens no list; common words (Werbung, Analysen, Marketing, Medien, …)
  are no one-word brand in a list. Real partner lists stay. The pages already
  read with relations of the rule tier are extracted again once
  (`relation_rules_recheck`; `sync.relationRecheck` counts the pages left), so
  the wrong partners leave the graph without a global re-extraction.
- **Hide a collection or delete its pages (Dashboard "−").** The dialog lists
  every collection with its page count and says what happens before anything
  changes: an empty collection created in Scoutro is removed as before; a
  collection with pages is **hidden** (`POST /v1/collections/{id}/hide`): it
  leaves the dashboard and every choice, the knowledge graph stops reading it
  (switched off, its data stay) and its pages stay in the index. **Also delete
  its pages from the index**, confirmed by typing the collection id, deletes
  the pages that belong to no other collection (`POST …/{id}/delete-pages`,
  irreversible); a page that also belongs to another collection stays and the
  collection is then hidden. Hidden collections are listed below the cards
  with **Show again** (`POST …/{id}/show`). Not while a Discovery profile, an
  account, agent, guest access or running crawl uses the collection (the push
  API's profile `push_<collection>` crawls nothing and no longer counts as a
  running crawl, so a collection filled through the push API can be hidden or
  removed). Kept in
  `DATA/SCOUTRO/collections-hidden.json`; administrator only, never an agent or
  MCP tool; audited as `api.collections.hide`, `.show` and `.delete-pages`.

## 0.10.2 / 1.942-scoutro.26 — release candidate: service categories, prices one by one, software hints of job advertisements

0.10.1 was published but not rolled out; 0.10.2 contains all of it and is the
upgrade target of an installed 0.10.0. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.2.md).

Upgrade from 0.10.1 (from 0.10.0 the steps of 0.10.1 below come first):
knowledge graph schema stays **6**, the extractor identity stays the same and
the upgrade changes or adds no setting. Collections without job objects read the software hints of their
job advertisements from then on: the first start gives the event
`job_reading_changed` and one targeted reconcile that extracts only their job
pages again (`sync.reconcile.jobRecheck`); no other page, no PDF, no download.

- **Service categories that explain themselves.** The category lists of
  Services, Compare and the new Prices view say why they are empty: the read
  failed (with its code), the collection has no vocabulary profile (with how
  to assign one), or no visible page states a category yet. `kg/facets`
  answers `counts=false` quickly for the selects and names the profile of
  each visible collection (`profiles`); derived counts are read on their own
  (`derived_error`). The page keeps the values for at most a minute, never
  fills a select with the reply of a former collection, and drops a chosen
  category on a collection switch. Nothing depends on collection names.
- **Prices one by one.** "With a current price" is a link to the new Prices
  view and `GET kg/services/prices` (agent grant `kg.read`): every published
  price of a provider's own service, exactly as published, with provider,
  currency and unit, conditions, date and source; filters for status
  (current, conflicting, outdated, uncertain, all), name and category, also
  without a category; 25 per page. The count and the list use one status
  rule (the collection's price age, expiry, conflicts) and the same rights;
  `kg/services` adds `with_any_price`. No average, no conversion, no mixing of
  providers.
- **Software hints of job advertisements.** A fourth job policy, *Read
  software hints from job ads* (`scoutro.kg.jobs.signals.<collection>`, on
  unless switched off), keeps the software and system mentions of an
  advertisement for its declared employer, also without job objects and
  whatever the job display says. Internal use, required or desirable
  competence and client work stay apart; a requirement is never a proof of
  own use, of a purchase or of a need. An intermediary's advertisement, one
  without a declared employer and one with several employers give no hint.
  The company view shows them as **Software and systems** with context and
  source. Matching uses them only under *Use stored job signals for
  matching*, a requirement alone stays weak. The labels and help of the
  three former switches now say what they do (*Extract jobs as objects*,
  *Show job objects*); explicit settings are kept. A changed policy re-reads
  only the job pages of the collection (`recheckJobs`).
- **Tests:** `ServicePricesTest`, `JobAdHintsTest`, `CompanySystemsTest`,
  `JobReadingHashTest`, additions to `SyncServiceTest`, `MatchingTest`,
  `KgCollectionSettingsTest` and `AgentCatalogTest`; browser tests
  `knowledge-services-prices-ui-test.mjs` and
  `knowledge-jobs-systems-ui-test.mjs` (EN/DE, phone and desktop).
  Details: docs/SCOUTRO_KNOWLEDGE_GRAPH.md, section 29.

## 0.10.1 / 1.942-scoutro.25 — release candidate: Discovery recovery, collections, process display, LLM coverage

Upgrade from 0.10.0: knowledge graph schema stays **6** and no page is
extracted again. The first start carries the former collection defaults once
into `DATA/SCOUTRO/knowledge/vocabulary/000-migrated-collections.json` and
records `scoutro.kg.migration.collectionProfiles`, the only key it adds to
`yacy.conf`; the extractor identity stays the same. The two new LLM settings
are optional and keep their defaults; long pages read before are audited and
read on at low priority. Access mode, cookie and sign-in limits are unchanged.
A Discovery batch blocked by an unconfirmed start stays blocked until an
administrator defers it. Rollback to 0.10.0: let an open batch with a deferred
start complete first, pause the job whose website was deferred and keep the
migrated vocabulary file. See the
[release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.1.md).

- HTML parser: a single stray quote or `<` no longer drops all text after
  it from the indexed text (`text_t`). A quote opens an attribute value only
  after `=` (`alt=Peter's` and `'Peter\'s'` end their tag); a `<` not
  followed by a letter, `/`, `!` or `?` is text (`a < b`, `3<5`); the
  content of `<script>` and `<style>` is read as raw text up to its end tag,
  so `<`, quotes or a `// don't` comment in code no longer swallow the page
  text after it, and a JSON-LD block with a `<` in a string is captured
  intact. Script code is no longer part of the text of an enclosing link or
  heading. `&lt;` and `&gt;` in text are decoded after the tags are
  stripped, so they no longer cut the rest of the text. A page with a few
  stray control characters (at most 8, at most one per 100 characters) is
  parsed with them read as spaces instead of being rejected as binary;
  binary data is still rejected. What is crawled and fetched is unchanged.
  Pages already indexed benefit after their next recrawl; no recrawl is
  triggered.

- Knowledge graph, collections: Scoutro no longer names collections. The
  shipped `categories.json` maps none, and no collection gets a vocabulary or
  facility kinds of the LLM tier by its name: a vocabulary (care, coaching,
  software, construction or an own one) is a profile the operator gives a
  collection (Settings, `scoutro.kg.vocab.<collection>` or a vocabulary file),
  and it brings its facility kinds (`llm_kinds`, replaced by
  `scoutro.kg.llm.kinds.<collection>`). An existing installation keeps the
  collection defaults earlier versions shipped: the first start writes them
  once into `DATA/SCOUTRO/knowledge/vocabulary/000-migrated-collections.json`
  and records `scoutro.kg.migration.collectionProfiles`; the extractor
  identity and the LLM cache keys stay the same and no page is read again
  (docs/SCOUTRO_KNOWLEDGE_GRAPH.md 28). No new setting is needed.

- Knowledge graph, LLM tier (follow-up of the 0.10.0 coverage analysis,
  docs/SCOUTRO_KNOWLEDGE_GRAPH.md 27): a queue item is never dropped while
  its page is still to do (a page left unconfirmed is retried with a backoff
  and then shown as `input_unconfirmed`); every LLM collection has its own
  resumable scan with an equal share of each refill and a revisit behind it,
  so a late collection is not left behind and pages that became to do again
  are found without a restart; a queue item waiting two hours is claimed
  before newer higher-priority ones. Every request is planned against the
  model's context window with an answer reserve
  (`scoutro.kg.llm.answerReserveTokens`, 1,200): a large list of known
  entities is cut to those the chunk names and as many others as fit, a
  chunk is split or the page is shown as `context_budget` instead of
  sending a request that does not fit; `num_ctx` is sent on Ollama's native
  path where `ai.service_num_ctx` is configured; otherwise the window
  Ollama reports for the loaded model (`/api/ps`, read-only, not sent) is
  used before the assumed 4,096. A long page reads its own content before
  navigation that recurs on its host (moved, never removed; never asked once
  the content is read), and is read to the end of its content in passes of
  at most `scoutro.kg.llm.continuationChunks` (5) requests at low priority,
  in the layout of its first reading, with a small progress row per page
  (positions, no text); `extract.maxStatementsPerDoc` holds over all its
  readings, a failed pass is tried again after one and two hours, and the
  rest shows as `text_cut` only after three failed passes, at the statement
  limit, for a legal page or with continuations off. Pages read before this
  version are audited once, 20 per scan pass, and a long one is read on from
  where it stopped, never from its start. A page whose text is missing
  (under 200 characters of its own while its HTML has 20,000 bytes or more,
  or a text asking for JavaScript) is marked `text_missing` and counts as
  not covered. The known entities are offered once per type and name, the
  declared operator first; a relation of an entity to itself is refused and
  counted, a claim about a dropped entity counts as `claim_entity_dropped`,
  and an organisation with a legal form joins the declared operator; the
  prompt and the validator's rules are unchanged. Up to 500 refusal samples
  without person names or contact data are kept in memory only (20 per
  reason, 128 KiB, 7 days; `GET /scoutro/api/v1/kg/llm-refusals`,
  administrator). A page published before schema 4 is confirmed with the
  input hash it was published with. New status blocks `llm.selection`,
  `llm.context`, `llm.continuation`, `llm.documents.coverage`,
  `llm.refusalSamples`, `llm.storage`, `llm.backlog` and counters (queue
  wait, intake, retries). No schema change; the two new settings are
  optional and not written to `yacy.conf`; no page is read again from its
  start.

- Discovery: an administrator can defer an unconfirmed crawl start that
  blocks all Discovery batches (`needs_review`, `submitted_unknown`, no crawl
  profile with its marker) on the Discovery page (**Defer start (outcome
  stays unknown)**) or with `POST /scoutro/api/v1/discovery/attempts/{id}/defer`.
  The crawl profiles are checked again first; the outcome stays unknown and
  is never recorded as not submitted; the website is held and never started
  again by itself (also not by retry, recrawl or the command line
  `--force`); accepted crawls of the batch are kept and other jobs continue.
  The decision (who, when, evidence) stays with the attempt, in the job's
  `held_attempts` and in the candidate state; a crawl with the marker that
  turns up while the batch is still open is recorded as accepted after all.
  The status lists the unconfirmed starts (`active_batch.review`) and counts
  held candidates (`held`). See the
  [recovery contract](docs/SCOUTRO_DISCOVERY_AUTOMATION_V1.md#161-deferring-an-unconfirmed-start-administrator-decision).
  Rollback note: a 0.10.0 image refuses the job store while an open batch
  contains a deferred start (complete the batch first) and does not honour
  the hold of a deferred website (pause the job after a rollback).
- Dashboard: the administrator adds and removes collections with **+** and
  **−** next to *Scoutro Collections*. **+** opens the existing *New
  collection* dialog. **−** removes a collection created in Scoutro from the
  collection list (`DELETE /scoutro/api/v1/collections/{id}`), but only while
  it holds no page (counted anew in the index), no Discovery profile names it
  and no account, agent, guest access or running crawl uses it; otherwise the
  dialog says why it stays. No page, crawl, knowledge-graph setting or other
  data is deleted. Accounts never see the buttons; the API answers them `403`.
  The pages of the collection are counted exactly before the removal (the
  catalog facet lists at most 500 collections); an unreadable account file
  refuses it (`503 collection_uses_unavailable`). `reassign` is now a reserved
  collection ID. The shared *New collection* dialog contains no form any more,
  so the dashboard holds none (the site search of the header aside).
- Knowledge graph status: a process display replaces the long technical status
  list at the top of the overview: web pages and structured data → rule
  processing and AI enrichment in parallel → knowledge store → customer and
  partner suggestions. Each step says what works or waits, how much is open
  (page changes, document tasks, model calls, knowledge objects and matching
  signals kept apart, each with unit and time basis), why it waits and whether
  to act; error, pause, planned waiting, waiting for the viewer and running
  work are distinguished, and a storage-guard reason means the same on every
  step. The AI step counts the pages not yet examined (the backlog) apart from
  its small queue; the average model request time comes only from requests
  that have ended. Pages are shown per collection (a page can belong to
  several), values of a refused or unknown run as *not available*, never 0.
  Details open on tap or Enter/Space; the former lists stay under *Technical
  diagnosis*. It only reads the status and shows no estimated percentages or
  remaining times. The status adds `llm.documents.pending`,
  `llm.processed.requestsFinished` and `llm.processed.averageRequestMillis`.

## 0.10.0 / 1.942-scoutro.24 — release candidate: users, roles and navigation

Upgrade from 0.9.1 keeps the **compatible access mode**: no account exists and
`scoutro.access.protected` stays off, so YaCy's previous rules apply. Browsers
see the Scoutro login page instead of the Digest dialog (the built-in
administrator signs in with the existing password); Digest and Bearer access
for tools and agents are unchanged. Knowledge graph schema stays **6**; no
extractor identity, re-extraction, rebuild or reset. Agent crawls stay on their
start host (see below). See the [release, upgrade and rollback notes](docs/SCOUTRO_RELEASE_0.10.0.md).

- Scoutro accounts for people with the roles Research, Operator and
  Administrator, collection access per account and a separate export right;
  passwords as Argon2id hashes in `DATA/SETTINGS/scoutro-users.json`.
- Own login page (`scoutro-login.html`) with safe return, sign-out, session
  expiry (30 minutes idle, 12 hours at most), server-side revocation,
  password change, administrator reset without e-mail, sign-in limits, CSRF
  protection and an audit log (`scoutro-user-audit.jsonl`). The built-in YaCy
  administrator signs in there with its existing password; HTTP Digest for
  tools and scripts is unchanged.
- Sign-in limits cannot be steered by client headers: connections from a
  trusted reverse proxy (`server.reverseProxy.trusted`, loopback by default,
  i.e. the Olares entrance chain) count in one shared bucket
  `proxy:<address>`; `X-Real-IP` counts only with
  `scoutro.auth.limits.proxyAddress=x-real-ip`, `X-Forwarded-For` never. The
  5-per-name limit and the 4 parallel password checks are unchanged. Behind an
  HTTPS-only entrance that forwards plain HTTP (Olares) set
  `scoutro.auth.cookie.secure=always` before the first browser sign-in.
- Protected access mode (`scoutro.access.protected`, off after an upgrade): an
  allowlist that closes native search, Solr, MCP, suggestions, chat and the old
  YaCy pages to everyone but administrators, the precondition for Research and
  Operator accounts. Optional guest access, off by default. YaCy's
  peer-to-peer routes that read or write the index (`/yacy/search.html`,
  `urls.xml`, `idx.json`, `query.html`, index transfer) need the
  administrator in this mode and the index distribution (DHT) pauses, unless
  peer-to-peer in protected mode (`scoutro.access.p2p`, off by default) is
  switched on.
- One header and navigation for all administration pages: search, account
  menu (My account, sign-out) and the groups Overview, Research, Knowledge,
  Data collection and Settings, shown by the rights of the signed-in identity;
  YaCy's own pages unchanged under "Advanced tools" for administrators, the
  same groups on phones. Re-Start and Shutdown moved from the header to
  Settings → System (with confirmation and an audit entry). The header link
  to the dashboard is now labelled "Overview": a user translation
  (`DATA/LOCALE/<code>.lng`) of the former label "Dashboard" no longer affects
  it; translate `>Overview<` in the `env/templates/header.template` section.
- New pages: My account (profile, password, own sessions), Settings → Users
  (access mode, guest access, accounts, audit log), Settings → Collections
  (catalog, "New collection") and Settings → System; a branded 403 page.
- Pages and data follow the rights (protected access mode): Research and
  Operator accounts use the Scoutro search (`scoutro-search.html`), chat,
  overview, websites, host analysis and the knowledge views within their
  collections; Operators also crawls, Discovery jobs and crawl reports of
  their collections. Every Scoutro API route has a permission and a
  collection scope; foreign collections, `collection:` in queries,
  peer-to-peer search, a wide crawl or a host of other collections are
  refused. Exports need the export right; knowledge-graph operations,
  Discovery's global switches, collections, users and system stay with the
  administrator. The overview is built from the collection catalog instead of
  a fixed list. A collection context in the navigation presets search and
  function pages. The model's index `search` tool is not offered to chats
  without all collections, crawls of such accounts, Discovery crawls and
  agent crawls stay on exactly their start host (YaCy's domain filter alone
  also follows look-alike hosts such as `example.com.au`, outside an agent's
  domain allowlist), and `/heuristic` in a search needs the administrator.
- Design and permission matrix: [SCOUTRO_USERS_ACCESS.md](docs/SCOUTRO_USERS_ACCESS.md);
  baseline with evidence: [SCOUTRO_ACCESS_BASELINE.md](docs/SCOUTRO_ACCESS_BASELINE.md).
- Knowledge graph telemetry: the vocabulary row is labelled without raw
  placeholders, `claim_employer_unresolved` and `value_signal_context_missing`
  are registered LLM invalid-item reasons (shown with 0 before they occur), and
  every reason has a readable, translated label next to its API code.
- Context classification of customer suggestions (shared parser
  `BusinessSignals` 3, no extractor-version change): markers are whole words
  ("SAP In-House Cash" is no own use), an organization's competence statement
  outside a posting is `stated_competence` (no need), and reference, case-study
  and client pages describe client work, never needs. Matching re-reads the
  stored quote as a veto, counts competence only from postings and treats a
  posting for a product the employer offers itself as delivery capacity.
  Existing wrong contributions (such as the two reference-page suggestions of
  STELLWERK) disappear on read right after the update; the regular matching
  cycles delete their cache rows with a delete notice. `MatchingRules.VERSION`
  stays 1, observations and history are unchanged; no rebuild or
  re-extraction. Details: [SCOUTRO_MATCHING.md](docs/SCOUTRO_MATCHING.md),
  "Context correction".

## 0.9.1 / 1.942-scoutro.23 — patch release candidate

- Fix a recursive clause regex that can overflow the stack on long text or
  JSON-LD descriptions and terminate the periodic KG synchronization task.
  The linear scanner preserves existing quotation, date and locator contracts.
- Show the sync task's scheduler state, last execution, error and reconcile
  progress in the administrator API and localized overview. Unexpected task
  failures are logged and remain terminal; fatal JVM errors are not retried.
- Preserve unpersisted dirty events after transaction failures and bind task
  diagnostics/cancellation to their runtime session, including late completion
  after close, restore or a rebuild swap. Existing Solr/storage retries remain.

The code failure is reproduced against the 0.9.0 image with the reported
scan/extraction/publication counters; the actual production trigger remains
unconfirmed. No schema, extractor identity, load threshold or matching change.
See [patch release notes](docs/SCOUTRO_RELEASE_0.9.1.md) and
[sync reproduction and validation](docs/SCOUTRO_KG_SYNC_VALIDATION.md).

## 0.9.0 / 1.942-scoutro.22 — release candidate

- Customer and partner suggestions include organizations in other **authorized**
  collections, with origin labels and working object, graph and evidence links.
  Ordinary facts remain within the selected collection; access checks cover the
  complete evidence chain.
- Durable, dated system/competence and business-need observations survive live
  evidence/source cleanup. Job search, source availability and system assertions
  have separate statuses. No expiry date means unknown status; source loss does
  not prove job completion or software shutdown.
- Six explicit evidence-based rule groups supplement industry matching: IT
  support, CAD/BIM, own construction/site expansion, energy renovation,
  leadership/team development and regional care-transition cooperation. Customer
  and partner roles and independent reasons remain separate. Own SAP/IT-consultant
  recruiting does not support the corresponding job-based customer reasons.
- Optional global LLM enrichment schedule: automatic remains the default;
  scheduled and manual modes, zone/weekdays/time window, shared call-start
  spacing, bounded manual runs and stop/resume. All existing guards remain active.
- Jetty/Solr relocation fixes preserve module/manifest/service metadata and ship
  original upstream attribution/provenance unchanged. Dependency-Guard retained.
- Release packaging includes Scoutro version metadata and these release notes;
  optional build-only proxy CA support does not add trust to the runtime image.

**Upgrade:** KG schema 4 → 5 → 6, full verified DATA/configuration backup and
storage reserve required; protection/backfill precedes new extraction. No
lossless downgrade. Older versions ignore scheduling and can repeat unfinished
chunks. See [release and operator notes](docs/SCOUTRO_RELEASE_0.9.0.md).

The existing 0.8.7 / 1.942-scoutro.21 image remains immutable. Its historical
[rollout notes](docs/SCOUTRO_ROLLOUT_0.8.7.md) are not a 0.9.0 upgrade contract.
