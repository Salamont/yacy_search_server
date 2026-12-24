---
page: htroot/ScoutroKnowledge_p.html
help: help/ScoutroKnowledge_p.md
title: Knowledge graph
package: scoutro
access: admin; read right (protected access mode)
kind: admin-page
backend_java: source/net/yacy/htroot/ScoutroKnowledge_p.java
---

# Knowledge graph

## Purpose

The knowledge graph collects organisations, facilities, sites, places,
services and jobs from the crawled pages of the followed collections, with
every fact tied to the page it comes from. Since vocabulary 2 (Scoutro 0.8) it
also holds the business view of a company: industry (NACE Rev. 2.1 / WZ 2025),
services and their published prices, organisation contacts, relations between
companies, jobs and audiences, plus suggested matches that are marked as
suggestions. This page shows its status, its objects, their network and a
price comparison, and the evidence behind each fact. Operator guide:
`docs/SCOUTRO_KNOWLEDGE.md`; plan: `docs/SCOUTRO_KNOWLEDGE_GRAPH.md`; API:
`docs/API.md`, section "Knowledge graph".

## Views

| View | URL | Content |
| --- | --- | --- |
| Overview | `ScoutroKnowledge_p.html` | The process display (see below); under **Technical diagnosis** the state cards, storage and JSON-LD budgets with their levels, synchronisation, LLM tier, vocabulary and derived relations; then the collections (see below), controls, backups, identity rebuild, recent events |
| Objects | `?view=objects&q=&type=&quality=&host=&industry=&category=&audience=` | Search by name, filter by type, quality, host, industry (NACE code; a section or division finds everything below it), service category and audience; 25 per page. Every hit shows its type, its provider and domain (a service: who offers it; a job: its employer; others: their own domain), its collection, place, quality, sources and last confirmation, with **Open provider**, **Network**, **Sources** and, for a service, **All providers** |
| Services | `?view=services&q=&category=` · `?view=services&name=SAP` | Services of the same name across providers ("SAP · 133 providers") and, for one name, every provider's service in its own row (see below); the category list says why it is empty (see [Service categories](#service-categories)) |
| Prices | `?view=prices&status=current&name=&category=` | Every service with a published price, one row per provider's own service, paged (see [Prices of services](#prices-of-services)) |
| Network of a name | `?view=network&group=SAP&category=&s=current,stale&list=1` | All providers of one service name around the name (see below) |
| Object | `?view=object&id=kge_…` | Sections with content only: Overview, Industry, Services, Prices, Contacts, Relations, Jobs, Software and systems, Audiences, Suggested matches, Evidence and sources, all facts and relations, relations pointing to it; evidence per fact; link to the network |
| Network | `?view=network&id=kge_…&depth=2&f=…&list=1` | The neighbourhood of one object as a drawing and as a list (see below) |
| Compare | `?view=compare&category=care/tagespflege` | One service category across providers with the prices as published; **With a current price** opens the price list of the category |
| Source | `?view=source&doc=<Solr id>` | What the graph holds from one page: state, tiers, LLM status, every fact with its evidence |
| Settings | `?view=settings` | The effective settings and their problems, and the knowledge graph settings of each collection: on or off, vocabulary, LLM enrichment and the four job policies (see below) |
| Assessments | `?view=assessments` | Administrators only: withdraw the evidence of a source, host or domain for a predicate, move it to another predicate, or add an operator statement with the source's quote; preview first, then store and apply; the stored assessments with their effect, review hints and Revoke (see [Assessments](#assessments)) |

### Status: the process display

The overview starts with what the knowledge graph is doing, as one flow:
**Web pages & structured data** → **Rule processing** and **AI enrichment** in
parallel → **Knowledge store** → **Customer & partner suggestions**. Each step
says in a few lines what works or waits, how much is open, why it waits and
whether you have to act (a red line; an optional hint is not red); tap or press Enter/Space on a step for
its details, and **Open the technical diagnosis** for the full status lists.
The display and its details only read the status: they start no work and
change no setting. **Reload status** reads it again.

- States: *Working*, *Up to date* (nothing open), *Waiting as planned* (time
  window, minimum interval, manual-only runs, the next interval of the
  suggestions, an AI request that is ready but not running yet), *Waiting for
  resources* (load, heap, indexing, a disk reserve or temporary storage limit,
  the write-ahead log), *Waiting for you* (deletions found by the comparison
  wait for your confirmation; the new extraction after an upgrade waits for a
  backup), *Paused* (by hand, or the storage budget), *Error* (stopped sync
  task, open circuit breaker, storage error, critical disk, failed integrity
  check), *Switched off* and *No data*.
- The storage guard has one meaning on every step: the same reason (for
  example `budget`, `manual`, `storage_error`) shows the same state and action
  on rule processing, AI enrichment, the knowledge store and the suggestions.
- **Web pages & structured data** counts the page changes detected in the index
  and not yet queued, a running full comparison with the index (pages checked
  so far, no percentage) and the JSON-LD capture. Its pages row shows the
  chosen collection, or every collection with its own count: one page can
  belong to several collections, so no total is added up.
- **Rule processing** counts the open **page changes of the page comparison**
  (queued plus detected). "No page change" concerns the page comparison only,
  never the AI queue; rule processing never waits for the AI. When the queue
  cannot be read the total is *not available*, never 0.
- **AI enrichment** counts the **pages not yet examined** by the AI in the AI
  collections: that is the backlog. Its **queue** is refilled from them in
  small portions; the queue's **document tasks** include the one in progress,
  which is never added again. **Model requests** are counted apart (one page
  can need several). Skipped pages (not selected, over the per-host limit,
  without a host) are no backlog; a failed page is an optional hint with the
  retry under Controls, not an error of the whole step. The average duration
  of a model request is shown only from requests that have ended since the
  last start, never from one still running.
- **Knowledge store** shows the **knowledge objects** of the chosen scope and
  the storage guard.
- **Customer & partner suggestions** shows the values of the **last run**
  (suggestions derived, signals examined, provider partitions completed) and
  the interval; these are no overall progress, and how many signals are still
  to match in total is not measured, which the display says. The values of the
  last run are kept in memory: after a restart, or when the last run was
  refused, they are *not available* instead of 0.
- Every number carries its unit and time basis: *current count*, *since the
  last start of Scoutro*, *status of the pages now in the graph* (done, failed
  and skipped pages of the AI), *per collection*, *last run* or *measured*. The
  line above the flow names when the status was read and the scope: only pages
  and knowledge objects follow the chosen collection; queues, runs and every
  other number count for the whole graph. No percentage or remaining time is
  estimated.

The synchronisation panel also shows the periodic task's state, last start
and finish, completed ticks, error class, and the current reconcile's scanned
count and cursor. Completed ticks include idle waits: compare queue,
published counters and reconcile progress rather than treating ticks as
processed documents. `Sync task terminated` / API `sync.state=failed`
means the periodic task ended unexpectedly even if its thread/executor
still exists. Inspect the server log for the full exception before a
controlled restart. Unexpected errors are not automatically repeated;
normal Solr/storage retry paths remain in effect. No watchdog revives a
closed session, including during restore or a rebuild swap. These status
details remain administrator-only, and opening the overview changes no data.

Every view takes `collection=<name>`. **Ordinary facts, names, values, counts,
hosts and sources are computed only from documents of that collection**;
customer/partner suggestions use the targeted exception described below.
Ordinary objects only other collections know are "not found" unless opened in
their own authorized target context. Without a collection the administrator
sees all followed collections. Status, storage and events on the overview
describe the whole graph.

