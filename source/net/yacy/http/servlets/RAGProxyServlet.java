/**
 *  RAGProxyServlet
 *  Copyright 2024 by Michael Peter Christen
 *  First released 17.05.2024 at https://yacy.net
 *
 *  This library is free software; you can redistribute it and/or
 *  modify it under the terms of the GNU Lesser General Public
 *  License as published by the Free Software Foundation; either
 *  version 2.1 of the License, or (at your option) any later version.
 *
 *  This library is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *  Lesser General Public License for more details.
 *
 *  You should have received a copy of the GNU Lesser General Public License
 *  along with this program in the file lgpl21.txt
 *  If not, see <http://www.gnu.org/licenses/>.
 */

package net.yacy.http.servlets;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

import javax.servlet.ServletException;
import javax.servlet.ServletOutputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.solr.servlet.cache.Method;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import net.yacy.ai.LLM;
import net.yacy.ai.PromptGuard;
import net.yacy.ai.RAGAugmentor;
import net.yacy.ai.ToolCallProtocol;
import net.yacy.ai.rag.ChatCollections;
import net.yacy.ai.rag.GraphFacts;
import net.yacy.ai.rag.JobSearch;
import net.yacy.ai.rag.RagFollowUp;
import net.yacy.ai.rag.ServiceSearch;
import net.yacy.ai.rag.RagCitations;
import net.yacy.ai.rag.RagContext;
import net.yacy.ai.rag.RagConversation;
import net.yacy.ai.rag.RagQuery;
import net.yacy.ai.rag.RagRetriever;
import net.yacy.ai.rag.RagSettings;
import net.yacy.ai.rag.ToolContext;
import net.yacy.ai.ToolProvider;
import net.yacy.cora.util.ConcurrentLog;
import net.yacy.cora.util.LogRedaction;
import net.yacy.http.ClientAddress;
import net.yacy.search.Switchboard;

/**
 * This class implements a Retrieval Augmented Generation ("RAG") proxy which
 * uses a YaCy search index to enrich a chat with search results.
 *
 * The endpoint has two operation modes (see LLMAdminProxyServlet for the concept):
 * without a "hoststub" request parameter it is the public, AIShield-regulated RAG chat
 * proxy implemented in this class, where the target LLM comes from the server-side
 * configuration. With a "hoststub" parameter the request is handed over to the
 * admin-only passthrough proxy which mirrors the given endpoint 1:1.
 *
 * AI Shield (see LLMAccess): a direct local connection passes; a remote client passes as
 * guest only with ai.shield.allow-nonlocalhost=true, otherwise only as authenticated YaCy
 * administrator from the same site. The client address comes from ClientAddress (forwarded
 * headers only from server.reverseProxy.trusted, a proxied request is never local).
 *
 * Prompt (see PromptGuard): the server puts its base system prompt first; client system
 * messages are only lower-priority preferences. Search results and attached texts are
 * untrusted data in a block with a random delimiter.
 *
 * You can test this using a curl command:
 curl -X POST "http://localhost:8090/v1/chat/completions"\
     -s -H "Content-Type: application/json"\
     -d '{
    "model": "llama3.2:1b", "temperature": 0.1, "max_tokens": 1024,
    "messages": [
      {"role": "system", "content": "You are a helpful assistant."},
      {"role": "user", "content": "Hello, how are you?"}
    ],
    "stream": false
 }'
 */
public class RAGProxyServlet extends HttpServlet {

    private static final long serialVersionUID = 3411544789759643137L;
    private static final int DIRECT_SEARCH_WORD_LIMIT = 40;

    public static final String LLM_SYSTEM_PROMPT_DEFAULT = "You are a smart and helpful chatbot. If possible, use friendly emojies.";
    static final String LLM_USER_PREFIX_DEFAULT = "\n\nSearch results (numbered sources, cite them as [n]):\n\n";
    private static final String LLM_QUERY_GENERATOR_PREFIX_DEFAULT = "Make a list of search words with low document frequency for the following prompt; use a JSON Array: ";

    // Volatile, in-memory access log for rate limiting. This is intentionally not persisted
    // to respect user privacy; entries older than 24h are purged on each access.
    public static final Deque<AbstractMap.SimpleEntry<Long, String>> ACCESS_LOG = new ConcurrentLinkedDeque<>();
    public static final long ONE_MINUTE_MS = 60_000L;
    public static final long ONE_HOUR_MS = 60 * ONE_MINUTE_MS;
    public static final long ONE_DAY_MS = 24 * ONE_HOUR_MS;

