/*
 *  BusinessExport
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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import net.yacy.scoutro.knowledge.KgException;
import net.yacy.scoutro.knowledge.KgJson;
import net.yacy.scoutro.knowledge.extract.Vocabulary;
import net.yacy.scoutro.knowledge.store.KgChangeLog;
import net.yacy.scoutro.knowledge.store.KgChangeLog.Viewer;
import net.yacy.scoutro.knowledge.store.KgSchema;
import net.yacy.scoutro.knowledge.store.KgStore;
import net.yacy.scoutro.knowledge.vocab.Categories;
import net.yacy.scoutro.knowledge.vocab.KgVocabularies;
import net.yacy.scoutro.knowledge.vocab.Nace;

/**
 * The entities of one type page by page, each with what an import needs in one
 * record (docs/SCOUTRO_KG_AGENT_SYNC_PROPOSAL.md, M6): its summary, its contact
 * values, its operators, its services, its main source and the newest evidence
 * of every value. The same facts, quality and scope as the business view
 * ({@link BusinessView}), without its derived sections (suggestions,
 * competitors, network), which are too expensive for a whole collection.
 * <p>
 * Keyset pages in the order of the entity row. The cursor
 * {@code <epoch>:<as_of_seq>:<f|o|j><rowid>} binds the type and carries the
 * change sequence at the start; like {@link KgExport} this is no snapshot, so a
 * consumer applies the change feed from {@code next_changes} afterwards and
 * reads the changed entities again.
 * <p>
 * Every page is one read lease and stops early: at {@code limit} entities, at
 * {@link #MAX_CANDIDATES} rows of the type looked at (a small collection within
 * a large graph) or after {@link #FILL_MILLIS}. A page can therefore hold fewer
 * entities than asked for, even none; only {@code complete} ends the export.
 */
public final class BusinessExport {

    public static final String SCHEMA = "scoutro.kg.business_export.v1";
    public static final int MAX_LIMIT = 25;
    /** The types of the export, and their letter in the cursor. */
    public static final Map<String, Character> TYPES = Map.of(Vocabulary.FACILITY, 'f', Vocabulary.ORGANIZATION, 'o', Vocabulary.JOB, 'j');
    static final int MAX_CANDIDATES = 20_000;
    /** No further entity is started after this time of a page; the lease itself ends later ({@code KgConfig.readMaxTransactionMillis}). */
    static final long FILL_MILLIS = 1_500L;
    static final int MAX_CONTACTS = 100;
    static final int MAX_OPERATORS = 20;
    static final int MAX_SERVICES = 50;
    static final int MAX_LOCATIONS = 10;

    private static final Pattern CURSOR = Pattern.compile("^([0-9a-f]{16}):([0-9]{1,18}):([foj])([0-9]{1,18})$");
    private static final Set<String> PLACE_PREDICATES = Set.of(Vocabulary.LOCALITY, Vocabulary.POSTAL_CODE, Vocabulary.ADDRESS);
    private static final Set<String> OPERATOR_PREDICATES = Set.of(Vocabulary.OPERATES, Vocabulary.CARRIER_OF);

    private final KgReader reader;
    private final BusinessView view;
    private final int candidates;
    private final long fillMillis;

    public BusinessExport(final KgReader reader) {
        this(reader, MAX_CANDIDATES, FILL_MILLIS);
    }

    /** For tests: the bounds of one page. */
    BusinessExport(final KgReader reader, final int candidates, final long fillMillis) {
        this.reader = reader;
        this.view = new BusinessView(reader);
        this.candidates = candidates;
        this.fillMillis = fillMillis;
    }

    /**
     * One page of the entities of {@code type} the viewer sees.
     *
     * @param type   a key of {@link #TYPES}
     * @param cursor {@code next} of the previous page with the same type, null to start
     */
    public JSONObject page(final String type, final String cursor, final int limit, final Viewer v) throws KgException {
        final Character letter = TYPES.get(type);
        if (letter == null) {
            throw new IllegalArgumentException("type " + type);
        }
        final int max = Math.max(1, Math.min(MAX_LIMIT, limit));
        final long now = this.reader.now();
        final long start = System.nanoTime();
        return this.reader.store().read(c -> {
            final String epoch = KgStore.getMeta(c, KgSchema.META_EPOCH);
            long asOf = KgExport.maxSeq(c);
            long after = 0L;
            if (cursor != null) {
                final Matcher m = CURSOR.matcher(cursor);
                if (!m.matches()) {
                    throw new KgException(KgException.INVALID_CURSOR, "a business export cursor must look like <epoch>:<seq>:<f|o|j><rowid>");
                }
                if (m.group(3).charAt(0) != letter) {
                    throw new KgException(KgException.INVALID_CURSOR, "the cursor belongs to an export of another type");
                }
                asOf = Long.parseLong(m.group(2));
                KgExport.verify(c, epoch, m.group(1), asOf);
                after = Long.parseLong(m.group(4));
            }
            this.view.loadCollections(c);
            final List<Long> rows = new ArrayList<>();
            final long[] scan = candidates(c, type, after, max, v, rows);
            long last = after;
            boolean more = scan[1] != 0L;
            int leftOut = 0;
            final JSONArray items = new JSONArray();
            for (final Long row : rows) {
                if (last != after && (System.nanoTime() - start) / 1_000_000L > this.fillMillis) {
                    more = true;
                    scan[0] = last; // the rest of the rows on the next page
                    break;
                }
                final JSONObject item = Vocabulary.JOB.equals(type) ? job(c, row, v, now) : business(c, row, type, v, now);
                if (item != null) {
                    items.put(item);
                } else {
                    leftOut++;
                }
                last = row;
            }
            final String next = more ? epoch + ":" + asOf + ":" + letter + scan[0] : null;
            final JSONObject o = KgJson.obj("schema", SCHEMA, "type", type, "epoch", epoch, "as_of_seq", asOf, "items", items, "complete", next == null,
                    "next", next, "next_changes", KgChangeLog.cursor(epoch, asOf));
            if (Vocabulary.JOB.equals(type)) {
                // postings of collections whose job objects are switched off: told, so that an empty page is no empty stock
                KgJson.put(o, "left_out_by_setting", leftOut);
            }
            return o;
        });
    }

