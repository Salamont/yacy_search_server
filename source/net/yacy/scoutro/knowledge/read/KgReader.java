/*
 *  KgReader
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

package net.yacy.scoutro.knowledge.read;

import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import net.yacy.cora.document.id.DigestURL;
import net.yacy.scoutro.knowledge.KgConfig;
import net.yacy.scoutro.knowledge.KgException;
import net.yacy.scoutro.knowledge.KgJson;
import net.yacy.scoutro.knowledge.extract.Vocabulary;
import net.yacy.scoutro.knowledge.store.KgChangeLog.Viewer;
import net.yacy.scoutro.knowledge.store.KgStore;

/**
 * The read projection {@code scoutro.kg.v1} (docs/SCOUTRO_KNOWLEDGE_GRAPH.md,
 * 4.5 and 8.1): entities, statements, evidence, hosts and sources, for one
 * viewer.
 * <p>
 * Visibility is computed from evidence: a piece of evidence is visible if its
 * document is in one of the viewer's collections, a statement if it has
 * visible evidence, an entity if it has a visible statement. Names, aliases,
 * identifiers, quality, {@code last_confirmed}, counts, hosts and the
 * collections of a source are computed <em>only</em> over visible evidence,
 * so a filtered view never reveals anything of another collection; an
 * invisible object is {@code not_found}, exactly like a missing one. The
 * administrator without a filter is {@link Viewer#ALL}. Every call is one or
 * a few bounded read leases; nothing is written.
 */
public final class KgReader {

    public static final String SCHEMA = "scoutro.kg.v1";
    public static final int MAX_LIMIT = 100;
    public static final int MAX_EVIDENCE_LIMIT = 50;
    public static final int MAX_OFFSET = 10_000;
    /** Statements read for one entity summary (names, quality, counts). */
    static final int SUMMARY_STATEMENTS = 2000;

    public static final Pattern ENTITY_ID = Pattern.compile("^kge_[a-z2-7]{20}$");
    public static final Pattern STATEMENT_ID = Pattern.compile("^kgs_[a-z2-7]{20}$");
    public static final Pattern DOC_ID = Pattern.compile("^[A-Za-z0-9_-]{12}$");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+");

    static final String[] QUALITY = {null, "supported", "uncertain", "conflicting", "stale"};
    static final String[] STATE = {null, "active", "unavailable", "gone", "expired"};
    static final String[] KIND = {null, "jsonld", "metadata", "rule", "llm", "operator"};

    private final KgStore store;
    private final KgConfig cfg;
    private final LongSupplier clock;
    /** False on the agent routes: the extractor of a piece of evidence without the model name and prompt hash. */
    private final boolean modelDetail;

    /** The read lease of this reader's own reads in milliseconds; 0: the configured one. */
    private final long leaseMillis;

    public KgReader(final KgStore store, final KgConfig cfg, final LongSupplier clock) {
        this(store, cfg, clock, true, 0L);
    }

    private KgReader(final KgStore store, final KgConfig cfg, final LongSupplier clock, final boolean modelDetail, final long leaseMillis) {
        this.store = store;
        this.cfg = cfg;
        this.clock = clock;
        this.modelDetail = modelDetail;
        this.leaseMillis = leaseMillis;
    }

    /**
     * The reader for agents: the same projection, but evidence names only the
     * extractor and its version ({@code llm/1}), not the configured model.
     */
    public KgReader forAgents() {
        return new KgReader(this.store, this.cfg, this.clock, false, this.leaseMillis);
    }

    /**
     * The same projection for an interactive caller (the chat's tools): the model is not named, as for agents, and each
     * read of this reader is interrupted after {@code millis} ({@link KgException#READ_TIMEOUT}), never later than the
     * configured lease.
     */
    public KgReader within(final long millis) {
        return new KgReader(this.store, this.cfg, this.clock, false, Math.max(1L, Math.min(millis, this.cfg.readMaxTransactionMillis)));
    }

    private <T> T read(final KgStore.SqlWork<T> work) throws KgException {
        return this.leaseMillis > 0L ? this.store.read(work, this.leaseMillis) : this.store.read(work);
    }

    KgStore store() {
        return this.store;
    }

    KgConfig config() {
        return this.cfg;
    }

    long now() {
        return this.clock.getAsLong();
    }

    /** Thrown for an unknown or invisible object (404 {@code not_found}). */
    public static final class NotFound extends Exception {
        private static final long serialVersionUID = 1L;

        public NotFound(final String what) {
            super(what);
        }
    }

    /** Query of the entity list. */
    public static final class EntityQuery {
        public String q;
        public String type;
        public String host;
        public String quality;
        /** Vocabulary 2: a NACE code; entities with an industry at this code or finer. */
        public String industry;
        /** A service category: entities offering a service of it (or services of it). */
        public String category;
        /** An audience code (customer type, segment, target category or industry). */
        public String audience;
        /**
         * 0.13.0: also entities without a current statement (their sources left the index or are too old); by default a list and
         * its count hold only entities with a current statement ({@link #currentStatement}), as the entity's own view shows them.
         */
        public boolean includeStale;
        /** 0.13.0: also facilities and sites whose type no source confirms ({@code type_unconfirmed}) in a filter by their type. */
        public boolean includeUnconfirmed;
        /** 0.13.0: {@code type_unconfirmed} lists only the places whose type no source confirms (the review report). */
        public String review;
        public int offset;
        public int limit = 25;
        /** Every word of {@link #q} must be a whole word of the name; by default the last one may be the start of a word. */
        public boolean wholeWords;
    }

    // --------------------------------------------------------------- viewer

