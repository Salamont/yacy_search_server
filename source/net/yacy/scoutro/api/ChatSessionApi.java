/*
 *  ChatSessionApi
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

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import net.yacy.ai.LLM;
import net.yacy.cora.util.ConcurrentLog;
import net.yacy.http.servlets.LLMAccess;
import net.yacy.http.servlets.RAGProxyServlet;
import net.yacy.scoutro.access.Caller;
import net.yacy.scoutro.access.Scope;
import net.yacy.scoutro.agents.Agent;
import net.yacy.scoutro.chat.ChatSessions;

/**
 * The chat with sessions, the same for people ({@code /v1/chat/sessions}) and agents
 * ({@code /agent/v1/chat/sessions}); docs/SCOUTRO_CHAT_SESSIONS.md.
 * <pre>
 * GET    sessions                      own sessions, the latest first
 * POST   sessions                      new session with its collection
 * GET    sessions/{id}                 with its messages
 * PATCH  sessions/{id}                 title
 * DELETE sessions/{id}                 with everything in it
 * POST   sessions/{id}/messages        a question; the answer as JSON or as an event stream
 * DELETE sessions/{id}/messages/{n}    one question with its answer (following=true: and all after it)
 * </pre>
 * The client sends only the new question; the conversation comes from the store. The answer flow is the one of
 * {@code /v1/chat/completions} ({@link RAGProxyServlet#answer}); what it may use is the {@link Member}'s, decided from
 * the authenticated identity.
 */
final class ChatSessionApi {

    private static final ConcurrentLog LOG = new ConcurrentLog("SCOUTRO-CHAT");

    /** Characters of a question: a person may paste a text, an agent asks a question. */
    static final int MAX_QUESTION = 32_000;
    static final int MAX_AGENT_QUESTION = 4_000;
    /** Characters of an attachment as a data URL (about 7 MB of data). */
    static final int MAX_ATTACHMENT = 10 * 1024 * 1024;
    /** Body limit of the people's routes that take attachments or an earlier conversation. */
    static final int MAX_BODY_BYTES = 12 * 1024 * 1024;
    private static final int MAX_IMPORTED_ANSWER = 200_000;
    private static final Pattern DATA_URL = Pattern.compile("data:(image/(png|jpeg)|text/[a-z0-9.+-]{1,40}|application/x-(tex|latex))(;charset=[A-Za-z0-9-]{1,20})?;base64,");

    // ------------------------------------------------------------------
    // identity
    // ------------------------------------------------------------------

    /** Who chats, and what that identity may use. */
    static final class Member {
        final ChatSessions.Owner owner;
        final Scope scope;
        /** the administrator role: every collection, the peer-to-peer search, system questions */
        final boolean admin;
        /** facts and tools of the knowledge graph */
        final boolean graph;

        private Member(final ChatSessions.Owner owner, final Scope scope, final boolean admin, final boolean graph) {
            this.owner = owner;
            this.scope = scope;
            this.admin = admin;
            this.graph = graph;
        }

        /** A signed-in person: an account owns its sessions, administrators without an account share theirs. */
        static Member of(final Caller caller) throws ApiException {
            if (!caller.signedIn()) {
                throw new ApiException(401, "unauthorized", "Chat sessions need a signed-in account.");
            }
            final ChatSessions.Owner owner = caller.kind == Caller.Kind.ACCOUNT ? ChatSessions.Owner.account(caller.name)
                    : ChatSessions.Owner.administrators();
            return new Member(owner, caller.admin() ? Scope.ALL : caller.scope(), caller.admin(), true);
        }

        /** An agent with the grant chat.use: always one collection of its scope, the graph only with kg.read. */
        static Member of(final Agent agent) {
            return new Member(ChatSessions.Owner.agent(agent.id), agent.scope.allCollections ? Scope.ALL : Scope.of(agent.scope.collections),
                    false, agent.actions.contains("kg.read"));
        }

