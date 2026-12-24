/*
 *  PortalSearch
 *  Copyright 2026 by Scoutro contributors
 *  Scoutro is an independent community project based on YaCy.
 *
 *  This library is free software; you can redistribute it and/or
 *  modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation; either version 2
 *  of the License, or (at your option) any later version.
 *
 *  This library is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *  General Public License for more details.
 */

package net.yacy.scoutro.api;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import net.yacy.ai.rag.JobSearch;
import net.yacy.ai.rag.SearchPages;
import net.yacy.ai.rag.ServiceSearch;
import net.yacy.ai.rag.SolrIndex;
import net.yacy.ai.rag.ToolContext;
import net.yacy.scoutro.knowledge.KgConfig;
import net.yacy.scoutro.knowledge.KgException;
import net.yacy.scoutro.knowledge.KgRuntime;
import net.yacy.scoutro.knowledge.read.KgReader;
import net.yacy.scoutro.knowledge.store.KgChangeLog.Viewer;
import net.yacy.search.Switchboard;

/**
 * The agent actions {@code jobs.search} and {@code providers.search} (docs/API.md, "Job and provider search"): the job and
 * the provider search of the chat ({@link JobSearch}, {@link ServiceSearch}) for programs such as a marketplace portal,
 * paged and without a model.
 * <ul>
 * <li>Exactly one collection per call: the requested one (already checked against the grant), or the only one of the
 * grant. An agent with several or with all collections must name it; the searches never run over "everything".</li>
 * <li>One such search at a time in this instance ({@link #SLOTS}): each reads the whole stock of its collection and would
 * otherwise take the few read leases of the graph from the chat and the other reads. A call waits shortly, then answers
 * {@code 503 search_busy}.</li>
 * <li>Independent of the release of the chat's tools; the grant decides.</li>
 * </ul>
 */
final class PortalSearch {

    static final int DEFAULT_LIMIT = 10;
    static final int MAX_QUERY = 300;
    static final int MAX_NAME = 80;
    static final int RETRY_SECONDS = 5;
    private static final long WAIT_MILLIS = 2_000L;
    /** shared by all requests: {@link ScopedActions} is created per request */
    static final Semaphore SLOTS = new Semaphore(1, true);

    private final Supplier<KgRuntime> knowledge;
    private final Supplier<ToolContext.Index> index;

    PortalSearch(final Supplier<KgRuntime> knowledge) {
        this(knowledge, PortalSearch::runningIndex);
    }

    /** @param index the local index read directly, or null while there is none (replaceable in tests) */
    PortalSearch(final Supplier<KgRuntime> knowledge, final Supplier<ToolContext.Index> index) {
        this.knowledge = knowledge;
        this.index = index;
    }

    private static ToolContext.Index runningIndex() {
        final Switchboard sb = Switchboard.getSwitchboard();
        return sb == null || sb.index == null || sb.index.fulltext().getDefaultConnector() == null ? null
                : new SolrIndex(() -> sb.index.fulltext().getDefaultConnector());
    }

    /** @param collections the collections of the request within the grant (null: all, none named) */
    JSONObject jobs(final Map<String, String> q, final List<String> collections) throws ApiException {
        allow(q, "q", "employer", "collection", "offset", "limit");
        final String query = text(q, "q", MAX_QUERY);
        final String employer = text(q, "employer", MAX_NAME);
        final int offset = intParam(q, "offset", 0, 0, SearchPages.MAX_OFFSET);
        final int limit = intParam(q, "limit", DEFAULT_LIMIT, 1, SearchPages.MAX_LIMIT);
        if (query == null && employer == null) {
            throw ApiException.invalid("q", "Give the subject of the postings in 'q' (e.g. 'Java Cloud') or the 'employer'.");
        }
        final JobSearch.Plan plan = JobSearch.plan(query, employer);
        if (plan.variants().isEmpty() && plan.employer() == null) {
            throw ApiException.invalid("q", "'q' names no subject of a posting (words such as 'Stellen' or 'alle' are none). For the whole"
                    + " stock of postings use kg/business?type=job.");
        }
        final String collection = one(collections);
        final KgRuntime runtime = running();
        if (runtime.config() != null && !runtime.config().jobsShown(collection)) {
            throw new ApiException(409, "jobs_display_off", "Job objects are switched off for the collection '" + collection + "' ("
                    + KgConfig.JOBS_COLLECTIONS + ", " + KgConfig.JOBS_DISPLAY_PREFIX + "<collection>).", Json.obj("collection", collection));
        }
        final ToolContext context = context(collection, runtime);
        final JobSearch.Result result = limited(() -> JobSearch.page(context, plan, offset, limit));
        if (result.error != null && result.scanned == 0) {
            throw KnowledgeApi.toApi(new KgException("unavailable".equals(result.error) ? KgException.UNAVAILABLE : result.error,
                    "the postings could not be read"), KnowledgeRead.AGENT_BASE + "/export");
        }
        return answer(() -> SearchPages.jobs(result, offset, limit), collection, runtime);
    }