    /** The viewer for collection names; null names = {@link Viewer#ALL}; unknown names see nothing. */
    public Viewer viewer(final Collection<String> collections) throws KgException {
        if (collections == null) {
            return Viewer.ALL;
        }
        return read(c -> {
            final Set<Integer> ids = new TreeSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT coll_id FROM kg_collection WHERE name = ?")) {
                for (final String name : collections) {
                    ps.setString(1, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            ids.add(rs.getInt(1));
                        }
                    }
                }
            }
            return Viewer.of(ids);
        });
    }

    /** A view filter may narrow an authenticated grant, never widen it. */
    public static Viewer within(final Viewer view, final Viewer permitted) {
        if (permitted.all()) return view;
        if (view.all()) return permitted;
        final Set<Integer> collections = new TreeSet<>(view.collections());
        collections.retainAll(permitted.collections());
        return Viewer.of(collections);
    }

    /** SQL condition: document {@code alias} is in the viewer's collections ("1" for all). */
    static String visibleDoc(final Viewer v, final String alias) {
        if (v.all()) {
            return "1";
        }
        return "EXISTS (SELECT 1 FROM kg_doc_collection vdc WHERE vdc.doc_rowid = " + alias + ".doc_rowid AND vdc.coll_id IN ("
                + ids(v) + "))";
    }

    private static String ids(final Viewer v) {
        final StringBuilder sb = new StringBuilder();
        for (final Integer i : v.collections()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(i.intValue());
        }
        return sb.length() == 0 ? "-1" : sb.toString();
    }

    /** SQL condition: statement {@code alias} has visible evidence. */
    static String visibleStatement(final Viewer v, final String alias) {
        if (v.all()) {
            return "1";
        }
        return "EXISTS (SELECT 1 FROM kg_statement_scope vss WHERE vss.stmt_rowid = " + alias + ".stmt_rowid AND vss.coll_id IN ("
                + ids(v) + "))";
    }

    /** SQL condition: entity {@code alias} is visible. */
    static String visibleEntity(final Viewer v, final String alias) {
        if (v.all()) {
            return alias + ".status = 1";
        }
        return alias + ".status = 1 AND EXISTS (SELECT 1 FROM kg_entity_scope ves WHERE ves.ent_rowid = " + alias
                + ".ent_rowid AND ves.coll_id IN (" + ids(v) + "))";
    }

    /** SQL condition: document {@code d} is current (4.4): active, or unavailable within the grace period, and not too old. */
    String currentDoc(final String d, final long now) {
        return "((" + d + ".state = 1 OR (" + d + ".state = 2 AND " + d + ".state_since >= " + (now - this.cfg.unavailableGraceMillis)
                + ")) AND (" + d + ".loaded_at IS NULL OR " + d + ".loaded_at >= " + (now - this.cfg.maxAgeMillis) + "))";
    }

    /**
     * SQL condition: statement {@code alias} has a current source the viewer
     * sees ({@link #current} as a query), so a list or a count agrees with
     * the status the viewer's own view gives the fact.
     */
    String currentStatement(final Viewer v, final String alias, final long now) {
        return "EXISTS (SELECT 1 FROM kg_evidence ce JOIN kg_doc cd ON cd.doc_rowid = ce.doc_rowid WHERE ce.stmt_rowid = " + alias + ".stmt_rowid"
                + " AND (cd.state = 1 OR (cd.state = 2 AND cd.state_since >= " + (now - this.cfg.unavailableGraceMillis) + "))"
                + " AND (cd.loaded_at IS NULL OR cd.loaded_at >= " + (now - this.cfg.maxAgeMillis) + ") AND " + visibleDoc(v, "cd") + ")";
    }

    /**
     * 0.13.0, SQL condition: entity {@code alias} is a place whose type no source the viewer sees confirms: a current
     * {@code type_unconfirmed} mark of the LLM tier, and no current name of it from another tier or from a page without the mark.
     */
    String typeUnconfirmed(final Viewer v, final String alias, final long now) {
        final String mark = "(SELECT term_id FROM kg_vocab WHERE kind = 2 AND name = '" + Vocabulary.TYPE_UNCONFIRMED + "')";
        return "EXISTS (SELECT 1 FROM kg_statement us WHERE us.subj = " + alias + ".ent_rowid AND us.pred = " + mark + " AND "
                + currentStatement(v, "us", now) + ") AND NOT EXISTS (SELECT 1 FROM kg_statement ns JOIN kg_evidence ne ON ne.stmt_rowid"
                + " = ns.stmt_rowid JOIN kg_doc nd ON nd.doc_rowid = ne.doc_rowid WHERE ns.subj = " + alias + ".ent_rowid AND ns.pred ="
                + " (SELECT term_id FROM kg_vocab WHERE kind = 2 AND name = 'name') AND " + currentDoc("nd", now) + " AND " + visibleDoc(v, "nd")
                + " AND (ne.tier < 3 OR NOT EXISTS (SELECT 1 FROM kg_statement ms JOIN kg_evidence me ON me.stmt_rowid = ms.stmt_rowid"
                + " WHERE ms.subj = " + alias + ".ent_rowid AND ms.pred = " + mark + " AND me.doc_rowid = ne.doc_rowid)))";
    }

    boolean current(final int state, final long stateSince, final Long loadedAt, final long now) {
        final boolean live = state == 1 || (state == 2 && now - stateSince <= this.cfg.unavailableGraceMillis);
        return live && (loadedAt == null || now - loadedAt <= this.cfg.maxAgeMillis);
    }

    // ---------------------------------------------------------- statistics

    /** What one viewer sees of one statement. */
    static final class Stat {
        final long rowid;
        final long subj;
        final String predicate;
        final Long objEnt;
        final String objVal;
        final String publicId;
        final long firstSeenStored;
        boolean visible;
        boolean current;
        boolean supported;
        boolean stated;
        final Set<Long> docs = new HashSet<>();
        final Set<String> kinds = new TreeSet<>();
        Long lastConfirmed;
        /** The last load of any visible page behind it, current or not: when a fact that is gone was last seen. */
        Long lastSeen;
        /**
         * 0.13.0: when the newest evidence was extracted ({@code observed_at}; of a current source if there is one), and by which
         * extractor ({@code name/version}) and model: a reading of today never makes an old source look freshly confirmed.
         */
        Long extractedAt;
        String extractedBy;
        String extractedModel;
        private boolean extractedCurrent;
        Long firstObserved;
        String quality;

        Stat(final long rowid, final long subj, final String predicate, final Long objEnt, final String objVal, final String publicId,
                final long firstSeen) {
            this.rowid = rowid;
            this.subj = subj;
            this.predicate = predicate;
            this.objEnt = objEnt;
            this.objVal = objVal;
            this.publicId = publicId;
            this.firstSeenStored = firstSeen;
        }

        int rank() {
            switch (this.quality) {
                case "supported":
                    return 1;
                case "conflicting":
                    return 2;
                case "uncertain":
                    return 3;
                default:
                    return 4;
            }
        }
    }

    static final String STMT_COLUMNS = "s.stmt_rowid, s.subj, v.name, s.obj_ent, s.obj_val, s.public_id, s.first_seen";

    static Stat stat(final ResultSet rs) throws SQLException {
        return new Stat(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getObject(4) == null ? null : rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getLong(7));
    }

    /** Fills the visible evidence aggregates of {@code stats}, then the quality with the conflict rule. */
    void compute(final Connection c, final Collection<Stat> stats, final Viewer v, final long now) throws SQLException {
        if (stats.isEmpty()) {
            return;
        }
        final Map<Long, Stat> byRow = new HashMap<>();
        for (final Stat s : stats) {
            byRow.put(s.rowid, s);
        }
        final List<Long> rows = new ArrayList<>(byRow.keySet());
        for (int from = 0; from < rows.size(); from += 500) {
            final List<Long> part = rows.subList(from, Math.min(rows.size(), from + 500));
            final StringBuilder in = new StringBuilder();
            for (final Long r : part) {
                in.append(in.length() == 0 ? "" : ",").append(r.longValue());
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT e.stmt_rowid, e.certainty, e.tier, e.kind, d.doc_rowid, d.state,"
                    + " d.state_since, d.loaded_at, e.observed_at, x.name, x.version, x.model FROM kg_evidence e JOIN kg_doc d"
                    + " ON d.doc_rowid = e.doc_rowid JOIN kg_extractor x ON x.ext_id = e.ext_id WHERE e.stmt_rowid IN (" + in + ") AND "
                    + visibleDoc(v, "d"));
                    ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    final Stat s = byRow.get(rs.getLong(1));
                    s.visible = true;
                    final int kind = rs.getInt(4);
                    if (kind >= 1 && kind < KIND.length) {
                        s.kinds.add(KIND[kind]);
                    }
                    final long observed = rs.getLong(9);
                    s.firstObserved = s.firstObserved == null ? observed : Math.min(s.firstObserved, observed);
                    final int state = rs.getInt(6);
                    final Long loaded = rs.getObject(8) == null ? null : rs.getLong(8);
                    if (loaded != null && (s.lastSeen == null || loaded > s.lastSeen)) {
                        s.lastSeen = loaded;
                    }
                    final boolean live = current(state, rs.getLong(7), loaded, now);
                    // the newest extraction, of a current source before any other
                    if (s.extractedAt == null || live && !s.extractedCurrent || live == s.extractedCurrent && observed > s.extractedAt) {
                        s.extractedAt = observed;
                        s.extractedBy = rs.getString(10) + "/" + rs.getString(11);
                        // agents see no model names (forAgents)
                        s.extractedModel = !this.modelDetail || rs.getString(12) == null || rs.getString(12).isEmpty() ? null : rs.getString(12);
                        s.extractedCurrent = live;
                    }
                    if (!live) {
                        continue;
                    }
                    s.current = true;
                    s.docs.add(rs.getLong(5));
                    if (rs.getInt(2) == 1) {
                        s.stated = true;
                        if (state == 1 && rs.getInt(3) != 3) {
                            s.supported = true;
                        }
                    }
                    if (loaded != null && (s.lastConfirmed == null || loaded > s.lastConfirmed)) {
                        s.lastConfirmed = loaded;
                    }
                }
            }
        }
        for (final Stat s : stats) {
            s.quality = !s.current ? "stale" : s.supported ? "supported" : "uncertain";
        }
        // the conflict rule over the viewer's statements: a functional predicate with more than one supported object
        final Map<String, List<Stat>> groups = new LinkedHashMap<>();
        for (final Stat s : stats) {
            final Vocabulary.Predicate p = Vocabulary.predicate(s.predicate);
            if (p != null && p.functional && "supported".equals(s.quality)) {
                groups.computeIfAbsent(s.subj + ":" + s.predicate, k -> new ArrayList<>()).add(s);
            }
        }
        for (final Map.Entry<String, List<Stat>> g : groups.entrySet()) {
            final Stat first = g.getValue().get(0);
            int supported = 0;
            final List<Stat> siblings = siblings(c, first.subj, first.predicate, v);
            compute0(c, siblings, v, now);
            for (final Stat s : siblings) {
                if (s.supported && s.current) {
                    supported++;
                }
            }
            if (supported > 1) {
                for (final Stat s : g.getValue()) {
                    s.quality = "conflicting";
                }
            }
        }
    }

    /** {@link #compute} without the conflict rule (for siblings). */
    private void compute0(final Connection c, final List<Stat> stats, final Viewer v, final long now) throws SQLException {
        final Map<Long, Stat> byRow = new HashMap<>();
        for (final Stat s : stats) {
            byRow.put(s.rowid, s);
        }
        if (byRow.isEmpty()) {
            return;
        }
        final StringBuilder in = new StringBuilder();
        for (final Long r : byRow.keySet()) {
            in.append(in.length() == 0 ? "" : ",").append(r.longValue());
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT e.stmt_rowid, e.certainty, e.tier, d.state, d.state_since, d.loaded_at"
                + " FROM kg_evidence e JOIN kg_doc d ON d.doc_rowid = e.doc_rowid WHERE e.stmt_rowid IN (" + in + ") AND "
                + visibleDoc(v, "d")); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                final Stat s = byRow.get(rs.getLong(1));
                final int state = rs.getInt(4);
                if (current(state, rs.getLong(5), rs.getObject(6) == null ? null : rs.getLong(6), now)) {
                    s.current = true;
                    if (rs.getInt(2) == 1 && state == 1 && rs.getInt(3) != 3) {
                        s.supported = true;
                    }
                }
            }
        }
    }

    private static List<Stat> siblings(final Connection c, final long subj, final String predicate, final Viewer v) throws SQLException {
        final List<Stat> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + STMT_COLUMNS + " FROM kg_statement s JOIN kg_vocab v"
                + " ON v.term_id = s.pred WHERE s.subj = ? AND v.kind = 2 AND v.name = ? AND " + visibleStatement(v, "s") + " LIMIT 50")) {
            ps.setLong(1, subj);
            ps.setString(2, predicate);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(stat(rs));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------- entities

    /** One page of visible entities, newest first, with the summary of each. */
    public JSONObject entities(final EntityQuery q, final Viewer v) throws KgException {
        final long now = this.clock.getAsLong();
        return read(c -> {
            final StringBuilder where = new StringBuilder(visibleEntity(v, "e"));
            final List<Object> args = new ArrayList<>();
            // a filter by quality "stale" asks for the others
            final boolean stale = q.includeStale || "stale".equals(q.quality);
            if (q.type != null) {
                where.append(" AND e.type = (SELECT term_id FROM kg_vocab WHERE kind = 1 AND name = ?)");
                args.add(q.type);
            }
            if (q.host != null) {
                final List<String> hostIds = hostIds(q.host);
                // 0.13.0: by the host's current pages; a page that left the index lists nothing of its own
                where.append(" AND e.ent_rowid IN (SELECT s.subj FROM kg_doc d JOIN kg_evidence ev ON ev.doc_rowid = d.doc_rowid"
                        + " JOIN kg_statement s ON s.stmt_rowid = ev.stmt_rowid WHERE d.host_id IN (")
                        .append(placeholders(hostIds.size())).append(") AND ").append(visibleDoc(v, "d"))
                        .append(stale ? "" : " AND " + currentDoc("d", now)).append(")");
                args.addAll(hostIds);
            }
            if (!stale) {
                where.append(" AND EXISTS (SELECT 1 FROM kg_statement cs WHERE cs.subj = e.ent_rowid AND ").append(currentStatement(v, "cs", now))
                        .append(")");
            }
            if (Vocabulary.TYPE_UNCONFIRMED.equals(q.review)) {
                where.append(" AND ").append(typeUnconfirmed(v, "e", now));
            } else if (q.type != null && !q.includeUnconfirmed && (Vocabulary.FACILITY.equals(q.type) || Vocabulary.SITE.equals(q.type))) {
                where.append(" AND NOT (").append(typeUnconfirmed(v, "e", now)).append(")");
            }
            if (q.q != null) {
                final String match = ftsQuery(q.q, !q.wholeWords);
                if (match == null) {
                    return page(q.offset, q.limit, 0L, new JSONArray(), c, v);
                }
                where.append(" AND e.ent_rowid IN (SELECT s.subj FROM kg_name_fts f JOIN kg_statement s ON s.stmt_rowid = f.rowid"
                        + " WHERE kg_name_fts MATCH ? AND ").append(visibleStatement(v, "s")).append(")");
                args.add(match);
            }
            if (q.quality != null) {
                where.append(" AND ").append(entityQuality(q.quality, v, now));
            }
            if (q.industry != null) {
                final List<String> codes = within(q.industry);
                where.append(" AND e.ent_rowid IN (SELECT s.subj FROM kg_statement s JOIN kg_vocab iv ON iv.term_id = s.pred WHERE iv.kind = 2"
                        + " AND iv.name = 'industry' AND s.obj_val IN (").append(placeholders(codes.size())).append(") AND ")
                        .append(visibleStatement(v, "s")).append(")");
                args.addAll(codes);
            }
            if (q.category != null) {
                where.append(" AND (e.ent_rowid IN (SELECT o.subj FROM kg_statement o JOIN kg_vocab ov ON ov.term_id = o.pred JOIN kg_statement k"
                        + " ON k.subj = o.obj_ent JOIN kg_vocab kv ON kv.term_id = k.pred WHERE ov.kind = 2 AND ov.name = 'offers' AND kv.kind = 2"
                        + " AND kv.name = 'category' AND k.obj_val = ? AND ").append(visibleStatement(v, "o")).append(" AND ")
                        .append(visibleStatement(v, "k")).append(") OR e.ent_rowid IN (SELECT k.subj FROM kg_statement k JOIN kg_vocab kv"
                        + " ON kv.term_id = k.pred WHERE kv.kind = 2 AND kv.name = 'category' AND k.obj_val = ? AND ")
                        .append(visibleStatement(v, "k")).append("))");
                args.add(q.category);
                args.add(q.category);
            }
            if (q.audience != null) {
                where.append(" AND e.ent_rowid IN (SELECT s.subj FROM kg_statement s JOIN kg_vocab av ON av.term_id = s.pred WHERE av.kind = 2"
                        + " AND av.name IN ('customer_type', 'audience_segment', 'target_category', 'target_industry', 'company_size')"
                        + " AND s.obj_val = ? AND ").append(visibleStatement(v, "s")).append(")");
                args.add(q.audience);
            }
            final long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM kg_entity e WHERE " + where)) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    total = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            final List<long[]> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT e.ent_rowid FROM kg_entity e WHERE " + where
                    + " ORDER BY e.created_seq DESC, e.ent_rowid DESC LIMIT ? OFFSET ?")) {
                final List<Object> a = new ArrayList<>(args);
                a.add(q.limit);
                a.add(q.offset);
                bind(ps, a);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new long[] {rs.getLong(1)});
                    }
                }
            }
            final List<Long> page = new ArrayList<>();
            for (final long[] r : rows) {
                page.add(r[0]);
            }
            // hosts, collections, places and, for services and jobs, the providers: batched for the whole page
            final Map<Long, JSONObject> context = EntityContexts.json(c, page, v, this, now);
            final JSONArray items = new JSONArray();
            for (final Long r : page) {
                final JSONObject o = summary(c, r, v, now, false);
                KgJson.put(o, "context", context.get(r));
                items.put(o);
            }
            final JSONObject out = page(q.offset, q.limit, total, items, c, v);
            if (Vocabulary.TYPE_UNCONFIRMED.equals(q.review)) {
                KgJson.put(out, "review", review(c, where.toString(), args, v));
            }
            return out;
        });
    }

    /**
     * 0.13.0: the review report of the places whose type no source confirms, per collection and model (the mark's evidence;
     * agents see no model): {collection, model, entities}.
     */
    private JSONArray review(final Connection c, final String where, final List<Object> args, final Viewer v) throws SQLException {
        final JSONArray out = new JSONArray();
        try (PreparedStatement ps = c.prepareStatement("SELECT k.name, x.model, count(DISTINCT s.subj) FROM kg_statement s JOIN kg_evidence ev"
                + " ON ev.stmt_rowid = s.stmt_rowid JOIN kg_extractor x ON x.ext_id = ev.ext_id JOIN kg_doc_collection dc ON dc.doc_rowid = ev.doc_rowid"
                + " JOIN kg_collection k ON k.coll_id = dc.coll_id WHERE s.pred = (SELECT term_id FROM kg_vocab WHERE kind = 2 AND name = '"
                + Vocabulary.TYPE_UNCONFIRMED + "')" + (v.all() ? "" : " AND dc.coll_id IN (" + ids(v) + ")")
                + " AND s.subj IN (SELECT e.ent_rowid FROM kg_entity e WHERE " + where + ") GROUP BY k.name, x.model ORDER BY k.name, x.model")) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(KgJson.obj("collection", rs.getString(1), "model", this.modelDetail ? rs.getString(2) : null, "entities", rs.getLong(3)));
                }
            }
        }
        return out;
    }

    /** The NACE codes at {@code code} or finer (an industry filter matches finer classifications too). */
    static List<String> within(final String code) {
        final net.yacy.scoutro.knowledge.vocab.Nace nace = net.yacy.scoutro.knowledge.vocab.KgVocabularies.get().nace;
        final List<String> out = new ArrayList<>();
        if (nace.size() > 0) {
            for (final String c : nace.codes()) {
                if (nace.within(c, code)) {
                    out.add(c);
                }
            }
        }
        if (out.isEmpty()) {
            out.add(code);
        }
        return out;
    }

    /** Entity filter by viewer quality: supported (or conflicting), uncertain, or stale. */
    private String entityQuality(final String quality, final Viewer v, final long now) {
        final String evidence = "SELECT 1 FROM kg_statement qs JOIN kg_evidence qe ON qe.stmt_rowid = qs.stmt_rowid"
                + " JOIN kg_doc qd ON qd.doc_rowid = qe.doc_rowid WHERE qs.subj = e.ent_rowid AND " + visibleDoc(v, "qd") + " AND "
                + currentDoc("qd", now);
        final String supported = "EXISTS (" + evidence + " AND qe.certainty = 1 AND qd.state = 1 AND qe.tier <> 3)";
        final String current = "EXISTS (" + evidence + ")";
        switch (quality) {
            case "supported":
                return supported;
            case "uncertain":
                return current + " AND NOT " + supported;
            default:
                return "NOT " + current;
        }
    }

    /** The entity (or a redirect to the visible survivor of a merge). */
    public JSONObject entity(final String id, final Viewer v) throws KgException, NotFound {
        final long now = this.clock.getAsLong();
        final Object r = read(c -> {
            final long[] ent = entityRow(c, id, v);
            if (ent == null) {
                return null;
            }
            if (ent[1] != 0L) {
                return KgJson.obj("schema", SCHEMA, "redirect", publicId(c, ent[1]));
            }
            final JSONObject o = summary(c, ent[0], v, now, true);
            KgJson.put(o, "schema", SCHEMA);
            asOf(c, o);
            return o;
        });
        if (r == null) {
            throw new NotFound("entity " + id);
        }
        return (JSONObject) r;
    }

    /**
     * {rowid, redirect target rowid or 0}; null if unknown or invisible. A
     * merged entity or a redirect ID answers with the survivor if that is
     * visible to the viewer.
     */
    static long[] entityRow(final Connection c, final String id, final Viewer v) throws SQLException {
        long rowid = 0L;
        int status = 0;
        long merged = 0L;
        try (PreparedStatement ps = c.prepareStatement("SELECT ent_rowid, status, coalesce(merged_into, 0) FROM kg_entity WHERE public_id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    rowid = rs.getLong(1);
                    status = rs.getInt(2);
                    merged = rs.getLong(3);
                }
            }
        }
        long target = 0L;
        if (rowid == 0L) {
            try (PreparedStatement ps = c.prepareStatement("SELECT target_rowid FROM kg_entity_redirect WHERE public_id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    target = rs.getLong(1);
                }
            }
        } else if (status == 2) {
            target = merged;
        }
        if (target != 0L) {
            for (int i = 0; i < 16; i++) {
                try (PreparedStatement ps = c.prepareStatement("SELECT status, coalesce(merged_into, 0) FROM kg_entity WHERE ent_rowid = ?")) {
                    ps.setLong(1, target);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getInt(1) == 1) {
                            break;
                        }
                        target = rs.getLong(2);
                    }
                }
            }
            return entityVisible(c, target, v) ? new long[] {target, target} : null;
        }
        return entityVisible(c, rowid, v) ? new long[] {rowid, 0L} : null;
    }

    private static boolean entityVisible(final Connection c, final long rowid, final Viewer v) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM kg_entity e WHERE e.ent_rowid = ? AND " + visibleEntity(v, "e"))) {
            ps.setLong(1, rowid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Names, identifiers, quality, dates and counts of one entity over the viewer's evidence. */
    JSONObject summary(final Connection c, final long rowid, final Viewer v, final long now, final boolean detail)
            throws SQLException {
        String publicId = null;
        String type = null;
        String kind = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT e.public_id, t.name, e.subkind FROM kg_entity e JOIN kg_vocab t"
                + " ON t.term_id = e.type WHERE e.ent_rowid = ?")) {
            ps.setLong(1, rowid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    publicId = rs.getString(1);
                    type = rs.getString(2);
                    kind = rs.getString(3);
                }
            }
        }
        final List<Stat> stats = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + STMT_COLUMNS + " FROM kg_statement s JOIN kg_vocab v ON v.term_id = s.pred"
                + " WHERE s.subj = ? AND " + visibleStatement(v, "s") + " LIMIT " + SUMMARY_STATEMENTS)) {
            ps.setLong(1, rowid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    stats.add(stat(rs));
                }
            }
        }
        compute(c, stats, v, now);
        Stat name = null;
        final Set<String> aliases = new LinkedHashSet<>();
        final JSONArray identifiers = new JSONArray();
        final Set<Long> docs = new HashSet<>();
        Long last = null;
        Long first = null;
        Stat extracted = null;
        String quality = "stale";
        int count = 0;
        for (final Stat s : stats) {
            if (!s.visible) {
                continue;
            }
            count++;
            if (s.extractedAt != null && (extracted == null || s.extractedCurrent && !extracted.extractedCurrent
                    || s.extractedCurrent == extracted.extractedCurrent && s.extractedAt > extracted.extractedAt)) {
                extracted = s;
            }
            docs.addAll(s.docs);
            if (s.lastConfirmed != null && (last == null || s.lastConfirmed > last)) {
                last = s.lastConfirmed;
            }
            final long f = v.all() ? s.firstSeenStored : s.firstObserved == null ? s.firstSeenStored : s.firstObserved;
            first = first == null ? f : Math.min(first, f);
            if (rankOf(s.quality) < rankOf(quality)) {
                quality = s.quality;
            }
            if (Vocabulary.NAME.equals(s.predicate)) {
                if (name == null || better(s, name)) {
                    name = s;
                }
            } else if (Vocabulary.ALIAS.equals(s.predicate) && s.objVal != null) {
                aliases.add(s.objVal);
            } else if (s.predicate.startsWith("identifier:") && s.objVal != null) {
                identifiers.put(KgJson.obj("scheme", s.predicate.substring("identifier:".length()), "value", s.objVal, "quality",
                        s.quality));
            }
        }
        for (final Stat s : stats) {
            if (s.visible && Vocabulary.NAME.equals(s.predicate) && s != name && s.objVal != null && !"stale".equals(s.quality)) {
                aliases.add(s.objVal);
            }
        }
        final JSONObject o = KgJson.obj("id", publicId, "type", type, "kind", kind, "name", name == null ? null : name.objVal);
        // the name to show: the stated one, else a legal name, the site's operator or the domain; never the ID (package 6.1)
        DisplayNames.put(o, DisplayNames.of(c, rowid, type, name == null ? null : name.objVal, aliases, v));
        if (detail) {
            KgJson.put(o, "aliases", new JSONArray(aliases));
            KgJson.put(o, "identifiers", identifiers);
        }
        KgJson.put(o, "quality", quality);
        // 0.11.5: the role read from keys, relations and name (operator, brand, manufacturer, or a generic word stored as a name)
        KgJson.put(o, "role", EntityRoles.of(c, rowid, type, name == null ? null : name.objVal, v));
        KgJson.put(o, "first_seen", iso(first));
        KgJson.put(o, "last_confirmed", iso(last));
        times(o, last, extracted);
        KgJson.put(o, "counts", KgJson.obj("statements", count, "sources", docs.size(), "truncated", stats.size() >= SUMMARY_STATEMENTS));
        if (detail) {
            KgJson.put(o, "hosts", hosts(c, rowid, v));
            KgJson.put(o, "possible_duplicates", duplicates(c, rowid, type, name == null ? null : name.objVal, v));
        }
        return o;
    }

    private static int rankOf(final String q) {
        switch (q) {
            case "supported":
                return 1;
            case "conflicting":
                return 2;
            case "uncertain":
                return 3;
            default:
                return 4;
        }
    }

    /** The better display name: quality, then current sources, then the latest confirmation. */
    private static boolean better(final Stat a, final Stat b) {
        if (a.rank() != b.rank()) {
            return a.rank() < b.rank();
        }
        if (a.docs.size() != b.docs.size()) {
            return a.docs.size() > b.docs.size();
        }
        final long la = a.lastConfirmed == null ? 0L : a.lastConfirmed;
        final long lb = b.lastConfirmed == null ? 0L : b.lastConfirmed;
        return la > lb;
    }

    /** Hosts of the viewer's documents with evidence for the entity (at most 20). */
    private static JSONArray hosts(final Connection c, final long rowid, final Viewer v) throws SQLException {
        final Set<String> out = new TreeSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT d.url FROM kg_statement s JOIN kg_evidence e"
                + " ON e.stmt_rowid = s.stmt_rowid JOIN kg_doc d ON d.doc_rowid = e.doc_rowid WHERE s.subj = ? AND "
                + visibleDoc(v, "d") + " LIMIT 200")) {
            ps.setLong(1, rowid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next() && out.size() < 20) {
                    final String h = host(rs.getString(1));
                    if (h != null) {
                        out.add(h);
                    }
                }
            }
        }
        return new JSONArray(out);
    }

    /** Visible entities of the same type with the same visible name (at most 5); never merged automatically. */
    private static JSONArray duplicates(final Connection c, final long rowid, final String type, final String name, final Viewer v)
            throws SQLException {
        final JSONArray out = new JSONArray();
        final String match = name == null ? null : ftsPhrase(name);
        if (match == null) {
            return out;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT e.public_id FROM kg_name_fts f JOIN kg_statement s"
                + " ON s.stmt_rowid = f.rowid JOIN kg_entity e ON e.ent_rowid = s.subj JOIN kg_vocab t ON t.term_id = e.type"
                + " WHERE kg_name_fts MATCH ? AND e.ent_rowid <> ? AND t.name = ? AND lower(s.obj_val) = lower(?) AND "
                + visibleStatement(v, "s") + " AND " + visibleEntity(v, "e") + " LIMIT 5")) {
            ps.setString(1, match);
            ps.setLong(2, rowid);
            ps.setString(3, type);
            ps.setString(4, name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1));
                }
            }
        }
        return out;
    }

    // ----------------------------------------------------------- statements

    /** Statements of an entity: its own facts and relations ({@code out}) or the relations pointing to it ({@code in}). */
    public JSONObject entityStatements(final String id, final String predicate, final boolean incoming, final boolean includeStale,
            final int offset, final int limit, final Viewer v) throws KgException, NotFound {
        final long now = this.clock.getAsLong();
        final Object r = read(c -> {
            final long[] ent = entityRow(c, id, v);
            if (ent == null) {
                return null;
            }
            if (ent[1] != 0L) {
                return KgJson.obj("schema", SCHEMA, "redirect", publicId(c, ent[1]));
            }
            final StringBuilder where = new StringBuilder(incoming ? "s.obj_ent = ?" : "s.subj = ?");
            where.append(" AND ").append(visibleStatement(v, "s"));
            final List<Object> args = new ArrayList<>();
            args.add(ent[0]);
            if (predicate != null) {
                where.append(" AND v.name = ?");
                args.add(predicate);
            }
            if (!includeStale) {
                where.append(" AND EXISTS (SELECT 1 FROM kg_evidence ce JOIN kg_doc cd ON cd.doc_rowid = ce.doc_rowid"
                        + " WHERE ce.stmt_rowid = s.stmt_rowid AND ").append(visibleDoc(v, "cd")).append(" AND ")
                        .append(currentDoc("cd", now)).append(")");
            }
            final String from = " FROM kg_statement s JOIN kg_vocab v ON v.term_id = s.pred WHERE " + where;
            final long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*)" + from)) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    total = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            final List<Stat> stats = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + STMT_COLUMNS + from + " ORDER BY v.name, s.stmt_rowid LIMIT ? OFFSET ?")) {
                final List<Object> a = new ArrayList<>(args);
                a.add(limit);
                a.add(offset);
                bind(ps, a);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        stats.add(stat(rs));
                    }
                }
            }
            compute(c, stats, v, now);
            final JSONArray items = new JSONArray();
            for (final Stat s : stats) {
                items.put(statementJson(c, s, v));
            }
            final JSONObject page = page(offset, limit, total, items, c, v);
            KgJson.put(page, "entity", id);
            KgJson.put(page, "direction", incoming ? "in" : "out");
            return page;
        });
        if (r == null) {
            throw new NotFound("entity " + id);
        }
        return (JSONObject) r;
    }

    /** One statement. */
    public JSONObject statement(final String id, final Viewer v) throws KgException, NotFound {
        final long now = this.clock.getAsLong();
        final Object r = read(c -> {
            final Stat s = statementRow(c, id, v);
            if (s == null) {
                return null;
            }
            if (s.publicId == null) {
                return KgJson.obj("schema", SCHEMA, "redirect", statementPublicId(c, s.rowid));
            }
            compute(c, List.of(s), v, now);
            final JSONObject o = statementJson(c, s, v);
            KgJson.put(o, "schema", SCHEMA);
            asOf(c, o);
            return o;
        });
        if (r == null) {
            throw new NotFound("statement " + id);
        }
        return (JSONObject) r;
    }

    /** The statement row for an ID or a redirect ID (then {@code publicId} is null); null if unknown or invisible. */
    static Stat statementRow(final Connection c, final String id, final Viewer v) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + STMT_COLUMNS + " FROM kg_statement s JOIN kg_vocab v ON v.term_id = s.pred"
                + " WHERE s.public_id = ? AND " + visibleStatement(v, "s"))) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return stat(rs);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT s.stmt_rowid, s.subj, v.name, s.obj_ent, s.obj_val, NULL, s.first_seen"
                + " FROM kg_statement_redirect r JOIN kg_statement s ON s.stmt_rowid = r.target_rowid JOIN kg_vocab v ON v.term_id = s.pred"
                + " WHERE r.public_id = ? AND " + visibleStatement(v, "s"))) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? stat(rs) : null;
            }
        }
    }

    JSONObject statementJson(final Connection c, final Stat s, final Viewer v) throws SQLException {
        final Vocabulary.Predicate p = Vocabulary.predicate(s.predicate);
        final JSONObject object;
        if (s.objEnt != null) {
            final String name = visibleName(c, s.objEnt, v);
            object = DisplayNames.put(KgJson.obj("entity", publicId(c, s.objEnt), "name", name), DisplayNames.known(c, s.objEnt, name, v));
        } else {
            object = KgJson.obj("value", s.objVal, "datatype", p == null ? Vocabulary.T_STRING : p.datatype);
        }
        final String subjectName = visibleName(c, s.subj, v);
        final JSONObject o = KgJson.obj("id", s.publicId, "subject", publicId(c, s.subj), "subject_name", subjectName);
        // the names to show of both ends (package 6.1); never an ID
        DisplayNames.put(o, DisplayNames.known(c, s.subj, subjectName, v), "subject_");
        KgJson.put(o, "predicate", s.predicate);
        KgJson.put(o, "object", object);
        KgJson.put(o, "quality", s.quality);
        KgJson.put(o, "certainty", s.stated || !s.current ? "stated" : "hedged");
        KgJson.put(o, "kinds", new JSONArray(s.kinds));
        KgJson.put(o, "first_seen", iso(v.all() ? s.firstSeenStored : s.firstObserved));
        KgJson.put(o, "last_confirmed", iso(s.lastConfirmed));
        times(o, s.lastConfirmed, s);
        KgJson.put(o, "sources", s.docs.size());
        return o;
    }

    /**
     * 0.13.0: the two times of a fact (docs/SCOUTRO_KNOWLEDGE_GRAPH.md, 40): {@code source_loaded_at}, the newest crawl of a
     * current source ({@code last_confirmed} is the same time, kept for the contract), and {@code extracted_at}, when its newest
     * evidence was extracted, with the extractor and (not for agents) the model of that evidence.
     */
    static void times(final JSONObject o, final Long sourceLoadedAt, final Stat extracted) {
        KgJson.put(o, "source_loaded_at", iso(sourceLoadedAt));
        KgJson.put(o, "extracted_at", extracted == null ? null : iso(extracted.extractedAt));
        KgJson.put(o, "extractor", extracted == null ? null : extracted.extractedBy);
        KgJson.put(o, "model", extracted == null ? null : extracted.extractedModel);
    }

    /** The best name of an entity among the viewer's name statements (stored order; nothing invisible is read). */
    static String visibleName(final Connection c, final long ent, final Viewer v) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT s.obj_val FROM kg_statement s JOIN kg_vocab v ON v.term_id = s.pred"
                + " WHERE s.subj = ? AND v.kind = 2 AND v.name = 'name' AND " + visibleStatement(v, "s")
                + " ORDER BY s.quality, s.current_sources DESC, s.last_confirmed DESC LIMIT 1")) {
            ps.setLong(1, ent);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    // -------------------------------------------------------------- evidence

    /** The visible evidence of a statement, newest observation first. */
    public JSONObject evidence(final String id, final int offset, final int limit, final Viewer v) throws KgException, NotFound {
        final Object r = read(c -> {
            final Stat s = statementRow(c, id, v);
            if (s == null) {
                return null;
            }
            final String from = " FROM kg_evidence e JOIN kg_doc d ON d.doc_rowid = e.doc_rowid JOIN kg_extractor x ON x.ext_id = e.ext_id"
                    + " WHERE e.stmt_rowid = ? AND " + visibleDoc(v, "d");
            final long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*)" + from)) {
                ps.setLong(1, s.rowid);
                try (ResultSet rs = ps.executeQuery()) {
                    total = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            final JSONArray items = new JSONArray();
            try (PreparedStatement ps = c.prepareStatement("SELECT d.doc_rowid, d.doc_id, d.url, d.state, d.loaded_at, e.observed_at, e.kind,"
                    + " e.tier, e.certainty, e.locator, e.excerpt, x.name, x.version, x.model, x.prompt_hash" + from
                    + " ORDER BY e.observed_at DESC, d.doc_id LIMIT ? OFFSET ?")) {
                ps.setLong(1, s.rowid);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.put(evidenceJson(c, rs, v));
                    }
                }
            }
            final JSONObject page = page(offset, limit, total, items, c, v);
            KgJson.put(page, "statement", s.publicId != null ? s.publicId : statementPublicId(c, s.rowid));
            return page;
        });
        if (r == null) {
            throw new NotFound("statement " + id);
        }
        return (JSONObject) r;
    }

    /**
     * The newest visible evidence of several statements in one read (the chat's tools): statement ID to its evidence
     * rows, at most {@code perStatement} each. A statement that is unknown or invisible to the viewer has no entry.
     */
    public Map<String, JSONArray> evidenceOf(final Collection<String> statementIds, final int perStatement, final Viewer v) throws KgException {
        return read(c -> {
            final Map<String, JSONArray> out = new LinkedHashMap<>();
            for (final String id : statementIds) {
                if (id == null || !STATEMENT_ID.matcher(id).matches() || out.containsKey(id)) {
                    continue;
                }
                final Stat s = statementRow(c, id, v);
                if (s == null) {
                    continue;
                }
                final JSONArray items = new JSONArray();
                try (PreparedStatement ps = c.prepareStatement("SELECT d.doc_rowid, d.doc_id, d.url, d.state, d.loaded_at, e.observed_at, e.kind,"
                        + " e.tier, e.certainty, e.locator, e.excerpt, x.name, x.version, x.model, x.prompt_hash FROM kg_evidence e"
                        + " JOIN kg_doc d ON d.doc_rowid = e.doc_rowid JOIN kg_extractor x ON x.ext_id = e.ext_id"
                        + " WHERE e.stmt_rowid = ? AND " + visibleDoc(v, "d") + " ORDER BY e.observed_at DESC, d.doc_id LIMIT ?")) {
                    ps.setLong(1, s.rowid);
                    ps.setInt(2, perStatement);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            items.put(evidenceJson(c, rs, v));
                        }
                    }
                }
                out.put(id, items);
            }
            return out;
        });
    }

    /** One evidence row: columns doc_rowid, doc_id, url, state, loaded_at, observed_at, kind, tier, certainty, locator, excerpt, extractor (4). */
    JSONObject evidenceJson(final Connection c, final ResultSet rs, final Viewer v) throws SQLException {
        final int state = rs.getInt(4);
        final int kind = rs.getInt(7);
        final String model = rs.getString(14);
        final String prompt = rs.getString(15);
        String extractor = rs.getString(12) + "/" + rs.getString(13);
        if (this.modelDetail && model != null && !model.isEmpty()) {
            extractor += " (" + model + (prompt == null || prompt.isEmpty() ? "" : ", prompt " + prompt.substring(0, Math.min(8, prompt.length())))
                    + ")";
        }
        final String url = rs.getString(3);
        return KgJson.obj("doc_id", rs.getString(2), "url", url, "host", host(url), "collections", docCollections(c, rs.getLong(1), v),
                "state", state >= 1 && state <= 4 ? STATE[state] : null, "loaded_at", iso(rs.getObject(5) == null ? null : rs.getLong(5)),
                "observed_at", iso(rs.getLong(6)), "kind", kind >= 1 && kind < KIND.length ? KIND[kind] : null, "tier", rs.getInt(8),
                "certainty", rs.getInt(9) == 2 ? "hedged" : "stated", "extractor", extractor, "locator", rs.getString(10),
                "excerpt", rs.getString(11));
    }

    /** Collections of a document the viewer may see. */
    static JSONArray docCollections(final Connection c, final long docRowid, final Viewer v) throws SQLException {
        final JSONArray out = new JSONArray();
        try (PreparedStatement ps = c.prepareStatement("SELECT k.coll_id, k.name FROM kg_doc_collection dc JOIN kg_collection k"
                + " ON k.coll_id = dc.coll_id WHERE dc.doc_rowid = ? ORDER BY k.name")) {
            ps.setLong(1, docRowid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (v.all() || v.collections().contains(rs.getInt(1))) {
                        out.put(rs.getString(2));
                    }
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- job digests (the chat's job search)

    /** One job posting as the chat's job search reads it: its visible current facts, their excerpts and its page. */
    public static final class JobDigest {
        public final String id;
        public final long rowid;
        public String name;
        /** predicate and value (a related entity by its visible name) of every visible current statement */
        public final List<String[]> facts = new ArrayList<>();
        /** the excerpts of their visible current evidence (the advertisement's text around a fact) */
        public final List<String> excerpts = new ArrayList<>();
        /** the page the posting was read from (the evidence of its name first), its collection and load date */
        public String url;
        public String collection;
        public String loadedAt;

        JobDigest(final String id, final long rowid) {
            this.id = id;
            this.rowid = rowid;
        }
    }

    /** A page of job digests in row order; {@code last} continues it, {@code more} says whether there are more. */
    public static final class JobPage {
        public final List<JobDigest> items;
        public final long last;
        public final boolean more;

        JobPage(final List<JobDigest> items, final long last, final boolean more) {
            this.items = items;
            this.last = last;
            this.more = more;
        }
    }

    static final int JOB_EXCERPTS = 24;

    /**
     * The visible current job postings of the viewer after row {@code after} (or those of {@code ids}), at most
     * {@code limit}, with their facts and excerpts: one read, three queries, for the chat's job search, which must see
     * the whole released stock and not only the names the name index finds. Read only; the viewer's scope as everywhere.
     */
    public JobPage jobDigests(final Viewer v, final Collection<String> ids, final long after, final int limit) throws KgException {
        return entityDigests(v, Vocabulary.JOB, ids, after, limit);
    }

    /**
     * As {@link #jobDigests}, for entities of {@code type} (null: any type, then only of {@code ids}): the providers of the chat's
     * provider search with their addresses, service areas and pages.
     */
    public JobPage entityDigests(final Viewer v, final String type, final Collection<String> ids, final long after, final int limit)
            throws KgException {
        final long now = this.clock.getAsLong();
        if (type == null && ids == null) throw new IllegalArgumentException("a type or the IDs");
        return read(c -> {
            final List<Object> args = new ArrayList<>();
            final StringBuilder where = new StringBuilder(visibleEntity(v, "e"));
            if (type != null) {
                where.append(" AND e.type = (SELECT term_id FROM kg_vocab WHERE kind = 1 AND name = ?)");
                args.add(type);
            }
            where.append(" AND EXISTS (SELECT 1 FROM kg_statement cs WHERE cs.subj = e.ent_rowid AND ").append(currentStatement(v, "cs", now))
                    .append(")");
            if (ids != null) {
                final List<String> wanted = new ArrayList<>();
                for (final String id : ids) if (id != null && !id.isEmpty() && wanted.size() < 1000) wanted.add(id);
                if (wanted.isEmpty()) return new JobPage(new ArrayList<>(), after, false);
                where.append(" AND e.public_id IN (").append(placeholders(wanted.size())).append(")");
                args.addAll(wanted);
            }
            where.append(" AND e.ent_rowid > ?");
            args.add(after);
            final Map<Long, JobDigest> jobs = new LinkedHashMap<>();
            boolean more = false;
            try (PreparedStatement ps = c.prepareStatement("SELECT e.ent_rowid, e.public_id FROM kg_entity e WHERE " + where
                    + " ORDER BY e.ent_rowid LIMIT ?")) {
                final List<Object> a = new ArrayList<>(args);
                a.add(limit + 1);
                bind(ps, a);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (jobs.size() >= limit) {
                            more = true;
                            break;
                        }
                        jobs.put(rs.getLong(1), new JobDigest(rs.getString(2), rs.getLong(1)));
                    }
                }
            }
            if (jobs.isEmpty()) return new JobPage(new ArrayList<>(), after, false);
            final String in = placeholders(jobs.size());
            final List<Object> rows = new ArrayList<>(jobs.keySet());
            // the facts: literal values, or the visible name of the related entity (employer, place)
            try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, v.name, s.obj_val, (SELECT n.obj_val FROM kg_statement n JOIN kg_vocab nv"
                    + " ON nv.term_id = n.pred WHERE n.subj = s.obj_ent AND nv.kind = 2 AND nv.name = '" + Vocabulary.NAME + "' AND "
                    + visibleStatement(v, "n") + " ORDER BY n.stmt_rowid LIMIT 1) FROM kg_statement s JOIN kg_vocab v ON v.term_id = s.pred"
                    + " WHERE s.subj IN (" + in + ") AND " + visibleStatement(v, "s") + " AND " + currentStatement(v, "s", now)
                    + " ORDER BY s.subj, s.stmt_rowid")) {
                bind(ps, rows);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        final JobDigest job = jobs.get(rs.getLong(1));
                        final String predicate = rs.getString(2);
                        final String value = rs.getString(3) != null ? rs.getString(3) : rs.getString(4);
                        if (job == null || value == null || value.isEmpty()) continue;
                        if (Vocabulary.NAME.equals(predicate) && job.name == null) job.name = value;
                        job.facts.add(new String[] {predicate, value});
                    }
                }
            }
            // the evidence: its page (that of the name first) and the excerpts
            // CROSS JOIN fixes the order (the statements of these entities, their evidence, its page): left to the planner, the
            // conditions on the page's state made it start from every current page of the graph and all their evidence
            try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, v.name, d.url, d.doc_rowid, d.loaded_at, ev.excerpt FROM kg_statement s"
                    + " CROSS JOIN kg_vocab v ON v.term_id = s.pred CROSS JOIN kg_evidence ev ON ev.stmt_rowid = s.stmt_rowid CROSS JOIN kg_doc d"
                    + " ON d.doc_rowid = ev.doc_rowid WHERE s.subj IN (" + in + ") AND " + visibleStatement(v, "s") + " AND " + visibleDoc(v, "d")
                    + " AND " + currentDoc("d", now) + " ORDER BY s.subj, CASE WHEN v.name = '" + Vocabulary.NAME + "' THEN 0 ELSE 1 END,"
                    + " ev.observed_at DESC, d.doc_id")) {
                bind(ps, rows);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        final JobDigest job = jobs.get(rs.getLong(1));
                        if (job == null) continue;
                        if (job.url == null && rs.getString(3) != null) {
                            job.url = rs.getString(3);
                            final JSONArray collections = docCollections(c, rs.getLong(4), v);
                            job.collection = collections.length() == 0 ? null : collections.optString(0, null);
                            job.loadedAt = iso(rs.getObject(5) == null ? null : rs.getLong(5));
                        }
                        final String excerpt = rs.getString(6);
                        if (excerpt != null && !excerpt.isEmpty() && job.excerpts.size() < JOB_EXCERPTS && !job.excerpts.contains(excerpt)) {
                            job.excerpts.add(excerpt);
                        }
                    }
                }
            }
            long last = after;
            for (final Long r : jobs.keySet()) last = Math.max(last, r);
            return new JobPage(new ArrayList<>(jobs.values()), last, more);
        });
    }

    /**
     * The town of each of these job postings by the address of the place it is located at: a posting mostly states an address
     * without a name of the place, which the digest then cannot name. ID of the posting to locality; without one absent.
     */
    public Map<String, String> jobLocalities(final Viewer v, final Collection<String> ids) throws KgException {
        final List<Object> wanted = new ArrayList<>();
        for (final String id : ids) if (id != null && !id.isEmpty() && wanted.size() < 1000) wanted.add(id);
        if (wanted.isEmpty()) return new LinkedHashMap<>();
        final long now = this.clock.getAsLong();
        return read(c -> {
            final Map<String, String> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT e.public_id, t.obj_val FROM kg_entity e JOIN kg_statement s ON s.subj = e.ent_rowid"
                    + " JOIN kg_vocab v ON v.term_id = s.pred JOIN kg_statement t ON t.subj = s.obj_ent JOIN kg_vocab tv ON tv.term_id = t.pred"
                    + " WHERE e.public_id IN (" + placeholders(wanted.size()) + ") AND v.kind = 2 AND v.name = '" + Vocabulary.JOB_LOCATION
                    + "' AND tv.kind = 2 AND tv.name = '" + Vocabulary.LOCALITY + "' AND " + visibleEntity(v, "e") + " AND " + visibleStatement(v, "s")
                    + " AND " + currentStatement(v, "s", now) + " AND " + visibleStatement(v, "t") + " ORDER BY e.ent_rowid, s.stmt_rowid, t.stmt_rowid")) {
                bind(ps, wanted);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getString(2) != null && !rs.getString(2).isEmpty()) out.putIfAbsent(rs.getString(1), rs.getString(2));
                    }
                }
            }
            return out;
        });
    }

    // ---------------------------------------------------------------- targeted reads (the chat's job and provider search)

    /** An entity of a scan: its ids, its name and the page its name was read from. No evidence text. */
    public static final class EntityRef {
        public final long rowid;
        public final String id;
        public String type;
        public String name;
        public String url;
        long nameStatement = Long.MAX_VALUE;
        long observed = Long.MIN_VALUE;

        EntityRef(final long rowid, final String id) {
            this.rowid = rowid;
            this.id = id;
        }
    }

    /** A statement of a scanned entity: a literal value, or a related entity by its row ({@code object} > 0). */
    public static final class FactRow {
        public final long subject;
        public final long statement;
        public final String predicate;
        public final String value;
        public final long object;

        FactRow(final long subject, final long statement, final String predicate, final String value, final long object) {
            this.subject = subject;
            this.statement = statement;
            this.predicate = predicate;
            this.value = value;
            this.object = object;
        }
    }

    /** A chunk of the entities of a type in row order with their statements; {@code last} continues it. */
    public static final class Scan {
        /** the entities of the chunk the viewer sees with a current page of their name */
        public final List<EntityRef> entities;
        /** the statements of the chunk's entities, not yet checked for the viewer (see {@link KgReader#currentStatements}) */
        public final List<FactRow> facts;
        /** entities of the type in the chunk, seen or not */
        public final int rows;
        public final long last;
        public final boolean more;

        Scan(final List<EntityRef> entities, final List<FactRow> facts, final int rows, final long last, final boolean more) {
            this.entities = entities;
            this.facts = facts;
            this.rows = rows;
            this.last = last;
            this.more = more;
        }
    }

    private static final String NAME_PRED = "(SELECT term_id FROM kg_vocab WHERE kind = 2 AND name = '" + Vocabulary.NAME + "')";

    /** The join that gives an entity its name and the visible current page of it; {@code e} is the entity. */
    private String refJoin(final Viewer v, final long now) {
        // CROSS JOIN fixes the order of the joins (entity, its name, the name's evidence, the page): each step is a lookup
        // by an index; left to the planner, the conditions on the page's state can make it start from all pages
        return " CROSS JOIN kg_statement s ON s.subj = e.ent_rowid AND s.pred = " + NAME_PRED + " CROSS JOIN kg_evidence ev ON ev.stmt_rowid ="
                + " s.stmt_rowid CROSS JOIN kg_doc d ON d.doc_rowid = ev.doc_rowid WHERE e.status = 1 AND " + visibleDoc(v, "d") + " AND "
                + currentDoc("d", now);
    }

    /** Reads the rows of {@link #refJoin}: e.ent_rowid, e.public_id, type name, s.stmt_rowid, s.obj_val, ev.observed_at, d.url. */
    private static void refs(final ResultSet rs, final Map<Long, EntityRef> out) throws SQLException {
        while (rs.next()) {
            final long row = rs.getLong(1);
            EntityRef ref = out.get(row);
            if (ref == null) {
                ref = new EntityRef(row, rs.getString(2));
                ref.type = rs.getString(3);
                out.put(row, ref);
            }
            // the first name statement; of its pages the one observed last (then the lower address, for a stable choice)
            final long statement = rs.getLong(4);
            final long observed = rs.getLong(6);
            final String url = rs.getString(7);
            if (url == null || rs.getString(5) == null) continue;
            if (statement < ref.nameStatement) {
                ref.nameStatement = statement;
                ref.name = rs.getString(5);
                ref.observed = observed;
                ref.url = url;
            } else if (statement == ref.nameStatement && (observed > ref.observed || (observed == ref.observed && url.compareTo(ref.url) < 0))) {
                ref.observed = observed;
                ref.url = url;
            }
        }
    }

    private static final String REF_COLUMNS = "SELECT e.ent_rowid, e.public_id, (SELECT tv.name FROM kg_vocab tv WHERE tv.term_id = e.type),"
            + " s.stmt_rowid, s.obj_val, ev.observed_at, d.url FROM kg_entity e";

    /**
     * The next {@code limit} entities of {@code type} after row {@code after}: those the viewer sees with a current page of
     * their name, and all statements of the chunk (subject, predicate, literal or related row). One read of three queries
     * that follow the indexes of the type, of the statements by subject and of the evidence; no evidence text, no check per
     * statement. For a search that must see every entity of a type (the postings of the chat's job search) and decides
     * itself what matches.
     */
    public Scan entityScan(final Viewer v, final String type, final long after, final int limit) throws KgException {
        final long now = this.clock.getAsLong();
        return read(c -> {
            final String typeId = "(SELECT term_id FROM kg_vocab WHERE kind = 1 AND name = ?)";
            long last = after;
            int rows = 0;
            boolean more = false;
            try (PreparedStatement ps = c.prepareStatement("SELECT e.ent_rowid FROM kg_entity e WHERE e.type = " + typeId
                    + " AND e.ent_rowid > ? ORDER BY e.ent_rowid LIMIT ?")) {
                ps.setString(1, type);
                ps.setLong(2, after);
                ps.setInt(3, limit + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rows >= limit) {
                            more = true;
                            break;
                        }
                        rows++;
                        last = rs.getLong(1);
                    }
                }
            }
            final Map<Long, EntityRef> refs = new LinkedHashMap<>();
            final List<FactRow> facts = new ArrayList<>();
            if (rows == 0) return new Scan(new ArrayList<>(), facts, 0, after, false);
            try (PreparedStatement ps = c.prepareStatement(REF_COLUMNS + refJoin(v, now) + " AND e.type = " + typeId
                    + " AND e.ent_rowid > ? AND e.ent_rowid <= ? ORDER BY e.ent_rowid")) {
                ps.setString(1, type);
                ps.setLong(2, after);
                ps.setLong(3, last);
                try (ResultSet rs = ps.executeQuery()) {
                    refs(rs, refs);
                }
            }
            refs.values().removeIf(r -> r.name == null || r.url == null);
            try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, s.stmt_rowid, pv.name, s.obj_val, s.obj_ent FROM kg_entity e"
                    + " CROSS JOIN kg_statement s ON s.subj = e.ent_rowid CROSS JOIN kg_vocab pv ON pv.term_id = s.pred WHERE e.type = " + typeId
                    + " AND e.status = 1 AND e.ent_rowid > ? AND e.ent_rowid <= ?")) {
                ps.setString(1, type);
                ps.setLong(2, after);
                ps.setLong(3, last);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        final long subject = rs.getLong(1);
                        if (!refs.containsKey(subject)) continue;
                        facts.add(new FactRow(subject, rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
                    }
                }
            }
            return new Scan(new ArrayList<>(refs.values()), facts, rows, last, more);
        });
    }

    /** The entities of these rows that the viewer sees with a current page of their name (see {@link EntityRef}). */
    public List<EntityRef> entityRefs(final Viewer v, final Collection<Long> rowids) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(rowids));
        final Map<Long, EntityRef> refs = new LinkedHashMap<>();
        for (int i = 0; i < wanted.size(); i += 500) {
            final List<Object> batch = new ArrayList<>(wanted.subList(i, Math.min(wanted.size(), i + 500)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement(REF_COLUMNS + refJoin(v, now) + " AND e.ent_rowid IN (" + placeholders(batch.size())
                        + ") ORDER BY e.ent_rowid")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        refs(rs, refs);
                    }
                }
                return null;
            });
        }
        refs.values().removeIf(r -> r.name == null || r.url == null);
        return new ArrayList<>(refs.values());
    }

    /** The first visible name of each of these entities, by row. */
    public Map<Long, String> entityNames(final Viewer v, final Collection<Long> rowids) throws KgException {
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(rowids));
        final Map<Long, String> names = new HashMap<>();
        for (int i = 0; i < wanted.size(); i += 500) {
            final List<Object> batch = new ArrayList<>(wanted.subList(i, Math.min(wanted.size(), i + 500)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT n.subj, n.obj_val FROM kg_statement n WHERE n.pred = " + NAME_PRED
                        + " AND n.subj IN (" + placeholders(batch.size()) + ") AND " + visibleStatement(v, "n") + " ORDER BY n.subj, n.stmt_rowid")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) if (rs.getString(2) != null) names.putIfAbsent(rs.getLong(1), rs.getString(2));
                    }
                }
                return null;
            });
        }
        return names;
    }

    /** Which of these statements the viewer sees with a current source: the check a scan leaves to its caller. */
    public Set<Long> currentStatements(final Viewer v, final Collection<Long> statements) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(statements));
        final Set<Long> out = new HashSet<>();
        for (int i = 0; i < wanted.size(); i += 500) {
            final List<Object> batch = new ArrayList<>(wanted.subList(i, Math.min(wanted.size(), i + 500)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT s.stmt_rowid FROM kg_statement s WHERE s.stmt_rowid IN ("
                        + placeholders(batch.size()) + ") AND " + visibleStatement(v, "s") + " AND " + currentStatement(v, "s", now))) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(rs.getLong(1));
                    }
                }
                return null;
            });
        }
        return out;
    }

    /**
     * The rows of the entities of these types whose name or alias matches the words (the name index; the last word as the
     * start of a word unless {@code wholeWords}), at most {@code max}: row and type, nothing else. The caller reads what it
     * needs of them ({@link #entityRefs}).
     */
    public Map<Long, String> namedEntities(final Viewer v, final String words, final boolean wholeWords, final Collection<String> types,
            final int max) throws KgException {
        final String match = ftsQuery(words, !wholeWords);
        final Map<Long, String> out = new LinkedHashMap<>();
        if (match == null || types.isEmpty()) return out;
        return read(c -> {
            final List<Object> args = new ArrayList<>();
            args.add(match);
            args.addAll(types);
            args.add(max);
            try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT e.ent_rowid, tv.name FROM kg_name_fts f CROSS JOIN kg_statement s"
                    + " ON s.stmt_rowid = f.rowid CROSS JOIN kg_entity e ON e.ent_rowid = s.subj CROSS JOIN kg_vocab tv ON tv.term_id = e.type"
                    + " WHERE kg_name_fts MATCH ? AND e.status = 1 AND tv.kind = 1 AND tv.name IN (" + placeholders(types.size()) + ") AND "
                    + visibleStatement(v, "s") + " ORDER BY e.ent_rowid LIMIT ?")) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.put(rs.getLong(1), rs.getString(2));
                }
            }
            return out;
        });
    }

    /** The rows of the subjects of the viewer's current statements of {@code predicate} into these entities (who offers a service). */
    public Set<Long> subjectsOf(final Viewer v, final String predicate, final Collection<Long> objects) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(objects));
        final Set<Long> out = new LinkedHashSet<>();
        for (int i = 0; i < wanted.size(); i += 500) {
            final List<Object> batch = new ArrayList<>();
            batch.add(predicate);
            batch.addAll(wanted.subList(i, Math.min(wanted.size(), i + 500)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT s.subj FROM kg_statement s WHERE +s.pred = (SELECT term_id FROM"
                        + " kg_vocab WHERE kind = 2 AND name = ?) AND s.obj_ent IS NOT NULL AND s.obj_ent IN (" + placeholders(batch.size() - 1) + ") AND "
                        + visibleStatement(v, "s") + " AND " + currentStatement(v, "s", now) + " ORDER BY s.subj")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(rs.getLong(1));
                    }
                }
                return null;
            });
        }
        return out;
    }

    /** The viewer's current statements of these predicates of these entities (an address, a service area). */
    public List<FactRow> factsOf(final Viewer v, final Collection<Long> subjects, final Collection<String> predicates) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(subjects));
        final List<FactRow> out = new ArrayList<>();
        if (predicates.isEmpty()) return out;
        for (int i = 0; i < wanted.size(); i += 400) {
            final List<Object> batch = new ArrayList<>(predicates);
            batch.addAll(wanted.subList(i, Math.min(wanted.size(), i + 400)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, s.stmt_rowid, pv.name, s.obj_val, s.obj_ent FROM kg_statement s"
                        + " CROSS JOIN kg_vocab pv ON pv.term_id = s.pred WHERE pv.kind = 2 AND pv.name IN (" + placeholders(predicates.size())
                        + ") AND s.subj IN (" + placeholders(batch.size() - predicates.size()) + ") AND " + visibleStatement(v, "s") + " AND "
                        + currentStatement(v, "s", now) + " ORDER BY s.subj, s.stmt_rowid")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(new FactRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
                    }
                }
                return null;
            });
        }
        return out;
    }

    /** The viewer's current statements of these predicates into these entities (who operates a facility, what is located at a site). */
    public List<FactRow> factsInto(final Viewer v, final Collection<String> predicates, final Collection<Long> objects) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(objects));
        final List<FactRow> out = new ArrayList<>();
        if (predicates.isEmpty()) return out;
        for (int i = 0; i < wanted.size(); i += 400) {
            final List<Object> batch = new ArrayList<>(wanted.subList(i, Math.min(wanted.size(), i + 400)));
            final int objectsInBatch = batch.size();
            batch.addAll(predicates);
            read(c -> {
                // from the objects by the index of the related entity; the predicate compared in the statement's row
                try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, s.stmt_rowid, pv.name, s.obj_ent FROM kg_statement s"
                        + " CROSS JOIN kg_vocab pv ON pv.term_id = +s.pred WHERE s.obj_ent IS NOT NULL AND s.obj_ent IN (" + placeholders(objectsInBatch)
                        + ") AND pv.kind = 2 AND pv.name IN (" + placeholders(predicates.size()) + ") AND " + visibleStatement(v, "s") + " AND "
                        + currentStatement(v, "s", now) + " ORDER BY s.obj_ent, s.stmt_rowid")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(new FactRow(rs.getLong(1), rs.getLong(2), rs.getString(3), null, rs.getLong(4)));
                    }
                }
                return null;
            });
        }
        return out;
    }

    /**
     * The declared operator of each of these hosts: the one active organisation the viewer sees that holds the operator key
     * of the host's registrable domain ({@code site_operator} or {@code domain_operator}). A host without one, or with
     * several, has no entry: who a site belongs to is then not known to the graph.
     */
    public Map<String, Long> siteOperators(final Viewer v, final Collection<String> hosts) throws KgException {
        final Map<String, List<String>> byScope = new LinkedHashMap<>();
        for (final String host : hosts) {
            final String domain = host == null ? null : net.yacy.scoutro.knowledge.resolve.Normalizers.registrableDomain(host);
            if (domain != null && !domain.isEmpty()) byScope.computeIfAbsent(Vocabulary.ORGANIZATION + "@" + domain, k -> new ArrayList<>()).add(host);
        }
        final Map<String, Long> out = new LinkedHashMap<>();
        final List<String> scopes = new ArrayList<>(byScope.keySet());
        for (int i = 0; i < scopes.size(); i += 400) {
            final List<Object> batch = new ArrayList<>(scopes.subList(i, Math.min(scopes.size(), i + 400)));
            read(c -> {
                final Map<String, Set<Long>> found = new LinkedHashMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT k.scope, k.ent_rowid FROM kg_vocab sv CROSS JOIN kg_entity_key k"
                        + " ON k.scheme = sv.term_id CROSS JOIN kg_entity e ON e.ent_rowid = k.ent_rowid WHERE sv.kind = 3 AND sv.name IN ('"
                        + Vocabulary.SITE_OPERATOR + "', '" + Vocabulary.DOMAIN_OPERATOR + "') AND k.scope IN (" + placeholders(batch.size()) + ") AND "
                        + visibleEntity(v, "e"))) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) found.computeIfAbsent(rs.getString(1), k -> new LinkedHashSet<>()).add(rs.getLong(2));
                    }
                }
                for (final Map.Entry<String, Set<Long>> e : found.entrySet()) {
                    if (e.getValue().size() != 1) continue; // several operators: not one identity
                    for (final String host : byScope.get(e.getKey())) out.put(host, e.getValue().iterator().next());
                }
                return null;
            });
        }
        return out;
    }

    /** A current page the viewer sees of each of these statements (the latest evidence): where a fact can be read. */
    public Map<Long, String> statementPages(final Viewer v, final Collection<Long> statements) throws KgException {
        final long now = this.clock.getAsLong();
        final List<Long> wanted = new ArrayList<>(new LinkedHashSet<>(statements));
        final Map<Long, String> out = new LinkedHashMap<>();
        for (int i = 0; i < wanted.size(); i += 400) {
            final List<Object> batch = new ArrayList<>(wanted.subList(i, Math.min(wanted.size(), i + 400)));
            read(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT ev.stmt_rowid, d.url FROM kg_evidence ev CROSS JOIN kg_doc d"
                        + " ON d.doc_rowid = ev.doc_rowid WHERE ev.stmt_rowid IN (" + placeholders(batch.size()) + ") AND d.url IS NOT NULL AND "
                        + visibleDoc(v, "d") + " AND " + currentDoc("d", now) + " ORDER BY ev.stmt_rowid, ev.observed_at DESC, d.doc_id")) {
                    bind(ps, batch);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.putIfAbsent(rs.getLong(1), rs.getString(2));
                    }
                }
                return null;
            });
        }
        return out;
    }

    /**
     * The viewer's current statements of these predicates whose literal value contains {@code text} (an address, a locality,
     * a service area that names a town), at most {@code max}: by the index of the predicates, the value compared in the
     * statement's row. The caller decides what the value says.
     */
    public List<FactRow> factsNaming(final Viewer v, final Collection<String> predicates, final String text, final int max) throws KgException {
        final long now = this.clock.getAsLong();
        final List<FactRow> out = new ArrayList<>();
        if (predicates.isEmpty() || text == null || text.trim().isEmpty()) return out;
        return read(c -> {
            final List<Object> args = new ArrayList<>(predicates);
            args.add("%" + text.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            args.add(max);
            try (PreparedStatement ps = c.prepareStatement("SELECT s.subj, s.stmt_rowid, pv.name, s.obj_val, 0 FROM kg_vocab pv CROSS JOIN kg_statement s"
                    + " ON s.pred = pv.term_id WHERE pv.kind = 2 AND pv.name IN (" + placeholders(predicates.size()) + ") AND s.obj_val LIKE ?"
                    + " ESCAPE '\\' AND " + visibleStatement(v, "s") + " AND " + currentStatement(v, "s", now) + " ORDER BY s.subj, s.stmt_rowid"
                    + " LIMIT ?")) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new FactRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), 0L));
                }
            }
            return out;
        });
    }

    /** The rows of the organisations and facilities the viewer sees on current pages of a host (its provider in the graph). */
    public List<Long> hostEntityRows(final Viewer v, final String host, final Collection<String> types, final int max) throws KgException {
        final long now = this.clock.getAsLong();
        final List<String> hostIds = hostIds(host);
        final List<Long> out = new ArrayList<>();
        if (hostIds.isEmpty() || types.isEmpty()) return out;
        return read(c -> {
            final List<Object> args = new ArrayList<>(hostIds);
            args.addAll(types);
            args.add(max);
            try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT e.ent_rowid FROM kg_doc d CROSS JOIN kg_evidence ev ON ev.doc_rowid ="
                    + " d.doc_rowid CROSS JOIN kg_statement s ON s.stmt_rowid = ev.stmt_rowid CROSS JOIN kg_entity e ON e.ent_rowid = s.subj"
                    + " CROSS JOIN kg_vocab tv ON tv.term_id = e.type WHERE d.host_id IN (" + placeholders(hostIds.size()) + ") AND tv.kind = 1 AND tv.name IN ("
                    + placeholders(types.size()) + ") AND e.status = 1 AND " + visibleDoc(v, "d") + " AND " + currentDoc("d", now)
                    + " ORDER BY e.ent_rowid LIMIT ?")) {
                bind(ps, args);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(rs.getLong(1));
                }
            }
            return out;
        });
    }

    // ---------------------------------------------------------------- hosts

    /** Entities with visible evidence from documents of a host (http and https). */
    public JSONObject hostEntities(final String host, final int offset, final int limit, final Viewer v) throws KgException {
        final EntityQuery q = new EntityQuery();
        q.host = host;
        q.offset = offset;
        q.limit = limit;
        final JSONObject page = entities(q, v);
        KgJson.put(page, "host", host);
        return page;
    }

    /** The host IDs of a host name for http and https (YaCy's host hash). */
    static List<String> hostIds(final String host) {
        final List<String> out = new ArrayList<>();
        for (final int port : new int[] {443, 80}) {
            try {
                final String h = DigestURL.hosthash(host, port);
                if (h != null && h.length() == 6 && !out.contains(h)) {
                    out.add(h);
                }
            } catch (final Exception e) {
                // not a usable host name: no ID
            }
        }
        if (out.isEmpty()) {
            out.add("------");
        }
        return out;
    }

    // -------------------------------------------------------------- sources

    /** What the graph holds from one source document: the document and its visible evidence. */
    public JSONObject source(final String docId, final int offset, final int limit, final Viewer v) throws KgException, NotFound {
        final long now = this.clock.getAsLong();
        final Object r = read(c -> {
            final JSONObject doc;
            final long rowid;
            try (PreparedStatement ps = c.prepareStatement("SELECT d.doc_rowid, d.url, d.state, d.loaded_at, d.processed_at, d.tiers,"
                    + " d.jsonld_bytes, d.jsonld_skipped, d.llm_status, d.llm_reason, d.state_since FROM kg_doc d WHERE d.doc_id = ? AND "
                    + visibleDoc(v, "d"))) {
                ps.setString(1, docId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    rowid = rs.getLong(1);
                    final int state = rs.getInt(3);
                    final int tiers = rs.getInt(6);
                    final JSONArray ran = new JSONArray();
                    for (int t = 1; t <= 3; t++) {
                        if ((tiers & (1 << (t - 1))) != 0) {
                            ran.put(t);
                        }
                    }
                    final Integer llm = rs.getObject(9) == null ? null : rs.getInt(9);
                    final Long loaded = rs.getObject(4) == null ? null : rs.getLong(4);
                    doc = KgJson.obj("doc_id", docId, "url", rs.getString(2), "host", host(rs.getString(2)),
                            "state", state >= 1 && state <= 4 ? STATE[state] : null,
                            "current", current(state, rs.getLong(11), loaded, now), "loaded_at", iso(loaded),
                            "processed_at", iso(rs.getObject(5) == null ? null : rs.getLong(5)), "tiers", ran,
                            "jsonld_bytes", rs.getLong(7), "jsonld_skipped", rs.getInt(8) == 1,
                            "llm", llm == null ? null : KgJson.obj("status", llm == 1 ? "done" : llm == 2 ? "failed" : "skipped",
                                    "reason", rs.getString(10)));
                }
            }
            KgJson.put(doc, "collections", docCollections(c, rowid, v));
            final long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM kg_evidence WHERE doc_rowid = ?")) {
                ps.setLong(1, rowid);
                try (ResultSet rs = ps.executeQuery()) {
                    total = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            final List<Stat> stats = new ArrayList<>();
            final Map<Long, JSONObject> ev = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + STMT_COLUMNS + ", e.kind, e.tier, e.certainty, e.locator, e.excerpt"
                    + " FROM kg_evidence e JOIN kg_statement s ON s.stmt_rowid = e.stmt_rowid JOIN kg_vocab v ON v.term_id = s.pred"
                    + " WHERE e.doc_rowid = ? ORDER BY s.subj, v.name, e.tier LIMIT ? OFFSET ?")) {
                ps.setLong(1, rowid);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        final Stat s = stat(rs);
                        stats.add(s);
                        final int kind = rs.getInt(8);
                        ev.put(s.rowid * 5 + rs.getInt(9), KgJson.obj("kind", kind >= 1 && kind < KIND.length ? KIND[kind] : null,
                                "tier", rs.getInt(9), "certainty", rs.getInt(10) == 2 ? "hedged" : "stated", "locator", rs.getString(11),
                                "excerpt", rs.getString(12)));
                    }
                }
            }
            final Map<Long, Stat> unique = new LinkedHashMap<>();
            for (final Stat s : stats) {
                unique.putIfAbsent(s.rowid, s);
            }
            compute(c, unique.values(), v, now);
            final JSONArray items = new JSONArray();
            for (final Map.Entry<Long, JSONObject> e : ev.entrySet()) {
                final Stat s = unique.get(e.getKey() / 5);
                final JSONObject item = statementJson(c, s, v);
                KgJson.put(item, "evidence", e.getValue());
                items.put(item);
            }
            final JSONObject page = page(offset, limit, total, items, c, v);
            KgJson.put(page, "source", doc);
            return page;
        });
        if (r == null) {
            throw new NotFound("source " + docId);
        }
        return (JSONObject) r;
    }

    // -------------------------------------------------------------- helpers

    private JSONObject page(final int offset, final int limit, final long total, final JSONArray items, final Connection c, final Viewer v)
            throws SQLException {
        final JSONObject o = KgJson.obj("schema", SCHEMA, "offset", offset, "limit", limit, "total", total, "items", items);
        asOf(c, o);
        return o;
    }

    private void asOf(final Connection c, final JSONObject o) throws SQLException {
        KgJson.put(o, "as_of", KgJson.obj("epoch", this.store.epoch(), "seq", KgStore.queryLong(c, "SELECT coalesce(max(seq), 0) FROM kg_change")));
    }

    static String publicId(final Connection c, final long ent) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT public_id FROM kg_entity WHERE ent_rowid = ?")) {
            ps.setLong(1, ent);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    static String statementPublicId(final Connection c, final long stmt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT public_id FROM kg_statement WHERE stmt_rowid = ?")) {
            ps.setLong(1, stmt);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** An FTS5 query from free text: every token quoted, the last one as a prefix; null without a token. */
    static String ftsQuery(final String text) {
        return ftsQuery(text, true);
    }

    /** As {@link #ftsQuery(String)}; without {@code prefix} every token must be a whole word. */
    static String ftsQuery(final String text, final boolean prefix) {
        final List<String> tokens = new ArrayList<>();
        final java.util.regex.Matcher m = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find() && tokens.size() < 8) {
            tokens.add(m.group());
        }
        if (tokens.isEmpty()) {
            return null;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            sb.append(i == 0 ? "" : " ").append('"').append(tokens.get(i)).append('"');
            if (prefix && i == tokens.size() - 1) {
                sb.append('*');
            }
        }
        return sb.toString();
    }

    /** An FTS5 phrase query for a whole name. */
    static String ftsPhrase(final String name) {
        final List<String> tokens = new ArrayList<>();
        final java.util.regex.Matcher m = TOKEN.matcher(name.toLowerCase(Locale.ROOT));
        while (m.find() && tokens.size() < 16) {
            tokens.add(m.group());
        }
        return tokens.isEmpty() ? null : "\"" + String.join(" ", tokens) + "\"";
    }

    private static String placeholders(final int n) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "?" : ",?");
        }
        return sb.toString();
    }

    private static void bind(final PreparedStatement ps, final List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) {
            final Object a = args.get(i);
            if (a instanceof Integer) {
                ps.setInt(i + 1, (Integer) a);
            } else if (a instanceof Long) {
                ps.setLong(i + 1, (Long) a);
            } else {
                ps.setString(i + 1, String.valueOf(a));
            }
        }
    }

    static String host(final String url) {
        if (url == null) {
            return null;
        }
        try {
            return new URI(url).getHost();
        } catch (final Exception e) {
            return null;
        }
    }

    static String iso(final Long millis) {
        return millis == null || millis <= 0L ? null : Instant.ofEpochMilli(millis).toString();
    }
}
