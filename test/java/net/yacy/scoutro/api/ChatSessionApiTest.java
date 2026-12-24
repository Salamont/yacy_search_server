package net.yacy.scoutro.api;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import net.yacy.http.servlets.LLMAccess;
import net.yacy.http.servlets.RAGProxyServlet;
import net.yacy.scoutro.access.Caller;
import net.yacy.scoutro.access.Role;
import net.yacy.scoutro.access.Scope;
import net.yacy.scoutro.agents.Agent;
import net.yacy.scoutro.agents.AgentStore;
import net.yacy.scoutro.agents.ScoutroAgents;
import net.yacy.scoutro.chat.ChatSessions;

/** Chat sessions of people and agents over an answer flow without a model (invented conversations). */
public class ChatSessionApiTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private ChatSessions store;
    private final ByteArrayOutputStream client = new ByteArrayOutputStream();
    /** what the answer flow received last */
    private JSONObject sent;
    private RAGProxyServlet.Admission admission;
    private ChatSessionApi.Answers answers = this::answer;
    private String text = "<think>hm</think>Zwei Bäckereien [1].";

    private final Caller anna = Caller.account("anna", Role.RESEARCH, Scope.of(Arrays.asList("musterstadt")), false);
    private final Caller bert = Caller.account("bert", Role.RESEARCH, Scope.of(Arrays.asList("musterstadt", "neustadt")), false);
    private final Caller admin = Caller.admin("admin");

    @Before
    public void setUp() throws Exception {
        this.store = new ChatSessions(new File(this.tmp.getRoot(), "chat"), this.now::get, new ChatSessions.Limits());
    }

    /** As RAGProxyServlet.answer: a first line, then the finished answer, its metadata and the end. */
    private void answer(final RAGProxyServlet.Admission a, final JSONObject body, final RAGProxyServlet.Reply reply, final String runId,
            final long start) throws IOException {
        this.admission = a;
        this.sent = body;
        reply.out().println("data: {\"choices\":[{\"delta\":{\"content\":\"Zwei Bäckereien €\"}}]}");
        reply.out().flush();
        final JSONObject session = reply.answered(this.text, new JSONArray().put(Json.obj("id", 1, "url", "https://a.example/", "title", "A")),
                Json.obj("invalid", new JSONArray()), "[1] A\nURL: https://a.example/");
        reply.out().println("data: " + Json.obj("scoutro-session", session));
        reply.out().println("data: [DONE]");
        reply.done();
    }

    private ChatSessionApi.Result call(final ChatSessionApi.Member member, final String method, final String path, final JSONObject body,
            final Map<String, String> query, final ChatSessionApi.Stream stream) throws ApiException {
        final List<String> segments = new ArrayList<>(Arrays.asList(("sessions/" + path).split("/")));
        return new ChatSessionApi(this.store, this.answers, member).handle(new ChatSessionApi.Request(method, segments, query,
                () -> body == null ? new JSONObject() : body, stream, () -> { }));
    }

    private JSONObject call(final Caller who, final String method, final String path, final JSONObject body) throws ApiException {
        return call(ChatSessionApi.Member.of(who), method, path, body, new HashMap<>(), () -> this.client).body;
    }

    private interface Call { void run() throws Exception; }

    private static void refused(final int status, final String code, final Call call) throws Exception {
        try {
            call.run();
        } catch (final ApiException e) {
            Assert.assertEquals(code, e.code());
            Assert.assertEquals(status, e.status());
            return;
        }
        Assert.fail("not refused: " + code);
    }

    private static JSONObject question(final String text) {
        return Json.obj("content", text);
    }

    @Test
    public void aConversationIsKeptOnTheServer() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        final JSONObject first = call(this.anna, "POST", id + "/messages", question("Welche Bäckereien gibt es?"));
        Assert.assertEquals("Zwei Bäckereien [1].", first.optJSONObject("message").optString("content"));
        Assert.assertEquals(1, first.optJSONObject("message").optJSONArray("sources").length());
        Assert.assertEquals("Welche Bäckereien gibt es?", first.optJSONObject("session").optString("title"));
        Assert.assertEquals("musterstadt", this.sent.optString("collection"));
        Assert.assertEquals(0, this.client.size());

        call(this.anna, "POST", id + "/messages", Json.obj("content", "Und mit Café?", "search", "auto"));
        final JSONArray messages = this.sent.optJSONArray("messages");
        Assert.assertEquals(3, messages.length());
        // without a new search the latest search results go along, as in the browser's chat
        Assert.assertEquals("scoutro-sources-musterstadt.md", messages.optJSONObject(0).optJSONArray("content").optJSONObject(1).optString("filename"));
        Assert.assertEquals("Zwei Bäckereien [1].", messages.optJSONObject(1).optString("content"));
        Assert.assertFalse(messages.optJSONObject(2).has("search"));

        call(this.anna, "POST", id + "/messages", question("Und in Neustadt?"));
        Assert.assertEquals("Welche Bäckereien gibt es?", this.sent.optJSONArray("messages").optJSONObject(0).optString("content"));
        Assert.assertEquals("local", this.sent.optJSONArray("messages").optJSONObject(4).optString("search"));

        final JSONObject read = call(this.anna, "GET", id, null);
        Assert.assertEquals(6, read.optJSONArray("messages").length());
        Assert.assertEquals("user", read.optJSONArray("messages").optJSONObject(4).optString("role"));
        Assert.assertFalse("search results stay internal", read.toString().contains("URL: https"));
        Assert.assertTrue(read.isNull("pending"));
        Assert.assertEquals(1, call(this.anna, "GET", "", null).optInt("total"));
        call(this.anna, "DELETE", id, null);
        Assert.assertEquals(0, call(this.anna, "GET", "", null).optInt("total"));
        refused(404, "session_not_found", () -> call(this.anna, "GET", id, null));
    }

    @Test
    public void aStreamedAnswerEndsWithTheStoredSession() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        Assert.assertNull(call(this.anna, "POST", id + "/messages", Json.obj("content", "Frage", "stream", true)));
        final String stream = this.client.toString("UTF-8");
        Assert.assertTrue(stream, stream.startsWith("data: {\"choices\""));
        Assert.assertTrue(stream, stream.contains("Bäckereien €"));
        Assert.assertTrue(stream, stream.contains("\"saved\":true"));
        Assert.assertTrue(stream, stream.trim().endsWith("data: [DONE]"));
    }

    @Test
    public void aClientThatLeavesFindsTheAnswerLater() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        final ChatSessionApi.Result r = call(ChatSessionApi.Member.of(this.anna), "POST", id + "/messages",
                Json.obj("content", "Frage", "stream", true), new HashMap<>(), () -> new OutputStream() {
                    @Override
                    public void write(final int b) throws IOException {
                        throw new IOException("gone");
                    }
                });
        Assert.assertNull(r.body);
        Assert.assertEquals(2, call(this.anna, "GET", id, null).optJSONArray("messages").length());
    }

    @Test
    public void deletingASessionEndsItsAnswer() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        this.answers = (a, body, reply, runId, start) -> {
            reply.out().println("data: {}");
            try {
                Assert.assertEquals("Frage", call(this.anna, "GET", id, null).optJSONObject("pending").optString("content"));
                refused(409, "answer_running", () -> call(this.anna, "POST", id + "/messages", question("noch eine")));
                call(this.anna, "DELETE", id, null);
            } catch (final Exception e) {
                throw new AssertionError(e);
            }
            reply.out().println("data: {}"); // throws: nobody waits any more
            Assert.fail("the deleted session's answer went on");
        };
        refused(404, "session_not_found", () -> call(this.anna, "POST", id + "/messages", question("Frage")));
        final String second = call(this.anna, "POST", "", null).optString("id");
        this.answers = (a, body, reply, runId, start) -> {
            reply.out().println("data: {}");
            try {
                call(this.anna, "DELETE", second, null);
            } catch (final ApiException e) {
                throw new AssertionError(e);
            }
            reply.out().println("data: secret");
        };
        call(this.anna, "POST", second + "/messages", Json.obj("content", "Frage", "stream", true));
        final String stream = this.client.toString("UTF-8");
        Assert.assertTrue(stream, stream.contains("session_not_found"));
        Assert.assertFalse(stream, stream.contains("secret"));
    }

    @Test
    public void failedAndEmptyAnswersAreNotStored() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        this.answers = (a, body, reply, runId, start) -> reply.fail(503, LLMAccess.NO_CHAT_MODEL, "none");
        refused(503, "no_chat_model", () -> call(this.anna, "POST", id + "/messages", Json.obj("content", "x", "stream", true)));
        Assert.assertEquals("a refusal is no stream", 0, this.client.size());
        this.answers = (a, body, reply, runId, start) -> { throw new IOException("broken"); };
        refused(502, "llm_error", () -> call(this.anna, "POST", id + "/messages", question("x")));
        this.answers = (a, body, reply, runId, start) -> reply.out().println("data: [DONE]");
        refused(502, "llm_error", () -> call(this.anna, "POST", id + "/messages", question("x")));
        this.answers = this::answer;
        this.text = "<think>nur gedacht</think>";
        refused(502, "llm_error", () -> call(this.anna, "POST", id + "/messages", question("x")));
        Assert.assertEquals(0, call(this.anna, "GET", id, null).optInt("questions"));
        Assert.assertFalse(call(this.anna, "GET", id, null).optBoolean("answering"));
    }

    @Test
    public void collectionsFollowTheIdentity() throws Exception {
        refused(400, "collection_required", () -> call(this.bert, "POST", "", null));
        refused(403, "collection_not_allowed", () -> call(this.bert, "POST", "", Json.obj("collection", "fremd")));
        refused(400, "invalid_request", () -> call(this.bert, "POST", "", Json.obj("collection", "a b")));
        final String id = call(this.bert, "POST", "", Json.obj("collection", "neustadt")).optString("id");
        call(this.bert, "POST", id + "/messages", question("x"));
        Assert.assertEquals(LLMAccess.Shield.ACCOUNT, this.admission.shield);
        Assert.assertFalse(this.admission.allCollections);
        Assert.assertTrue(this.admission.graph);
        // the collection was withdrawn: no question, no reading, but deleting
        final Caller narrowed = Caller.account("bert", Role.RESEARCH, Scope.of(Arrays.asList("musterstadt")), false);
        refused(403, "collection_not_allowed", () -> call(narrowed, "GET", id, null));
        refused(403, "collection_not_allowed", () -> call(narrowed, "POST", id + "/messages", question("x")));
        Assert.assertFalse(call(narrowed, "GET", "", null).optJSONArray("sessions").optJSONObject(0).optBoolean("available"));
        call(narrowed, "DELETE", id, null);
    }

    @Test
    public void administratorsMayUseTheWholeIndex() throws Exception {
        final JSONObject s = call(this.admin, "POST", "", null);
        Assert.assertTrue(s.isNull("collection"));
        call(this.admin, "POST", s.optString("id") + "/messages", Json.obj("content", "x", "search", "global"));
        Assert.assertTrue(this.admission.allCollections);
        Assert.assertFalse(this.sent.has("collection"));
        refused(403, "forbidden", () -> call(this.anna, "POST", call(this.anna, "POST", "", null).optString("id") + "/messages",
                Json.obj("content", "x", "search", "global")));
        refused(404, "session_not_found", () -> call(this.anna, "GET", s.optString("id"), null));
    }

    @Test
    public void guestsHaveNoSessions() throws Exception {
        refused(401, "unauthorized", () -> call(Caller.anonymous(), "GET", "", null));
    }

    @Test
    public void invalidRequests() throws Exception {
        final String id = call(this.anna, "POST", "", null).optString("id");
        refused(400, "invalid_request", () -> call(this.anna, "POST", id + "/messages", null));
        refused(400, "invalid_request", () -> call(this.anna, "POST", id + "/messages", Json.obj("content", "x", "messages", new JSONArray())));
        refused(400, "invalid_request", () -> call(this.anna, "POST", id + "/messages", Json.obj("content", "x", "search", "all")));
        refused(400, "invalid_request", () -> call(this.anna, "POST", id + "/messages",
                Json.obj("content", "x", "attachment", Json.obj("name", "a.html", "dataUrl", "data:application/pdf;base64,AA"))));
        refused(400, "invalid_request", () -> call(this.anna, "PATCH", id, Json.obj("title", new String(new char[121]).replace('\0', 'x'))));
        refused(400, "invalid_request", () -> call(this.anna, "PATCH", id, null));
        refused(405, "method_not_allowed", () -> call(this.anna, "PUT", id, null));
        refused(404, "not_found", () -> call(this.anna, "GET", id + "/other", null));
        refused(404, "session_not_found", () -> call(this.anna, "DELETE", id + "/messages/x", null));
        Assert.assertEquals("a b", call(this.anna, "PATCH", id, Json.obj("title", " a\n\u202eb ")).optString("title"));
    }

    @Test
    public void anEarlierConversationBecomesASession() throws Exception {
        final JSONArray messages = new JSONArray()
                .put(Json.obj("role", "system", "content", "ignored"))
                .put(Json.obj("role", "user", "content", "Alte Frage", "attachment", Json.obj("name", "n.txt", "dataUrl", "data:text/plain;base64,QQ==")))
                .put(Json.obj("role", "assistant", "content", "Alte Antwort", "sources", new JSONArray()
                        .put(Json.obj("id", 1, "url", "javascript:alert(1)")).put(Json.obj("id", 2, "url", "https://b.example/", "extra", "x"))))
                .put(Json.obj("role", "user", "content", "Ohne Antwort"));
        final JSONObject s = call(this.anna, "POST", "", Json.obj("messages", messages));
        Assert.assertEquals("Alte Frage", s.optString("title"));
        final JSONArray read = call(this.anna, "GET", s.optString("id"), null).optJSONArray("messages");
        Assert.assertEquals(2, read.length());
        Assert.assertEquals("n.txt", read.optJSONObject(0).optString("attachment"));
        Assert.assertEquals(1, read.optJSONObject(1).optJSONArray("sources").length());
        Assert.assertFalse(read.toString().contains("extra"));
        call(this.anna, "POST", s.optString("id") + "/messages", question("Weiter"));
        Assert.assertTrue(this.sent.toString().contains("QQ=="));
        refused(400, "invalid_request", () -> call(this.anna, "POST", "", Json.obj("messages", new JSONArray())));
    }

    // ------------------------------------------------------------------
    // agents
    // ------------------------------------------------------------------

    private ScoutroAgents agents;
    private AgentApi agentApi;

    private String agent(final boolean all, final String... actions) throws Exception {
        if (this.agents == null) {
            this.agents = ScoutroAgents.createForTest(this.tmp.newFolder("SETTINGS"), this.now::get);
            final ScopedActions scoped = new ScopedActions(null, this.agents.store);
            scoped.chat = member -> new ChatSessionApi(this.store, this.answers, member);
            this.agentApi = new AgentApi(this.agents, scoped);
        }
        final Agent.Builder b = new Agent.Builder();
        b.name = "Portal " + this.now.incrementAndGet();
        b.scope = new Agent.Scope(new LinkedHashSet<>(all ? new ArrayList<>() : Arrays.asList("musterstadt")), all);
        b.actions = new LinkedHashSet<>(Arrays.asList(actions));
        return this.agents.store.issueToken(this.agents.store.createAgent(b).id, 30 * AgentStore.DAY).plainText();
    }

    private AgentApi.Response agentCall(final String token, final String method, final String path, final JSONObject body) {
        return this.agentApi.handle(new AgentApi.Request(method, new ArrayList<>(Arrays.asList(("chat/sessions/" + path).split("/"))),
                new HashMap<>(), "Bearer " + token, "10.1.2.3", null, () -> body == null ? new JSONObject() : body, null, () -> this.client));
    }

    @Test
    public void agentsNeedTheGrant() throws Exception {
        final String token = agent(false, "search", "kg.read");
        final AgentApi.Response r = agentCall(token, "POST", "", null);
        Assert.assertEquals(403, r.status);
        Assert.assertEquals("action_not_granted", r.body.optJSONObject("error").optString("code"));
        for (final String preset : net.yacy.scoutro.agents.AgentActionRegistry.presetNames()) {
            Assert.assertFalse(net.yacy.scoutro.agents.AgentActionRegistry.preset(preset).contains("chat.use"));
        }
    }

    @Test
    public void agentsChatInOneGrantedCollection() throws Exception {
        final String token = agent(false, "chat.use"), other = agent(false, "chat.use", "kg.read");
        final AgentApi.Response made = agentCall(token, "POST", "", null);
        Assert.assertEquals(201, made.status);
        Assert.assertEquals("musterstadt", made.body.optString("collection"));
        Assert.assertFalse(made.body.isNull("expiresAt"));
        final String id = made.body.optString("id");
        Assert.assertEquals(200, agentCall(token, "POST", id + "/messages", question("Streng geheime Frage")).status);
        Assert.assertFalse(this.admission.allCollections);
        Assert.assertFalse("no graph without kg.read", this.admission.graph);
        final AgentApi.Response streamed = agentCall(token, "POST", id + "/messages", Json.obj("content", "Frage", "stream", true));
        Assert.assertEquals(200, streamed.status);
        Assert.assertNull(streamed.body);
        Assert.assertTrue(this.client.toString("UTF-8").contains("[DONE]"));

        Assert.assertEquals(404, agentCall(other, "GET", id, null).status);
        Assert.assertEquals(404, agentCall(other, "DELETE", id, null).status);
        final String own = agentCall(other, "POST", "", null).body.optString("id");
        agentCall(other, "POST", own + "/messages", question("x"));
        Assert.assertTrue(this.admission.graph);

        Assert.assertEquals(400, agentCall(token, "POST", id + "/messages", Json.obj("content", "x", "attachment", Json.obj())).status);
        Assert.assertEquals(403, agentCall(token, "POST", id + "/messages", Json.obj("content", "x", "search", "global")).status);
        Assert.assertEquals(405, agentCall(token, "PUT", id, null).status);
        Assert.assertEquals(200, agentCall(token, "DELETE", id, null).status);

        final String log = new String(java.nio.file.Files.readAllBytes(new File(this.agents.settingsDir, auditFile()).toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(log, log.contains("chat.use"));
        Assert.assertTrue(log, log.contains("musterstadt"));
        Assert.assertFalse(log.contains("Streng geheime Frage"));
    }

    private String auditFile() {
        for (final String name : this.agents.settingsDir.list()) if (name.contains("audit") || name.contains("activity")) return name;
        throw new AssertionError(Arrays.toString(this.agents.settingsDir.list()));
    }

    @Test
    public void anAgentWithTheCompleteIndexStillNamesOneCollection() throws Exception {
        final String token = agent(true, "chat.use");
        final AgentApi.Response r = agentCall(token, "POST", "", null);
        Assert.assertEquals("collection_required", r.body.optJSONObject("error").optString("code"));
        final String id = agentCall(token, "POST", "", Json.obj("collection", "neustadt")).body.optString("id");
        agentCall(token, "POST", id + "/messages", question("x"));
        Assert.assertFalse(this.admission.allCollections);
        Assert.assertEquals("neustadt", this.sent.optString("collection"));
    }
}
