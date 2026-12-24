package net.yacy.scoutro.api;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import net.yacy.scoutro.agents.Agent;
import net.yacy.scoutro.agents.AgentStore;
import net.yacy.scoutro.agents.AgentTokens;
import net.yacy.scoutro.agents.ScoutroAgents;

/** MCP over HTTP on the agent path: protocol versions, tool list, arguments, grants, scope, limits and audit. */
public class AgentMcpTest {

    private static final String META = "io.modelcontextprotocol/";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private ScoutroAgents agents;
    private AgentApi api;
    private final List<String> executed = new ArrayList<>();
    private int upstream = 200;
    private String filler = "";
    private Agent agent;
    private String token;

    @Before
    public void setUp() throws Exception {
        this.agents = ScoutroAgents.createForTest(this.tmp.newFolder("SETTINGS"), this.now::get);
        this.api = new AgentApi(this.agents, new ScopedActions(null, null) {
            @Override
            AgentApi.Response execute(final String action, final String id, final AgentApi.Call call) {
                AgentMcpTest.this.executed.add(action + " " + call.request.method + " " + call.request.path + " " + call.request.query);
                return new AgentApi.Response(AgentMcpTest.this.upstream, Json.obj("action", action, "text", AgentMcpTest.this.filler));
            }
        });
        use(60, "search", "seo.read", "crawl.start", "config.set");
    }

    private void use(final int perMinute, final String... actions) throws Exception {
        final Agent.Builder b = new Agent.Builder();
        b.name = "MCP reader " + perMinute;
        b.scope = new Agent.Scope(new LinkedHashSet<>(Arrays.asList("musterstadt-web")), false);
        b.actions = new LinkedHashSet<>(Arrays.asList(actions));
        final Agent.Limits l = b.limits;
        b.limits = new Agent.Limits(Arrays.asList("a.example"), l.maxDepth, l.maxPages, l.maxParallelCrawls, perMinute,
                l.maxTaskSeconds, l.modelAllowed);
        this.agent = this.agents.store.createAgent(b);
        this.token = this.agents.store.issueToken(this.agent.id, 30 * AgentStore.DAY).plainText();
    }

    private AgentApi.Response send(final String http, final String authorization, final AgentMcp.Headers headers, final String body) {
        return this.api.handle(new AgentApi.Request(http, Arrays.asList("mcp"), new HashMap<>(), authorization, "10.1.2.3", null,
                () -> Json.parseObject(body), headers, null));
    }

    private AgentApi.Response legacy(final String body) {
        return send("POST", "Bearer " + this.token, new AgentMcp.Headers(false, "2025-11-25", null, null), body);
    }

    private AgentApi.Response legacyCall(final String tool, final String arguments) {
        return legacy("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}}");
    }

    private static JSONObject modernBody(final String method, final String version, final Object... params) {
        final JSONObject p = Json.obj(params);
        Json.put(p, "_meta", Json.obj(META + "protocolVersion", version, META + "clientCapabilities", new JSONObject()));
        return Json.obj("jsonrpc", "2.0", "id", "m1", "method", method, "params", p);
    }

    private AgentApi.Response modern(final JSONObject body, final String version, final String method, final String name) {
        return send("POST", "Bearer " + this.token, new AgentMcp.Headers(false, version, method, name), body.toString());
    }

    private static JSONObject result(final AgentApi.Response r) {
        Assert.assertEquals(String.valueOf(r.body), 200, r.status);
        final JSONObject result = r.body.optJSONObject("result");
        Assert.assertNotNull(r.body.toString(), result);
        return result;
    }

    private static void error(final AgentApi.Response r, final int status, final int code) {
        Assert.assertEquals(r.body.toString(), status, r.status);
        Assert.assertEquals(r.body.toString(), code, r.body.optJSONObject("error").optInt("code"));
    }