The collection is chosen from a list at the top (a `select`, no free text):
"All collections" first, then the collections of the index alphabetically; a
new collection appears as soon as the index has pages of it. Choosing applies
it at once. A `collection=` of a link that is not in the list falls back to
all collections and the page says so.

## Reading the facts

- **Quality:** `supported`, shown as *stated by sources* (stated in a current
  page by structured data or the rules; extracted automatically, verified by
  nobody), `uncertain` (only hedged, only from unavailable pages, or only read
  by the LLM tier), `conflicting` (a single-valued fact with several supported
  values), `stale` (no current source; hidden unless asked for). The badge's
  tooltip says the same: a quality names the current source evidence, never a
  review by a person.
- **Role (0.11.5):** an organisation shows what the reader derives from its
  keys, relations and name, nothing is rewritten: *site operator* (a
  `site_operator` or `domain_operator` key), *brand* or *manufacturer* (the
  brand or maker of a product, or named by a page's `brand` or `manufacturer`
  property; never the operator, and listed under *Brands and manufacturers*
  apart from partners and customers), *no proper name* (only page-local keys
  and a name that is a navigation label such as "Bildergalerie" or a kind of
  organisation such as "Banken", stored by an extraction before 0.11.5). The
  business view hides relations to entries without a proper name and counts
  them; the entry's own object view keeps every statement. Pages read since
  0.11.5 no longer produce such entries, existing ones are neither deleted nor
  merged.
- **Kinds:** `jsonld`, `metadata`, `rule`, `llm`. "Only from the LLM tier"
  marks facts no other tier confirms; their evidence always carries the quote
  from the page.
- **Evidence:** the page (opens externally), its collections (only visible
  ones), state, load date, extractor (for the LLM tier with model and prompt
  version) and the excerpt; links to the source view and the Index Browser.
- **Two times (0.13.0):** *Source read* is the newest crawl of a current page
  behind the fact (`source_loaded_at`; `last_confirmed` in the API is the same
  time), *Evaluated* when its newest evidence was extracted, with the
  extractor and, for the LLM tier, the model (`extracted_at`, `extractor`,
  `model`): "Source read: 30.09.2026 · Evaluated: 24.10.2026 (llm/5, model …)".
  A reading of today never makes an old page look freshly confirmed.
- **Current lists (0.13.0):** lists, the host list, the type filter, the name
  search and their counts hold the objects with a current fact, as the
  object's own view shows them; an object whose pages left the index is shown
  with `include_stale=true` (or the quality filter *stale*).
- **Places whose type is unconfirmed (0.13.0):** a facility or site the LLM
  tier names without a place in its context (a proper name, but no place
  word, address or verb of a place) is kept, marked *Type unconfirmed*
  (`type_unconfirmed`, quality uncertain) and left out of the facility and
  site filter and its count (`include_unconfirmed=true` shows it). The review
  list is `GET kg/entities?review=type_unconfirmed`, with the numbers per
  collection and model (`review`). A menu item, a page label ("Kontakt",
  "Referenzen"), a generic noun, an activity ("Logistikbau"), the building of
  a project page or the name of a service of the page is no place: it is
  dropped and counted. The name of a section ("Kontakt", "Über uns",
  "Referenzen", "Jobs") is no service either.
- **Services without a category (0.13.0):** an item of an offer list under
  an offer heading ("Leistungen") that matches no category is listed as a
  service *without a category* (uncertain); matching ignores it. The quality
  metric `uncategorized_service_names` lists their names per collection, the
  input of the vocabularies.
- **Possible duplicates** are objects of the same type with the same name.
  They are never merged automatically.
- **Names:** an object is shown with its stated name. Without one the page
  uses a legal name, the declared operator of the site, or for an
  organisation a name from its domain, marked "derived from the domain"
  (`zimmerei-boehmer.de` → "Zimmerei Boehmer"); otherwise "Unnamed
  organisation", "Unnamed service" and so on. These names are only for
  display: they are not stored, not used to merge objects and not given to
  the chat as facts. The ID appears only as *Technical ID* in the object view.

## Business view (vocabulary 2)

- **Industry:** main and further industries with their NACE Rev. 2.1 / WZ 2025
  code down to the four-digit class, the path (section › division › group ›
  class) and the Scoutro categories. If two different codes are equally
  strong, the safe common higher level is shown. Labels are the official
  English NACE titles.
- **Services** (0.12.0): a service counts as offered with an offer sentence,
  a heading such as "Services:", a price or a consulting sentence of the
  company ("We support you with the introduction of …"), or by the page's
  structure: the site's title or brand line, a bulleted item or the page of
  one service. A service shown only by the structure is marked **structural
  evidence**. Tools the company uses, denials, news and a client's project
  stay topics, and so do the application areas or markets of a menu
  ("Anwendungen: … Flooring") and a network of partners.
- **Services and prices:** every price exactly as the page published it:
  amount or range, currency, unit, kind (from, up to, range), conditions, VAT,
  care level, own share and the date. Nothing is estimated, converted,
  normalised or averaged. Two different published amounts for the same thing
  stay visible as **conflicting**. A price without a date of its own is
  **outdated** after `scoutro.kg.prices.staleDays` (180; per collection
  `scoutro.kg.prices.staleDays.<collection>`); a validity date of the source
  wins (**expired**).
- **Topics of the website** (0.11.8): subjects the site names without
  offering them, that is without a price, without offer wording and not on a
  services page (for example a menu entry or a line on the home page). Each
  topic is listed with its sources and marked **no proof of an offer**. A
  topic never feeds customer or partner suggestions and never excludes a
  company from them. A subject a shown service already carries is not
  repeated. API field `website_topics` of the business view: the `topic`
  statements with `value` (category code), `label_de`, `label_en`, status,
  confidence and `source_docs`, like other coded facts; absent when there are
  none.