    /**
     * The next visible rows of the type: read in order and stopped at {@code max} or at the bound of rows looked at.
     *
     * @return the row the next page continues after, and 1 when there is more
     */
    private long[] candidates(final Connection c, final String type, final long after, final int max, final Viewer v, final List<Long> rows)
            throws SQLException {
        long last = after;
        int looked = 0;
        try (PreparedStatement ps = c.prepareStatement("SELECT e.ent_rowid, (" + KgReader.visibleEntity(v, "e") + ") FROM kg_entity e"
                + " WHERE e.type = (SELECT term_id FROM kg_vocab WHERE kind = 1 AND name = ?) AND e.ent_rowid > ? ORDER BY e.ent_rowid LIMIT ?")) {
            ps.setString(1, type);
            ps.setLong(2, after);
            ps.setInt(3, this.candidates + 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rows.size() >= max || looked >= this.candidates) {
                        return new long[] {last, 1L};
                    }
                    looked++;
                    last = rs.getLong(1);
                    if (rs.getInt(2) != 0) {
                        rows.add(last);
                    }
                }
            }
        }
        return new long[] {last, 0L};
    }

    /** An organisation or facility: summary, contacts, operators, services, main source. */
    private JSONObject business(final Connection c, final long row, final String type, final Viewer v, final long now) throws SQLException {
        final Categories cats = KgVocabularies.get().categories;
        final Nace nace = KgVocabularies.get().nace;
        final JSONObject o = this.reader.summary(c, row, v, now, true);
        if (Vocabulary.FACILITY.equals(type)) {
            // a place whose type no source confirms: the lists leave it out by default, an import must be able to
            KgJson.put(o, "type_unconfirmed", typeUnconfirmed(c, row, v, now));
        }
        final JSONObject contacts = new JSONObject();
        final List<BusinessView.Fact> own = this.view.facts(c, row, false, BusinessView.CONTACT_PREDICATES, v, now, MAX_CONTACTS + 1);
        for (final BusinessView.Fact f : own.subList(0, Math.min(MAX_CONTACTS, own.size()))) {
            JSONArray values = contacts.optJSONArray(f.stat.predicate);
            if (values == null) {
                values = new JSONArray();
                KgJson.put(contacts, f.stat.predicate, values);
            }
            values.put(evidenced(c, BusinessView.literal(f, cats, nace), f, v));
        }
        KgJson.put(o, "contacts", contacts);
        // who operates or carries it: the statements into it
        final JSONArray operators = new JSONArray();
        final List<BusinessView.Fact> in = this.view.facts(c, row, true, OPERATOR_PREDICATES, v, now, MAX_OPERATORS + 1);
        for (final BusinessView.Fact f : in) {
            if (operators.length() < MAX_OPERATORS && BusinessView.visible(c, f.stat.subj, v)) {
                final JSONObject item = KgJson.obj("statement", f.stat.publicId, "predicate", f.stat.predicate, "entity",
                        BusinessView.entityRef(c, f.stat.subj, v));
                BusinessView.fact(item, f);
                operators.put(evidenced(c, item, f, v));
            }
        }
        KgJson.put(o, "operators", operators);
        final JSONArray services = new JSONArray();
        final List<BusinessView.Fact> offers = this.view.facts(c, row, false, Set.of(Vocabulary.OFFERS), v, now, MAX_SERVICES + 1);
        final Set<String> docs = new LinkedHashSet<>();
        for (final BusinessView.Fact f : offers) {
            if (services.length() < MAX_SERVICES && f.stat.objEnt != null && BusinessView.visible(c, f.stat.objEnt, v)) {
                final JSONObject service = this.view.service(c, f, v, now, cats, new JSONArray(), new JSONArray(), docs);
                final JSONArray categories = service.optJSONArray("categories");
                for (int i = 0; categories != null && i < categories.length(); i++) {
                    categories.optJSONObject(i).remove("source_docs");
                }
                services.put(evidenced(c, service, f, v));
            }
        }
        KgJson.put(o, "services", services);
        KgJson.put(o, "truncated", KgJson.obj("contacts", own.size() > MAX_CONTACTS, "operators", in.size() > MAX_OPERATORS, "services",
                offers.size() > MAX_SERVICES));
        KgJson.put(o, "main_source", mainSource(c, row, v));
        return o;
    }

    /** A job posting as the business view shows it, with its employer; null where the display of jobs is switched off for its collections. */
    private JSONObject job(final Connection c, final long row, final Viewer v, final long now) throws SQLException {
        final JSONObject o = this.view.job(c, row, v, now, KgVocabularies.get().categories, KgVocabularies.get().nace, new LinkedHashSet<>());
        if (o == null) {
            return null;
        }
        KgJson.put(o, "type", Vocabulary.JOB);
        final JSONArray evidence = new JSONArray();
        final JSONArray locations = new JSONArray();
        for (final BusinessView.Fact f : this.view.facts(c, row, false,
                Set.of(Vocabulary.NAME, Vocabulary.HIRING_ORGANIZATION, Vocabulary.JOB_LOCATION), v, now, 20)) {
            if (Vocabulary.NAME.equals(f.stat.predicate)) {
                final JSONArray newest = KgExport.evidence(this.reader, c, f.stat.rowid, v, 1);
                if (evidence.length() == 0 && newest.length() > 0) {
                    evidence.put(newest.opt(0));
                    KgJson.put(o, "quality", f.stat.quality);
                }
            } else if (!o.has("employer") && f.stat.objEnt != null && BusinessView.visible(c, f.stat.objEnt, v)) {
                final JSONObject employer = KgJson.obj("statement", f.stat.publicId, "entity", BusinessView.entityRef(c, f.stat.objEnt, v));
                BusinessView.fact(employer, f);
                KgJson.put(o, "employer", evidenced(c, employer, f, v));
            } else if (Vocabulary.JOB_LOCATION.equals(f.stat.predicate) && locations.length() < MAX_LOCATIONS && f.stat.objEnt != null
                    && BusinessView.visible(c, f.stat.objEnt, v)) {
                // a posting mostly states an address without a name of the place: the address is what an import needs
                final JSONObject location = BusinessView.entityRef(c, f.stat.objEnt, v);
                for (final BusinessView.Fact a : this.view.facts(c, f.stat.objEnt, false, PLACE_PREDICATES, v, now, 20)) {
                    if (!location.has(a.stat.predicate)) {
                        KgJson.put(location, a.stat.predicate, a.stat.objVal);
                    }
                }
                locations.put(location);
            }
        }
        o.remove("location"); // one of them, in the business view
        KgJson.put(o, "locations", locations);
        KgJson.put(o, "evidence", evidence);
        KgJson.put(o, "main_source", mainSource(c, row, v));
        return o;
    }

    /** The value with its newest evidence the viewer sees, in place of the list of its pages. */
    private JSONObject evidenced(final Connection c, final JSONObject value, final BusinessView.Fact f, final Viewer v) throws SQLException {
        value.remove("source_docs");
        KgJson.put(value, "evidence", KgExport.evidence(this.reader, c, f.stat.rowid, v, 1));
        return value;
    }

    private boolean typeUnconfirmed(final Connection c, final long row, final Viewer v, final long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM kg_entity e WHERE e.ent_rowid = ? AND "
                + this.reader.typeUnconfirmed(v, "e", now))) {
            ps.setLong(1, row);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The page that carries most of the entity's evidence, an active one first; null without one. */
    private static JSONObject mainSource(final Connection c, final long row, final Viewer v) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT d.doc_rowid, d.doc_id, d.url, d.state, d.loaded_at, count(*) AS n FROM kg_statement s"
                + " JOIN kg_evidence e ON e.stmt_rowid = s.stmt_rowid JOIN kg_doc d ON d.doc_rowid = e.doc_rowid WHERE s.subj = ? AND "
                + KgReader.visibleDoc(v, "d") + " GROUP BY d.doc_rowid ORDER BY (d.state = 1) DESC, n DESC, d.doc_id LIMIT 1")) {
            ps.setLong(1, row);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                final int state = rs.getInt(4);
                return KgJson.obj("doc_id", rs.getString(2), "url", rs.getString(3), "state",
                        state >= 1 && state <= 4 ? KgReader.STATE[state] : null, "loaded_at",
                        KgReader.iso(rs.getObject(5) == null ? null : rs.getLong(5)), "evidence_count", rs.getInt(6), "collections",
                        KgReader.docCollections(c, rs.getLong(1), v));
            }
        }
    }
}