    /** @param collections the collections of the request within the grant (null: all, none named) */
    JSONObject providers(final Map<String, String> q, final List<String> collections) throws ApiException {
        allow(q, "q", "place", "collection", "offset", "limit");
        final String query = text(q, "q", MAX_QUERY);
        final String place = text(q, "place", MAX_NAME);
        final int offset = intParam(q, "offset", 0, 0, SearchPages.MAX_OFFSET);
        final int limit = intParam(q, "limit", DEFAULT_LIMIT, 1, SearchPages.MAX_LIMIT);
        if (query == null) {
            throw ApiException.invalid("q", "Give the service or the problem in 'q' (e.g. 'Schimmelsanierung').");
        }
        final ServiceSearch.Plan plan = ServiceSearch.planAny(query, place);
        if (plan == null) {
            throw ApiException.invalid("q", "'q' names no service (e.g. 'Schimmelsanierung' or 'Wer hilft bei Schimmel im Keller?').");
        }
        final String collection = one(collections);
        // without a running graph the index still answers; the search then reports the missing half as a gap
        final KgRuntime runtime = this.knowledge.get();
        final ToolContext context = context(collection, runtime);
        if (!context.graph && !context.hasIndex()) {
            throw new ApiException(503, "search_unavailable", "Neither the knowledge graph nor the local index is available.");
        }
        final ServiceSearch.Result result = limited(() -> ServiceSearch.page(context, plan, offset, limit));
        return answer(() -> SearchPages.providers(result, offset, limit), collection, runtime);
    }

    // ------------------------------------------------------------------
    // scope and budget
    // ------------------------------------------------------------------

    /** The one collection of a call; never null, never several. */
    static String one(final List<String> collections) throws ApiException {
        if (collections != null && collections.size() == 1) {
            return collections.get(0);
        }
        throw ApiException.invalid("collection", "This search runs in exactly one collection; name it with the parameter 'collection'.");
    }

    private KgRuntime running() throws ApiException {
        final KgRuntime r = this.knowledge.get();
        try {
            if (r == null) {
                throw new KgException(KgException.DISABLED, "not started");
            }
            r.reader(); // the state check of every graph read
            return r;
        } catch (final KgException e) {
            throw KnowledgeApi.toApi(e, KnowledgeRead.AGENT_BASE + "/export");
        }
    }

    private static boolean isRunning(final KgRuntime r) {
        return r != null && r.state() == KgRuntime.State.RUNNING;
    }

    /** The scope of one search: this collection only, the graph read as every agent reads it. */
    private ToolContext context(final String collection, final KgRuntime runtime) {
        final ToolContext.Graph graph = !isRunning(runtime) ? null : new ToolContext.Graph() {
            @Override
            public KgReader reader() throws Exception {
                return runtime.reader().forAgents();
            }

            @Override
            public Viewer viewer(final KgReader reader, final String scope) throws Exception {
                return reader.viewer(List.of(scope));
            }
        };
        final ToolContext context = new ToolContext(collection, graph != null, null, graph, ToolContext.MIN_RESULT_CHARS, "agent");
        final ToolContext.Index direct = this.index.get();
        return direct == null ? context : context.withIndex(direct);
    }

    private static <T> T limited(final Supplier<T> search) throws ApiException {
        boolean mine = false;
        try {
            mine = SLOTS.tryAcquire(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            if (!mine) {
                throw new ApiException(503, "search_busy", "Another job or provider search is running; try again in a few seconds.",
                        Json.obj("retryAfter", RETRY_SECONDS));
            }
            return search.get();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "search_busy", "The search was interrupted; try again.", Json.obj("retryAfter", RETRY_SECONDS));
        } finally {
            if (mine) {
                SLOTS.release();
            }
        }
    }

    private interface Body {
        JSONObject get() throws JSONException;
    }

    /** The page with its collection; a collection the graph does not follow is a gap, never a complete zero. */
    private static JSONObject answer(final Body body, final String collection, final KgRuntime runtime) throws ApiException {
        try {
            final JSONObject out = body.get();
            out.put("collection", collection);
            final String gap = !isRunning(runtime) ? "graph: not running, only the pages of the index were searched"
                    : runtime.config() != null && !runtime.config().follows(collection)
                            ? "graph: the knowledge graph does not follow this collection" : null;
            if (gap != null) {
                final JSONArray gaps = out.getJSONArray("gaps");
                gaps.put(gap);
                out.put("complete", false);
            }
            return out;
        } catch (final JSONException e) {
            throw new ApiException(500, "internal_error", "The result could not be written.");
        }
    }

    // ------------------------------------------------------------------
    // parameters
    // ------------------------------------------------------------------

    private static void allow(final Map<String, String> q, final String... names) throws ApiException {
        final List<String> allowed = Arrays.asList(names);
        for (final String k : new TreeSet<>(q.keySet())) {
            if (!allowed.contains(k)) {
                throw ApiException.invalid(k, "Unknown parameter '" + k + "'. Allowed: " + String.join(", ", names) + ".");
            }
        }
    }

    private static String text(final Map<String, String> q, final String name, final int max) throws ApiException {
        final String v = q.get(name);
        if (v == null || v.trim().isEmpty()) {
            return null;
        }
        if (v.length() > max) {
            throw ApiException.invalid(name, "At most " + max + " characters.");
        }
        return v.trim();
    }

    private static int intParam(final Map<String, String> q, final String name, final int dflt, final int min, final int max)
            throws ApiException {
        final String v = q.get(name);
        if (v == null || v.trim().isEmpty()) {
            return dflt;
        }
        try {
            final int n = Integer.parseInt(v.trim());
            if (n >= min && n <= max) {
                return n;
            }
        } catch (final NumberFormatException e) {
            // the message below
        }
        throw ApiException.invalid(name, "Parameter '" + name + "' must be a whole number between " + min + " and " + max + ".");
    }
}