- **Clients named by a description** (0.14.0): a reference that names its
  client only by a description ("Dienstleister für …", "Energieversorger in
  …") is shown with the provider, at its project, its state and the products
  of its context. Such a client is no company of the graph, joins no other and
  is never a possible customer. API field `audiences.client_descriptions` of
  the business view: `statement`, `description`, `project`, `state`,
  `products` and the fact's status and sources; absent when there are none.
- **Possible competitors** (0.12.0): the business view lists only the
  categories the company offers itself (the categories of its shown, current
  offers). Opening a category reads its possible competitors: the evidenced
  offers of other organisations of a service of the same category in the
  selected collections, one line per offer with the other company, its own
  service and up to three source pages the viewer may see; "More" reads the
  next page. A competitor is a suggestion, no fact, no customer relation and
  no input of the customer and partner suggestions; a topic of a website
  makes nobody a competitor, and a company can be a competitor and still a
  possible customer for another need. Competitors are read on demand and are
  **not part of the export or the change feed**. API:
  `entities/{id}/competitors?category&cursor&limit` (below).
- **Other amounts:** amounts the sources name that are no price of the
  business, each with its role: **statutory benefit** (an insurance or the law
  pays it, such as the Entlastungsbetrag), **donation**, **subsidy**, or
  **role unclear** (the sentence names a price and such an amount at once).
  They are never counted as prices and never appear in the price lists.
- **Contacts:** only organisation contacts (central phone, fax, role
  mailboxes, contact form, departments without names, opening and office
  hours, company profiles, website, directions). Person names, personal
  e-mail addresses and extensions are never stored.
- **Relations:** carrier, parent and subsidiary, member, partner,
  cooperation, customer and reference, supplier, service provider, brand,
  certification, funding and sponsoring, with their direction. **Derived,
  no facts:** "same operator" and weak link signals (linked pages).
- **Jobs** (only where job objects are extracted and shown, see [Job policies](#job-policies-settings)): title, employment type,
  place, salary with unit and date, dates and how to apply. A published deadline is marked separately from a confirmed end. A missing
  page or old undated posting does not prove an end; current search may be unknown.
  Ended/deadline-passed jobs stay visible for
  `scoutro.kg.jobs.endedVisibleDays` (90) days.
- **Software and systems:** software and system mentions of the company with
  their context and source: its own pages (**from the company's own pages**),
  its reference pages (**from a reference page**) and its own job
  advertisements (**from a job advertisement**). The context keeps what the
  page says: **internal use** ("we use SAP"), **required** or **desirable
  competence** (a requirement of an advertisement), **client work** (systems
  of its clients), a stated competence or offer. A required or desirable skill
  is a requirement, never a proof of own use or of a purchase. Shown whether
  or not job objects are shown; the job itself is never named here.
- **Audiences** in three layers that never mix: the declared audience
  (customer types, segments, sizes, target categories and industries, sought
  services, service area), published customers and references, and
  **suggestions**. Since 0.13.0 a declared audience is read only in the clause
  of its address and only from a phrase that names organisations ("Wir
  unterstützen Pflegeeinrichtungen", "Lösungen für WordPress-Agenturen"); a
  service or product word alone ("Netzwerk", "Cloud", "WordPress") is none.
  It is shown only while the current reader confirms one of its sources;
  repeated text of a site counts once (**evidence**: "1 piece of evidence on 7
  pages", `evidence_count` beside `sources`).
- **Suggested matches** combine what one company offers with what another
  seeks (or a shared audience for partners). They are always labelled as a
  suggestion or possible customer, never as a customer relation, and only
  shown when both collections are authorized (the view filter may be narrower).
  Every reason names its kind of evidence (0.12.0): **need** (a planned
  project, support sought for an own migration), **use** (an own system),
  **job requirement** (a skill a posting asks for) or **documented purchase**
  (another provider's reference names the company as the client of a project:
  a project profile, a reference heading or title, a customer's voice; the
  context reads "purchased service" or "purchased program"). A company can be a
  possible competitor and still a possible customer for another need; only a
  posting for the company's own offer (its consultants) is no customer need.
  The provider that documents the purchase gets no suggestion for its own
  client. A suggestion of the older path, **audience fit** (the declared
  audience of A meets the industry of B, `evidence_kind`
  `declared_audience`, `rule_version` `legacy-2`), proves no need: it is
  labelled so and ranked below every matching reason of the same pair; it is
  hidden as soon as its basis is gone, stale or no longer confirmed by the
  reader.

The selected collection filters the origin organization and its ordinary facts,
sources and graph relations. Existing **customer and partner suggestions** may
reach all collections authorized for the caller. For an administrator these are
all collections; an agent's fixed grants determine its permission scope. The
filter never adds permissions. External targets show **Other collection: NAME**
(**Andere Collection: NAME** in German); all authorized memberships are listed,
without hidden membership counts. Contributions from multiple collections are
grouped by organization and relationship before sorting and paging.

The **Suggested customers and partners** checkbox controls these derivations in
the object list and network (including its list view). Reasons and supporting
facts are expandable. Every evidence and source link uses its contribution's
collection; target object/network links open the explicit authorized target
collection. Browser Back restores the origin view. A missing or inaccessible
supporting statement is omitted and its contribution marked incomplete. Sorting
scores are technical ranking values, not measured probabilities or chances of
winning a customer.

`GET /scoutro/api/v1/kg/entities/{id}/suggestions?collection=ORIGIN&offset=0&limit=25`
returns authorized groups, `total`, `next_offset`, target contexts, memberships
and collection-pair `contributions` with scoped supporting statements. Limits:
1–100 groups per page; the business view embeds the first 100 with a More button.
The agent path `/scoutro/api/agent/v1/kg/entities/{id}/suggestions` requires
`kg.read`; collection must be granted, and candidates may reach the remaining
granted collections. Unknown parameters are rejected. No extraction, matching,
schema change or rebuild is performed by these reads. Counts and ordering use
only authorized rows; without an authorized origin the response is 404.

Network JSON and GraphML exports contain the currently shown, authorized nodes
and derivations, their target/membership contexts and supporting contributions.
Load further neighbour pages to include more stored suggestions. General
`kg/export`, downloads, facets and change feeds retain their strict collection
filter and separate export grant. The existing derivation computation limits
still bound which suggestions exist; displaying all authorized collections does
not run additional matching. Reuse existing graph data; no re-extraction needed.

## Services of the same name

A service belongs to its provider: "SAP" of Example Consulting GmbH
(example.com) and "SAP" of another company are two objects, each with its own
provider, prices and sources; nothing is merged, and the IDs stay as they are.
The object list therefore shows each service with its provider and domain
(`SAP` · `Example Consulting GmbH · example.com · my-portal-web`); a service whose provider
the selected collection does not show says **No provider assigned**.

Searching a name that several providers use adds a line above the list
("SAP · 133 providers"); it opens **Services**, which counts the services of
one name for reading only: providers, services without a provider, the
collections, the providers' places, how many have a current price and how
many a current source. **All providers** lists every service of the name in
its own row with its provider, domain, collection, place, price count,
quality and sources. Prices are never mixed between providers; each row's
prices are its own service's.

## Service categories

The category lists of **Services**, **Compare** and **Prices** show the
service categories of the selected collection, or of every visible
collection. They come only from the vocabulary profile of a collection, never
from its name, so the same rule holds for every collection name you choose.
When a list has nothing to offer it says why:

- **Service categories could not be loaded: …** — the read failed (for
  example a timeout); this is no statement about your data. Reload the page.
- **No service categories: no vocabulary is assigned to …** — the collection
  has no profile. An administrator assigns one under Settings, column
  **Vocabulary**; the pages of that collection are then read again.
- **No service categories found in the visible pages yet.** — the
  collection has a profile, but no visible page states one of its
  categories yet.

Choosing another collection removes a chosen category: a category belongs to
the vocabulary of a collection and does not carry over. The list is read
without counts (`facets?counts=false`) and kept for at most a minute.

## Prices of services

**With a current price** in **Services** (the count of each name, and the
counts of one name) and in **Compare** is a link, and **Prices** is a view of
its own: it lists the services with a published price, also without a
category. Every row is one published
price of one provider's own service, exactly as published: provider (with
domain), service, amount or range, currency and unit, conditions, the date and
the source page. Prices of different providers are never mixed, converted or
averaged.

- **Status:** **Current prices** (default), **Conflicting prices** (two
  different published amounts for the same thing), **Outdated or expired
  prices** (older than the collection's price age, or past a validity date of
  the source), **Uncertain prices** and **All prices**. The counts above the
  list belong to the same rule as the count **With a current price**: the
  number of services with a current price in **Services** equals the
  services the list shows under **Current prices**, for the same collection
  and the same rights.
- **Filters:** a service name and a category (both optional); 25 prices per
  page with **Previous** and **Next**. At most the first 2,000 services with
  a price are read per request; the page says so, narrow the list by a name
  or a category then.
- **Rights:** the list shows only what the selected collection and your
  rights show; an agent sees only its collections.

## Network of all providers of a name

**Network** next to a name in **Services** (and **Network of all providers**
above the rows of one name, and next to the line above the object list)
draws every provider of that name: `CTcon GmbH → offers → SAP`. The centre
is the name only, no object (a dashed card "Service name"): nothing is opened
or merged there. Every line is one provider's own `offers` fact and names
that provider's own service, with its own prices, sources and collections;
the services, prices and facts of different providers are never mixed.

- **Providers** are cards like in any network, with their domain,
  collections, places, quality and sources; a provider with two services of
  the name has two lines. A service without a visible provider is counted in
  the centre's panel (**Services without a provider**), not drawn.
- **Paging:** the 50 strongest providers first (24 on a phone), **Show more**
  for the next.
- **Details:** the centre shows the counts of the name (services, providers,
  collections, places, current prices and sources) and **All providers as a
  list**; a provider its lines, each with its own service; a line its
  status, evidence and the provider's own service with **Open service** and
  **Network of this service**.
- **Filters:** status only (current, outdated); depth and the layers of an
  object's network do not apply. The list below the drawing names each line's
  own service; **GraphML** and **JSON** carry it too.
- The network of one object (`?view=network&id=…`) is unchanged.

## Network

The network shows the neighbourhood of one object, never the whole graph:
depth 1 (direct neighbours) or 2 (also the neighbours of organisations and
facilities), the 50 strongest neighbours first and **Show more** for the
next.

- **Nodes** are cards by type (organisation, facility or site, service, job,
  place, industry or audience, price): the name and a second line, the domain
  of an organisation (`CTcon GmbH` / `ctcon.de`), "Service" for a service, the
  place of a facility. The centre is framed in dark blue.
- **Lines** point in the direction the source states and carry their
  relation: offers, partner of, customer of, same carrier, belongs to,
  location, audience, weak link signal, suggested customer or partner. Solid
  lines are facts extracted from a source, dashed lines uncertain facts,
  dotted lines derived rows, which are no facts. On a crowded drawing the labels appear
  for the lines of the node you point at or select.
- **Around a service** its providers are shown above it (the incoming
  `offers`: `CTcon GmbH → offers → SAP`), with their facilities and, at depth
  2, their relations to other companies, but not their other services (open a
  provider's own network for those). Around a job its employer. Industry,
  audiences, places, prices, jobs, weak signals and suggestions can be added.
  Around an organisation the default shows its relations, structure,
  services, places, industry, audiences, jobs and the same-operator rows.
- **Filters**, grouped: facts (relations between companies, structure and
  operators, services and providers, places, industry, audiences, jobs and
  employers, prices of services), derived (same operator, weak link signals,
  suggested customers and partners), status (current, outdated).
  **Default view** returns to the defaults of the centre's type.
- **Details:** a tap, a click or the keyboard (Tab, Enter) on a node opens
  its panel: name, type, domain, collections, quality, sources, last
  confirmation and its relation to the centre, with **Open object**,
  **Network of this object** and **Open sources**. A line shows its status
  and evidence.
- **Status *Extracted from source*** (formerly *confirmed*): the
  statement was extracted from a current page of a source by a rule or from
  structured data, with a confidence of at least 60 %. It is not reviewed by a
  person, and one page is enough: a rule relation of one page has 65 %. The
  confidence and the number of sources are shown separately next to the status
  (list, details and the line of a phone); **Open sources** shows each page and
  its excerpt. The API keeps the value `confirmed`. The legend and the tooltip
  of the status say the same.
- **Layout:** on a narrow screen (and for many nodes) the drawing is layered:
  what points to the centre above it, what it points to below, wrapped to the
  width, as high as its content; for a few neighbours on a wide screen it is
  radial. The page never scrolls sideways.

The same data is always listed as a table below (**List only** hides the
drawing). **GraphML** (for Gephi or Cytoscape) and **JSON** download what is
shown. No external library is loaded.

## Storage levels

The meters show the graph's storage (budget `scoutro.kg.budget.maxBytes`,
default 10 GiB, for everything in `DATA/SCOUTRO/knowledge`) and the JSON-LD
stored in the Solr index (`scoutro.kg.jsonld.maxTotalBytes`, default 2 GiB).
From 70 % the level is a notice, from 80 % a warning (banner, also in the
dashboard), from 90 % new growth pauses (for JSON-LD: the capture pauses, pages
are still indexed), and the budget is the hard limit. Crawling and indexing
never stop because of these budgets.

## Controls

**Pause growth** stops new growth only (deletions and state changes continue);
**Resume** ends it and schedules a reconcile; **Reconcile now**; **Confirm
deletions** appears only when the mass-deletion brake stopped a reconcile;
**Retry failed LLM documents**; **Create backup**. All are
`POST /scoutro/api/v1/kg/control` with a JSON body from the same origin;
nothing here changes the Solr index.

## Backups

Backups are single SQLite files in `DATA/SCOUTRO/knowledge/backup`, inside the
app's data, made while the graph runs and checked (`quick_check`, SHA-256).
**Download** keeps a copy outside the app. **Restore** asks for a
confirmation, checks the backup first, keeps the current graph as a backup
("before a restore"), starts a new dataset epoch (export consumers sync again)
and reconciles with the index. Scheduled every `scoutro.kg.backup.intervalDays`
(7); the newest `scoutro.kg.backup.keep` (1) stay.

**Delete** (package 6.3, administrator only) removes one backup for good,
after a question that names its file, type, size and creation date; a copy
"before an upgrade" adds that it is the way back to the previous version.
Afterwards the list and the space of the backups (**Backup files**) are
updated. Only a backup file of the backup folder can be deleted, by its name
(`graph-<UTC>[-before-restore|-before-rebuild|-before-upgrade].db`): never a
path, never the live `graph.db` or its `-wal`/`-shm` files, never a link or a
file outside that folder. Its metadata file goes with it. While a backup,
restore or rebuild runs, nothing is deleted (409); download and restore of the
other backups stay as they are.

## LLM tier counters

The **LLM tier** panel of the overview shows the calls, **Accepted entities ·
claims · values**, **Dropped as not quoted** and **Dropped as invalid**. These
numbers count since the last start of Scoutro (since the pod start), only in
memory; every restart resets them, so they are no long-term statistics.

- **Dropped as invalid** counts single entities, claims and values of
  accepted answers that break a rule (an extra field, an unknown type, an id
  that refers to nothing, a relation between the wrong types, …). It is not
  the number of failed calls: one answer can bring valid items and several
  invalid ones. Answers refused as a whole (`invalid_json`, `unknown_field`,
  …) are counted separately in the status (`refusedBy`).
- **Invalid items by reason (since the last start)** (folded) lists the
  reasons that occurred, the most frequent first, each with a readable label
  and the code of the API (`llm.processed.droppedInvalidByReason`); a code
  without a label (for example from a newer server) is shown as the code.
  Each item counts once, under the first rule it breaks; the counts add up to
  **Dropped as invalid**. The codes and their rules:
  `docs/SCOUTRO_KNOWLEDGE_GRAPH.md`, section 6.3.
- A service needs a source passage that states an offer independently of its
  name (`entity_service_not_offered`). An `offers` statement also needs an
  offer of that service by its named provider (`claim_offer_not_stated`).
  Flat navigation and a privacy sentence do not inherit an earlier offer
  heading. Explicit offer lists and content offers remain valid, including
  names also used in navigation. Dependents of a rejected entity are dropped
  with it; these diagnostics do not remove existing graph data. See section 34
  of `docs/SCOUTRO_KNOWLEDGE_GRAPH.md` for examples and limits.
- These are diagnostic counters. For diagnosis, up to 500 samples of dropped
  items and refused answers are kept in memory only (20 per reason, 128 KiB,
  seven days; a restart clears them): reason, item, predicate, types, page
  and an excerpt of at most 160 characters without person names, e-mail
  addresses or phone numbers, never a prompt or a whole answer
  (`GET /scoutro/api/v1/kg/llm-refusals`, administrator).
- **Long pages and missing text** (process display, AI enrichment): a long
  page counts as done after its first reading and is shown as **read on**
  until its own content is read (navigation recurring on the site is not
  read); **read to the end of their content**, **text left unread** (a
  legal page, the statement limit, three failed passes or continuations
  off) and **text missing** (the HTML is large but its text is near empty,
  or it asks for JavaScript; such a page is not covered) are shown apart.
- **Structured output** shows what the endpoint is asked for: *Schema
  enforced by the provider* (the model's format capability is supported),
  *Schema sent, enforcement not confirmed* (capability unknown, or the
  schema forced by `scoutro.kg.llm.structuredOutput`), *JSON only, no
  schema*, *Validator only, no format sent* (capability unsupported or the
  setting `none`) or *Fallback after rejection (HTTP 400)*, with the format
  capability. **Requests by format** counts the requests with schema, JSON
  only and without format and the rejections since the last start. In every
  mode the validator checks each answer the same way. The format capability
  is the technical test of the [LLM selection](LLMSelection_p.md); a value of
  the former mood probe counts as unknown. An Ollama model is asked on
  Ollama's native `/api/chat` with the schema as `format` (status
  `api: ollama_native`); every other service on `/v1/chat/completions`.
- **Collection fit of home pages** (`scoutro.kg.llm.collectionFit`, off by
  default; only with `scoutro.kg.llm.structuredOutput` `none` or
  `json_object`): the first request of a home page also asks, in at most 500
  characters, whether the website fits its collections. The prompt, the
  schema and the extraction are unchanged; the answer is never a statement
  and goes to the [correction proposals](ScoutroCollections_p.md) as a
  reading of the home page. Counters: `llm.processed.collectionFit` of the
  status.

## Collections

The overview lists every collection the graph follows, maps or holds
documents of: followed or not, its vocabulary and where it comes from (a
setting or a vocabulary file), jobs, the LLM tier, its documents in the graph
and its state (following, waiting for documents, not followed, vocabulary
missing).

The overview shows the graph in two layers (package 6.3):
**Knowledge graph (rules and structured data)** active or inactive,
**LLM enrichment** active or inactive with its reason, and **Model (usage
knowledge)**: the model chosen for the usage *knowledge* in the
[LLM selection](LLMSelection_p.md). There is no second model setting. The
graph works without the LLM enrichment; it only adds statements (shown as
uncertain, each with a quote of the page).

- With `scoutro.kg.collections=*` a new collection (for example
  `newportal-web`) is followed at once; with a fixed list only the named ones.
- You choose the names of your collections. A vocabulary (care, coaching,
  software, construction or one of your own) is a profile you give a
  collection; Scoutro gives no collection one by itself. The profile brings
  its service categories and audiences, and the facility kinds the LLM
  enrichment may assign on the collection's pages.
- A collection without a vocabulary is shown as **No vocabulary assigned**:
  it gets generic facts (names, addresses, contacts, relations, the industry
  of a declared business type) but no service categories. Its vocabulary is
  never guessed from its name.
- Assign a vocabulary under **Settings** (column **Vocabulary**) or with
  `scoutro.kg.vocab.<collection>=<vocabulary>` (for example
  `scoutro.kg.vocab.newportal-web=software`, also under `*`); an empty value
  switches a default off. A new vocabulary, or a default mapping of your
  collections (`"collections": {"my-portal-web": "software"}`), is a JSON file
  in `DATA/SCOUTRO/knowledge/vocabulary/` in the format of
  `defaults/scoutro/knowledge/categories.json`, without a schema change. Both
  take effect at the next start and re-extract the pages concerned.
- An installation that used the collection defaults earlier versions of
  Scoutro shipped keeps them: the first start of this version writes them
  once into `DATA/SCOUTRO/knowledge/vocabulary/000-migrated-collections.json`
  (your file from then on) and records that in
  `scoutro.kg.migration.collectionProfiles`; no page is read again.
- Job objects are extracted only for collections named in
  `scoutro.kg.jobs.collections` (shown under Settings) or switched on per
  collection; a new collection never gets them by itself. The software hints
  of job advertisements are read for every followed collection unless
  switched off (see [Job policies](#job-policies-settings)).

### Switching collections on and off (Settings)

**Settings** lists every collection of the collection catalog with its
pages in the index, **Knowledge graph** (On, Off), **Vocabulary**, its
documents in the graph and its state, and **Save** per row. A new collection
(created with **New collection** or with pages in the index) appears by
itself, without a vocabulary, and is followed only under `*`; YaCy's internal
`robot_*` collections never appear.

- **On** follows the collection: its name is added to
  `scoutro.kg.collections` (with `*` the list stays `*`). The pages it already
  has in the index are read through the reconcile every start of the graph
  runs (the existing backfill); its state shows **waiting for documents**
  until they are in.
- **Off** stops reading the collection but **keeps its graph data**: its
  name leaves `scoutro.kg.collections` and is added to
  `scoutro.kg.collections.inactive` (state **switched off, data kept**). The
  reconcile deletes nothing of it and nothing new is read from it, also under
  `*`. A page deleted from the index still leaves the graph, as always; a page
  that also belongs to a followed collection is still read through that one.
- **Vocabulary:** **Default** (a mapping of your vocabulary files, e.g.
  `care` for `my-portal-web`; none for a new collection), one of the
  vocabularies, or **No vocabulary** (`scoutro.kg.vocab.<collection>`: unset,
  a name, empty). A new vocabulary of a followed collection makes the graph
  read its pages again in the background (`reextract`); the LLM enrichment
  then uses the facility kinds of that vocabulary.
- Only the keys of that one collection change; the other collections, jobs,
  the LLM tier and all other settings stay as they are. A change takes effect
  at once: the graph is closed cleanly and opened again (a manual pause
  stays). While a backup, restore or rebuild runs, nothing is saved (409).
- An identity rebuild builds the graph from the followed collections only:
  switch a collection on again before a rebuild if its data should stay.

### Job policies (Settings)

The column **Job policies** of each row holds four independent switches.
None of them is a permission, and switching one off deletes no knowledge.

| Switch | Key | What it does | Change |
| --- | --- | --- | --- |
| **Extract jobs as objects** | `scoutro.kg.jobs.extract.<collection>` (initially `scoutro.kg.jobs.collections`) | Job objects with title, employer, place, salary and dates | Reads every page of every collection again |
| **Read software hints from job ads** | `scoutro.kg.jobs.signals.<collection>` (unset: on; or the list `scoutro.kg.jobs.signals.collections`) | Software and system mentions of a job advertisement are kept for its declared employer, also without job objects | Checks the pages of that collection and reads only its job pages again |
| **Show job objects** | `scoutro.kg.jobs.display.<collection>` | Whether job objects appear in the company view and in the chat | Reading only; nothing is extracted again |
| **Use stored job signals for matching** | `scoutro.kg.jobs.matching.<collection>` | Whether hints of job objects and job advertisements may feed customer suggestions | Reading only; a requirement alone stays a weak signal |

- **Software hints** are read from job pages (a page with a `JobPosting` in
  its structured data, or a careers page) of the collection, for the
  employer the advertisement declares: one `hiringOrganization`, or a careers
  page whose operator says it is hiring ("wir suchen", "we are hiring"). An advertisement of an
  intermediary ("for our client"), one without a declared employer and one
  with several employers give no hint to any company.
- **Kept apart:** internal use ("we use", "our system"), required or
  desirable competence (a requirement of the advertisement) and client work
  (systems the company works on for its clients). A requirement is never a
  proof of own use or of a purchase, and it is never turned into a need.
- **Independent of the display:** the hints are shown under **Software and
  systems** of the company whether job objects are shown or not.
- **Explicit settings stay:** the upgrade changes none of the three former
  switches, and a stored `false` of the new one stays off; only collections
  without a setting read the hints.
- **Targeted re-check:** a changed policy (also the first start of 0.10.2
  with an existing graph) gives the event `job_reading_changed` and a re-check
  of the collections concerned: their
  pages are checked against the index, only their job pages are extracted
  again; no other page, no PDF and no download is read, and the extractor
  identity does not change. Its progress is under Overview › Technical
  diagnosis (`sync.reconcile.jobRecheck` of `kg/status`).
- The LLM enrichment adds no software hints of job advertisements while job
  objects are off.

### LLM enrichment per collection (Settings)

The column **LLM enrichment** (On, Off) of each row switches the LLM tier for
that collection; above the table the page shows whether the enrichment is
active and which model of the LLM selection it uses.

- **On** adds the name to `scoutro.kg.llm.collections` after a question that
  names the model; **Off** removes it (an empty list removes the key). Only
  that collection changes; the deterministic graph of the collection stays as
  it is. Applied at once by reopening the graph, like the other settings.
- No collection is switched on by itself, also not a new one or one switched
  on for the knowledge graph. With `scoutro.kg.llm.collections=*` every row
  shows **On (all collections, \*)**; that setting is not rewritten into a
  list here (409 `llm_all_collections`), change it in the Advanced
  Properties.
- The LLM enrichment of a collection works only while the collection is on
  for the knowledge graph and a model has the usage knowledge. Otherwise the
  setting is saved and the row says what it waits for.
- `LLM: off · no_llm_collections` in the status means that no collection is
  switched on for the LLM enrichment; it is not an error of the LLM
  selection. The status names the selected model also then.

## Vocabulary and upgrade

The overview shows the vocabularies in force (categories per collection, NACE
codes), the derived relations (last run, interval
`scoutro.kg.derived.intervalMinutes`, 60) and the upgrade of the last start.
**Recompute suggestions now** (under Controls) runs the derived layer at the
next maintenance step. When a graph of Scoutro 0.7 is upgraded, it is first checked
(`quick_check`) and copied to `graph-<UTC>-before-upgrade.db` in the backup
folder; that copy is the way back to 0.7 and stays through the backup
retention. A graph that fails the check is not touched and the graph stays off
(`upgrade_blocked`). If there is no room for the copy, a banner says so: the
new extraction of every page waits until a backup succeeds.

**Replay of the LLM tier (0.13.0).** A new version of the LLM tier whose
change is only what it keeps of an answer (from `llm/4` to `llm/5`: a place
needs a place in its context) asks the model nothing again. Each page's
stored answer is rebuilt from its evidence, checked with the page's text as
the index holds it and published again as `llm/5`, with the model and the
prompt of the answer; nothing is crawled and no model is asked. It runs after
the new reading of the rules (a page waits until the rules have read it) and
is shown in the status of the LLM tier (`llm.validation`: pages left,
replayed, places refused, marked *type unconfirmed*); the events
`llm_validation_queued` and `llm_validation_done` mark its start and end.

## Re-resolve identities

**Rebuild identities** builds the whole graph anew from the Solr index with the
current identity rules and vocabulary, in `DATA/SCOUTRO/knowledge/rebuild` and within the
remaining budget, while the current graph keeps serving. The panel shows the
phase and the progress and refreshes itself. Before the swap the new graph is
checked; if it has far fewer pages than the current one it waits for **Swap
in the rebuilt graph**. The current graph is kept as a backup ("before a
rebuild"), stored entity IDs keep leading to their objects. **Cancel the
rebuild**, or a stop of Scoutro, before the swap deletes the new graph and
changes nothing.

## Assessments

An assessment is the durable correction of what one source supports
([docs/SCOUTRO_KG_ASSESSMENTS.md](../docs/SCOUTRO_KG_ASSESSMENTS.md)).

- **Withdraw evidence**: the evidence of the scope (one source, a host or a
  registrable domain) for a predicate, narrowed by value, subject and tier,
  leaves the graph; the same fact from an independent source stays. Derived
  industries go along when only the withdrawn category or offer supported them.
- **Move to another predicate**: the same evidence supports a predicate with the
  same kind of value instead (for example a relation named the wrong way).
- **Operator statement**: one source, a subject (entity ID), a value and a quote
  that is in the source's text as Solr holds it. It is evidence of tier 4
  (kind `operator`), counts as stated, survives new readings, purges, a full reset
  and a rebuild, and is never withdrawn by another assessment, only revoked.
- **Preview** shows what it changes now; **Store and apply** confirms exactly that
  (a changed graph asks for a new preview).
- The list shows every assessment with its effect (withdrawn rows, claims held
  back since), a review hint when the source changed, and **Revoke**: the
  withdrawn evidence comes back unchanged where the source is the same revision.

Nothing is sent to a model; the index is not changed.

### Identity change preview

Two identity changes are off by default because they change entities that
already exist (docs/SCOUTRO_KG_EXTRACTION_SEMANTICS.md):

- `scoutro.kg.identity.productUrl`: a product or service joins the one with the
  same address of its own product page on the same site, and only with the same
  name (the product on the home page and on its page become one). An address
  several products of one page declare is no product page.
- `scoutro.kg.identity.providerServiceKey`: a service whose provider only the
  structured data's `provider` or the AI enrichment names joins that provider's
  service of the same category or name.

**Preview identity change** reads up to 200 active pages of one registrable
domain from the index, publishes them with the rules twice in one transaction
(as configured and with the change) and rolls back: it shows the pages whose
facts would move, entities and services before and after, the merges and the
merges a different name or another discriminator blocks. For the AI enrichment
it estimates from the stored offers how many of its services would get a key.
Nothing is written and no model is called. Switching a change on reads every
page again once with the rules (no model); a merge is not undone when it is
switched off again.

## Access And Safety

Administrator access (Digest) is required, for the page and for every API
route it uses (`/scoutro/api/v1/kg/*`). All page and graph text is rendered as
text; links to crawled pages open in a new tab without a referrer.

## Automation And API

| Endpoint | Method | Purpose |
| --- | --- | --- |
| `/scoutro/api/v1/kg/status` | GET | Status, with `collections` (vocabulary, jobs, LLM tier, documents and state per collection) and the LLM tier's counters since the start (`llm.processed`, with `valuesAccepted`, `droppedInvalid` and `droppedInvalidByReason`; `llm.structuredOutput`; the collection fit of home pages, `llm.processed.collectionFit`), its scan per collection (`llm.selection`), request budget (`llm.context`), long pages read on to the end of their content (`llm.continuation`), how much of the done pages' text was read (`llm.documents.coverage`), refusal samples (`llm.refusalSamples`), what the tier keeps between readings (`llm.storage`) and the backlog over the last day (`llm.backlog`) |
| `/scoutro/api/v1/kg/llm-refusals` | GET | Samples of what the LLM tier dropped or refused since the start, newest first (`reason`, `limit` 1–100): reason, item, predicate, types, page, chunk and an excerpt of at most 160 characters without person names, e-mail addresses or phone numbers; in memory only (at most 500, 20 per reason, 128 KiB, seven days) |
| `/scoutro/api/v1/kg/identity-preview` | POST | Identity change preview for one `domain` (`productUrl`, `providerServiceKey`, `limit` ≤ 200): baseline and preview counts, `documentsChanged`, `merges`, `conflicts`, `llm` estimate; writes nothing, calls no model; 503 `sync_unavailable` without the Solr synchronisation |
| `/scoutro/api/v1/kg/assessments` | GET, POST | Assessments: list (`status` active, revoked, all; `limit`); without `token` a preview, with the preview's `token` stored and applied (actions `withdraw`, `reclassify`, `assert` with `quote`); 409 `assessment_preview_stale`, `assessment_too_large`, `assessment_source_unavailable`, 422 `assessment_quote_not_in_source` |
| `/scoutro/api/v1/kg/assessments/{id}/revoke` | POST | Revokes an assessment; 404 unknown, 409 revoked already |
| `/scoutro/api/v1/kg/entities` | GET | Objects (`q`, `type`, `host`, `quality`, `industry`, `category`, `audience`, `offset`, `limit`, `collection`; 0.13.0: `include_stale`, `include_unconfirmed`, `review=type_unconfirmed`); each item with its `context`: hosts, collections, places, quality, sources and, for a service or job, `providers` and `provider_count`, and the times `source_loaded_at` and `extracted_at` with `extractor` and `model` |
| `/scoutro/api/v1/kg/entities/{id}/business` | GET | The business view in sections (`include=hidden_jobs`) |
| `/scoutro/api/v1/kg/entities/{id}/neighborhood` | GET | Nodes (with hosts, collections, places, quality, sources) and edges (with `direction` at the centre) (`depth`, `limit` ≤ 200, `offset`, `types`, `weak`, `derived`, `suggested`, `values`, `prices`, `include=stale`) |
| `/scoutro/api/v1/kg/services` | GET | Services of the same name across providers, read-only groups (`q`, `category`, `offset`, `limit` ≤ 50) |
| `/scoutro/api/v1/kg/services/providers` | GET | The services of one name, each with its provider (`name`, `category`, `offset`, `limit`) |
| `/scoutro/api/v1/kg/services/prices` | GET | The services with a published price, one item per provider's own service with its prices exactly as published (`name`, `category`, `status` = `current` (default), `conflicting`, `outdated`, `uncertain` or `all`, `offset`, `limit` ≤ 50, `collection`); `counts` per status and `services_with_current` follow the same rule as `with_price` of `kg/services` |
| `/scoutro/api/v1/kg/services/network` | GET | All providers of one name around a virtual centre (`center` `service_group:<name>`), one line per provider's own `offers` with its own `service` (`name`, `category`, `offset`, `limit` ≤ 200, `include=stale`) |
| `/scoutro/api/v1/kg/collections` | GET | Administrator: the knowledge graph settings of each collection (`active`, `inactive`, `vocabulary`, `vocabularySetting`, `defaultVocabulary`, documents, `state`, `llm`, `jobsExtraction`, `jobsSignals`, `jobsDisplay`, `jobsMatching`) |
| `/scoutro/api/v1/kg/collections/{collection}` | PATCH | Administrator: `{"active": true|false, "vocabulary": "care"|""|null, "llm": …, "jobsExtraction": …, "jobsSignals": …, "jobsDisplay": …, "jobsMatching": …}`; changes only that collection's keys and reopens the graph (`applied`, `backfill`, `kept`, `reextract`, `recheckJobs`) |
| `/scoutro/api/v1/kg/compare` | GET | One service category across providers (`category`) |
| `/scoutro/api/v1/kg/derived` | GET | Derived rows (`kind`, `entity`) |
| `/scoutro/api/v1/kg/facets` | GET | Industries, categories, audiences and counts of the visible graph, and `profiles` (the vocabulary of each visible collection and where it comes from); `counts=false` gives the values without counts, quickly; derived counts that could not be read give `derived: null` with `derived_error` |
| `/scoutro/api/v1/kg/entities/{id}` | GET | Object (or `{"redirect":…}` after a merge) |
| `/scoutro/api/v1/kg/entities/{id}/statements` | GET | Facts and relations (`direction=out|in`, `predicate`, `include=stale`) |
| `/scoutro/api/v1/kg/statements/{id}` / `…/evidence` | GET | One fact and its evidence (≤ 50 per page) |
| `/scoutro/api/v1/kg/hosts/{host}/entities` | GET | Objects of a host |
| `/scoutro/api/v1/kg/sources/{docId}`, `/scoutro/api/v1/kg/sources?url=…` | GET | What the graph holds from one page, by its ID or its URL |
| `/scoutro/api/v1/kg/control` | POST | `pause`, `resume`, `reconcile`, `confirm_reconcile`, `llm_retry`, `backup`, `restore` (with `backup`), `delete_backup` (with `backup`), `rebuild`, `rebuild_cancel`, `rebuild_confirm`, `derive` |
| `/scoutro/api/v1/kg/backups` | GET | The backup files with their metadata |
| `/scoutro/api/v1/kg/backups/{file}` | GET | Download one backup (SQLite file) |
| `/scoutro/api/v1/kg/export` | GET | Export pages (`cursor`, `limit` ≤ 200, `include=evidence`, `collection`) |
| `/scoutro/api/v1/kg/changes` | GET | Changes after a cursor, with delete notices (`expand=true` adds the records) |
| `/scoutro/api/v1/kg/business` | GET | The objects of one type (`type=facility|organization|job`) with contacts, operators, services and evidence, in pages (`cursor`, `limit` ≤ 25, `collection`) |
| `/scoutro/api/v1/kg/export/download` | GET | The whole export as a file (`format=ndjson|json`, `include=evidence`, `collection`) |

The export is not a snapshot: after it, read the changes from its
`next_changes` cursor. A cursor that is too old or from before a reset answers
410 with `details.full_sync`; start the export again.

The page and every route need the administrator; backups, restore, rebuild,
the collection settings and the download are never available to agents.

**Agents** get the same reads with the grant `kg.read` and export and changes
with the separate grant `kg.export` (Agents & Access), on
`/scoutro/api/agent/v1/kg/…` (also `…/kg/services/network`), always limited
to their collections. Status, controls, the collection settings and the
download are never available to agents.

**Chat:** for local and administrator use, the chat adds facts of the graph as
numbered sources marked "Scoutro knowledge graph", each linking the page it
was read from, within the chat's collection: also industries, services,
prices (always with their date), jobs (with status; salaries with unit and
date) and incoming relations; suggestions are marked as such. Settings: `scoutro.kg.chat.*`
(shown under Settings).

Settings are `scoutro.kg.*` configuration keys; they take effect at the next
start, except the collection settings saved under Settings, which reopen the
graph at once. Invalid values are listed under Settings and keep the graph off.

## Related Pages

- [SEO / Host Analysis](ScoutroSEO_p.md): tab **Knowledge** per host.
- [Index Browser](IndexBrowser_p.md): **Knowledge** links per domain and page.
- [Dashboard](scoutro-dashboard.md): knowledge graph card.
- [LLM Selection](LLMSelection_p.md): the optional model for the LLM tier.

## Durable system and need history (package B)

**System and need history** opens with ?view=history; filter an actor with
?view=history&entity=kge_… or open an observation with ?view=history&observation=kgo_….
The object view links to this history; a removed live object can still lead to its
authorized historical observations. History and audit events are paginated, with
no hidden totals. Quotes are rendered as text, not executable page markup.

Source state, vacancy status and assertion context are independent. No deadline
or confirmed end means the archived search status is unknown, even for an old
or disappeared posting. A confirmed end does not erase historical system use.
Internal use is qualified with “Zuletzt belegt am …; heutiger Einsatz nicht erneut
bestätigt”. Required/desirable knowledge remains competence, never installed
software. Customer-project work, planned/completed migrations and shutdown have
their own contexts. Later changes affect only a supported system scope.

Observation/source/processing dates remain separate; missing dates are unknown.
Assertion dates retain their original precision. Collection classification is
current, not historical: source reclassification applies to all revisions.
History details and quotes stay reachable without live statements.

**Settings** adds independent extraction, display and stored-signal matching
checkboxes. All initially inherit the previous jobs opt-in; the first edit freezes
display/matching opt-ins. Off deletes no knowledge and changes no permissions.
Only extraction changes need re-extraction. B adds no matching rules.

Read endpoints under /scoutro/api/v1/kg are history (entity/source/after/limit,
limit 1–100), entities/{id}/history, observations/{id}, and
observations/{id}/history (after/limit). Unknown or inaccessible IDs share 404.
Administrator authentication is unchanged. Agent mirrors require kg.read;
history export/changes separately require kg.export. No presets gain grants.

**Download complete authorized history** uses export/download?include=history;
the page export uses export?include=history. Schema scoutro.kg.history.v1 includes
every permitted observation and audit event, not the live export's 20-evidence
sample. Follow all next pages, check complete, then next_changes. Streams have
an explicit complete/incomplete trailer. Re-read changed observation events and
deduplicate stable kgh IDs. This is not a transaction-wide snapshot.

See [upgrade, rollback and lifecycle details](../docs/SCOUTRO_DURABLE_OBSERVATIONS.md).
Rebuild carries archived revisions/corrections/current scopes at final swap;
restore selects the chosen backup and does not merge newer history automatically.
An old schema backup does not preserve observations created after its date.

## Additional service and signal suggestions (package C)

Changing the stored-job matching setting or disabling calculation also updates
contribution change-feed notices when the graph reopens. This works while normal
calculation is paused or deferred. Turning matching off keeps historical knowledge;
turning it on again does not need a new extraction. Scores remain sorting values.
If storage refuses the notice write, reads remain available and use the changed
settings immediately. The overview shows the pending change-feed notices; storage
recovery retries them. A consumer must not infer a completed notification update
from that pending status.

Specific provider services can also match durable system/competence, construction,
energy renovation, leadership/team development and hospital-transition observations.
No declared target industry is required. Care transitions suggest **possible
cooperation partners**, not customers or confirmed cooperation. Six explicit rule
groups are described in `docs/SCOUTRO_MATCHING.md`; there is no arbitrary keyword
or LLM matching.

The suggestion details separate matching strength, service fit and temporal
restriction, show the original archived quotes and source/assignment contexts,
and retain historical dates. An expired/removed vacancy does not refute an earlier
system observation. Competence is not a confirmed installed system. Unresolved
employers are deferred; own IT/SAP consultancy/system-integrator job signals are
excluded while independently grounded reasons remain.

The same checkbox controls list and graph. Other permitted collections remain
tagged and clickable; archive-only targets open history. At most 25 reasons are
previewed; **More reasons** fetches the complete authorized pages. Visible totals,
ranking and pagination use only currently eligible, fully authorized reasons.
Technical scores are sorting values, never success probabilities.

Overview shows the service/signal calculation's examined signals and completed
provider partitions. A deferred work budget resumes later without withdrawing
unprocessed reasons. A provider above the observation limit remains deferred;
other providers continue. Operator limits, upgrade/rollback and API/agent/export
contracts are documented in `docs/SCOUTRO_MATCHING.md`.

## Zeitsteuerung der LLM-Anreicherung

Unter Einstellungen steuert ein globaler Plan ausschließlich die zusätzliche LLM-Stufe: **Wie bisher automatisch** (Standard), **Nach Zeitplan**, **Nur manuell**. Collection-Schalter und Schutzprüfungen bleiben maßgeblich. Regeln/JSON-LD, Crawling, Indexierung und gespeichertes Wissen bleiben verfügbar.

Speichern prüft den ganzen Plan und übernimmt ihn ohne Graph-Neustart oder Neuextraktion. Zeitfenster sind Von einschließlich / Bis ausschließlich; über Mitternacht gilt der Startwochentag, gleiche Zeiten bedeuten 24 Stunden. Die Planzone ist ausdrücklich gespeichert; Sommerzeitlücken erlauben keine Starts, doppelte Zeiten beide. Der optionale Mindestabstand (Standard 0) gilt gemeinsam über Worker und Format-Fallbacks, nicht für Cachetreffer.

**Jetzt anreichern** verarbeitet offene Arbeit mit Standardlimit 25 Dokumente / 100 tatsächliche Aufrufstarts und höchstens einer Stunde; Maxima 100 / 1000. **Stoppen** lässt laufende Anfragen abschließen; unfertige Ergebnisse bleiben erhalten. Manuell übersteuert das Zeitfenster, keine KG-Pause, Rechte/Collection-Auswahl, Ressourcen oder Breaker. Erledigte Seiten werden nicht neu ausgewertet; fehlgeschlagene benötigen Retry. `wake()`/Retry umgehen keinen Zeitplan.

Übersicht/Einstellungen zeigen Modus, Wochentage, Fenster, Zone, aktuellen Fensterstatus, nächsten zeitlich erlaubten Start, tatsächlichen Wartegrund, laufende Anfragen und manuellen Lauf. Der nächste Zeitpunkt garantiert keine freien Ressourcen und kein Fertigstellungsdatum. Ungültige manuell editierte Pläne pausieren nur LLM-Aufrufe.

Admin-API: `GET`/`PUT /scoutro/api/v1/kg/llm-schedule` (vollständiger Plan mit `mode`, `days`, `from`, `until`, `zone`, `minStartSeconds`); `POST /scoutro/api/v1/kg/llm-run` (`action:start`, optional `maxDocuments`/`maxRequests`, oder `action:stop`). Keine Query-Parameter, keine beliebigen Konfigurationsschlüssel, keine Agentenfreigabe. Authentifizierung und Cross-site-Prüfung wie bei bestehenden Admin-Aktionen. Technische Grenzen, Zeitsemantik und Rücknahme: [Zeitsteuerung](../docs/SCOUTRO_LLM_SCHEDULE.md).

## Scoutro accounts (protected access mode)

Accounts with the **read** right open the knowledge views (*Knowledge →
Organisations, Services, Comparisons, History*) within their collections;
without a request the view covers all of their collections, never the whole
graph. Status, controls, backups, re-resolution, the LLM tier and the
collection settings form the administrator view *Settings → Knowledge graph
operations* (`?view=operations`, an alias of the overview); for accounts the
page opens the objects view and hides the overview and settings tabs, and
the API refuses those routes (`403`). Downloads (`/kg/export`,
`/kg/export/download`, `/kg/changes`, the network as GraphML or JSON) need
the **export** right. Accounts read like agents: no model names and no
graph-wide backlog figures. See [SCOUTRO_USERS_ACCESS.md](../docs/SCOUTRO_USERS_ACCESS.md) for roles, permissions and the protected access mode.
