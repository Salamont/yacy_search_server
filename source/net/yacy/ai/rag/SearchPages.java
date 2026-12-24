/* Copyright 2026 Scoutro contributors. LGPL-2.1-or-later. */
package net.yacy.ai.rag;

import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The job and the provider search as structured data for programs (the agent actions {@code jobs.search} and
 * {@code providers.search}, docs/API.md): the searches of the chat ({@link JobSearch}, {@link ServiceSearch}) with the
 * whole list in pages, without a model, without numbered sources and without instructions to a model.
 * <p>
 * Titles, names and excerpts are text of the indexed pages and facts read from them: untrusted data for the consumer.
 * Each page runs the search again over the current stock, so a list can shift between two pages.
 */
public final class SearchPages {

    public static final String JOBS_SCHEMA = "scoutro.jobs.search.v1";
    public static final String PROVIDERS_SCHEMA = "scoutro.providers.search.v1";
    /** items of one page */
    public static final int MAX_LIMIT = 25;
    /** how far a list can be paged */
    public static final int MAX_OFFSET = 10_000;

    private SearchPages() {
    }

    /** A page of the job postings that match the plan. */
    public static JSONObject jobs(final JobSearch.Result result, final int offset, final int limit) throws JSONException {
        final JSONObject out = new JSONObject(true);
        out.put("schema", JOBS_SCHEMA);
        out.put("subjects", new JSONArray(result.plan.criteria()));
        out.put("employer", orNull(result.plan.employer()));
        out.put("found", result.found);
        out.put("records", result.records);
        out.put("scanned", result.scanned);
        out.put("complete", result.complete);
        out.put("gaps", new JSONArray(result.gaps));
        out.put("per_subject", counts(result.perSubject));
        out.put("mentions", result.mentions);
        out.put("pages_not_attributed", result.pageOnly);
        page(out, offset, limit, result.jobs.size(), result.found);
        out.put("evidence_complete", !result.evidenceFailed);
        final JSONArray items = new JSONArray();
        for (final JobSearch.Job job : result.jobs) {
            final JSONObject o = new JSONObject(true);
            o.put("id", job.id);
            o.put("title", RagContext.clean(job.title, RagContext.MAX_TITLE_CHARS));
            o.put("employer", orNull(job.employer));
            o.put("place", orNull(job.place));
            o.put("employment_type", orNull(job.employmentType));
            o.put("date_posted", orNull(job.datePosted));
            o.put("valid_through", orNull(job.validThrough));
            o.put("url", orNull(job.url));
            o.put("collection", orNull(job.collection));
            o.put("loaded_at", orNull(job.loadedAt));
            final JSONArray shown = new JSONArray();
            for (final Map.Entry<String, Integer> e : job.how.entrySet()) {
                shown.put(new JSONObject(true).put("subject", e.getKey()).put("shown_by", e.getValue() >= JobSearch.BY_TITLE ? "title"
                        : e.getValue() == JobSearch.BY_FACT ? "fact" : "page_text"));
            }
            o.put("matches", shown);
            o.put("missing", new JSONArray(job.missing));
            o.put("partial", job.partial());
            o.put("excerpt", orNull(job.excerpt));
            items.put(o);
        }
        out.put("items", items);
        return out;
    }

    /** A page of the providers that match the plan. */
    public static JSONObject providers(final ServiceSearch.Result result, final int offset, final int limit) throws JSONException {
        final ServiceSearch.Plan plan = result.plan;
        final JSONObject out = new JSONObject(true);
        out.put("schema", PROVIDERS_SCHEMA);
        out.put("services", new JSONArray(plan.services));
        out.put("place", orNull(plan.place));
        out.put("found", result.found);
        out.put("complete", !result.lowerBound());
        out.put("gaps", new JSONArray(result.gaps));
        if (plan.place != null) {
            out.put("per_place", counts(result.perPlace));
            out.put("place_complete", !result.placeOpen());
            out.put("place_gaps", new JSONArray(result.placeGaps));
        }
        page(out, offset, limit, result.providers.size(), result.found);
        out.put("evidence_complete", !result.evidenceFailed);
        final RagQuery words = RagQuery.prepare(String.join(" ", plan.services) + (plan.place == null ? "" : " " + plan.place));
        final JSONArray items = new JSONArray();
        for (final ServiceSearch.Provider p : result.providers) {
            final JSONObject o = new JSONObject(true);
            o.put("id", orNull(p.entity)); // null: known by the pages of its host only
            o.put("name", RagContext.clean(p.name, RagContext.MAX_TITLE_CHARS));
            o.put("host", orNull(p.host));
            o.put("url", orNull(p.url()));
            o.put("collection", orNull(p.collection));
            final JSONArray by = new JSONArray();
            if (p.byGraph) by.put("graph");
            if (p.byText) by.put("page_text");
            o.put("service_shown_by", by);
            o.put("page_count", Math.max(p.pageCount, p.byText ? p.pages.size() : 0));
            if (plan.place != null) {
                o.put("place", new JSONObject(true).put("relation", p.place).put("evidence", orNull(p.placeEvidence))
                        .put("source_url", orNull(p.placeSource)).put("note", orNull(p.placeNote)));
            }
            String excerpt = null;
            if (p.text.length() > 0) {
                excerpt = RagContext.excerpt(new RagCandidate(p.url(), p.name, "", p.text.toString(), "", List.of(), 0), words,
                        ServiceSearch.EXCERPT_CHARS);
            }
            o.put("excerpt", orNull(excerpt));
            items.put(o);
        }
        out.put("items", items);
        return out;
    }

    private static void page(final JSONObject out, final int offset, final int limit, final int shown, final int found) throws JSONException {
        final int next = offset + shown;
        out.put("offset", offset);
        out.put("limit", limit);
        out.put("next_offset", shown > 0 && next < found && next <= MAX_OFFSET ? (Object) next : JSONObject.NULL);
    }

    private static JSONObject counts(final Map<String, Integer> counts) throws JSONException {
        final JSONObject out = new JSONObject(true);
        for (final Map.Entry<String, Integer> e : counts.entrySet()) out.put(e.getKey(), e.getValue().intValue());
        return out;
    }

    private static Object orNull(final String value) {
        return value == null || value.isEmpty() ? JSONObject.NULL : value;
    }
}
