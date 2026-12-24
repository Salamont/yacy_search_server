/*
 *  PortalSearchTest
 *  Copyright 2026 by Scoutro contributors
 *
 *  This library is free software; you can redistribute it and/or
 *  modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation; either version 2
 *  of the License, or (at your option) any later version.
 */

package net.yacy.scoutro.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import net.yacy.ai.rag.RagCandidate;
import net.yacy.ai.rag.ToolContext;
import net.yacy.scoutro.agents.Agent;
import net.yacy.scoutro.agents.AgentStore;
import net.yacy.scoutro.agents.ScoutroAgents;
import net.yacy.scoutro.knowledge.KgConfig;
import net.yacy.scoutro.knowledge.KgRuntime;
import net.yacy.scoutro.knowledge.KgTestSupport;
import net.yacy.scoutro.knowledge.budget.StorageGuard.WriteClass;
import net.yacy.scoutro.knowledge.extract.ExtractContext;
import net.yacy.scoutro.knowledge.extract.Extraction;
import net.yacy.scoutro.knowledge.extract.JsonLdExtractor;
import net.yacy.scoutro.knowledge.publish.Aggregates;
import net.yacy.scoutro.knowledge.publish.Publisher;
import net.yacy.scoutro.knowledge.publish.Terms;
import net.yacy.scoutro.knowledge.store.KgStore;
import net.yacy.scoutro.knowledge.vocab.KgVocabularies;

/**
 * The agent actions jobs.search and providers.search against a real graph and an index in memory: own grants, exactly one
 * collection, nothing of another collection in any field, the whole list in pages, and one search at a time.
 */