    private static String toolError(final AgentApi.Response r) throws Exception {
        final JSONObject result = result(r);
        Assert.assertTrue(result.optBoolean("isError"));
        return new JSONObject(text(result)).getJSONObject("error").getString("code");
    }

    private static String text(final JSONObject result) {
        return result.optJSONArray("content").optJSONObject(0).optString("text");
    }

    private static List<String> names(final JSONObject list) {
        final List<String> out = new ArrayList<>();
        final JSONArray tools = list.optJSONArray("tools");
        for (int i = 0; i < tools.length(); i++) {
            out.add(tools.optJSONObject(i).optString("name"));
        }
        return out;
    }

    private String lastAudit() {
        return this.agents.audit.recent(null, null, 1).get(0).toString();
    }

    @Test
    public void legacyHandshakeListAndCall() throws Exception {
        JSONObject r = result(send("POST", "Bearer " + this.token, new AgentMcp.Headers(false, null, null, null),
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}}"));
        Assert.assertEquals("2025-06-18", r.optString("protocolVersion"));
        Assert.assertTrue(r.optJSONObject("capabilities").has("tools"));
        // a version this server does not speak is answered with its own newest handshake version
        r = result(legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2024-11-05\"}}"));
        Assert.assertEquals("2025-11-25", r.optString("protocolVersion"));
        final AgentApi.Response ack = legacy("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        Assert.assertEquals(202, ack.status);
        Assert.assertNull(ack.body);
        Assert.assertEquals(0, result(legacy("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}")).length());
        r = result(legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}"));
        Assert.assertFalse(r.has("resultType"));
        Assert.assertTrue(names(r).contains("scoutro_search"));
        r = result(legacyCall("scoutro_search", "{\"q\":\"Java Musterstadt\",\"limit\":5}"));
        Assert.assertFalse(r.optBoolean("isError"));
        Assert.assertEquals("search", new JSONObject(text(r)).optString("action"));
        Assert.assertEquals(Arrays.asList("search GET [search] {q=Java Musterstadt, limit=5}"), this.executed);
        error(legacy("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/list\"}"), 200, AgentMcp.METHOD_NOT_FOUND);
    }

    @Test
    public void modernRequestsNeedNoHandshake() {
        JSONObject r = result(modern(modernBody("server/discover", AgentMcp.MODERN), AgentMcp.MODERN, "server/discover", null));
        Assert.assertEquals("complete", r.optString("resultType"));
        Assert.assertEquals("[\"2026-07-28\"]", r.optJSONArray("supportedVersions").toString());
        Assert.assertEquals("private", r.optString("cacheScope"));
        Assert.assertTrue(r.optJSONObject("_meta").has(META + "serverInfo"));
        r = result(modern(modernBody("tools/list", AgentMcp.MODERN), AgentMcp.MODERN, "tools/list", null));
        Assert.assertTrue(r.has("ttlMs"));
        Assert.assertTrue(names(r).contains("scoutro_search"));
        final JSONObject call = modernBody("tools/call", AgentMcp.MODERN, "name", "scoutro_search", "arguments", Json.obj("q", "Java"));
        r = result(modern(call, AgentMcp.MODERN, "tools/call", "scoutro_search"));
        Assert.assertEquals("complete", r.optString("resultType"));
        final String encoded = "=?base64?" + Base64.getEncoder().encodeToString("scoutro_search".getBytes(StandardCharsets.UTF_8)) + "?=";
        result(modern(call, AgentMcp.MODERN, "tools/call", encoded));
        Assert.assertEquals(2, this.executed.size());
        for (final String gone : new String[] {"initialize", "ping", "subscriptions/listen"}) {
            error(modern(modernBody(gone, AgentMcp.MODERN), AgentMcp.MODERN, gone, null), 404, AgentMcp.METHOD_NOT_FOUND);
        }
    }