        /** Whether the identity may still use the collection a session was made with. */
        boolean allows(final ChatSessions.Session s) {
            return s.collection == null ? this.scope.isAll() && !this.owner.agent : this.scope.allows(s.collection);
        }

        RAGProxyServlet.Admission admission(final ChatSessions.Session s) {
            if (this.admin) return new RAGProxyServlet.Admission(LLMAccess.Shield.ADMIN, null, true);
            // an agent never gets more than the session's collection, also with the complete index as its scope
            final Scope member = this.owner.agent ? Scope.of(java.util.Collections.singletonList(s.collection)) : this.scope;
            return new RAGProxyServlet.Admission(LLMAccess.Shield.ACCOUNT, member, false, this.graph);
        }
    }

    // ------------------------------------------------------------------
    // request
    // ------------------------------------------------------------------

    /** The answer flow (replaceable in tests). */
    interface Answers {
        void answer(RAGProxyServlet.Admission admission, JSONObject body, RAGProxyServlet.Reply reply, String runId, long start)
                throws IOException, JSONException;
    }

    /** Opens the event stream to the client; called at most once, with the first part of the answer. */
    interface Stream {
        OutputStream open() throws IOException;
    }

    /** Reads the JSON body (the same cross-site rules as every changing call). */
    interface Body {
        JSONObject get() throws ApiException, IOException;
    }

    /** The rate limit of the AI Shield; throws 429. */
    interface Rate {
        void take() throws ApiException;
    }

    static final class Request {
        final String method;
        /** path segments after {@code chat} */
        final List<String> path;
        final Map<String, String> query;
        final Body body;
        final Stream stream;
        final Rate rate;

