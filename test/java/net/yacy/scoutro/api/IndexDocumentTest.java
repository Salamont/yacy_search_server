/*
 *  IndexDocumentTest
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
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** index.document and the ID and load date of index.lookup: scope, slices, hash. */
public class IndexDocumentTest {

    private static final String URL = "https://www.muster.example/angebot";
    /** white space and control characters as an index holds them, and a character outside the basic plane */
    private static final String RAW = "  Pflege\n\n und\tBetreuung \u200b in Musterstadt. " + "Text ".repeat(40) + "\uD83D\uDE00 Ende ";

    /** Solr with one page in collections a and b. */
    private static final class OnePage extends FakeUpstream {
        @Override
        public String getAdmin(final String path, final YaCyLoopback.Params p) throws ApiException {
            this.calls.add(new Call(path, p));
            final String fq = p.get("fq");
            final JSONArray docs = new JSONArray();
            if (p.get("q").equals("sku:\"" + URL + "\"") && (fq == null || fq.contains("\"a\"") || fq.contains("\"b\""))) {
                final JSONObject doc = Json.obj("id", "AAAAAAhost01", "sku", URL, "title", new JSONArray().put("Angebot"), "host_s", "www.muster.example",
                        "last_modified", "2026-11-01T00:00:00Z", "load_date_dt", "2026-12-01T10:00:00Z", "collection_sxt",
                        new JSONArray().put("a").put("b"));
                if (p.get("fl").contains("text_t")) Json.put(doc, "text_t", RAW);
                docs.put(doc);
            }
            return Json.obj("response", Json.obj("numFound", docs.length(), "docs", docs)).toString();
        }
    }

    private final OnePage solr = new OnePage();
    private final ScoutroActions actions = new ScoutroActions(this.solr);

    private JSONObject document(final List<String> scope, final String... query) throws Exception {
        final Map<String, String> q = new HashMap<>(Map.of("url", URL));
        for (int i = 0; i < query.length; i += 2) q.put(query[i], query[i + 1]);
        return this.actions.indexDocument(q, scope);
    }

    @Test
    public void slicesJoinToTheHashedText() throws Exception {
        final StringBuilder text = new StringBuilder();
        String hash = null;
        Object offset = 0;
        int length = 0;
        int calls = 0;
        while (offset != JSONObject.NULL) {
            final JSONObject d = document(List.of("a"), "maxChars", "100", "offset", offset.toString()).getJSONObject("document");
            assertEquals(text.length(), d.getInt("offset"));
            text.append(d.getString("text"));
            assertTrue(hash == null || hash.equals(d.getString("contentHash")));
            hash = d.getString("contentHash");
            length = d.getInt("textLength");
            offset = d.get("nextOffset");
            assertTrue(++calls < 20);
        }
        assertTrue(calls > 1);
        assertEquals(length, text.length());
        assertTrue(text.toString(), text.toString().startsWith("Pflege und Betreuung in Musterstadt. Text"));
        assertTrue(text.toString().endsWith("\uD83D\uDE00 Ende"));
        final StringBuilder hex = new StringBuilder();
        for (final byte b : MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8))) hex.append(String.format("%02x", b));
        assertEquals(hex.toString(), hash);
    }

    @Test
    public void noSliceCutsACharacterInTwo() throws Exception {
        final int emoji = document(null).getJSONObject("document").getString("text").indexOf("\uD83D");
        final JSONObject before = document(null, "offset", Integer.toString(emoji - 99), "maxChars", "100").getJSONObject("document");
        assertEquals(emoji, before.getInt("nextOffset"));
        assertFalse(Character.isHighSurrogate(before.getString("text").charAt(before.getString("text").length() - 1)));
        assertEquals("an offset within it starts at it", emoji, document(null, "offset", Integer.toString(emoji + 1)).getJSONObject("document").getInt("offset"));
        final JSONObject beyond = document(null, "offset", "999999").getJSONObject("document");
        assertEquals("", beyond.getString("text"));
        assertTrue(beyond.isNull("nextOffset"));
    }

    @Test
    public void aPageOutsideTheScopeIsNotIndexed() throws Exception {
        final JSONObject own = document(List.of("a")).getJSONObject("document");
        assertEquals("[\"a\"]", own.getJSONArray("collections").toString());
        assertEquals("AAAAAAhost01", own.getString("id"));
        assertEquals("2026-12-01T10:00:00Z", own.getString("loadDate"));
        final JSONObject foreign = document(List.of("c"));
        assertFalse(foreign.getBoolean("indexed"));
        assertTrue(foreign.isNull("document"));
        assertEquals("(collection_sxt:\"c\")", this.solr.last("solr/select").get("fq"));
        assertFalse(document(List.of()).getBoolean("indexed"));
    }

    @Test
    public void theLookupNamesIdAndLoadDateWithoutText() throws Exception {
        final JSONObject d = this.actions.indexLookup(Map.of("url", URL + "/"), List.of("a")).getJSONObject("document");
        assertEquals("AAAAAAhost01", d.getString("id"));
        assertEquals("2026-12-01T10:00:00Z", d.getString("loadDate"));
        assertFalse(this.solr.last("solr/select").get("fl").contains("text_t"));
    }

    @Test
    public void badParametersAreRefused() throws Exception {
        for (final String[] bad : new String[][] {{"url", "ftp://muster.example/"}, {"url", ""}, {"maxChars", "99"}, {"maxChars", "4001"}, {"offset", "-1"},
                {"host", "muster.example"}}) {
            try {
                document(List.of("a"), bad);
                fail(bad[0] + "=" + bad[1]);
            } catch (final ApiException e) {
                assertEquals(400, e.status());
            }
        }
        assertTrue(this.solr.calls.isEmpty());
    }
}
