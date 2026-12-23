/**
 *  LLM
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

package net.yacy.ai;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import net.yacy.cora.util.ConcurrentLog;
import net.yacy.cora.util.LogRedaction;
import net.yacy.search.Switchboard;

public class LLM {

    private static final ConcurrentLog log = new ConcurrentLog("LLM");
    private static final String MODEL_CAPABILITIES_CONFIG = "ai.model_capabilities";
    /** config key: JSON object mapping a service hoststub to its context window (num_ctx) */
    public static final String SERVICE_NUM_CTX_CONFIG = "ai.service_num_ctx";
    private static String[] STOPTOKENS = new String[]{"[/INST]", "<|im_end|>", "<|end_of_turn|>", "<|eot_id|>", "<|end_header_id|>", "<EOS_TOKEN>", "</s>", "<|end|>"};

    public static enum LLMType {
        OPENAI("https://api.openai.com"),
        OLLAMA("http://localhost:11434"),
        LMSTUDIO("http://localhost:1234"),
        OPENROUTER("https://openrouter.ai/api"),
        /** Anthropic's OpenAI-compatible Chat Completions ({@code /v1/chat/completions}, {@code /v1/models}), see {@link LLM#serviceHeaders(LLMType)}. */
        ANTHROPIC("https://api.anthropic.com"),
        OTHER(null);
        public String hoststub;
        private LLMType(String hoststub) {
            this.hoststub = hoststub;
        }
    }
    
    /** The API version every request to an {@link LLMType#ANTHROPIC} endpoint names. */
    public static final String ANTHROPIC_VERSION_HEADER = "anthropic-version";
    public static final String ANTHROPIC_VERSION = "2023-06-01";
    /**
     * The workspace of a key that can act on several Anthropic workspaces ({@code anthropic-workspace-id}). Optional:
     * a key of a single workspace needs none, and the empty default sends none.
     */
    public static final String ANTHROPIC_WORKSPACE_HEADER = "anthropic-workspace-id";
    public static final String ANTHROPIC_WORKSPACE_CONFIG = "ai.anthropic.workspace_id";
    private static final java.util.regex.Pattern ANTHROPIC_WORKSPACE = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,128}");

    /**
     * The headers a service needs beside {@code Authorization: Bearer} (which every service keeps): for
     * {@link LLMType#ANTHROPIC} the API version and, if configured, the workspace; none for every other service.
     */
    public static Map<String, String> serviceHeaders(final LLMType type) {
        if (type != LLMType.ANTHROPIC) return Map.of();
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put(ANTHROPIC_VERSION_HEADER, ANTHROPIC_VERSION);
        final Switchboard sb = Switchboard.getSwitchboard();
        final String workspace = anthropicWorkspace(sb == null ? null : sb.getConfig(ANTHROPIC_WORKSPACE_CONFIG, ""));
        if (workspace != null) headers.put(ANTHROPIC_WORKSPACE_HEADER, workspace);
        return headers;
    }

    /** The configured workspace id if it is one (letters, digits, {@code _}, {@code -}), else null: nothing else becomes a header. */
    static String anthropicWorkspace(final String configured) {
        final String value = configured == null ? "" : configured.trim();
        return ANTHROPIC_WORKSPACE.matcher(value).matches() ? value : null;
    }

    /**
     * Whether a request to the service carries {@code temperature}: not for {@link LLMType#ANTHROPIC}, whose newer
     * models refuse a temperature below 1; every other service as before.
     */
    public static boolean sendsTemperature(final LLMType type) {
        return type != LLMType.ANTHROPIC;
    }

    /** {@link #sendsTemperature(LLMType)} for the service name of a production row. */
    public static boolean sendsTemperature(final String service) {
        return !LLMType.ANTHROPIC.name().equals(service == null ? "" : service.trim());
    }

    /**
     * Whether the service ignores {@code response_format} on its OpenAI-compatible Chat Completions: Anthropic does, so
     * a schema-shaped answer there is the prompt's work, never an enforced schema.
     */
    public static boolean ignoresResponseFormat(final String service) {
        return LLMType.ANTHROPIC.name().equals(service == null ? "" : service.trim());
    }

    public static enum LLMUsage {
        search,
        chat,
        translation,
        classification,
        query,
        qapairs,
        tldr,
        logreport,
        /** Scoutro knowledge graph extraction (tier 3); opt-in, never a chat or RAG model. */
        knowledge
    }
    
    public static class LLMModel {
        public LLM llm;
        public String model;
        public boolean tooling;
        public boolean thinking;
        /**
         * The "format" capability of the selection, a result of the current structured-output probe only
         * ({@link #formatCapability(JSONObject)}): {@code supported}, {@code unsupported}, {@code ignored} or
         * {@code unknown}. Informative for most usages; the knowledge usage negotiates its structured output with it.
         */
        public String formatCapability = "unknown";
        /**
         * The "thinking" capability as the native Ollama path knows it ({@link #thinkingCapability(JSONObject, LLMType)}):
         * for an OLLAMA model only a result of the native thinking probe, else {@code unknown}. Read by the native
         * requests only ({@link #nativeNoThinking()}); {@link #thinking} keeps its meaning for every other caller.
         */
        public String thinkingCapability = "unknown";
        /**
         * Whether tools that read the whole index ({@link ToolProvider#readsIndex(String)}) may be offered and run:
         * false for a chat limited to some collections (a Scoutro account, an AI Shield guest), true otherwise.
         */
        public boolean indexTools = true;
        /**
         * The server-side scope of the tools of one chat request (its collection, budgets and sources), or null: with it
         * the search tool searches the local index within that scope and the knowledge graph tools may run
         * ({@link ToolProvider}); set by the RAG chat from the session, never from the request body.
         */
        public net.yacy.ai.rag.ToolContext toolContext = null;
        public LLMModel(LLM llm, String model, boolean tooling, boolean thinking) {
            this.llm = llm;
            this.model = model;
            this.tooling = tooling;
            this.thinking = thinking;
        }
        /**
         * Whether a native Ollama request (knowledge extraction, structured output) says {@code think: false}: always,
         * except for a model the native probe found not to think. Ollama refuses only {@code think: true} for a model
         * without thinking and accepts {@code think: false} for every model, while a thinking model thinks by default on
         * {@code /api/chat} and may spend its whole answer budget on it.
         */
        public boolean nativeNoThinking() {
            return !"unsupported".equals(this.thinkingCapability);
        }
    }
    
    /** Ollama's out-of-the-box context window; used when a service has no num_ctx configured. */
    public static final int DEFAULT_NUM_CTX = 4096;
    /**
     * Sole fallback for a model's max_tokens when a config row is missing the field
     * (legacy/malformed rows only). The Production Models Matrix is the place where
     * max_tokens is defined; this must match the matrix UI default (DEFAULT_MAX_TOKENS
     * in LLMSelection_p.html) so no divergent default exists.
     */
    public static final int DEFAULT_MAX_TOKENS = 2048;

    public final String hoststub;
    public final String api_key;
    public final int max_tokens; // output-token cap (OpenAI max_tokens = Ollama num_predict)
    public final int num_ctx;    // context window of the inference service (per-service, advisory)
    /** True if {@link #num_ctx} was configured for the service ({@link #SERVICE_NUM_CTX_CONFIG}), false for the assumed default. */
    public final boolean num_ctx_configured;
    public final LLMType type;

    public LLM(final String hoststub, final String api_key, final int max_tokens, final LLMType type) {
        this(hoststub, api_key, max_tokens, 0, type);
    }

    /** @param num_ctx the configured context window of the service; 0 or less for none (the default is assumed) */
    public LLM(final String hoststub, final String api_key, final int max_tokens, final int num_ctx, final LLMType type) {
        this.hoststub = hoststub.endsWith("/") ? hoststub.substring(0, hoststub.length() - 1) : hoststub;
        this.api_key = api_key == null ? "" : api_key;
        this.max_tokens = max_tokens <= 0 ? DEFAULT_MAX_TOKENS : max_tokens;
        this.num_ctx = num_ctx <= 0 ? DEFAULT_NUM_CTX : num_ctx;
        this.num_ctx_configured = num_ctx > 0;
        this.type = type;
    }
    
    /**
     * The following function picks up the right model that was configured in the LLMSelection.
     * @param llmUsage
     * @return
     */
    public static LLMModel llmFromUsage(LLMUsage llmUsage) {
        return llmFromUsage(llmUsage, null, null);
    }

    public static LLMModel llmFromUsage(final LLMUsage llmUsage, final String runId, final String caller) {
        return llmFromUsage(llmUsage, runId, caller, true);
    }

    public static LLMModel llmFromUsageQuiet(final LLMUsage llmUsage) {
        return llmFromUsage(llmUsage, null, null, false);
    }

    private static LLMModel llmFromUsage(final LLMUsage llmUsage, final String runId, final String caller, final boolean logRouting) {
        final long start = System.currentTimeMillis();
        final Switchboard sb = Switchboard.getSwitchboard();
        if (sb == null) {
            if (logRouting) log.warn(routePrefix(runId, caller) + "event=model-routing phase=fail usage=" + llmUsage + " reason=switchboard-unavailable durationMs=" + elapsed(start));
            return null;
        }
        final String pms = sb.getConfig("ai.production_models", "[]");
        JSONObject model_capabilities = readModelCapabilities();
        try {
            JSONArray production_models = new JSONArray(new JSONTokener(pms));
            // got through all the selected models to find which one has the wanted usage flag switched on
            for (int i = 0; i < production_models.length(); i++) {
                JSONObject row = production_models.getJSONObject(i);
                boolean switched_on = row.optBoolean(llmUsage.name(), false);
                if (switched_on) {
                    // found one that shall be used for this use case
                    final String hoststub = row.optString("hoststub", "");
                    final String api_key = row.optString("api_key", "");
                    final int max_tokens = Integer.parseInt(row.optString("max_tokens", String.valueOf(DEFAULT_MAX_TOKENS)));
                    final String model = row.optString("model", "");
                    final LLMType type = LLMType.valueOf(row.optString("service", "OLLAMA"));
                    boolean tooling = row.optBoolean("tooling", false);
                    boolean thinking = row.optBoolean("thinking", false);
                    final JSONObject capabilityEntry = model_capabilities.optJSONObject(capabilityKey(type, hoststub, model));
                    if (!tooling || !thinking) {
                        if (capabilityEntry != null) {
                            if (!tooling) tooling = "supported".equals(capabilityEntry.optString("tooling", ""));
                            if (!thinking) thinking = "supported".equals(capabilityEntry.optString("thinking", ""));
                        }
                    }
                    final int num_ctx = configuredServiceNumCtx(sb, hoststub);
                    LLM llm = new LLM(hoststub, api_key, max_tokens, num_ctx, type);
                    LLMModel llmmodel = new LLMModel(llm, model, tooling, thinking);
                    // the row's format flag is only the displayed probe result of the page: not a result of its own
                    llmmodel.formatCapability = formatCapability(capabilityEntry, type);
                    // the native thinking capability: for OLLAMA only a result of the native probe (the row flag is its display)
                    llmmodel.thinkingCapability = thinkingCapability(capabilityEntry, type);
                    if (logRouting) {
                        log.info(routePrefix(runId, caller) + "event=model-routing phase=select usage=" + llmUsage + " row=" + i + " service=" + type.name() + " model=" + LogRedaction.redact(model) + " backend=" + LogRedaction.redact(llm.hoststub) + " maxTokens=" + llm.max_tokens + " numCtx=" + llm.num_ctx + " tooling=" + tooling + " thinking=" + thinking + " productionRows=" + production_models.length() + " durationMs=" + elapsed(start));
                    }
                    return llmmodel;
                }
            }
            if (logRouting) {
                log.info(routePrefix(runId, caller) + "event=model-routing phase=miss usage=" + llmUsage + " productionRows=" + production_models.length() + " durationMs=" + elapsed(start));
            }
        } catch (JSONException | IllegalArgumentException e) {
            if (logRouting) {
                log.warn(routePrefix(runId, caller) + "event=model-routing phase=fail usage=" + llmUsage + " errorClass=" + e.getClass().getName() + " reason=" + LogRedaction.redactMessage(e) + " durationMs=" + elapsed(start));
            }
        }
        // so if we don't find a model for that specific usage, we purposely return null to show that there is a missing configuration
        return null;
    }    

    private static String routePrefix(final String runId, final String caller) {
        final StringBuilder prefix = new StringBuilder();
        if (runId != null && !runId.isEmpty()) prefix.append("runId=").append(runId).append(' ');
        if (caller != null && !caller.isEmpty()) prefix.append("caller=").append(caller).append(' ');
        return prefix.toString();
    }

    private static long elapsed(final long start) {
        return System.currentTimeMillis() - start;
    }
    
    public String getHoststub() {
		return this.hoststub;
	}

    public static String capabilityKey(final LLMType type, final String hoststub, final String model) {
        final String normalizedType = type == null ? "" : type.name();
        final String normalizedHoststub = hoststub == null ? "" : hoststub.replaceAll("/+$", "");
        final String normalizedModel = model == null ? "" : model.trim();
        return normalizedType + "|" + normalizedHoststub + "|" + normalizedModel;
    }

    /** Normalize a hoststub for use as a service key: trim and drop trailing slashes. */
    public static String normalizeHoststub(final String hoststub) {
        if (hoststub == null) return "";
        return hoststub.trim().replaceAll("/+$", "");
    }

    /**
     * Context window (num_ctx) configured for the inference service at the given hoststub.
     * num_ctx is a per-service setting (a self-hosted server exposes one context length for
     * all its models via OLLAMA_CONTEXT_LENGTH), stored under SERVICE_NUM_CTX_CONFIG keyed by
     * hoststub. The value is advisory: YaCy uses it to budget the prompt against the window,
     * it does not enforce it on the backend. Falls back to DEFAULT_NUM_CTX when unset.
     */
    public static int serviceNumCtx(final Switchboard sb, final String hoststub) {
        final int value = configuredServiceNumCtx(sb, hoststub);
        return value <= 0 ? DEFAULT_NUM_CTX : value;
    }

    /** {@link #serviceNumCtx}, but 0 if the service has no configured context window. */
    public static int configuredServiceNumCtx(final Switchboard sb, final String hoststub) {
        if (sb == null) return 0;
        final String json = sb.getConfig(SERVICE_NUM_CTX_CONFIG, "{}");
        try {
            final JSONObject map = new JSONObject(new JSONTokener(json));
            final int value = map.optInt(normalizeHoststub(hoststub), 0);
            return Math.max(0, value);
        } catch (final JSONException e) {
            return 0;
        }
    }

    private static JSONObject readModelCapabilities() {
        final Switchboard sb = Switchboard.getSwitchboard();
        if (sb == null) return new JSONObject(true);
        final String capabilitiesJson = sb.getConfig(MODEL_CAPABILITIES_CONFIG, "{}");
        try {
            return new JSONObject(new JSONTokener(capabilitiesJson));
        } catch (JSONException e) {
            return new JSONObject(true);
        }
    }

    /**
     * Version of the "format" probe of the LLM selection (htroot/env/scoutro/format-probe.js), stored with its result
     * as {@code format_probe}. Version 2 is a technical structured-output test of the OpenAI-compatible
     * {@code /v1/chat/completions}; a format value without it comes from the mood probe up to Scoutro 0.8.3 (an
     * invalid schema type, and a wrong mood counted as unsupported).
     */
    public static final int FORMAT_PROBE_VERSION = 2;
    /**
     * Version of the format probe for {@link LLMType#OLLAMA}: the same test on the native {@code /api/chat} with
     * {@code format}, the path the knowledge usage takes for Ollama. A version 2 value of an Ollama model was measured
     * on {@code /v1/chat/completions}, which says nothing about the native path, and counts as unknown. A version 3 value
     * was measured without {@code think: false} for a model taken as non-thinking by the former thinking test (e.g. a
     * Qwen3 model, which then spends the probe's budget on thinking: ignored) and counts as unknown too.
     */
    public static final int FORMAT_PROBE_VERSION_OLLAMA = 4;

    /**
     * Version of the native thinking probe of an {@link LLMType#OLLAMA} model (htroot/env/scoutro/thinking-probe.js),
     * stored with its result as {@code thinking_probe}: Ollama's own capability list of {@code /api/show}, else a small
     * {@code /api/chat} with {@code think: true}. A thinking value without it was measured by the former streaming test
     * on {@code /v1/chat/completions}, which misses the thinking of some models (e.g. Qwen3), and counts as unknown for
     * the native path. Other services have no thinking probe version: their stored value counts as before.
     */
    public static final int THINKING_PROBE_VERSION_OLLAMA = 2;

    /**
     * The thinking capability of an entry of {@code ai.model_capabilities} for the native path of a service:
     * {@code supported} or {@code unsupported}, for OLLAMA only with the native probe version, else {@code unknown}.
     */
    public static String thinkingCapability(final JSONObject capabilityEntry, final LLMType type) {
        return thinkingCapability(capabilityEntry, type == null ? null : type.name());
    }

    /** {@link #thinkingCapability(JSONObject, LLMType)} for the service name of a production row. */
    public static String thinkingCapability(final JSONObject capabilityEntry, final String service) {
        if (capabilityEntry == null) return "unknown";
        if (LLMType.OLLAMA.name().equals(service == null ? "" : service.trim())
                && capabilityEntry.optInt("thinking_probe", 0) != THINKING_PROBE_VERSION_OLLAMA) return "unknown";
        final String status = capabilityStatus(capabilityEntry.optString("thinking", ""));
        return "ignored".equals(status) ? "unknown" : status;
    }

    /** The format probe version whose result counts for a service ({@code OLLAMA}, {@code OPENAI}, ...). */
    public static int formatProbeVersion(final String service) {
        return LLMType.OLLAMA.name().equals(service == null ? "" : service.trim()) ? FORMAT_PROBE_VERSION_OLLAMA : FORMAT_PROBE_VERSION;
    }

    /** A stored capability value as {@code supported}, {@code unsupported}, {@code ignored} or {@code unknown}. */
    public static String capabilityStatus(final String value) {
        final String v = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
        return "supported".equals(v) || "unsupported".equals(v) || "ignored".equals(v) ? v : "unknown";
    }

    /**
     * The format capability of an entry of {@code ai.model_capabilities}: its value only if it was found by the
     * current probe version ({@code format_probe}), else {@code unknown}. Thinking, tooling and vision are not affected.
     */
    public static String formatCapability(final JSONObject capabilityEntry) {
        return formatCapability(capabilityEntry, (String) null);
    }

    /** {@link #formatCapability(JSONObject)} for a service: an Ollama model needs the native probe version. */
    public static String formatCapability(final JSONObject capabilityEntry, final LLMType type) {
        return formatCapability(capabilityEntry, type == null ? null : type.name());
    }

    /**
     * {@link #formatCapability(JSONObject, LLMType)} for the service name of a production row. A service that ignores
     * {@code response_format} ({@link #ignoresResponseFormat(String)}) is never {@code supported}: a compliant probe
     * answer there is {@code ignored}.
     */
    public static String formatCapability(final JSONObject capabilityEntry, final String service) {
        final int version = formatProbeVersion(service);
        if (capabilityEntry == null || capabilityEntry.optInt("format_probe", 0) != version) return "unknown";
        final String status = capabilityStatus(capabilityEntry.optString("format", ""));
        return "supported".equals(status) && ignoresResponseFormat(service) ? "ignored" : status;
    }

    public static boolean isCapabilitySupported(final LLMType type, final String hoststub, final String model, final String capabilityName) {
        if (capabilityName == null || capabilityName.isEmpty()) return false;
        final JSONObject modelCapabilities = readModelCapabilities();
        final JSONObject capabilityEntry = modelCapabilities.optJSONObject(capabilityKey(type, hoststub, model));
        return capabilityEntry != null && "supported".equalsIgnoreCase(capabilityEntry.optString(capabilityName, ""));
    }

    public static void applyNoThinkingParameters(final JSONObject data) {
        applyNoThinkingParameters(data, null);
    }

    /**
     * The "no thinking" switches of the OpenAI-compatible services ({@code reasoning_effort: none},
     * {@code enable_thinking: false}); for {@link LLMType#ANTHROPIC} none of them, and ones a client sent are removed
     * (0.11.5): Anthropic's Chat Completions refuse or ignore them, thinking is not switched there.
     */
    public static void applyNoThinkingParameters(final JSONObject data, final LLMType type) {
        if (data == null) return;
        try {
            if (type == LLMType.ANTHROPIC) {
                stripLocalHints(data, type);
                return;
            }
            data.put("reasoning_effort", "none");
            data.put("enable_thinking", false);
        } catch (JSONException e) {
        }
    }

    /**
     * Whether a request to the service carries the hints of a local or self-hosted server: Ollama's {@code num_ctx}, the
     * llama-style stop tokens ({@link #STOPTOKENS}) and the thinking switches. Not for {@link LLMType#ANTHROPIC} (0.11.5):
     * its API knows none of them, a stop list of chat-template tokens has no meaning there, and an unknown field is a
     * risk of a refused request that still costs. Every other service as before.
     */
    public static boolean sendsLocalHints(final LLMType type) {
        return type != LLMType.ANTHROPIC;
    }

    /** The fields {@link #sendsLocalHints} names: {@code num_ctx}, {@code reasoning_effort}, {@code enable_thinking}. */
    public static final String[] LOCAL_HINTS = {"num_ctx", "reasoning_effort", "enable_thinking"};

    /** Removes the {@link #LOCAL_HINTS} from a request body for a service that does not take them; no change otherwise. */
    public static void stripLocalHints(final JSONObject data, final LLMType type) {
        if (data == null || sendsLocalHints(type)) return;
        for (final String key : LOCAL_HINTS) data.remove(key);
    }

    // API Helper Methods

    private static String sendPostRequest(final String urls, final JSONObject data, final String apiKey) throws IOException, URISyntaxException {
        // Batch calls like the log report generation run large models on CPU and may
        // take many minutes for a single response. Nothing on our side is allowed to
        // abort such a call: connecting must fail fast, but reading must never time out.
        return sendPostRequest(urls, data, apiKey, 0, 0);
    }

    /**
     * @param readTimeoutMillis read timeout, 0 for none
     * @param maxResponseChars  the response is refused (IOException) beyond this many characters, 0 for no limit
     */
    private static String sendPostRequest(final String urls, final JSONObject data, final String apiKey, final int readTimeoutMillis,
            final int maxResponseChars) throws IOException, URISyntaxException {
        return sendPostRequest(urls, data, apiKey, readTimeoutMillis, maxResponseChars, 10000);
    }

    /** @param connectTimeoutMillis connect timeout */
    private static String sendPostRequest(final String urls, final JSONObject data, final String apiKey, final int readTimeoutMillis,
            final int maxResponseChars, final int connectTimeoutMillis) throws IOException, URISyntaxException {
        return sendPostRequest(urls, data, apiKey, readTimeoutMillis, maxResponseChars, connectTimeoutMillis, Map.of());
    }

    /** @param headers the service's own headers ({@link #serviceHeaders(LLMType)}) */
    private static String sendPostRequest(final String urls, final JSONObject data, final String apiKey, final int readTimeoutMillis,
            final int maxResponseChars, final int connectTimeoutMillis, final Map<String, String> headers) throws IOException, URISyntaxException {
        final URL url = new URI(urls).toURL();
        final HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(connectTimeoutMillis);
        conn.setReadTimeout(Math.max(0, readTimeoutMillis));
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        if (apiKey != null && !apiKey.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        }
        for (final Map.Entry<String, String> header : headers.entrySet()) conn.setRequestProperty(header.getKey(), header.getValue());
        conn.setDoOutput(true);

        try (OutputStream os = conn.getOutputStream()) {
            final byte[] input = data.toString().getBytes("utf-8");
            os.write(input, 0, input.length);
        }

        final int responseCode = conn.getResponseCode();
        if (responseCode == HttpURLConnection.HTTP_OK) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "utf-8"))) {
                final StringBuilder response = new StringBuilder();
                if (maxResponseChars > 0) {
                    // bounded read: a single-line response must not be read into memory beyond the limit
                    final char[] buf = new char[8192];
                    int n;
                    while ((n = br.read(buf)) >= 0) {
                        response.append(buf, 0, n);
                        if (response.length() > maxResponseChars) {
                            throw new IOException("response exceeds " + maxResponseChars + " characters");
                        }
                    }
                    return response.toString().trim();
                }
                String responseLine;
                while ((responseLine = br.readLine()) != null) {
                    response.append(responseLine.trim());
                }
                return response.toString();
            }
        } else {
            // the provider's reason, bounded and without keys (0.10.7): a rejected parameter, an exceeded window, a missing model
            throw LlmHttpError.read(responseCode, conn, apiKey);
        }
    }

    private static String sendGetRequest(final String urls) throws IOException, URISyntaxException {
        final URL url = new URI(urls).toURL();
        final HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");

        final int responseCode = conn.getResponseCode();
        if (responseCode == HttpURLConnection.HTTP_OK) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "utf-8"))) {
                final StringBuilder response = new StringBuilder();
                String responseLine;
                while ((responseLine = br.readLine()) != null) {
                    response.append(responseLine.trim());
                }
                return response.toString();
            }
        } else {
            throw LlmHttpError.read(responseCode, conn, null);
        }
    }
    
    
    /**
     * A bounded, read-only GET with the service's key: short timeouts, at most {@code maxChars} characters. For the
     * metadata endpoints of a model server, never for inference.
     */
    private String sendMetadataGet(final String urls, final int timeoutMillis, final int maxChars) throws IOException, URISyntaxException {
        final URL url = new URI(urls).toURL();
        final HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(timeoutMillis);
        conn.setReadTimeout(timeoutMillis);
        conn.setRequestMethod("GET");
        if (this.api_key != null && !this.api_key.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + this.api_key);
        }
        final int responseCode = conn.getResponseCode();
        if (responseCode != HttpURLConnection.HTTP_OK) {
            throw LlmHttpError.read(responseCode, conn, this.api_key);
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "utf-8"))) {
            final StringBuilder response = new StringBuilder();
            final char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) >= 0) {
                response.append(buf, 0, n);
                if (response.length() > maxChars) {
                    throw new IOException("response exceeds " + maxChars + " characters");
                }
            }
            return response.toString();
        }
    }

    /** True if two Ollama model names mean the same model ({@code qwen3} is {@code qwen3:latest}). */
    static boolean sameOllamaModel(final String a, final String b) {
        if (a == null || b == null) return false;
        final String x = a.contains(":") ? a : a + ":latest";
        final String y = b.contains(":") ? b : b + ":latest";
        return x.equals(y);
    }

    /**
     * The context window an Ollama server has currently loaded {@code model} with: {@code context_length} of the
     * model's entry in {@code GET /api/ps}, which newer Ollama versions report for loaded models. Null if the model is
     * not loaded or the server does not report the field. Read-only, no inference.
     *
     * @throws IOException if the server cannot be asked (not reachable, an HTTP error, the timeout)
     */
    public Integer ollamaLoadedContext(final String model, final int timeoutMillis) throws IOException {
        try {
            final JSONObject ps = new JSONObject(sendMetadataGet(this.hoststub + "/api/ps", timeoutMillis, 256 * 1024));
            final JSONArray models = ps.optJSONArray("models");
            if (models == null) return null;
            for (int i = 0; i < models.length(); i++) {
                final JSONObject m = models.optJSONObject(i);
                if (m != null && (sameOllamaModel(model, m.optString("name", null)) || sameOllamaModel(model, m.optString("model", null)))) {
                    final int n = m.optInt("context_length", 0);
                    return n > 0 ? n : null;
                }
            }
            return null;
        } catch (final URISyntaxException e) {
            throw new IOException(e.getMessage());
        } catch (JSONException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The longest context the model itself supports: {@code model_info.<architecture>.context_length} of
     * {@code POST /api/show}. Null if unknown. Read-only, no inference.
     */
    public Integer ollamaModelContext(final String model, final int timeoutMillis) {
        try {
            final JSONObject data = new JSONObject();
            data.put("model", model);
            data.put("name", model);
            final JSONObject show = new JSONObject(sendPostRequest(this.hoststub + "/api/show", data, this.api_key, timeoutMillis, 4 * 1024 * 1024,
                    timeoutMillis));
            final JSONObject info = show.optJSONObject("model_info");
            if (info == null) return null;
            final String arch = info.optString("general.architecture", "");
            int n = arch.isEmpty() ? 0 : info.optInt(arch + ".context_length", 0);
            if (n <= 0) {
                for (final String key : info.keySet()) {
                    if (key.endsWith(".context_length")) {
                        n = Math.max(n, info.optInt(key, 0));
                    }
                }
            }
            return n > 0 ? n : null;
        } catch (JSONException | URISyntaxException | IOException | RuntimeException e) {
            return null;
        }
    }

    public LinkedHashMap<String, Long> listOllamaModels() {
        final LinkedHashMap<String, Long> sortedMap = new LinkedHashMap<>();
        try {
            final String response = sendGetRequest(this.hoststub + "/api/tags");
            final JSONObject responseObject = new JSONObject(response);
            final JSONArray models = responseObject.getJSONArray("models");

            final List<Map.Entry<String, Long>> list = new ArrayList<>();
            for (int i = 0; i < models.length(); i++) {
                final JSONObject model = models.getJSONObject(i);
                final String name = model.optString("name", "");
                final long size = model.optLong("size", 0);
                list.add(new AbstractMap.SimpleEntry<>(name, size));
            }

            // Sort the list in descending order based on the values
            list.sort((o1, o2) -> o2.getValue().compareTo(o1.getValue()));

            // Create a new LinkedHashMap and add the sorted entries
            for (final Map.Entry<String, Long> entry : list) {
                sortedMap.put(entry.getKey(), entry.getValue());
            }
        } catch (JSONException | URISyntaxException | IOException e) {
            e.printStackTrace();
        }
        return sortedMap;
    }

    public boolean ollamaModelExists(final String name) {
        final JSONObject data = new JSONObject();
        try {
            data.put("name", name);
            sendPostRequest(this.hoststub + "/api/show", data, this.api_key);
            return true;
        } catch (JSONException | URISyntaxException | IOException e) {
            return false;
        }
    }

    public boolean pullOllamaModel(final String name) {
        final JSONObject data = new JSONObject();
        try {
            data.put("name", name);
            data.put("stream", false);
            final String response = sendPostRequest(this.hoststub + "/api/pull", data, this.api_key);
            // this sends {"status": "success"} in case of success
            final JSONObject responseObject = new JSONObject(response);
            final String status = responseObject.optString("status", "");
            return status.equals("success");
        } catch (JSONException | URISyntaxException | IOException e) {
            return false;
        }
    }
    
    // chat endpoints
    
    public static class Context extends JSONArray {
        public Context(String systemPrompt) throws JSONException {
            super();
            final JSONObject systemPromptObject = new JSONObject(true);
            systemPromptObject.put("role", "system");
            systemPromptObject.put("content", systemPrompt);
            this.put(systemPromptObject);
        }
        public void addDialog(String user, String assistant) throws JSONException {
            final JSONObject userPromptObject = new JSONObject(true);
            userPromptObject.put("role", "user");
            userPromptObject.put("content", user);
            this.put(userPromptObject);
            final JSONObject assistantPromptObject = new JSONObject(true);
            assistantPromptObject.put("role", "assistant");
            assistantPromptObject.put("content", assistant);
            this.put(assistantPromptObject);
        }
        public void addPrompt(String userPrompt) throws JSONException {
            final JSONObject userPromptObject = new JSONObject(true);
            userPromptObject.put("role", "user");
            userPromptObject.put("content", userPrompt);
            this.put(userPromptObject);
        }
    }

    // OpenAI chat client, works with llama.cpp and Ollama
    public String chat(final String model, final Context context, JSONObject schema, final int max_tokens) throws IOException {
        return chat(model, context, schema, max_tokens, 0, 0);
    }

    /**
     * Like {@link #chat(String, Context, JSONObject, int)}, with a read timeout and a
     * size limit for the raw response (both 0 for none, the default of the other callers).
     */
    public String chat(final String model, final Context context, JSONObject schema, final int max_tokens,
            final int readTimeoutMillis, final int maxResponseChars) throws IOException {
        final JSONObject response_format;
        try {
            if (schema != null) {
                JSONObject json_schema = new JSONObject(true);
                json_schema.put("strict", true);
                json_schema.put("schema", schema);
                response_format = new JSONObject();
                response_format.put("type", "json_schema");
                response_format.put("json_schema", json_schema);
            } else {
                response_format = null;
            }
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        }
        return chatWithResponseFormat(model, context, response_format, max_tokens, readTimeoutMillis, maxResponseChars);
    }

    /**
     * Like {@link #chat(String, Context, JSONObject, int, int, int)}, with the complete OpenAI
     * {@code response_format} object of the caller ({@code json_schema}, {@code json_object}) sent
     * as it is, or none for null. The caller decides what the endpoint can be asked for.
     */
    public String chatWithResponseFormat(final String model, final Context context, final JSONObject response_format,
            final int max_tokens, final int readTimeoutMillis, final int maxResponseChars) throws IOException {
        return chatWithResponseFormat(model, context, response_format, max_tokens, readTimeoutMillis, maxResponseChars, null);
    }

    /**
     * {@link #chatWithResponseFormat(String, Context, JSONObject, int, int, int)} that also reports what the endpoint
     * counted: {@code promptTokens}, {@code answerTokens} (null where it does not say) and {@code stop} (the finish reason).
     */
    public String chatWithResponseFormat(final String model, final Context context, final JSONObject response_format,
            final int max_tokens, final int readTimeoutMillis, final int maxResponseChars,
            final java.util.function.Consumer<JSONObject> usage) throws IOException {
        final JSONObject data = new JSONObject();
        
        try {
            data.put("model", model);
            if (sendsTemperature(this.type)) data.put("temperature", 0.1);
            data.put("max_tokens", max_tokens);
            // Best-effort hint for Ollama's context window (num_ctx), taken from the
            // per-service configuration. Ollama's OpenAI-compatible endpoint does not read
            // this today and pure-OpenAI backends ignore unknown fields, so it is a harmless
            // forward-looking hedge; the reliable way to raise the context window remains
            // OLLAMA_CONTEXT_LENGTH or a Modelfile PARAMETER num_ctx.
            if (sendsLocalHints(this.type)) data.put("num_ctx", this.num_ctx);
            data.put("messages", context);
            if (sendsLocalHints(this.type)) data.put("stop", new JSONArray(STOPTOKENS));
            data.put("stream", false);
            applyNoThinkingParameters(data, this.type);

            if (response_format != null) {
                data.put("response_format", response_format);
            }
            
            final String response = sendPostRequest(this.hoststub + "/v1/chat/completions", data, this.api_key, readTimeoutMillis,
                    maxResponseChars, 10000, serviceHeaders(this.type));
            final JSONObject responseObject = new JSONObject(response);
            final JSONArray choices = responseObject.getJSONArray("choices");
            final JSONObject choice = choices.getJSONObject(0);
            final JSONObject message = choice.getJSONObject("message");
            final String content = message.optString("content", "");
            // A truncated answer is not an abort on our side but a generation limit;
            // make the cause visible because the caller only sees a fragment.
            final String finishReason = choice.optString("finish_reason", "");
            if ("length".equals(finishReason)) {
                log.warn("chat response was truncated by the max_tokens limit (" + max_tokens
                        + "), model=" + LogRedaction.redact(model)
                        + ", contentChars=" + content.length()
                        + ". Configure a higher max_tokens for this model if complete outputs are required.");
            }
            if (usage != null) {
                final JSONObject u = responseObject.optJSONObject("usage");
                final JSONObject out = new JSONObject();
                if (u != null && u.has("prompt_tokens")) out.put("promptTokens", u.optLong("prompt_tokens"));
                if (u != null && u.has("completion_tokens")) out.put("answerTokens", u.optLong("completion_tokens"));
                out.put("stop", finishReason);
                // the model and, behind a router, the provider the endpoint says it served (0.10.7): diagnostics of provenance
                out.put("requestedModel", model);
                if (responseObject.has("model")) out.put("servedModel", responseObject.optString("model", ""));
                if (responseObject.has("provider")) out.put("servedProvider", responseObject.optString("provider", ""));
                usage.accept(out);
            }
            return stripThinkBlocks(content);
        } catch (JSONException | URISyntaxException e) {
            throw new IOException(e.getMessage());
        }
    }

    /**
     * Native Ollama chat ({@code POST <hoststub>/api/chat}, not streamed), used by the knowledge usage for
     * {@link LLMType#OLLAMA} because Ollama enforces structured output on this path ({@code format}), while its
     * OpenAI-compatible {@code /v1/chat/completions} may ignore a {@code response_format}. No other usage calls it.
     * <p>
     * The options mirror what Ollama derives from {@link #chatWithResponseFormat}'s request: {@code temperature} 0.1,
     * {@code num_predict} = max_tokens and the stop tokens. {@code num_ctx} is not sent here (the OpenAI-compatible path
     * ignores it too, so the server's own context length applies as before); the overload with {@code numCtx} sends the
     * window a service has configured; {@code think: false} unless the model is known not to think
     * ({@link LLMModel#nativeNoThinking()}; the other path always sends reasoning_effort none).
     *
     * @param format a JSON schema (JSONObject), the string {@code "json"} (JSON mode), or null for none
     * @param noThinking send {@code think: false}
     * @return {@code message.content} of the answer, think blocks removed
     */
    public String chatOllamaNative(final String model, final Context context, final Object format, final int max_tokens,
            final boolean noThinking, final int readTimeoutMillis, final int maxResponseChars) throws IOException {
        return chatOllamaNative(model, context, format, max_tokens, noThinking, readTimeoutMillis, maxResponseChars, 0, null);
    }

    /**
     * {@link #chatOllamaNative(String, Context, Object, int, boolean, int, int)} with a context window to send and a
     * report of what Ollama counted.
     *
     * @param numCtx {@code num_ctx} to send (the service's configured window); 0 or less sends none, so the server's
     *        own context length applies as before
     * @param usage receives {@code promptTokens} (Ollama's {@code prompt_eval_count}: the prompt tokens it evaluated,
     *        without a prefix served from its prompt cache), {@code answerTokens} ({@code eval_count}) and {@code stop}
     *        ({@code done_reason}); may be null
     */
    public String chatOllamaNative(final String model, final Context context, final Object format, final int max_tokens,
            final boolean noThinking, final int readTimeoutMillis, final int maxResponseChars, final int numCtx,
            final java.util.function.Consumer<JSONObject> usage) throws IOException {
        try {
            final JSONObject options = new JSONObject(true);
            options.put("temperature", 0.1);
            options.put("num_predict", max_tokens);
            if (numCtx > 0) options.put("num_ctx", numCtx);
            options.put("stop", new JSONArray(STOPTOKENS));
            final JSONObject data = new JSONObject(true);
            data.put("model", model);
            data.put("messages", context);
            data.put("stream", false);
            data.put("options", options);
            if (noThinking) data.put("think", false);
            if (format != null) data.put("format", format);
            final String response = sendPostRequest(this.hoststub + "/api/chat", data, this.api_key, readTimeoutMillis, maxResponseChars);
            final JSONObject responseObject = new JSONObject(response);
            final JSONObject message = responseObject.getJSONObject("message");
            final String content = message.optString("content", "");
            if ("length".equals(responseObject.optString("done_reason", ""))) {
                log.warn("chat response was truncated by the max_tokens limit (" + max_tokens
                        + "), model=" + LogRedaction.redact(model)
                        + ", contentChars=" + content.length()
                        + ". Configure a higher max_tokens for this model if complete outputs are required.");
            }
            if (usage != null) {
                final JSONObject out = new JSONObject();
                if (responseObject.has("prompt_eval_count")) out.put("promptTokens", responseObject.optLong("prompt_eval_count"));
                if (responseObject.has("eval_count")) out.put("answerTokens", responseObject.optLong("eval_count"));
                out.put("stop", responseObject.optString("done_reason", ""));
                out.put("requestedModel", model);
                if (responseObject.has("model")) out.put("servedModel", responseObject.optString("model", ""));
                usage.accept(out);
            }
            return stripThinkBlocks(content);
        } catch (JSONException | URISyntaxException e) {
            throw new IOException(e.getMessage());
        }
    }

    /**
     * Remove reasoning blocks from a chat answer. Some backends deliver the chain of
     * thought of thinking models inline as &lt;think&gt;...&lt;/think&gt; in the content;
     * a report or answer must only contain the text after the reasoning. An unclosed
     * think block (e.g. because the response was cut by the token limit) is removed
     * up to the end of the content.
     */
    protected static String stripThinkBlocks(final String content) {
        if (content == null || content.indexOf("<think>") < 0) return content;
        final String withoutClosed = content.replaceAll("(?s)<think>.*?</think>", "");
        final int unclosed = withoutClosed.indexOf("<think>");
        final String result = unclosed < 0 ? withoutClosed : withoutClosed.substring(0, unclosed);
        return result.trim();
    }

    /** The answer without the model's reasoning, never null. */
    public static String answerText(final String content) {
        final String text = stripThinkBlocks(content);
        return text == null ? "" : text;
    }
    
    public String chat(final String model, final String systemPrompt, final String userPrompt, final int max_tokens) throws IOException {
        try {
            Context context = new Context(systemPrompt);
            context.addPrompt(userPrompt);
            return chat(model, context, null, max_tokens);
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        }
    }

    /**
     * OpenAI chat client like chat(), but with streaming: the model output is read
     * as server-sent events and every content delta is passed to the onDelta consumer
     * as soon as it arrives. This allows callers (i.e. the log report generator) to
     * show partially generated output live while the model is still working.
     * @param onDelta receives each content fragment in order; may be null
     * @return the complete concatenated model output
     */
    public String chatStream(final String model, final String systemPrompt, final String userPrompt, final int max_tokens, final java.util.function.Consumer<String> onDelta) throws IOException {
        final JSONObject data = new JSONObject();
        try {
            final Context context = new Context(systemPrompt);
            context.addPrompt(userPrompt);
            data.put("model", model);
            if (sendsTemperature(this.type)) data.put("temperature", 0.1);
            data.put("max_tokens", max_tokens);
            // best-effort num_ctx hint from the per-service config, see chat(); harmless to non-Ollama backends
            if (sendsLocalHints(this.type)) data.put("num_ctx", this.num_ctx);
            data.put("messages", context);
            if (sendsLocalHints(this.type)) data.put("stop", new JSONArray(STOPTOKENS));
            data.put("stream", true);
            applyNoThinkingParameters(data, this.type);

            final URL url = new URI(this.hoststub + "/v1/chat/completions").toURL();
            final HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "text/event-stream");
            if (this.api_key != null && !this.api_key.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + this.api_key);
            }
            for (final Map.Entry<String, String> header : serviceHeaders(this.type).entrySet()) conn.setRequestProperty(header.getKey(), header.getValue());
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                final byte[] input = data.toString().getBytes("utf-8");
                os.write(input, 0, input.length);
            }

            final int responseCode = conn.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                // the provider's reason, bounded and without keys (0.10.7); the log report used to see the status only
                throw LlmHttpError.read(responseCode, conn, this.api_key);
            }
            final StringBuilder full = new StringBuilder();
            String finishReason = "";
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "utf-8"))) {
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (!line.startsWith("data:")) continue; // SSE frames only; keep-alive lines are skipped
                    final String payload = line.substring(5).trim();
                    if (payload.equals("[DONE]")) break;
                    final JSONObject event = new JSONObject(payload);
                    final JSONArray choices = event.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) continue;
                    final JSONObject choice = choices.getJSONObject(0);
                    final JSONObject delta = choice.optJSONObject("delta");
                    final String content = delta == null ? "" : delta.optString("content", "");
                    if (!content.isEmpty()) {
                        full.append(content);
                        if (onDelta != null) onDelta.accept(content);
                    }
                    // the terminal chunk carries the finish_reason; remember the last non-empty one
                    final String reason = choice.optString("finish_reason", "");
                    if (!reason.isEmpty()) finishReason = reason;
                }
            }
            // A truncated answer is not an abort on our side but a generation limit. Unlike
            // chat() the streaming path used to drop this signal, so a report that ends
            // mid-word (prompt fills the context window, leaving no room to generate) was
            // invisible in the logs; surface it explicitly here.
            if ("length".equals(finishReason)) {
                log.warn("chatStream response was truncated by the max_tokens limit (" + max_tokens
                        + "), model=" + LogRedaction.redact(model)
                        + ", contentChars=" + full.length()
                        + ". The prompt likely fills the context window, leaving no room to generate;"
                        + " reduce the prompt size or raise the model context/max_tokens.");
            }
            return full.toString();
        } catch (JSONException | URISyntaxException e) {
            throw new IOException(e.getMessage());
        }
    }
    
    public static String[] stringsFromChat(String chatanswer) throws JSONException {
        final List<String> list = new ArrayList<>();
        if (chatanswer == null || chatanswer.isEmpty()) return new String[0];

        try {
            extractStrings(new JSONArray(chatanswer), list);
        } catch (JSONException e) {
            // Some models return a truncated JSON array on token limit. Try salvage.
            final String trimmed = chatanswer.trim();
            final int lastArrayEnd = trimmed.lastIndexOf(']');
            if (lastArrayEnd > 0) {
                try {
                    extractStrings(new JSONArray(trimmed.substring(0, lastArrayEnd + 1)), list);
                } catch (JSONException ignored) {
                    // ignore and continue with lightweight quoted-string extraction
                }
            }
            if (list.isEmpty()) {
                list.addAll(extractQuotedStrings(trimmed));
            }
            if (list.isEmpty()) throw e;
        }

        String[] result = new String[list.size()];
        return list.toArray(result);
    }

    private static void extractStrings(final JSONArray ja, final List<String> list) {
        for (int i = 0; i < ja.length(); i++) {
            final Object item = ja.opt(i);
            if (item == null) continue;
            if (item instanceof String) {
                final String s = ((String) item).trim();
                if (!s.isEmpty()) list.add(s);
                continue;
            }
            if (item instanceof JSONObject) {
                final JSONObject jo = (JSONObject) item;
                final String answer = jo.optString("answer", null);
                if (answer != null) {
                    final String s = answer.trim();
                    if (!s.isEmpty()) list.add(s);
                    continue;
                }
                for (String key : jo.keySet()) {
                    final String value = jo.optString(key, null);
                    if (value == null) continue;
                    final String s = value.trim();
                    if (s.isEmpty()) continue;
                    list.add(s);
                    break;
                }
            }
        }
    }

    private static List<String> extractQuotedStrings(final String input) {
        final List<String> list = new ArrayList<>();
        if (input == null || input.isEmpty()) return list;
        boolean inString = false;
        boolean escaped = false;
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            final char c = input.charAt(i);
            if (!inString) {
                if (c == '"') {
                    inString = true;
                    sb.setLength(0);
                }
                continue;
            }
            if (escaped) {
                sb.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                final String s = sb.toString().trim();
                if (!s.isEmpty()) list.add(s);
                inString = false;
                continue;
            }
            sb.append(c);
        }
        return list;
    }
    
    public final static JSONObject listSchema = new JSONObject(Map.of(
        "title", "Answer List",
        "type", "array",
        "items", Map.of("type", "string")
    ));
    
    public static void main(final String[] args) {
        final LLM llm = new LLM(LLMType.OLLAMA.hoststub, null, 4069, LLMType.OLLAMA);

        final LinkedHashMap<String, Long> models = llm.listOllamaModels();
        System.out.println(models.toString());

        // check if model exists
        final String model = "qwen2.5:0.5b";
        if (llm.ollamaModelExists(model))
            System.out.println("model " + model + " exists");
        else
            System.out.println("model " + model + " does not exist");

        // pull a model
        final boolean success = llm.pullOllamaModel(model);
        System.out.println("pulled model: " + model + ": " + success);
        
        String response;
		try {
			response = llm.chat(model, "You are a helpful assistant.", "What is the capital of France?", 1000);
	        System.out.println("Chat response: " + response);
		} catch (IOException e) {
	
			e.printStackTrace();
		}

        // make chat completion with model
        String question = "Who invented the wheel?";
        try {
            final String answer = llm.chat(model, "Make short answers.", question, 200);
            System.out.println(answer);
        } catch (final IOException e) {
            e.printStackTrace();
        }

        // try the json parser from chat results
        question = "Make a list of four names from Star Wars movies. Use a JSON Array.";
        try {
            Context context = new Context("Make short answers");
            context.addPrompt(question);
            final String[] a = stringsFromChat(llm.chat(model, context, listSchema, 1000));
            for (String s : a) {
                System.out.println(s);
            }
        } catch (final IOException | JSONException e) {
            e.printStackTrace();
        }
    }
    
}