    @Override
    public void service(ServletRequest request, ServletResponse response) throws IOException, ServletException {
        final String runId = UUID.randomUUID().toString();
        final long requestStart = System.currentTimeMillis();
        response.setContentType("application/json;charset=utf-8");

        HttpServletResponse hresponse = (HttpServletResponse) response;
        HttpServletRequest hrequest = (HttpServletRequest) request;

        // admin passthrough mode: a hoststub parameter selects a configured LLM endpoint
        // which is mirrored 1:1 (admin-only, no RAG augmentation, no AIShield rules)
        if (LLMAdminProxyServlet.tryHandle(hrequest, hresponse)) return;

        // Add CORS headers
        hresponse.setHeader("Access-Control-Allow-Origin", "*");
        hresponse.setHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS, DELETE");
        hresponse.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization");

        final Switchboard sb = Switchboard.getSwitchboard();
        if ("OPTIONS".equals(hrequest.getMethod())) {
            // CORS preflight: no data, no AI Shield decision needed
            hresponse.setStatus(HttpServletResponse.SC_OK);
            return;
        }
        final ClientAddress client = LLMAccess.client(hrequest);
        final String clientIP = client.effective();
        // Scoutro: a signed-in account without the administrator role chats only within its collections
        // (docs/SCOUTRO_USERS_ACCESS.md); its session, not its address, decides
        final net.yacy.scoutro.access.Scope member = ChatCollections.member(hrequest);
        if (member != null && member.isEmpty()) {
            LLMAccess.error(hresponse, HttpServletResponse.SC_FORBIDDEN, LLMAccess.COLLECTION_NOT_ALLOWED,
                    "Your account has no collection for the chat; ask an administrator.");
            return;
        }
        final LLMAccess.Shield shield = member != null ? LLMAccess.Shield.ACCOUNT
                : LLMAccess.shield(sb.getConfigBool("ai.shield.allow-nonlocalhost", false), client,
                LLMAccess.crossSite(hrequest, client), LLMAccess.bearerToken(hrequest),
                () -> LLMAccess.admin(hrequest, hresponse, true));
        ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=start method=" + hrequest.getMethod() + " localhost=" + client.isLocal() + " " + client + " shield=" + shield);
        if (!shield.allowed()) {
            ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=reject reason=" + shield.name().toLowerCase(java.util.Locale.ROOT) + " durationMs=" + elapsed(requestStart));
            if (shield == LLMAccess.Shield.ADMIN_REQUIRED) {
                LLMAccess.error(hresponse, HttpServletResponse.SC_UNAUTHORIZED, LLMAccess.ADMIN_REQUIRED,
                        "YaCy administrator login required: the AI Shield admits remote clients only as administrator (guest access is off).");
            } else if (shield == LLMAccess.Shield.BLOCKED_CROSS_SITE) {
                LLMAccess.error(hresponse, HttpServletResponse.SC_FORBIDDEN, LLMAccess.AI_SHIELD_BLOCKED,
                        "Blocked by the AI Shield: requests from another site are not accepted.");
            } else {
                LLMAccess.error(hresponse, HttpServletResponse.SC_FORBIDDEN, LLMAccess.AI_SHIELD_BLOCKED,
                        "Blocked by the AI Shield: remote clients are admitted only as YaCy administrator, not with an agent token.");
            }
            return;
        }
        if (isRateLimited(sb, clientIP, shield.privileged)) {
            ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=reject reason=rate-limited localhost=" + client.isLocal() + " shield=" + shield + " durationMs=" + elapsed(requestStart));
            LLMAccess.error(hresponse, 429, LLMAccess.AI_SHIELD_RATE_LIMITED, "Blocked by the AI Shield: rate limit reached, please wait and try again.");
            return;
        }
        recordAccess(clientIP);

        final Method reqMethod = Method.getMethod(hrequest.getMethod());
        if (reqMethod == Method.OTHER) {
            // required to handle CORS
            hresponse.setStatus(HttpServletResponse.SC_OK);
            ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=options durationMs=" + elapsed(requestStart));
            return;
        }

        // We expect a POST request
        if (reqMethod != Method.POST) {
            ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=reject reason=method-not-allowed method=" + hrequest.getMethod() + " durationMs=" + elapsed(requestStart));
            LLMAccess.error(hresponse, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "method_not_allowed", "Use POST.");
            return;
        }

        // get the output stream early to be able to generate messages to the user
        // before the actual retrieval starts
        ServletOutputStream out = response.getOutputStream();

        // read the body of the request and parse it as JSON
        BufferedReader reader = request.getReader();
        StringBuilder bodyBuilder = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            bodyBuilder.append(line);
        }
        String body = bodyBuilder.toString();
        ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=body-read bodyChars=" + body.length());
        JSONObject bodyObject;
        try {
            // get system message and user prompt
            bodyObject = new JSONObject(body);
            if (net.yacy.scoutro.api.SystemQuestionChat.handle(hrequest, hresponse, bodyObject)) {
                ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=system-question phase=end status=" + hresponse.getStatus());
                return;
            }
        } catch (JSONException e) {
            ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=failure errorClass=" + e.getClass().getName() + " reason=" + LogRedaction.redactMessage(e) + " durationMs=" + elapsed(requestStart));
            LLMAccess.error(hresponse, HttpServletResponse.SC_BAD_REQUEST, "invalid_request", "The request body is not a valid chat completion request.");
            return;
        }
        try {
            answer(new Admission(shield, member, shield.privileged || ChatCollections.privileged(client, hrequest)), bodyObject,
                    new HttpReply(hresponse, out), runId, requestStart);
        } catch (JSONException e) {
            if (!hresponse.isCommitted()) {
                LLMAccess.error(hresponse, HttpServletResponse.SC_BAD_REQUEST, "invalid_request", "The request body is not a valid chat completion request.");
                return;
            }
            throw new IOException(e.getMessage());
        }
    }

    /**
     * What an already admitted chat request may use. It is decided before {@link #answer} from the identity of the
     * request, never from its body: the AI Shield for /v1/chat/completions, the account or the agent's grant for the
     * chat sessions (net.yacy.scoutro.chat).
     */
    public static final class Admission {
        public final LLMAccess.Shield shield;
        /** the collections of a member without the administrator role; null: administrators, local access, guests */
        public final net.yacy.scoutro.access.Scope member;
        /** every collection and the tools that read the whole index */
        public final boolean allCollections;
        /** knowledge graph facts and tools (a guest's facts have their own setting) */
        public final boolean graph;

        public Admission(final LLMAccess.Shield shield, final net.yacy.scoutro.access.Scope member, final boolean privileged) {
            this(shield, member, privileged, shield == LLMAccess.Shield.LOCAL || shield == LLMAccess.Shield.ADMIN || shield == LLMAccess.Shield.ACCOUNT);
        }

        public Admission(final LLMAccess.Shield shield, final net.yacy.scoutro.access.Scope member, final boolean privileged, final boolean graph) {
            this.shield = shield;
            this.member = member;
            this.allCollections = member != null ? member.isAll() : privileged;
            this.graph = graph;
        }

        /** Local, administrator and member access: tools with the scope of the request. */
        boolean scopedTools() {
            return this.shield == LLMAccess.Shield.LOCAL || this.shield == LLMAccess.Shield.ADMIN || this.shield == LLMAccess.Shield.ACCOUNT;
        }
    }

    /** Where an answer goes: the event stream, a refusal before it, and the finished answer with its sources. */
    public interface Reply {
        ServletOutputStream out() throws IOException;

        /** A refusal or an upstream failure; nothing was sent before it. */
        void fail(int status, String code, String message) throws IOException;

        /** The stream is complete. */
        void done() throws IOException;

        /**
         * The complete answer, before the end of the stream.
         *
         * @param sources    the numbered sources (scoutro-sources)
         * @param citations  the citation check (scoutro-citations)
         * @param searchText the numbered search results the model saw, or null when this question did not search
         * @return the value of {@code scoutro-session} in the last metadata, or null for none
         */
        default JSONObject answered(final String answer, final JSONArray sources, final JSONObject citations, final String searchText) {
            return null;
        }
    }

    /** The reply of /v1/chat/completions. */
    private static final class HttpReply implements Reply {
        private final HttpServletResponse response;
        private final ServletOutputStream out;

        HttpReply(final HttpServletResponse response, final ServletOutputStream out) {
            this.response = response;
            this.out = out;
        }

        @Override
        public ServletOutputStream out() {
            return this.out;
        }

        @Override
        public void fail(final int status, final String code, final String message) throws IOException {
            LLMAccess.error(this.response, status, code, message);
        }

        @Override
        public void done() throws IOException {
            this.response.setStatus(HttpServletResponse.SC_OK);
            this.out.close(); // close this here to end transmission
        }
    }

    /**
     * Answers the last user message of a chat completion request: scope, search, knowledge graph, model and tools, citation
     * check. The one answer flow of /v1/chat/completions and of the chat sessions; the caller has admitted the request.
     *
     * @throws JSONException the body is not a chat completion request
     */
    public static void answer(final Admission admission, final JSONObject bodyObject, final Reply reply, final String runId,
            final long requestStart) throws IOException, JSONException {
        final Switchboard sb = Switchboard.getSwitchboard();
        final LLMAccess.Shield shield = admission.shield;
        final net.yacy.scoutro.access.Scope member = admission.member;
        try {
            // get chat functions
            String model = bodyObject.optString("model", LLM.LLMUsage.chat.name());
            //Double temperature = bodyObject.optDouble("temperature", 0.0);
            //int max_tokens = bodyObject.optInt("max_tokens", 1024);
            //boolean stream = bodyObject.optBoolean("stream", false);

            // resolve true model name from configuration
            LLM.LLMUsage usage = LLM.LLMUsage.chat;
            try {usage = LLM.LLMUsage.valueOf(model);} catch (IllegalArgumentException e) {}
            if (usage == LLM.LLMUsage.knowledge) usage = LLM.LLMUsage.chat; // the extraction model is never a chat model
            LLM.LLMModel llm4Chat = LLM.llmFromUsage(usage, runId, "rag-chat");
            LLM.LLMModel llm4tldr = LLM.llmFromUsage(LLM.LLMUsage.tldr, runId, "rag-query-generator");
            if (llm4Chat == null) {
                ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=reject reason=no-chat-model usage=" + usage + " durationMs=" + elapsed(requestStart));
                reply.fail(HttpServletResponse.SC_SERVICE_UNAVAILABLE, LLMAccess.NO_CHAT_MODEL,
                        "No chat model is configured: assign a model to the chat role in LLM Selection.");
                return;
            }
            bodyObject.put("model", llm4Chat.model); // replace the model with the decoded model name

            // RAG scope: an explicit collection of the request (validated), never mixed with other collections
            final Object requestedCollection = bodyObject.opt("collection");
            String collection = null;
            if (requestedCollection != null && requestedCollection != JSONObject.NULL && !String.valueOf(requestedCollection).trim().isEmpty()) {
                collection = String.valueOf(requestedCollection).trim();
                if (!RagSettings.COLLECTION.matcher(collection).matches()) {
                    reply.fail(HttpServletResponse.SC_BAD_REQUEST, "invalid_request",
                            "collection must be a collection name (letters, digits, '-' and '_', at most 64 characters).");
                    return;
                }
            }
            bodyObject.remove("collection");
            // the scope a client may choose (package 6.1): local and administrator access every collection, an AI Shield
            // guest only the released ones; the chat page lists exactly these, a name outside them is refused and never echoed
            final String releasedCollections = sb.getConfig(ChatCollections.GUEST_SETTING, "");
            final boolean allCollections = admission.allCollections;
            if (member != null && !member.isAll() && collection == null) {
                // an account never chats with the whole index unless it has all collections: its only one, or a choice
                if (member.collections().size() == 1) {
                    collection = member.collections().get(0);
                } else {
                    reply.fail(HttpServletResponse.SC_BAD_REQUEST, "collection_required",
                            "Choose one of your collections for this chat.");
                    return;
                }
            }
            // tools that search the whole index (every collection, the peer-to-peer network) only with all collections
            llm4Chat.indexTools = allCollections;
            if (member != null ? collection != null && !member.allows(collection)
                    : !ChatCollections.permits(allCollections, collection, releasedCollections)) {
                ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=reject reason=collection-not-allowed shield=" + shield + " durationMs=" + elapsed(requestStart));
                reply.fail(HttpServletResponse.SC_FORBIDDEN, LLMAccess.COLLECTION_NOT_ALLOWED,
                        "This collection is not available for this chat; choose one of the listed collections or the whole index.");
                return;
            }

            // server base system prompt first; client system messages become lower-priority preferences
            final PromptGuard guard = new PromptGuard();
            JSONArray messages = guard.withSystemPrompt(bodyObject.optJSONArray("messages"),
                    sb.getConfig("ai.system-prompt", LLM_SYSTEM_PROMPT_DEFAULT));
            bodyObject.put("messages", messages);
            // tools of this request: their scope is the session's (the collection resolved above, or the whole local index
            // for local and administrator access); nothing of the request body or of a tool call can widen it. Local,
            // administrator and account access only, as for the graph facts; an AI Shield guest keeps the tools it had.
            final ToolContext toolContext = admission.scopedTools()
                    ? new ToolContext(collection, admission.graph,
                            (concepts, q, c, n) -> RAGAugmentor.searchCandidates(concepts, q, c, n, false, runId), ToolContext.runtimeGraph(),
                            toolResultChars(llm4Chat.llm.num_ctx), runId)
                            .withIndex(new net.yacy.ai.rag.SolrIndex(() -> sb.index.fulltext().getDefaultConnector()))
                    : null;
            llm4Chat.toolContext = toolContext;
            final List<String> scopedTools = llm4Chat.tooling ? ToolProvider.scopedTools(llm4Chat.indexTools, toolContext) : new ArrayList<>();
            if (!scopedTools.isEmpty()) guard.addServerRules(messages, PromptGuard.toolGuidance(scopedTools, toolContext.scopeLabel()));
            final String userPrefix = userPrefix(sb.getConfig("ai.llm-user-prefix", LLM_USER_PREFIX_DEFAULT));
            final RagSettings ragSettings = RagSettings.current();

            UserObject userObject = null;
            String user = "";
            String ragMode = "no";
            int lastUserIndex = -1;
            for (int i = messages.length() - 1; i >= 0; i--) {
                JSONObject message = messages.getJSONObject(i);
                if ("user".equals(message.optString("role", ""))) {
                    lastUserIndex = i;
                    break;
                }
            }
            if (lastUserIndex >= 0) {
                userObject = new UserObject(messages.getJSONObject(lastUserIndex));
                user = userObject.getContentText(); // this is the latest user prompt
                ragMode = userObject.getSearchMode();
            }
            // the search goal: a follow-up such as "Such noch mal" searches with the topic of the conversation (section 12);
            // one that names no search mode searches the local index when it carries an earlier topic (an explicit "no" stays)
            final RagFollowUp.Goal goal = RagFollowUp.goal(messages, lastUserIndex, user);
            final boolean searchAgain = userObject != null && !userObject.hasSearchMode() && goal.followUp && goal.topical;
            if (searchAgain) ragMode = "local";
            final boolean fresh = userObject != null && !"no".equals(ragMode);

            // answer parameters from the model configuration (LLM Selection) and the RAG settings
            int maxTokens = llm4Chat.llm.max_tokens;
            final int requestedMaxTokens = bodyObject.optInt("max_tokens", 0);
            if (requestedMaxTokens > 0 && requestedMaxTokens < maxTokens) maxTokens = requestedMaxTokens;
            bodyObject.put("max_tokens", maxTokens);
            applyTemperature(bodyObject, llm4Chat.llm.type, ragSettings.temperature);
            if (llm4Chat.llm.type == LLM.LLMType.OLLAMA || llm4Chat.llm.type == LLM.LLMType.LMSTUDIO) {
                bodyObject.put("num_ctx", llm4Chat.llm.num_ctx); // best-effort hint, as LLM.chat sends it
            }

            // budget: num_ctx minus answer, system prompt and question; the rest for history and sources
            final int fixedChars = RagConversation.chars(messages.optJSONObject(0)) + (user == null ? 0 : user.length())
                    + userPrefix.length() + 160;
            final RagContext.Budget budget = RagContext.plan(llm4Chat.llm.num_ctx, maxTokens, fixedChars, ragSettings.searchDocumentMaxLength);

            // earlier search documents: dropped when this turn searches again, else only the latest is kept
            final RagConversation.Pruned pruned = RagConversation.pruneSearchAttachments(messages, fresh);
            List<RagContext.Source> sources = new ArrayList<>();
            if (!fresh && pruned.keptSearchText != null) {
                final String limited = RagContext.limitEntries(pruned.keptSearchText, budget.sourceChars(0));
                RagConversation.replaceSearchDocument(messages, limited);
                sources = RagContext.parse(limited);
            }

            // attached texts (files, the kept search document) are untrusted data
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.getJSONObject(i);
                if (message.optString("role", "").equals("user")) {
                    UserObject attachments = new UserObject(message);
                    attachments.attachAttachment(userPrefix, guard);
                }
            }
            final int trimmed = RagConversation.trimHistory(messages, fresh ? budget.historyAllowance : budget.freeChars);
            if (!fresh && !pruned.keptAfterTrim(trimmed)) sources = new ArrayList<>(); // its message did not fit
            final String question = user == null ? "" : user;
            int currentExtraChars = 0;
            for (int i = messages.length() - 1; i >= 0; i--) {
                if ("user".equals(messages.getJSONObject(i).optString("role", ""))) {
                    userObject = new UserObject(messages.getJSONObject(i));
                    user = userObject.getContentText(); // with the data of files attached to this message
                    currentExtraChars = Math.max(0, user.length() - question.length());
                    break;
                }
            }
            ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=messages messages=" + messages.length() + " ragMode=" + ragMode
                    + " searchMode=" + (userObject == null ? "none" : userObject.hasSearchMode() ? "sent" : searchAgain ? "followUp" : "absent")
                    + " userChars=" + (user == null ? 0 : user.length()) + " collection=" + (collection != null) + " numCtx=" + llm4Chat.llm.num_ctx
                    + " maxTokens=" + maxTokens + " freeChars=" + budget.freeChars + " prunedSearchDocs=" + pruned.removed + " staleAnswers=" + pruned.staleAnswers + " trimmedMessages=" + trimmed);

            // RAG: one retrieval for the LLM context and for the sources shown to the user
            JSONObject initialMetadata = null;
            String searchText = null; // what the model saw of this question's search
            String directAnswer = null;
            if (fresh) {
                final long searchStart = System.currentTimeMillis();
                final String searchQuestion = goal.text;
                RagQuery query = RagQuery.prepare(searchQuestion);
                // a collection: modifier of the question counts only within the client's collections, else the whole index
                final String scope = collection != null ? collection
                        : ChatCollections.permits(allCollections, query.questionCollection, releasedCollections) ? query.questionCollection : null;
                // Scoutro: the peer-to-peer network search stays with administrators and the AI Shield's own rules
                final boolean global = "global".equals(ragMode) && scope == null && member == null;
                final RagRetriever retriever = new RagRetriever((concepts, q, c, n, g) -> RAGAugmentor.searchCandidates(concepts, q, c, n, g, runId));
                RagRetriever.Result result = retriever.retrieve(query, scope, global, ragSettings.maxSources);
                if (result.selected.isEmpty() && countWords(searchQuestion) > DIRECT_SEARCH_WORD_LIMIT && llm4tldr != null) {
                    // long question without result: let the tldr model suggest search words once
                    final String words = RAGAugmentor.searchWordsForPrompt(llm4tldr.llm, llm4tldr.model, searchQuestion,
                            sb.getConfig("ai.llm-query-generator-prefix", LLM_QUERY_GENERATOR_PREFIX_DEFAULT), runId);
                    if (words != null && !words.isEmpty()) {
                        query = RagQuery.prepare(words);
                        result = retriever.retrieve(query, scope, global, ragSettings.maxSources);
                    }
                }
                final int sourceChars = Math.max(0, budget.sourceChars(RagConversation.historyChars(messages)) - currentExtraChars);
                // Scoutro knowledge graph: facts of the entities the question names or the found pages hold, as further
                // numbered sources after the search results; local and administrator access only (guests by setting)
                // job postings: a question about jobs whose automatic search matched weakly searches the knowledge graph's postings
                // (type=job) before the answer, whatever the model does; release of kg_search and scope of the request (section 12)
                JobSearch.Built jobs = null;
                JobSearch.Result jobResult = null;
                // what the question asks for: a number, a list, a recommendation (or something of one posting or provider)
                final net.yacy.ai.rag.QuestionKind kind = net.yacy.ai.rag.QuestionKind.of(searchQuestion);
                // a plain count question is answered by the server itself: the number is the search's, no model writes it,
                // and the entries shown need no room in a model's context
                final boolean plainCount = kind == net.yacy.ai.rag.QuestionKind.COUNT && !goal.followUp && currentExtraChars == 0
                        && net.yacy.ai.rag.QuestionKind.plainCount(question) && sb.getConfigBool(COUNT_DIRECT_SETTING, true);
                // a question for the postings, all of them or their number searches the whole stock, also after strong first hits
                final boolean allJobs = JobSearch.intent(searchQuestion) && (JobSearch.wantsAll(searchQuestion)
                        || kind == net.yacy.ai.rag.QuestionKind.COUNT || kind == net.yacy.ai.rag.QuestionKind.LIST);
                if (JobSearch.intent(searchQuestion) && (allJobs || JobSearch.weak(result)) && JobSearch.released(llm4Chat.indexTools, toolContext)) {
                    jobResult = JobSearch.run(toolContext, JobSearch.plan(searchQuestion));
                    // a third of the source room, but room for at least one posting
                    jobs = JobSearch.format(jobResult, 1, plainCount ? JobSearch.ALL_SHOWN : Math.min(sourceChars, Math.max(1200, sourceChars / 3)),
                            toolContext.scopeLabel(), goal.followUp);
                    // "none found" only when the search found none, never when only the room was missing
                    if (!jobs.sources.isEmpty() || jobResult.jobs.isEmpty()) {
                        guard.addServerRules(messages, PromptGuard.jobSearchNote(jobResult.found, jobs.sources.size(), jobResult.gaps,
                                jobResult.searched, jobResult.plan.criteria(), toolContext.scopeLabel(), jobResult.plan.employer(),
                                jobResult.mentions, jobResult.pageOnly));
                    }
                    ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-jobsearch phase=end stage=" + result.stage + " followUp=" + goal.followUp
                            + " searched=" + jobResult.searched.size() + " found=" + jobResult.found + " lowerBound=" + jobResult.lowerBound() + " scanned="
                            + jobResult.scanned + " records=" + jobResult.records + " shown=" + jobs.sources.size() + " partial="
                            + jobs.meta.optInt("partial") + " all=" + allJobs + " kind=" + kind + " employer=" + (jobResult.plan.employer() != null)
                            + " mentions=" + jobResult.mentions + " pageOnly=" + jobResult.pageOnly + " gaps=" + jobResult.gaps.size()
                            + " timedOut=" + jobResult.timedOut + " error=" + jobResult.error + " ms=" + jobResult.millis
                            + " phases=" + phases(jobResult.phases));
                }
                final int jobCount = jobs == null ? 0 : jobs.sources.size();
                final int jobChars = jobs == null || jobs.text.isEmpty() ? 0 : jobs.text.length() + 2;
                // providers of a service: a question for one whose automatic search matched weakly or found no page naming the
                // service searches the local index again for the service and the place it asks for (section 13); jobs stay type=job
                ServiceSearch.Result services = null;
                ServiceSearch.Built serviceBuilt = null;
                List<RagRetriever.Scored> selected = result.selected;
                final ServiceSearch.Plan servicePlan = jobs == null && !JobSearch.intent(searchQuestion) ? ServiceSearch.plan(searchQuestion) : null;
                // a question for the providers, all of them, their number or a recommendation searches them all, also after strong first hits
                final boolean allProviders = servicePlan != null && (JobSearch.wantsAll(searchQuestion) || kind != net.yacy.ai.rag.QuestionKind.OTHER);
                if (servicePlan != null && (allProviders || ServiceSearch.weak(result, servicePlan)) && ServiceSearch.released(llm4Chat.indexTools, toolContext)) {
                    services = ServiceSearch.run(toolContext, servicePlan, result.selected);
                    serviceBuilt = ServiceSearch.format(services, jobCount + 1, plainCount ? DIRECT_CHARS : Math.max(1200, (sourceChars - jobChars) / 2),
                            toolContext.scopeLabel(), goal.followUp);
                    final java.util.Set<String> found = new java.util.HashSet<>();
                    for (final RagContext.Source s : serviceBuilt.sources) found.add(s.url);
                    // the providers' pages first; the automatic hits after them, without the same page twice
                    selected = new ArrayList<>();
                    for (final RagRetriever.Scored s : result.selected) if (!found.contains(s.candidate.url)) selected.add(s);
                    final List<Integer> named = new ArrayList<>();
                    final JSONArray namedJson = serviceBuilt.meta.optJSONArray("placeNamedBy");
                    for (int i = 0; namedJson != null && i < namedJson.length(); i++) named.add(namedJson.optInt(i));
                    guard.addServerRules(messages, PromptGuard.serviceSearchNote(services.found, serviceBuilt.sources.size(), services.gaps,
                            services.searched, servicePlan.place, named, toolContext.scopeLabel(), services.undecided(), services.placeGaps));
                    ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-servicesearch phase=end stage=" + result.stage + " followUp="
                            + goal.followUp + " all=" + allProviders + " searched=" + services.searched.size() + " found=" + services.found
                            + " lowerBound=" + services.lowerBound() + " shown=" + serviceBuilt.sources.size() + " placeNamed=" + named.size()
                            + " kind=" + kind + " servicePages=" + services.servicePages + " gaps=" + services.gaps.size() + " placeOpen="
                            + services.undecided() + " placeGaps=" + services.placeGaps.size() + " timedOut="
                            + services.timedOut + " ms=" + services.millis + " phases=" + phases(services.phases));
                }
                final int serviceCount = serviceBuilt == null ? 0 : serviceBuilt.sources.size();
                final int serviceChars = serviceBuilt == null || serviceBuilt.text.isEmpty() ? 0 : serviceBuilt.text.length() + 2;
                final boolean directCount = plainCount
                        && ((jobResult != null && jobResult.error == null && jobs != null) || (services != null && serviceBuilt != null));
                // a count, a list or a recommendation the search answered: the hits shown with their short entries are the
                // context, the pages of the automatic search and their graph facts stay out of it
                final boolean focused = directCount || (kind != net.yacy.ai.rag.QuestionKind.OTHER && jobCount + serviceCount > 0);
                if (focused) selected = new ArrayList<>();
                if (focused && !directCount) guard.addServerRules(messages, PromptGuard.kindNote(kind, serviceCount > 0));
                // graph facts of the pages found again too (the provider's offers), then of the automatic hits
                final List<RagRetriever.Scored> graphPages = new ArrayList<>();
                graphPages.addAll(selected);
                final GraphFacts.Selected graphSelection = focused ? GraphFacts.skipped("focused", scope) : GraphFacts.collect(GraphFacts.runtime(),
                        admission.graph,
                        shield == LLMAccess.Shield.GUEST,
                        scope, global, graphPages, query, Math.max(0, sourceChars - jobChars - serviceChars));
                final RagContext.Built built = RagContext.build(selected, query,
                        Math.max(0, sourceChars - jobChars - serviceChars - graphSelection.reservedChars()), ragSettings.documentMaxLength,
                        ragSettings.maxSources, scope, jobCount + serviceCount + 1);
                final GraphFacts.Built graph = GraphFacts.format(graphSelection, jobCount + serviceCount + built.sources.size() + 1);
                // the postings or the pages found again first: the automatic search matched only weakly
                sources = new ArrayList<>();
                if (jobs != null) sources.addAll(jobs.sources);
                if (serviceBuilt != null) sources.addAll(serviceBuilt.sources);
                sources.addAll(built.sources);
                sources.addAll(graph.sources);
                final StringBuilder context = new StringBuilder();
                for (final String part : new String[] {jobs == null ? "" : jobs.text, serviceBuilt == null ? "" : serviceBuilt.text, built.text,
                        graph.text}) {
                    if (part.isEmpty()) continue;
                    if (context.length() > 0) context.append("\n\n");
                    context.append(part);
                }
                final String contextText = context.toString();
                user += userPrefix;
                user += guard.data(contextText.isEmpty() ? "(no search results)" : contextText);
                userObject.setContentText(user);
                ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-retrieval phase=end ragMode=" + ragMode + " followUp=" + goal.followUp + " terms=" + query.terms.size()
                        + " stage=" + result.stage + " candidates=" + result.candidates + " foreignDropped=" + result.foreignDropped
                        + " sources=" + built.sources.size() + " graphFacts=" + graph.meta.optInt("facts") + " graphReason=" + graph.meta.opt("reason")
                        + " contextChars=" + contextText.length() + " searchMs=" + (System.currentTimeMillis() - searchStart));
                // weak automatic hits: the model is told, so it searches again with the tools instead of answering from them
                if (!scopedTools.isEmpty() && ("any".equals(result.stage) || "none".equals(result.stage)) && jobCount == 0 && serviceCount == 0) {
                    guard.addServerRules(messages, PromptGuard.weakRetrievalNote(result.stage));
                }
                initialMetadata = new JSONObject(true);
                initialMetadata.put("scoutro-sources", RagContext.sourcesJson(sources));
                initialMetadata.put("scoutro-graph", graph.meta);
                if (jobs != null) initialMetadata.put("scoutro-jobsearch", jobs.meta);
                if (serviceBuilt != null) initialMetadata.put("scoutro-servicesearch", serviceBuilt.meta);
                final JSONObject retrieval = new JSONObject(true);
                retrieval.put("query", query.searchString(false));
                retrieval.put("followUp", goal.followUp);
                retrieval.put("stage", result.stage);
                retrieval.put("collection", scope == null ? JSONObject.NULL : scope);
                retrieval.put("global", result.global);
                retrieval.put("candidates", result.candidates);
                retrieval.put("contextChars", contextText.length());
                retrieval.put("contextTokens", RagContext.tokens(contextText.length()));
                retrieval.put("numCtx", llm4Chat.llm.num_ctx);
                retrieval.put("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
                retrieval.put("focused", focused);
                initialMetadata.put("scoutro-retrieval", retrieval);
                if (directCount) {
                    directAnswer = jobResult != null ? net.yacy.ai.rag.QuestionKind.countOfJobs(question, jobResult, jobs.sources, toolContext)
                            : net.yacy.ai.rag.QuestionKind.countOfProviders(question, services, serviceBuilt.sources, toolContext);
                }
                if (!contextText.isEmpty()) {
                    searchText = contextText;
                    // the attachment the chat page keeps for follow-up questions: exactly what the model saw
                    initialMetadata.put("search-filename", "scoutro-sources-" + (scope == null ? "index" : scope) + ".md");
                    initialMetadata.put("search-text-base64", Base64.getEncoder().encodeToString(contextText.getBytes(StandardCharsets.UTF_8)));
                }
            } else if (!sources.isEmpty()) {
                initialMetadata = new JSONObject(true);
                initialMetadata.put("scoutro-sources", RagContext.sourcesJson(sources));
            }
            final List<RagContext.Source> answerSources = sources;
            final String answerSearchText = searchText;
            // pages of tool results are numbered after these sources and join them: one list for the reader and the check
            if (toolContext != null) toolContext.attach(answerSources);
            final ToolCallProtocol.AnswerHook citations = new ToolCallProtocol.AnswerHook(answer -> {
                try {
                    final JSONObject meta = new JSONObject(true);
                    final List<RagContext.Source> all = toolContext == null ? answerSources : toolContext.sources();
                    if (toolContext != null && toolContext.calls() > 0) {
                        // all sources once more, with the pages the tools added, before the check that refers to them
                        meta.put("scoutro-sources", RagContext.sourcesJson(all));
                        meta.put("scoutro-tools", toolContext.meta());
                        ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-tools phase=end calls=" + toolContext.calls()
                                + " toolSources=" + toolContext.added() + " toolMs=" + toolContext.spentMillis());
                    }
                    final JSONObject check = RagCitations.check(answer, all);
                    meta.put("scoutro-citations", check);
                    final JSONObject session = reply.answered(answer, RagContext.sourcesJson(all), check, answerSearchText);
                    if (session != null) meta.put("scoutro-session", session);
                    return meta;
                } catch (final JSONException e) {
                    return null;
                }
            });

            if (directAnswer != null) {
                // the server's own answer to a plain count question: the stream a model would have sent, without a model request
                ToolCallProtocol.answerDirectly(reply.out(), llm4Chat.model, directAnswer, initialMetadata, runId, citations);
                reply.done();
                ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=success status=200 answeredBy=server modelCalls=0"
                        + " answerChars=" + directAnswer.length() + " durationMs=" + elapsed(requestStart));
                return;
            }
            // ToolCallProtocol owns request preparation, initial stream handling and follow-up tool rounds.
            final int status;
            try {
                status = ToolCallProtocol.proxyToolLifecycle(reply.out(), llm4Chat, bodyObject, messages, initialMetadata, runId, citations);
            } catch (final ToolCallProtocol.UpstreamUnavailable e) {
                ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=llm-unreachable reason=" + LogRedaction.redactMessage(e) + " durationMs=" + elapsed(requestStart));
                reply.fail(HttpServletResponse.SC_BAD_GATEWAY, LLMAccess.LLM_UNREACHABLE,
                        "The LLM endpoint is not reachable from the Scoutro server: check the hoststub in LLM Selection.");
                return;
            }
            if (status != HttpServletResponse.SC_OK) {
                ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=llm-error status=" + status + " durationMs=" + elapsed(requestStart));
                if (status == HttpServletResponse.SC_UNAUTHORIZED || status == HttpServletResponse.SC_FORBIDDEN) {
                    reply.fail(HttpServletResponse.SC_BAD_GATEWAY, LLMAccess.LLM_AUTH_FAILED,
                            "The LLM endpoint rejected the credentials (HTTP " + status + "): check the API key in LLM Selection.");
                } else {
                    reply.fail(HttpServletResponse.SC_BAD_GATEWAY, LLMAccess.LLM_ERROR,
                            "The LLM endpoint answered with HTTP " + status + ".");
                }
                return;
            }
            reply.done();
            ConcurrentLog.info("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=success status=" + status + " durationMs=" + elapsed(requestStart));
        } catch (JSONException e) {
            ConcurrentLog.warn("RAGProxy", "runId=" + runId + " event=rag-request phase=end result=failure errorClass=" + e.getClass().getName() + " reason=" + LogRedaction.redactMessage(e) + " durationMs=" + elapsed(requestStart));
            throw e;
        }
    }

    /** the stored default of older versions asked the model not to discuss the documents; citations need the opposite */
    static final String LLM_USER_PREFIX_LEGACY = "\n\nAdditional Information:\n\nbelow you find a collection of texts that might be useful to generate a response. Do not discuss these documents, just use them to answer the question above.\n\n";

    /**
     * The configured RAG prefix between blank lines; empty or the legacy default (which asked the model
     * not to discuss the documents, the opposite of citing them) select the current default.
     */
    public static String userPrefix(final String configured) {
        String prefix = configured == null ? "" : configured.replace("\\n", "\n").trim();
        if (prefix.isEmpty() || prefix.equals(LLM_USER_PREFIX_LEGACY.trim())) prefix = LLM_USER_PREFIX_DEFAULT.trim();
        return "\n\n" + prefix + "\n\n";
    }

    /**
     * Characters all tool results of one answer may have together: a third of the context window, so the results of
     * several rounds stay beside the question, its sources and the answer.
     */
    static int toolResultChars(final int numCtx) {
        return Math.max(1500, Math.min(16000, numCtx * RagContext.CHARS_PER_TOKEN / 3));
    }

    /** room for the entries shown with the server's own answer: all of them, no model context limits it */
    static final int DIRECT_CHARS = 12000;

    /** Setting: the server answers a plain count question for postings or providers itself (default on). */
    public static final String COUNT_DIRECT_SETTING = "scoutro.chat.count.direct";

    /** The steps of a search and their milliseconds, for the log: scan:12,names:3,... */
    private static String phases(final java.util.Map<String, Long> phases) {
        final StringBuilder sb = new StringBuilder();
        for (final java.util.Map.Entry<String, Long> e : phases.entrySet()) sb.append(sb.length() == 0 ? "" : ",").append(e.getKey()).append(':').append(e.getValue());
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static long elapsed(final long start) {
        return System.currentTimeMillis() - start;
    }

    private static int countWords(final String text) {
        if (text == null) return 0;
        final String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        return trimmed.split("\\s+").length;
    }

    public final static class DataURL {
    	private String mimetype;
    	private byte[] data;
    	private int signature; // identifier/helper
    	public DataURL(String data_url) {
    		if (data_url == null || !data_url.startsWith("data:")) {
                throw new IllegalArgumentException("data url not valid: it must start with 'data:'");
            }
    		int commaIndex = data_url.indexOf(',');
            if (commaIndex == -1) {
                throw new IllegalArgumentException("data url not valid: it must contain a comma");
            }
            String header = data_url.substring(5, commaIndex); // "image/jpeg;base64"
            String base64Data = data_url.substring(commaIndex + 1); // "/9j/4AAQSkZJRgABAQEASAB..."
            String[] headerParts = header.split(";");
            this.mimetype = headerParts[0]; // i.e. "image/jpeg"
            this.data = Base64.getDecoder().decode(base64Data);
            this.signature = base64Data.hashCode();
    	}
    	public String getMimetype() {
    		return this.mimetype;
    	}
    	public byte[] getData() {
    		return this.data;
    	}
    	public int getSiganture() {
    	    return this.signature;
    	}
    }

    public final static class UserObject {
        private JSONObject userObject;

        public UserObject(JSONObject userObject) {
            this.userObject = userObject;
        }
        
        public void attachAttachment(String prefix, PromptGuard guard) {
            List<DataURL> data_urls = this.getContentAttachments(); // this list is a copy of the content data_urls
            
            // if the data_urls contains a text object, we remove that and inject it into the text prompt
            // as untrusted data (attached files and the search results of earlier rounds)
            for (DataURL data_url: data_urls) {
                if (!data_url.getMimetype().startsWith("text/")) continue;
                String user = this.getContentText(); // this is the latest prompt
                String attachment = new String(data_url.getData(), StandardCharsets.UTF_8);
                user += prefix;
                user += guard.data(attachment);
                this.setContentText(user);
                this.removeContentAttachment(data_url);
            }
            this.normalize();
        }
        
        /** Whether the message names its search mode (also "no"); without one a follow-up may search again. */
        public boolean hasSearchMode() {
            return this.userObject.has("search") && !this.userObject.isNull("search");
        }

        public String getSearchMode() {
            Object raw = this.userObject.opt("search");
            if (raw instanceof Boolean) {
                return ((Boolean) raw) ? "local" : "no";
            }
            final String search = this.userObject.optString("search", "").trim().toLowerCase();
            if (search.isEmpty() || "no".equals(search) || "false".equals(search)) {
                return "no";
            }
            if ("local".equals(search) || "global".equals(search)) {
                return search;
            }
            return "no";
        }
        
        public String getContentText() {
            Object content = this.userObject.opt("content");
            assert content != null;
            if (content instanceof JSONArray) {
                JSONArray array = (JSONArray) content;
                for (int i = 0; i < array.length(); i++) {
                    JSONObject j = array.optJSONObject(i);
                    String ctype = j.optString("type");
                    if (ctype != null && ctype.equals("text")) {
                        String text = j.optString("text", "");
                        return text;
                    }
                }
                return "";
            }
            assert content instanceof String;
            return (String) content;
        }
        
        public List<DataURL> getContentAttachments() {
        	ArrayList<DataURL> list = new ArrayList<>();
            Object content = this.userObject.opt("content");
            assert content != null;
            if (content instanceof JSONArray) {
                JSONArray array = (JSONArray) content;
                for (int i = 0; i < array.length(); i++) {
                    JSONObject j = array.optJSONObject(i);
                    String ctype = j.optString("type");
                    if (ctype != null && ctype.equals("image_url")) {
                        JSONObject image_url = j.optJSONObject("image_url");
                        if (image_url != null) {
                        	String data_url = image_url.optString("url", "");
                        	if (data_url.length() > 0) {
                        		DataURL dataurl = new DataURL(data_url);
                        		list.add(dataurl);
                        	}
                        }
                    }
                }
            }
            return list;
        }
        
        public void removeContentAttachment(final DataURL delete_data_url) {
            Object content = this.userObject.opt("content");
            assert content != null;
            if (content instanceof JSONArray) {
                JSONArray array = (JSONArray) content;
                arrayloop: for (int i = 0; i < array.length(); i++) {
                    JSONObject j = array.optJSONObject(i);
                    String ctype = j.optString("type");
                    if (ctype != null && ctype.equals("image_url")) {
                        JSONObject image_url = j.optJSONObject("image_url");
                        if (image_url != null) {
                            String data_url = image_url.optString("url", "");
                            if (data_url.length() > 0) {
                                DataURL dataurl = new DataURL(data_url);
                                if (dataurl.getSiganture() == delete_data_url.getSiganture()) {
                                    array.remove(i);
                                    break arrayloop;
                                }
                            }
                        }
                    }
                }
                normalize();
            }
        }
        
        public void normalize() {
            // make a canonical form, which is that if the user object has no attachment,
            // then it should not have a "content" object.
            Object content = this.userObject.opt("content");
            assert content != null;
            if (content instanceof String) return;
            assert content instanceof JSONArray;
            JSONArray array = (JSONArray) content;
            assert array.length() > 0;
            if (array.length() != 1) return;
            JSONObject j = array.optJSONObject(0);
            String ctype = j.optString("type");
            assert ctype != null;
            assert ctype.equals("text");
            if (!ctype.equals("text")) return; // but thats wrong
            String text = j.optString("text", "");
            // simply replace the content array with the text, because nothing else is there.
            try {this.userObject.putOpt("content", text);} catch (JSONException e) {}
        }
        
        public void setContentText(String text) {
            Object content = this.userObject.opt("content");
            assert content != null;
            if (content instanceof String) {
                try {this.userObject.put("content", text);} catch (JSONException e) {}
                return;
            }
            assert content instanceof JSONArray;
            JSONArray array = (JSONArray) content;
            for (int i = 0; i < array.length(); i++) {
                JSONObject j = array.optJSONObject(i);
                String ctype = j.optString("type");
                if (ctype != null && ctype.equals("text")) {
                    try {j.putOpt("text", text);} catch (JSONException e) {}
                    return;
                }
            }
        }
    }

    public static void pruneOldEntries(long now) {
        while (true) {
            final AbstractMap.SimpleEntry<Long, String> head = ACCESS_LOG.peekFirst();
            if (head == null) break;
            if (now - head.getKey() > ONE_DAY_MS) {
                ACCESS_LOG.pollFirst();
            } else {
                break;
            }
        }
    }

    public static void recordAccess(String ip) {
        final long now = System.currentTimeMillis();
        pruneOldEntries(now);
        ACCESS_LOG.addLast(new AbstractMap.SimpleEntry<>(now, ip));
    }

    public static long countAccess(String ip, long windowMillis, long now) {
        return ACCESS_LOG.stream()
                .filter(e -> (ip == null || e.getValue().equals(ip)) && (now - e.getKey()) <= windowMillis)
                .count();
    }

    public static boolean isRateLimited(Switchboard sb, String ip, boolean localhostAccess) {
        final long now = System.currentTimeMillis();
        pruneOldEntries(now);
        boolean allow_nonlocalhost = sb.getConfigBool("ai.shield.allow-nonlocalhost", false);
        boolean limit_all = sb.getConfigBool("ai.shield.limit-all", false);
        
        // guest limits apply only to non-localhost
        if (!localhostAccess) {
            long perMinuteLimit = allow_nonlocalhost ? parseLimit(sb.getConfig("ai.shield.rate.per-minute", "0")) : 0;
            long perHourLimit = allow_nonlocalhost ? parseLimit(sb.getConfig("ai.shield.rate.per-hour", "0")) : 0;
            long perDayLimit = allow_nonlocalhost ? parseLimit(sb.getConfig("ai.shield.rate.per-day", "0")) : 0;
            if (perMinuteLimit > 0 && countAccess(ip, ONE_MINUTE_MS, now) >= perMinuteLimit) return true;
            if (perHourLimit > 0 && countAccess(ip, ONE_HOUR_MS, now) >= perHourLimit) return true;
            if (perDayLimit > 0 && countAccess(ip, ONE_DAY_MS, now) >= perDayLimit) return true;
        }

        if (localhostAccess && limit_all) {
            long allMinute = parseLimit(sb.getConfig("ai.shield.all.per-minute", "0"));
            long allHour = parseLimit(sb.getConfig("ai.shield.all.per-hour", "0"));
            long allDay = parseLimit(sb.getConfig("ai.shield.all.per-day", "0"));
            if (allMinute > 0 && countAccess(null, ONE_MINUTE_MS, now) >= allMinute) return true;
            if (allHour > 0 && countAccess(null, ONE_HOUR_MS, now) >= allHour) return true;
            if (allDay > 0 && countAccess(null, ONE_DAY_MS, now) >= allDay) return true;
        }
        return false;
    }

    private static long parseLimit(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * The temperature of a RAG answer: the client's, else the RAG setting's; none for a service that does not take one
     * ({@link LLM#sendsTemperature(LLM.LLMType)}: Anthropic refuses most values), also when the client sent one.
     */
    static void applyTemperature(final JSONObject body, final LLM.LLMType type, final double ragTemperature) throws JSONException {
        if (!LLM.sendsTemperature(type)) body.remove("temperature");
        else if (!(body.opt("temperature") instanceof Number)) body.put("temperature", ragTemperature);
    }
}