    @Test
    public void modernHeadersMustMatchTheBody() {
        final JSONObject call = modernBody("tools/call", AgentMcp.MODERN, "name", "scoutro_search", "arguments", Json.obj("q", "Java"));
        error(modern(call, null, "tools/call", "scoutro_search"), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, "2025-11-25", "tools/call", "scoutro_search"), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, AgentMcp.MODERN, "tools/list", "scoutro_search"), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, AgentMcp.MODERN, null, "scoutro_search"), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, AgentMcp.MODERN, "tools/call", "scoutro_seo_hosts"), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, AgentMcp.MODERN, "tools/call", null), 400, AgentMcp.HEADER_MISMATCH);
        error(modern(call, AgentMcp.MODERN, "tools/call", "=?base64?%%%?="), 400, AgentMcp.HEADER_MISMATCH);
        // the version header announces the modern revision, but _meta is missing
        error(send("POST", "Bearer " + this.token, new AgentMcp.Headers(false, AgentMcp.MODERN, "tools/list", null),
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"), 400, AgentMcp.INVALID_PARAMS);
        Assert.assertTrue(this.executed.isEmpty());
    }

    @Test
    public void unsupportedVersionsNameTheSupportedOne() {
        final AgentApi.Response r = modern(modernBody("tools/list", "1900-01-01"), "1900-01-01", "tools/list", null);
        error(r, 400, AgentMcp.UNSUPPORTED_VERSION);
        final JSONObject data = r.body.optJSONObject("error").optJSONObject("data");
        Assert.assertEquals("1900-01-01", data.optString("requested"));
        Assert.assertEquals("[\"2026-07-28\"]", data.optJSONArray("supported").toString());
        error(send("POST", "Bearer " + this.token, new AgentMcp.Headers(false, "2025-03-26", null, null),
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"), 400, AgentMcp.UNSUPPORTED_VERSION);
    }

    @Test
    public void malformedMessagesAreRejected() {
        error(legacy("{not json"), 400, AgentMcp.PARSE_ERROR);
        for (final String bad : new String[] {"{}", "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", "{\"jsonrpc\":\"2.0\",\"id\":1}",
                "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}", "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"}) {
            final AgentApi.Response r = legacy(bad);
            error(r, 400, AgentMcp.INVALID_REQUEST);
            Assert.assertFalse(bad, r.body.has("id"));
        }
        error(legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":[]}"), 400, AgentMcp.INVALID_PARAMS);
    }

    @Test
    public void transportIsPostOnlyWithBearerAndWithoutForeignOrigins() {
        final AgentMcp.Headers h = new AgentMcp.Headers(false, null, null, null);
        final String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
        for (final String method : new String[] {"GET", "DELETE"}) {
            final AgentApi.Response r = send(method, "Bearer " + this.token, h, ping);
            Assert.assertEquals(405, r.status);
            Assert.assertEquals("POST", r.headers.get("Allow"));
        }
        AgentApi.Response r = send("POST", null, h, ping);
        Assert.assertEquals(401, r.status);
        Assert.assertTrue(r.headers.get("WWW-Authenticate").startsWith("Bearer"));
        Assert.assertEquals(401, send("POST", "Basic YWRtaW46eWFjeQ==", h, ping).status);
        Assert.assertEquals(401, send("POST", "Bearer " + AgentTokens.generate().plainText(), h, ping).status);
        r = send("POST", "Bearer " + this.token, new AgentMcp.Headers(true, null, null, null), ping);
        Assert.assertEquals(403, r.status);
        Assert.assertEquals("cross_origin_forbidden", r.body.optJSONObject("error").optString("code"));
    }

    @Test
    public void onlyGrantedReadActionsAreTools() throws Exception {
        final JSONObject list = result(legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}"));
        final List<String> names = names(list);
        Assert.assertTrue(names.contains("scoutro_seo_hosts"));
        Assert.assertTrue("a delegate is granted", names.contains("scoutro_system_questions"));
        Assert.assertFalse("not granted", names.contains("scoutro_index_evidence"));
        // text and parameters are those of the agent path: its collection filter, no administrator wording
        final JSONObject search = list.optJSONArray("tools").optJSONObject(names.indexOf("scoutro_search"));
        Assert.assertTrue(search.optJSONObject("inputSchema").optJSONObject("properties").has("collection"));
        for (int i = 0; i < names.size(); i++) {
            final JSONObject tool = list.optJSONArray("tools").optJSONObject(i);
            Assert.assertTrue(tool.optJSONObject("annotations").optBoolean("readOnlyHint"));
            Assert.assertFalse(tool.optJSONObject("inputSchema").optBoolean("additionalProperties", true));
        }
        // write actions stay out, although this agent holds their grants
        final JSONArray actions = new JSONObject(new String(Files.readAllBytes(new File("htroot/env/scoutro/api/actions.json").toPath()),
                StandardCharsets.UTF_8)).getJSONArray("actions");
        int write = 0;
        for (int i = 0; i < actions.length(); i++) {
            final JSONObject a = actions.getJSONObject(i);
            if (a.getBoolean("mutating") && a.has("mcpTool")) {
                write++;
                Assert.assertFalse(a.getString("name"), names.contains(a.getString("mcpTool")));
                error(legacyCall(a.getString("mcpTool"), "{}"), 200, AgentMcp.INVALID_PARAMS);
            }
            this.now.addAndGet(61_000);
        }
        Assert.assertTrue(write > 1);
        error(legacyCall("scoutro_index_evidence", "{\"domain\":\"a.example\"}"), 200, AgentMcp.INVALID_PARAMS);
        Assert.assertTrue(this.executed.isEmpty());
        Assert.assertEquals(names, names(result(legacy("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\"}"))));
    }

    @Test
    public void everyCatalogToolIsRoutableToItsGrant() throws Exception {
        Assert.assertTrue(AgentMcp.catalog().size() > 20);
        // the chat with sessions is an agent action without a tool (docs/SCOUTRO_CHAT_SESSIONS.md)
        Assert.assertTrue(AgentMcp.catalog().stream().noneMatch(t -> t.path.get(0).equals("chat")));
        final LinkedHashSet<String> names = new LinkedHashSet<>();
        for (final AgentMcp.Tool tool : AgentMcp.catalog()) {
            Assert.assertTrue(tool.name, names.add(tool.name) && tool.name.matches("[A-Za-z0-9_.-]{1,128}"));
            Assert.assertFalse(tool.name, tool.description.contains("Administrator only"));
            for (final String key : tool.parameters.keySet()) {
                final JSONObject p = tool.parameters.getJSONObject(key);
                Assert.assertTrue(tool.name + " " + key, Arrays.asList("string", "integer", "boolean").contains(p.optString("type")));
                Pattern.compile(p.optString("pattern"));
                Assert.assertEquals(tool.name + " " + key, "path".equals(p.getString("in")), tool.path.contains("{" + key + "}"));
            }
            if (!tool.path.equals(Arrays.asList("system", "questions"))) {
                final List<String> path = new ArrayList<>(tool.path);
                path.replaceAll(s -> s.startsWith("{") ? "c1" : s);
                final String action = AgentApi.route("GET", path).action;
                Assert.assertNotNull(tool.name, action);
                Assert.assertTrue(tool.name + " needs " + action, tool.allowed(java.util.Collections.singleton(action)));
            }
        }
    }

    @Test
    public void argumentsAreCheckedAndReportedToTheModel() throws Exception {
        for (final String bad : new String[] {"{}", "{\"q\":\"\"}", "{\"q\":5}", "{\"q\":\"a\",\"limit\":0}", "{\"q\":\"a\",\"limit\":101}",
                "{\"q\":\"a\",\"limit\":\"5\"}", "{\"q\":\"a\",\"limit\":1.5}", "{\"q\":\"a\",\"source\":\"web\"}", "{\"q\":\"a\",\"path\":\"../x\"}",
                "{\"q\":\"a\\u0007\"}", "{\"q\":\"a\",\"collection\":\"a b\"}"}) {
            Assert.assertEquals(bad, "invalid_request", toolError(legacyCall("scoutro_search", bad)));
        }
        for (final String bad : new String[] {"..", ".", "a/pages", "a\\\\b", ""}) {
            Assert.assertEquals(bad, "invalid_request", toolError(legacyCall("scoutro_seo_host", "{\"host\":\"" + bad + "\"}")));
        }
        error(legacy("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"scoutro_search\",\"arguments\":[]}}"),
                200, AgentMcp.INVALID_PARAMS);
        Assert.assertTrue(this.executed.isEmpty());
        result(legacyCall("scoutro_seo_host", "{\"host\":\"a.example\",\"collection\":null}"));
        Assert.assertEquals(Arrays.asList("seo.read GET [seo, hosts, a.example] {}"), this.executed);
    }

    @Test
    public void scopeGrantAndUpstreamErrorsBecomeToolErrors() throws Exception {
        Assert.assertEquals("collection_not_in_scope", toolError(legacyCall("scoutro_search", "{\"q\":\"a\",\"collection\":\"other-web\"}")));
        Assert.assertTrue(lastAudit(), lastAudit().contains("collection_not_in_scope"));
        // the broader grant behind a parameter is checked as on the REST path
        Assert.assertEquals("action_not_granted", toolError(legacyCall("scoutro_search", "{\"q\":\"a\",\"source\":\"network\"}")));
        Assert.assertEquals("action_not_granted", toolError(legacyCall("scoutro_system_questions", "{\"q\":\"Wie viele Seiten?\"}")));
        Assert.assertTrue(this.executed.isEmpty());
        this.upstream = 503;
        Assert.assertTrue(result(legacyCall("scoutro_search", "{\"q\":\"a\"}")).optBoolean("isError"));
        this.upstream = 200;
        this.filler = new String(new char[1024 * 1024]).replace('\0', 'x');
        Assert.assertEquals("result_too_large", toolError(legacyCall("scoutro_search", "{\"q\":\"a\"}")));
    }

    @Test
    public void everyMessageCountsOnceAndIsAudited() throws Exception {
        use(5, "search");
        for (int i = 0; i < 2; i++) {
            result(legacyCall("scoutro_search", "{\"q\":\"a\"}"));
        }
        Assert.assertTrue(lastAudit(), lastAudit().contains("search") && lastAudit().contains("allow"));
        toolError(legacyCall("scoutro_search", "{}"));
        Assert.assertTrue(lastAudit(), lastAudit().contains("invalid_request"));
        Assert.assertEquals(202, legacy("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").status);
        result(legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        Assert.assertTrue(lastAudit(), lastAudit().contains("agent.capabilities"));
        // the sixth message is over the limit: a tool result for a call, an HTTP 429 otherwise
        Assert.assertEquals("rate_limited", toolError(legacyCall("scoutro_search", "{\"q\":\"a\"}")));
        error(legacy("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"), 429, AgentMcp.REFUSED);
        error(legacy("{}"), 429, AgentMcp.REFUSED);
        Assert.assertEquals(429, legacy("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").status);
        Assert.assertEquals(2, this.executed.size());
    }

    @Test
    public void changedGrantsAndRevocationActImmediately() throws Exception {
        result(legacyCall("scoutro_search", "{\"q\":\"a\"}"));
        this.agents.store.revoke(this.agent.id);
        final AgentApi.Response r = legacyCall("scoutro_search", "{\"q\":\"a\"}");
        Assert.assertTrue(r.status == 401 || r.status == 403);
        Assert.assertEquals(1, this.executed.size());
    }

    @Test
    public void listingToolsMarksTheAgentAsConnected() {
        Assert.assertEquals(0L, this.agents.store.connection(this.agent.id).optLong("handshakeAt"));
        result(legacy("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}"));
        Assert.assertEquals(this.now.get(), this.agents.store.connection(this.agent.id).optLong("handshakeAt"));
    }
}