public class PortalSearchTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private final List<RagCandidate> pages = new ArrayList<>();
    private KgRuntime runtime;
    private KgStore store;
    private Publisher publisher;
    private ScoutroAgents agents;
    private long version = 1000L;
    private int agentNumber;
    /** false: the instance has no local index */
    private boolean indexed = true;

    @Before
    public void setUp() throws Exception {
        start(KgTestSupport.enabled(KgConfig.JOBS_COLLECTIONS, "*", "scoutro.kg.collections", "kga,kgb"));
        this.agents = ScoutroAgents.createForTest(this.tmp.newFolder("SETTINGS"), this.now::get);
        for (int i = 1; i <= 7; i++) {
            job("JOBAA" + i + "host01", "https://www.muster-it.example/jobs/" + i, "kga", "Java Entwickler Team " + i + " (m/w/d)", "Muster IT GmbH",
                    "Wir suchen Verstärkung für das Team " + i + ". Java und Cloud.");
        }
        job("JOBAA8host01", "https://www.muster-it.example/jobs/8", "kga", "Buchhalter (m/w/d)", "Muster IT GmbH", "Debitoren und Kreditoren.");
        job("JOBBB1host02", "https://www.geheim.example/jobs/1", "kgb", "Java Architekt (m/w/d)", "Geheime Holding AG", "Java im Konzern.");
        for (int i = 1; i <= 3; i++) {
            page("https://www.sanierung" + i + ".example/schimmel", "Schimmelsanierung Betrieb " + i,
                    "Wir bieten Schimmelsanierung an. Sitz: Musterstraße " + i + ", 12345 Musterstadt.", "kga");
        }
        page("https://www.geheim.example/schimmel", "Schimmelsanierung Geheim", "Schimmelsanierung in Musterstadt.", "kgb");
    }

    private void start(final Map<String, String> settings) throws Exception {
        this.runtime = new KgRuntime(KgTestSupport.env(this.tmp.newFolder("DATA" + settings.size()), settings, new KgTestSupport.Probe()));
        this.runtime.open();
        assertEquals(KgRuntime.State.RUNNING, this.runtime.state());
        this.store = KgTestSupport.store(this.runtime);
        final Terms terms = new Terms();
        this.store.write(WriteClass.SYSTEM, 0, tx -> {
            terms.seed(tx);
            return null;
        });
        this.publisher = new Publisher(KgTestSupport.config(settings), terms);
    }

    @After
    public void tearDown() {
        this.runtime.close();
        assertEquals("every search gave its slot back", 1, PortalSearch.SLOTS.availablePermits());
    }

    private void page(final String url, final String title, final String text, final String collection) {
        this.pages.add(new RagCandidate(url, title, "", text, java.net.URI.create(url).getHost(), List.of(collection), this.pages.size()));
    }

    private void job(final String id, final String url, final String collection, final String title, final String employer, final String text)
            throws Exception {
        final Publisher.Doc d = new Publisher.Doc();
        d.docId = id;
        d.url = url;
        d.host = java.net.URI.create(url).getHost();
        d.hostId = net.yacy.cora.document.id.DigestURL.hosthash(d.host, 443);
        d.language = "de";
        d.state = Aggregates.STATE_ACTIVE;
        d.token = new byte[8];
        d.inputHash = new byte[16];
        d.collections = List.of(collection);
        d.solrVersion = ++this.version;
        d.loadedAt = this.now.get();
        final Extraction ex = new Extraction(50);
        new JsonLdExtractor(200).extract(List.of("{\"@type\":\"JobPosting\",\"title\":\"" + title + "\",\"datePosted\":\"2026-11-02\",\"url\":\"" + url
                + "\",\"hiringOrganization\":{\"@type\":\"Organization\",\"name\":\"" + employer
                + "\"},\"jobLocation\":{\"@type\":\"Place\",\"address\":{\"@type\":\"PostalAddress\",\"addressLocality\":\"Musterstadt\","
                + "\"postalCode\":\"12345\",\"streetAddress\":\"Musterweg 1\"}}}"), d.url, d.host, d.language, ex,
                new ExtractContext(KgVocabularies.get(), Set.of(), true, true, List.of(collection)));
        final Publisher.Row cur = this.store.read(c -> Publisher.row(c, id));
        this.store.write(WriteClass.GROWTH, 0, tx -> this.publisher.apply(tx, d, cur == null ? -1L : cur.generation, ex, this.now.get()));
        page(url, title, title + ". " + text, collection);
    }

    /** The pages of a collection that hold every word as the start of a word. */
    private final class MemoryIndex implements ToolContext.Index {
        @Override
        public ToolContext.IndexPage find(final List<String> words, final String collection, final Collection<String> urls, final int offset,
                final int count) {
            assertTrue("a search always names its collection", collection != null);
            final List<RagCandidate> hits = new ArrayList<>();
            for (final RagCandidate p : PortalSearchTest.this.pages) {
                if (!p.inCollection(collection) || urls != null && !urls.contains(p.url)) continue;
                final String text = " " + (p.title + " " + p.text).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ");
                boolean all = true;
                for (final String w : words) all &= text.contains(" " + w.toLowerCase(Locale.ROOT));
                if (all) hits.add(p);
            }
            return new ToolContext.IndexPage(new ArrayList<>(hits.subList(Math.min(offset, hits.size()), Math.min(hits.size(), offset + count))),
                    hits.size());
        }
    }

    private String token(final List<String> collections, final String... actions) throws Exception {
        final Agent.Builder b = new Agent.Builder();
        b.name = "portal " + (++this.agentNumber);
        b.kind = Agent.Kind.EXTERNAL;
        b.scope = new Agent.Scope(collections == null ? new LinkedHashSet<>() : new LinkedHashSet<>(collections), collections == null);
        b.actions = new LinkedHashSet<>(Arrays.asList(actions));
        final Agent a = this.agents.store.createAgent(b);
        return this.agents.store.issueToken(a.id, 30 * AgentStore.DAY).plainText();
    }

    private AgentApi.Response with(final KgRuntime graph, final String token, final String path, final String... query) {
        final Map<String, String> q = new HashMap<>();
        for (int i = 0; i + 1 < query.length; i += 2) {
            q.put(query[i], query[i + 1]);
        }
        final PortalSearch portal = new PortalSearch(() -> graph, () -> this.indexed ? new MemoryIndex() : null);
        final AgentApi api = new AgentApi(this.agents, new ScopedActions(null, null, () -> graph, portal));
        return api.handle(new AgentApi.Request("GET", Arrays.asList(path.split("/")), q, "Bearer " + token, "10.1.2.3", null, JSONObject::new));
    }

    private AgentApi.Response get(final String token, final String path, final String... query) {
        return with(this.runtime, token, path, query);
    }

    private static String code(final AgentApi.Response r) {
        return r.body.optJSONObject("error") == null ? null : r.body.optJSONObject("error").optString("code");
    }

    private static JSONObject ok(final AgentApi.Response r) {
        assertEquals(r.body.toString(), 200, r.status);
        assertFalse("nothing of the other collection: " + r.body, r.body.toString().toLowerCase(Locale.ROOT).contains("geheim"));
        return r.body;
    }

    @Test
    public void jobsAreFoundWithTheirSourceAndHowTheyShowTheSubject() throws Exception {
        final JSONObject r = ok(get(token(List.of("kga"), "jobs.search"), "search/jobs", "q", "Java Cloud"));
        assertEquals("scoutro.jobs.search.v1", r.getString("schema"));
        assertEquals("kga", r.getString("collection"));
        assertEquals(7, r.getInt("found"));
        assertEquals(8, r.getInt("scanned"));
        assertTrue(r.toString(), r.getBoolean("complete") && r.getBoolean("evidence_complete"));
        assertEquals(7, r.getJSONObject("per_subject").getInt("Java"));
        final JSONObject job = r.getJSONArray("items").getJSONObject(0);
        assertTrue(job.getString("id").startsWith("kge_"));
        assertEquals("Muster IT GmbH", job.getString("employer"));
        assertEquals("the town of an address without a name of the place", "Musterstadt", job.getString("place"));
        assertEquals("2026-11-02", job.getString("date_posted"));
        assertTrue(job.getString("url").startsWith("https://www.muster-it.example/jobs/"));
        assertFalse(job.isNull("loaded_at"));
        assertTrue(job.isNull("valid_through"));
        assertFalse(job.getBoolean("partial"));
        final Map<String, String> how = new HashMap<>();
        for (int i = 0; i < job.getJSONArray("matches").length(); i++) {
            how.put(job.getJSONArray("matches").getJSONObject(i).getString("subject"), job.getJSONArray("matches").getJSONObject(i).getString("shown_by"));
        }
        assertEquals(Map.of("Java", "title", "Cloud", "page_text"), how);
        assertTrue(job.getString("excerpt").contains("Cloud"));
    }

    @Test
    public void pagesCoverTheWholeListOnce() throws Exception {
        final String t = token(List.of("kga"), "jobs.search", "providers.search");
        for (final String[] search : new String[][] {{"search/jobs", "Java", "7", "id"}, {"search/providers", "Schimmelsanierung", "3", "host"}}) {
            final Set<String> seen = new LinkedHashSet<>();
            Object offset = 0;
            int calls = 0;
            while (offset != JSONObject.NULL) {
                final JSONObject r = ok(get(t, search[0], "q", search[1], "limit", "2", "offset", offset.toString()));
                assertEquals(search[2], Integer.toString(r.getInt("found")));
                final JSONArray items = r.getJSONArray("items");
                assertTrue(items.length() <= 2);
                for (int i = 0; i < items.length(); i++) assertTrue("once", seen.add(items.getJSONObject(i).getString(search[3])));
                offset = r.get("next_offset");
                assertTrue(++calls < 10);
            }
            assertEquals(search[2], Integer.toString(seen.size()));
            final JSONObject beyond = ok(get(t, search[0], "q", search[1], "offset", "50"));
            assertEquals(0, beyond.getJSONArray("items").length());
            assertTrue(beyond.isNull("next_offset"));
        }
    }

    @Test
    public void anEmployerLimitsTheListToItsPostings() throws Exception {
        final String t = token(List.of("kga"), "jobs.search");
        final JSONObject own = ok(get(t, "search/jobs", "employer", "Muster IT"));
        assertEquals(8, own.getInt("found"));
        assertEquals("Muster IT", own.getString("employer"));
        assertEquals("the other collection's employer is unknown here", 0,
                get(t, "search/jobs", "employer", "Geheime Holding").body.getInt("found"));
    }

    @Test
    public void providersCarryServiceAndPlaceWithTheirEvidence() throws Exception {
        final JSONObject r = ok(get(token(List.of("kga"), "providers.search"), "search/providers", "q", "Schimmelsanierung", "place", "Musterstadt"));
        assertEquals("scoutro.providers.search.v1", r.getString("schema"));
        assertEquals(3, r.getInt("found"));
        assertEquals("Musterstadt", r.getString("place"));
        int places = 0;
        for (final String k : r.getJSONObject("per_place").keySet()) places += r.getJSONObject("per_place").getInt(k);
        assertEquals("every provider has one relation to the place", 3, places);
        final JSONObject p = r.getJSONArray("items").getJSONObject(0);
        assertTrue("no graph entity: known by its pages", p.isNull("id"));
        assertEquals("[\"page_text\"]", p.getJSONArray("service_shown_by").toString());
        assertTrue(p.getString("host").startsWith("sanierung"));
        assertTrue(p.getString("excerpt").contains("Schimmelsanierung"));
        assertTrue(p.getJSONObject("place").has("relation"));
        assertFalse("no place asked, no place told", ok(get(token(List.of("kga"), "providers.search"), "search/providers", "q",
                "Schimmelsanierung")).has("per_place"));
    }

    @Test
    public void everySearchNeedsItsGrantAndExactlyOneCollection() throws Exception {
        final String jobs = token(List.of("kga"), "jobs.search");
        assertEquals(403, get(jobs, "search/providers", "q", "Schimmelsanierung").status);
        assertEquals(403, get(token(List.of("kga"), "search", "kg.read", "kg.export", "providers.search"), "search/jobs", "q", "Java").status);
        final AgentApi.Response foreign = get(jobs, "search/jobs", "q", "Java", "collection", "kgb");
        assertEquals(403, foreign.status);
        for (final List<String> scope : Arrays.asList(List.of("kga", "kgb"), (List<String>) null)) {
            final String t = token(scope, "jobs.search", "providers.search");
            for (final String path : new String[] {"search/jobs", "search/providers"}) {
                final AgentApi.Response r = get(t, path, "q", "Java");
                assertEquals("never several collections at once", 400, r.status);
                assertEquals("collection", r.body.getJSONObject("error").getJSONObject("details").getString("field"));
            }
            assertEquals(7, ok(get(t, "search/jobs", "q", "Java", "collection", "kga")).getInt("found"));
        }
    }

    @Test
    public void invalidRequestsNameTheirField() throws Exception {
        final String t = token(List.of("kga"), "jobs.search", "providers.search");
        final String[][] bad = {{"search/jobs", "q", "offset", "0"}, {"search/jobs", "q", "q", "alle Stellen"}, {"search/jobs", "limit", "q", "Java", "limit", "26"},
                {"search/jobs", "offset", "q", "Java", "offset", "-1"}, {"search/jobs", "source", "q", "Java", "source", "network"},
                {"search/jobs", "q", "q", "x".repeat(301)}, {"search/providers", "q", "place", "Musterstadt"},
                {"search/providers", "limit", "q", "Schimmel", "limit", "viele"}};
        for (final String[] b : bad) {
            final AgentApi.Response r = get(t, b[0], Arrays.copyOfRange(b, 2, b.length));
            assertEquals(Arrays.toString(b) + r.body, 400, r.status);
            assertEquals(b[1], r.body.getJSONObject("error").getJSONObject("details").getString("field"));
        }
        assertEquals(405, AgentApi.route("POST", List.of("search", "jobs")).error.status());
        assertEquals(404, AgentApi.route("GET", List.of("search", "people")).error.status());
    }

    @Test
    public void aMissingHalfIsAGapAndNeverACompleteZero() throws Exception {
        final String t = token(List.of("kga"), "jobs.search", "providers.search");
        final AgentApi.Response off = with(null, t, "search/jobs", "q", "Java");
        assertEquals(409, off.status);
        assertEquals("kg_disabled", code(off));
        final JSONObject providers = ok(with(null, t, "search/providers", "q", "Schimmelsanierung"));
        assertEquals(3, providers.getInt("found"));
        assertFalse(providers.getBoolean("complete"));
        assertTrue(providers.getJSONArray("gaps").toString().contains("graph"));
        this.indexed = false;
        final JSONObject jobs = ok(get(t, "search/jobs", "q", "Java Cloud"));
        assertEquals("the titles still count", 7, jobs.getInt("found"));
        assertFalse(jobs.getBoolean("complete"));
        assertEquals(503, with(null, t, "search/providers", "q", "Schimmelsanierung").status);
        // a collection the graph does not follow
        this.indexed = true;
        final JSONObject unknown = ok(get(token(null, "jobs.search"), "search/jobs", "q", "Java", "collection", "new-web"));
        assertEquals(0, unknown.getInt("found"));
        assertFalse(unknown.toString(), unknown.getBoolean("complete"));
    }

    @Test
    public void jobObjectsSwitchedOffAreRefusedNotReportedAsZero() throws Exception {
        this.runtime.close();
        start(KgTestSupport.enabled(KgConfig.JOBS_COLLECTIONS, "*", KgConfig.JOBS_DISPLAY_COLLECTIONS, "kgb", "scoutro.kg.collections", "kga,kgb"));
        final AgentApi.Response r = get(token(List.of("kga"), "jobs.search"), "search/jobs", "q", "Java");
        assertEquals(409, r.status);
        assertEquals("jobs_display_off", code(r));
    }

    @Test
    public void oneSearchAtATime() throws Exception {
        final String t = token(List.of("kga"), "jobs.search");
        PortalSearch.SLOTS.acquire();
        try {
            final AgentApi.Response r = get(t, "search/jobs", "q", "Java");
            assertEquals(503, r.status);
            assertEquals("search_busy", code(r));
            assertEquals(PortalSearch.RETRY_SECONDS, r.body.getJSONObject("error").getJSONObject("details").getInt("retryAfter"));
        } finally {
            PortalSearch.SLOTS.release();
        }
        assertEquals(7, ok(get(t, "search/jobs", "q", "Java")).getInt("found"));
    }
}