        Request(final String method, final List<String> path, final Map<String, String> query, final Body body, final Stream stream, final Rate rate) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.body = body;
            this.stream = stream;
            this.rate = rate;
        }
    }

    static final class Result {
        final int status;
        /** null: the answer was streamed */
        final JSONObject body;
        /** the collection of the session, for the audit log */
        final String collection;

        Result(final int status, final JSONObject body, final String collection) {
            this.status = status;
            this.body = body;
            this.collection = collection;
        }
    }

    private final ChatSessions sessions;
    private final Answers answers;
    private final Member member;

    ChatSessionApi(final ChatSessions sessions, final Answers answers, final Member member) {
        this.sessions = sessions;
        this.answers = answers;
        this.member = member;
    }

    /** The API over the running server's sessions. */
    static ChatSessionApi current(final Member member) throws ApiException {
        try {
            return new ChatSessionApi(ChatSessions.get(), RAGProxyServlet::answer, member);
        } catch (final IOException e) {
            LOG.warn("chat sessions not available: " + e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    /** Whether the segments after {@code chat} are a route, for the agent path's routing: null, or the allowed methods. */
    static String[] methods(final List<String> path) {
        if (path.isEmpty() || !"sessions".equals(path.get(0))) return null;
        switch (path.size()) {
            case 1: return new String[] {"GET", "POST"};
            case 2: return new String[] {"GET", "PATCH", "DELETE"};
            case 3: return "messages".equals(path.get(2)) ? new String[] {"POST"} : null;
            case 4: return "messages".equals(path.get(2)) ? new String[] {"DELETE"} : null;
            default: return null;
        }
    }

    Result handle(final Request r) throws ApiException {
        final String[] allowed = methods(r.path);
        if (allowed == null) throw new ApiException(404, "not_found", "Unknown API path. See /scoutro/api/openapi.json.");
        if (!java.util.Arrays.asList(allowed).contains(r.method)) {
            throw new ApiException(405, "method_not_allowed", "Method " + r.method + " is not allowed here. Allowed: "
                    + String.join(", ", allowed) + ".", Json.obj("allowed", String.join(", ", allowed)));
        }
        final String id = r.path.size() > 1 ? r.path.get(1) : null;
        try {
            if (id == null) return "GET".equals(r.method) ? list(r.query) : create(r.body.get());
            if (r.path.size() == 2) {
                if ("GET".equals(r.method)) return read(id);
                final JSONObject body = r.body.get();
                if ("PATCH".equals(r.method)) return rename(id, body);
                fields(body);
                final String collection = this.sessions.get(this.member.owner, id).collection;
                this.sessions.delete(this.member.owner, id);
                return new Result(200, Json.obj("deleted", id), collection);
            }
            if (r.path.size() == 3) return ask(id, r);
            fields(r.body.get());
            return deleteTurns(id, r.path.get(3), "true".equals(r.query.get("following")));
        } catch (final ChatSessions.Refused e) {
            throw refused(e);
        } catch (final IOException e) {
            LOG.warn("chat sessions: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            throw unavailable();
        }
    }

    // ------------------------------------------------------------------
    // sessions
    // ------------------------------------------------------------------

    private Result list(final Map<String, String> query) throws ApiException {
        final int limit = number(query, "limit", 50, 1, 200);
        final int offset = number(query, "offset", 0, 0, 1_000_000);
        final String collection = query.get("collection") == null ? "" : query.get("collection").trim();
        if (!collection.isEmpty()) requireCollection(collection);
        final List<ChatSessions.Session> own = new ArrayList<>();
        for (final ChatSessions.Session s : this.sessions.list(this.member.owner)) {
            if (collection.isEmpty() || collection.equals(s.collection)) own.add(s);
        }
        final JSONArray page = new JSONArray();
        for (int i = offset; i < own.size() && i < offset + limit; i++) page.put(view(own.get(i)));
        return new Result(200, Json.obj("sessions", page, "total", own.size(), "limit", limit, "offset", offset,
                "max", this.sessions.limits.sessions(this.member.owner)), collection.isEmpty() ? null : collection);
    }

    private Result create(final JSONObject body) throws ApiException, ChatSessions.Refused, IOException {
        fields(body, this.member.owner.agent ? new String[] {"collection", "title"} : new String[] {"collection", "title", "messages"});
        final String collection = collection(body);
        final List<ChatSessions.Turn> turns = new ArrayList<>();
        final Map<Integer, ChatSessions.Attachment> attachments = new HashMap<>();
        if (body.has("messages")) imported(body.optJSONArray("messages"), turns, attachments);
        final ChatSessions.Session s = this.sessions.create(this.member.owner, collection, title(body), turns, attachments);
        return new Result(201, view(s), s.collection);
    }

    private Result read(final String id) throws ApiException, ChatSessions.Refused, IOException {
        final ChatSessions.Session s = own(id);
        final JSONObject out = view(s);
        final JSONArray messages = new JSONArray();
        for (final ChatSessions.Turn t : this.sessions.turns(this.member.owner, id)) {
            messages.put(Json.obj("turn", t.number, "role", "user", "content", t.question, "search", t.search,
                    "attachment", t.attachmentName, "createdAt", AgentApi.iso(t.askedAt)));
            messages.put(answer(t.number, t.answer, t.sources, t.citations, t.answeredAt));
        }
        Json.put(out, "messages", messages);
        final ChatSessions.Run run = this.sessions.running(s);
        // the question a reloaded page is still waiting for
        Json.put(out, "pending", run == null ? null : Json.obj("content", run.question, "createdAt", AgentApi.iso(run.startedAt)));
        return new Result(200, out, s.collection);
    }

    private Result rename(final String id, final JSONObject body) throws ApiException, ChatSessions.Refused, IOException {
        fields(body, "title");
        if (!body.has("title")) throw ApiException.invalid("title", "Give the new title; an empty one restores the first question.");
        final ChatSessions.Session s = this.sessions.rename(this.member.owner, id, title(body));
        return new Result(200, view(s), s.collection);
    }

    private Result deleteTurns(final String id, final String turn, final boolean following) throws ApiException, ChatSessions.Refused, IOException {
        if (!turn.matches("[0-9]{1,6}")) throw refused(null);
        final ChatSessions.Session s = this.sessions.deleteTurns(this.member.owner, id, Integer.parseInt(turn), following);
        return new Result(200, view(s), s.collection);
    }

    /** The session, if its collection is still one of the identity's; a withdrawn collection hides its answers. */
    private ChatSessions.Session own(final String id) throws ApiException, ChatSessions.Refused {
        final ChatSessions.Session s = this.sessions.get(this.member.owner, id);
        if (!this.member.allows(s)) {
            throw new ApiException(403, LLMAccess.COLLECTION_NOT_ALLOWED,
                    "The collection of this session is no longer available to you. You can only delete the session.");
        }
        return s;
    }

    private JSONObject view(final ChatSessions.Session s) {
        final long expires = this.sessions.expiresAt(s);
        final ChatSessions.Run run = this.sessions.running(s);
        // while the first question is answered, it already names the session
        final String title = s.title.isEmpty() && run != null ? ChatSessions.shorten(run.question) : s.title;
        return Json.obj("id", s.id, "title", title, "collection", s.collection, "questions", s.turns, "createdAt", AgentApi.iso(s.createdAt),
                "updatedAt", AgentApi.iso(s.updatedAt), "expiresAt", expires == 0L ? null : AgentApi.iso(expires),
                "answering", run != null, "available", this.member.allows(s));
    }

    private static JSONObject answer(final int turn, final String text, final JSONArray sources, final JSONObject citations, final long at) {
        return Json.obj("turn", turn, "role", "assistant", "content", text, "sources", sources == null ? new JSONArray() : sources,
                "citations", citations, "createdAt", AgentApi.iso(at));
    }

    // ------------------------------------------------------------------
    // questions
    // ------------------------------------------------------------------

    private Result ask(final String id, final Request r) throws ApiException, ChatSessions.Refused, IOException {
        final ChatSessions.Session session = own(id);
        final boolean agent = this.member.owner.agent;
        final JSONObject body = r.body.get();
        fields(body, agent ? new String[] {"content", "search", "stream"} : new String[] {"content", "search", "stream", "attachment"});
        final String question = question(body.opt("content"), "content", agent ? MAX_AGENT_QUESTION : MAX_QUESTION);
        final String search = search(body);
        if (body.has("stream") && !(body.opt("stream") instanceof Boolean)) throw ApiException.invalid("stream", "'stream' must be true or false.");
        final boolean stream = body.optBoolean("stream", false);
        final ChatSessions.Attachment attachment = attachment(body.opt("attachment"));
        r.rate.take();

        final ChatSessions.Run run = this.sessions.begin(this.member.owner, id, question);
        final SessionReply reply = new SessionReply(run, search, attachment, stream ? r.stream : null);
        final String runId = UUID.randomUUID().toString();
        try {
            final String system = systemAnswer(question);
            if (system != null) {
                net.yacy.ai.ToolCallProtocol.answerDirectly(reply.out(), "scoutro-system-actions", system, null, runId, reply.hook());
            } else {
                this.answers.answer(this.member.admission(session), completion(session, question, search, attachment), reply, runId,
                        System.currentTimeMillis());
            }
        } catch (final JSONException e) {
            reply.fail(400, "invalid_request", "The question could not be read.");
        } catch (final IOException e) {
            // the model's stream broke off, or the session was deleted
            LOG.info("runId=" + runId + " event=chat-session phase=end result=broken errorClass=" + e.getClass().getSimpleName());
            if (reply.failure == null) reply.fail(502, LLMAccess.LLM_ERROR, "The answer broke off before it was complete and was not saved. Ask again.");
        } finally {
            this.sessions.end(run);
        }
        final ApiException failure = reply.failure();
        if (failure != null) {
            if (!reply.sent()) throw failure;
            reply.sendFailure(failure);
        }
        if (reply.sent()) return new Result(200, null, session.collection);
        return new Result(200, Json.obj("session", view(reply.stored), "message", reply.message), session.collection);
    }

    /** The chat completion request for the next question: the stored conversation, then the question. */
    private JSONObject completion(final ChatSessions.Session session, final String question, final String search,
            final ChatSessions.Attachment attachment) throws JSONException, IOException, ChatSessions.Refused {
        final List<ChatSessions.Turn> turns = this.sessions.turns(this.member.owner, session.id);
        int latestSearch = -1;
        // without a new search the model gets the latest search results again, as in the browser's chat
        if (!"local".equals(search) && !"global".equals(search)) {
            for (int i = 0; i < turns.size(); i++) if (turns.get(i).searchText != null) latestSearch = i;
        }
        final JSONArray messages = new JSONArray();
        for (int i = 0; i < turns.size(); i++) {
            final ChatSessions.Turn t = turns.get(i);
            final JSONArray parts = new JSONArray().put(Json.obj("type", "text", "text", t.question));
            if (t.attachmentName != null) {
                final String dataUrl = this.sessions.attachment(this.member.owner, session.id, t.number);
                if (dataUrl != null) parts.put(file(t.attachmentName, dataUrl));
            }
            if (i == latestSearch) {
                parts.put(file("scoutro-sources-" + (session.collection == null ? "index" : session.collection) + ".md", "data:text/markdown;base64,"
                        + java.util.Base64.getEncoder().encodeToString(t.searchText.getBytes(StandardCharsets.UTF_8))));
            }
            messages.put(Json.obj("role", "user", "content", parts.length() == 1 ? t.question : parts));
            messages.put(Json.obj("role", "assistant", "content", t.answer));
        }
        final JSONObject user = Json.obj("role", "user", "content", attachment == null ? question
                : new JSONArray().put(Json.obj("type", "text", "text", question)).put(file(attachment.name, attachment.dataUrl)));
        // "auto" names no mode: the server searches when a follow-up asks for it
        if (!"auto".equals(search)) user.put("search", search);
        messages.put(user);
        final JSONObject body = Json.obj("model", LLM.LLMUsage.chat.name(), "messages", messages, "stream", true);
        if (session.collection != null) body.put("collection", session.collection);
        return body;
    }

    private static JSONObject file(final String name, final String dataUrl) {
        return Json.obj("type", "image_url", "image_url", Json.obj("url", dataUrl), "filename", name);
    }

    /** A question about this Scoutro system is answered from its own data (SystemQuestions), only for administrators. */
    private String systemAnswer(final String question) throws ApiException {
        if (SystemQuestions.detect(question) == null) return null;
        if (!this.member.admin) {
            throw new ApiException(403, "system_forbidden", "System data requires the administrator role; no web answer is substituted.");
        }
        final Map<String, String> query = new HashMap<>();
        query.put("q", question);
        return SystemQuestions.admin(SystemQuestions.require(question), query, new ScoutroActions()).optString("answer");
    }

    /** Takes the answer flow's stream: to the client, or nowhere for an answer as one JSON object. */
    private final class SessionReply implements RAGProxyServlet.Reply {
        private final ChatSessions.Run run;
        private final String search;
        private final ChatSessions.Attachment attachment;
        private final AnswerStream out;
        private ApiException failure;
        private boolean answered;
        ChatSessions.Session stored;
        JSONObject message;

        SessionReply(final ChatSessions.Run run, final String search, final ChatSessions.Attachment attachment, final Stream stream) {
            this.run = run;
            this.search = search;
            this.attachment = attachment;
            this.out = new AnswerStream(run, stream);
        }

        @Override
        public ServletOutputStream out() {
            return this.out;
        }

        @Override
        public void fail(final int status, final String code, final String message) {
            this.failure = new ApiException(status, code, message);
        }

        @Override
        public void done() {
            // the servlet closes the response
        }

        net.yacy.ai.ToolCallProtocol.AnswerHook hook() {
            return new net.yacy.ai.ToolCallProtocol.AnswerHook(answer -> Json.obj("scoutro-session", answered(answer, new JSONArray(), null, null)));
        }

        @Override
        public JSONObject answered(final String answer, final JSONArray sources, final JSONObject citations, final String searchText) {
            this.answered = true;
            final String text = LLM.answerText(answer);
            final String id = this.run.session.id;
            if (text.trim().isEmpty()) {
                fail(502, LLMAccess.LLM_ERROR, "The model gave no answer. Ask again.");
                return Json.obj("id", id, "saved", false);
            }
            try {
                this.stored = ChatSessionApi.this.sessions.store(this.run, this.search, this.attachment, text, sources, citations, searchText);
            } catch (final IOException e) {
                LOG.warn("chat answer not stored: " + e.getClass().getSimpleName());
                this.failure = unavailable();
                return Json.obj("id", id, "saved", false);
            }
            if (this.stored == null) return Json.obj("id", id, "saved", false); // deleted meanwhile
            final int turn = ChatSessions.lastTurn(this.stored);
            this.message = answer(turn, text, sources, citations, this.stored.updatedAt);
            return Json.obj("id", id, "saved", true, "turn", turn, "title", this.stored.title, "questions", this.stored.turns,
                    "updatedAt", AgentApi.iso(this.stored.updatedAt));
        }

        /** Why there is no stored answer, or null. */
        ApiException failure() {
            if (this.run.cancelled()) return refused(null); // deleted: whatever else went wrong
            if (this.failure != null || this.stored != null) return this.failure;
            return this.answered ? unavailable() : new ApiException(502, LLMAccess.LLM_ERROR, "The LLM endpoint gave no complete answer. Ask again.");
        }

        boolean sent() {
            return this.out.sent;
        }

        /** The stream has begun with status 200: the failure is its last event. */
        void sendFailure(final ApiException e) throws IOException {
            this.out.cancellable = false;
            this.out.println("data: " + e.toJson());
            this.out.println();
            this.out.flush();
        }
    }

    /**
     * The event stream of an answer. A client that goes away does not end the answer: it is completed and stored, and the
     * session shows it when the client is back. A deleted session ends it with the next line.
     */
    private static final class AnswerStream extends ServletOutputStream {
        private final ChatSessions.Run run;
        private Stream stream;
        private OutputStream client;
        boolean sent;
        boolean cancellable = true;

        AnswerStream(final ChatSessions.Run run, final Stream stream) {
            this.run = run;
            this.stream = stream;
        }

        @Override
        public void write(final byte[] bytes, final int offset, final int length) throws IOException {
            if (this.cancellable && this.run.cancelled()) throw new IOException("the chat session was deleted");
            if (this.stream == null) return;
            try {
                if (this.client == null) {
                    this.sent = true;
                    this.client = this.stream.open();
                }
                this.client.write(bytes, offset, length);
            } catch (final IOException e) {
                this.stream = null;
            }
        }

        @Override
        public void write(final int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        // ServletOutputStream.print knows only ISO 8859-1; the answer flow prints its lines
        @Override
        public void print(final String s) throws IOException {
            write(s.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void println(final String s) throws IOException {
            write((s + "\n").getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void println() throws IOException {
            write('\n');
        }

        @Override
        public void flush() {
            if (this.stream == null || this.client == null) return;
            try {
                this.client.flush();
            } catch (final IOException e) {
                this.stream = null;
            }
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(final WriteListener listener) {
            throw new IllegalStateException("blocking stream");
        }
    }

    // ------------------------------------------------------------------
    // input
    // ------------------------------------------------------------------

    private static void fields(final JSONObject body, final String... known) throws ApiException {
        for (final String key : body.keySet()) {
            if (!java.util.Arrays.asList(known).contains(key)) throw ApiException.invalid(key, "Unknown field '" + clean(key, 40) + "'.");
        }
    }

    /** The collection of a new session: the named one, the only one, or the whole index for people with all collections. */
    private String collection(final JSONObject body) throws ApiException {
        final Object raw = body.isNull("collection") ? "" : body.opt("collection");
        if (!(raw instanceof String)) throw ApiException.invalid("collection", "'collection' must be a collection name.");
        final String name = ((String) raw).trim();
        if (!name.isEmpty()) {
            requireCollection(name);
            return name;
        }
        if (this.member.scope.isAll() && !this.member.owner.agent) return null;
        if (this.member.scope.collections().size() == 1) return this.member.scope.collections().get(0);
        if (this.member.scope.isEmpty()) {
            throw new ApiException(403, LLMAccess.COLLECTION_NOT_ALLOWED, "No collection is available to you.", Json.obj("field", "collection"));
        }
        throw new ApiException(400, "collection_required", "Choose one collection for this session.", Json.obj("field", "collection"));
    }

    private void requireCollection(final String name) throws ApiException {
        if (!Scope.NAME.matcher(name).matches()) {
            throw ApiException.invalid("collection", "collection must be a collection name (letters, digits, '-' and '_', at most 64 characters).");
        }
        if (!this.member.scope.allows(name)) {
            throw new ApiException(403, LLMAccess.COLLECTION_NOT_ALLOWED, "This collection is not available to you.", Json.obj("field", "collection"));
        }
    }

    private static String title(final JSONObject body) throws ApiException {
        if (body.isNull("title")) return "";
        if (!(body.opt("title") instanceof String)) throw ApiException.invalid("title", "'title' must be a text.");
        final String title = clean(body.optString("title"), Integer.MAX_VALUE);
        if (title.length() > ChatSessions.MAX_TITLE) {
            throw ApiException.invalid("title", "'title' has at most " + ChatSessions.MAX_TITLE + " characters.");
        }
        return title;
    }

    private static String question(final Object raw, final String field, final int max) throws ApiException {
        final String question = raw instanceof String ? ((String) raw).trim() : "";
        if (question.isEmpty()) throw ApiException.invalid(field, "'" + field + "' must be a question.");
        if (question.length() > max) throw ApiException.invalid(field, "'" + field + "' has at most " + max + " characters.");
        return question;
    }

    private String search(final JSONObject body) throws ApiException {
        if (body.isNull("search")) return "local";
        final Object raw = body.opt("search");
        final String search = raw instanceof String ? ((String) raw).trim().toLowerCase(Locale.ROOT) : "";
        if ("global".equals(search) && !this.member.admin) {
            throw new ApiException(403, "forbidden", "The search in the YaCy network needs the administrator role.", Json.obj("field", "search"));
        }
        if (!java.util.Arrays.asList("local", "no", "auto", "global").contains(search)) {
            throw ApiException.invalid("search", "'search' must be local, no, auto or global.");
        }
        return search;
    }

    private static ChatSessions.Attachment attachment(final Object raw) throws ApiException {
        if (raw == null || raw == JSONObject.NULL) return null;
        final JSONObject o = raw instanceof JSONObject ? (JSONObject) raw : new JSONObject();
        final String url = o.optString("dataUrl", "");
        if (url.length() > MAX_ATTACHMENT) throw new ApiException(413, "payload_too_large", "The attachment is too large.", Json.obj("field", "attachment"));
        if (!DATA_URL.matcher(url).lookingAt()) {
            throw ApiException.invalid("attachment", "'attachment' needs a name and a dataUrl with a PNG or JPEG image or a text file.");
        }
        final String name = clean(o.optString("name", ""), 200);
        return new ChatSessions.Attachment(name.isEmpty() ? "attachment" : name, url);
    }

    /**
     * An earlier conversation of the browser as turns: each question with the answer after it. Questions without an answer,
     * system and tool messages and search documents are left out; the texts are the person's own copy, not Scoutro's record.
     */
    private static void imported(final JSONArray messages, final List<ChatSessions.Turn> turns,
            final Map<Integer, ChatSessions.Attachment> attachments) throws ApiException {
        if (messages == null) throw ApiException.invalid("messages", "'messages' must be a list.");
        final long now = System.currentTimeMillis();
        JSONObject user = null;
        for (int i = 0; i < messages.length(); i++) {
            final JSONObject m = messages.optJSONObject(i);
            if (m == null) throw ApiException.invalid("messages", "A message must be an object.");
            if ("user".equals(m.optString("role"))) {
                user = m;
            } else if ("assistant".equals(m.optString("role")) && user != null) {
                final String answer = LLM.answerText(m.opt("content") instanceof String ? m.optString("content") : "").trim();
                if (answer.isEmpty()) continue;
                if (answer.length() > MAX_IMPORTED_ANSWER) throw ApiException.invalid("messages", "An answer is too long.");
                final int number = turns.size() + 1;
                final ChatSessions.Attachment attachment = attachment(user.opt("attachment"));
                if (attachment != null) attachments.put(number, attachment);
                turns.add(new ChatSessions.Turn(number, question(user.opt("content"), "messages", MAX_QUESTION), "auto", answer,
                        sources(m.optJSONArray("sources")), m.optJSONObject("citations"), null, attachment == null ? null : attachment.name, now, now));
                user = null;
            }
        }
        if (turns.isEmpty()) throw ApiException.invalid("messages", "The conversation has no answered question.");
    }

    /** Only the fields of a source the page shows, and only web addresses. */
    private static JSONArray sources(final JSONArray given) {
        final JSONArray out = new JSONArray();
        for (int i = 0; given != null && i < given.length() && i < 100; i++) {
            final JSONObject s = given.optJSONObject(i);
            if (s == null || !s.optString("url").matches("(?i)https?://.{1,2000}")) continue;
            final JSONObject source = Json.obj("id", s.optInt("id"), "url", s.optString("url"), "title", clean(s.optString("title"), 300),
                    "host", clean(s.optString("host"), 255));
            if ("graph".equals(s.optString("kind"))) Json.put(source, "kind", "graph");
            out.put(source);
        }
        return out;
    }

    private static String clean(final String text, final int max) {
        final String line = text.replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").trim();
        return line.length() > max ? line.substring(0, max) : line;
    }

    private static int number(final Map<String, String> query, final String name, final int preset, final int min, final int max) throws ApiException {
        final String raw = query.get(name);
        if (raw == null || raw.trim().isEmpty()) return preset;
        try {
            final int n = Integer.parseInt(raw.trim());
            if (n >= min && n <= max) return n;
        } catch (final NumberFormatException e) {
            // refused below
        }
        throw ApiException.invalid(name, "'" + name + "' must be a number from " + min + " to " + max + ".");
    }

    // ------------------------------------------------------------------
    // refusals
    // ------------------------------------------------------------------

    private static ApiException unavailable() {
        return new ApiException(503, "chat_store_unavailable", "The chat sessions cannot be read or written at the moment.");
    }

    /** @param e null: not found */
    private ApiException refused(final ChatSessions.Refused e) {
        switch (e == null ? "not_found" : e.reason) {
            case "too_many_sessions":
                return new ApiException(409, "too_many_sessions", "At most " + this.sessions.limits.sessions(this.member.owner)
                        + " chat sessions are kept; delete some first.");
            case "session_full":
                return new ApiException(409, "session_full", "A session has at most " + ChatSessions.MAX_TURNS + " questions; start a new one.");
            case "answer_running":
                return new ApiException(409, "answer_running", "The previous question of this session is still being answered.");
            case "too_many_answers":
                return new ApiException(429, "too_many_answers", "At most " + ChatSessions.MAX_RUNNING + " questions are answered at the same time.");
            case "daily_limit":
                return new ApiException(429, "daily_limit", "The agent's chat questions of the last 24 hours are used up.");
            default:
                return new ApiException(404, "session_not_found", "There is no such chat session.");
        }
    }
}
