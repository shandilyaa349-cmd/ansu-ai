package com.ansu.ai.agent.llm

import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.LlmResponse
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

private val llmJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

/**
 * Default OkHttpClient tuned for mobile internet connections and free-tier LLM endpoints.
 * Deliberately omits HTTP body/header logging interceptors so API keys are never logged.
 */
fun createDefaultLlmOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectionPool(okhttp3.ConnectionPool(6, 5, TimeUnit.MINUTES))
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .callTimeout(55, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .build()

/**
 * Exception raised when an LLM provider returns an HTTP error or invalid payload.
 * Messages are always sanitized so secrets/API keys cannot leak into logs or UI.
 */
class LlmProviderException(
    val statusCode: Int,
    message: String,
    val retryable: Boolean = statusCode == 429 || statusCode in 500..599,
    val retryAfterMs: Long = 0L,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Google Gemini REST API client (`generateContent` / `streamGenerateContent?alt=sse`) supporting
 * system instructions, multi-turn history, function calling, and vision images (`inlineData` JPEG).
 */
class GeminiClient(
    private val okHttpClient: OkHttpClient = createDefaultLlmOkHttpClient()
) : LlmProviderClient {

    override val providerType: ProviderType = ProviderType.GEMINI

    override suspend fun complete(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        settings: AiSettings,
        onToken: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val apiKey = settings.apiKey.trim()
        if (apiKey.isBlank()) {
            throw LlmProviderException(
                statusCode = 401,
                message = "Gemini API key is missing. Add a free key in Settings."
            )
        }

        val baseUrl = settings.baseUrl.trim().ifBlank { ProviderType.GEMINI.defaultBaseUrl }.trimEnd('/')
        val rawModel = settings.model.trim().ifBlank { ProviderType.GEMINI.defaultModel }
        val model = rawModel.removePrefix("models/")
        val useStream = onToken != null && tools.isEmpty()
        val endpoint = if (useStream) "streamGenerateContent?alt=sse" else "generateContent"
        val url = "$baseUrl/models/$model:$endpoint"

        val requestBodyJson = buildRequestPayload(messages, tools)
        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", if (useStream) "text/event-stream, application/json" else "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val startMs = System.currentTimeMillis()
        com.ansu.ai.core.metrics.RuntimeMetrics.recordApiRequest(ProviderType.GEMINI)

        try {
            if (useStream) {
                val (code, retryAfterMs, streamedText, rawBody) = executeStreamingRequest(
                    okHttpClient,
                    request,
                    apiKey,
                    startMs,
                    extractDelta = { data -> extractGeminiSseDelta(data) },
                    onToken = onToken!!
                )
                if (code !in 200..299) {
                    val msg = extractApiError(code, rawBody, "Gemini", apiKey)
                    com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(
                        ProviderType.GEMINI,
                        msg,
                        isRateLimit = code == 429,
                        rateLimitedUntilMs = if (code == 429) System.currentTimeMillis() + retryAfterMs.coerceAtLeast(15_000L) else 0L
                    )
                    throw LlmProviderException(code, msg, retryAfterMs = retryAfterMs)
                }
                val parsed = if (streamedText.isNotEmpty()) {
                    LlmResponse(
                        text = streamedText.trim(),
                        providerUsed = ProviderType.GEMINI,
                        modelUsed = model
                    )
                } else {
                    parseResponse(rawBody, model).also {
                        if (it.text.isNotEmpty()) onToken(it.text)
                    }
                }
                com.ansu.ai.core.metrics.RuntimeMetrics.recordApiSuccess(ProviderType.GEMINI, (System.currentTimeMillis() - startMs).coerceAtLeast(0L))
                return@withContext parsed
            }

            val (code, body, retryAfterMs) = executeRequest(okHttpClient, request, apiKey)
            if (code !in 200..299) {
                val msg = extractApiError(code, body, "Gemini", apiKey)
                com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(
                    ProviderType.GEMINI,
                    msg,
                    isRateLimit = code == 429,
                    rateLimitedUntilMs = if (code == 429) System.currentTimeMillis() + retryAfterMs.coerceAtLeast(15_000L) else 0L
                )
                throw LlmProviderException(statusCode = code, message = msg, retryAfterMs = retryAfterMs)
            }

            val parsed = parseResponse(body, model)
            if (parsed.text.isNotEmpty()) {
                com.ansu.ai.core.metrics.RuntimeMetrics.recordLlmTtft((System.currentTimeMillis() - startMs).coerceAtLeast(0L))
                onToken?.invoke(parsed.text)
            }
            com.ansu.ai.core.metrics.RuntimeMetrics.recordApiSuccess(ProviderType.GEMINI, (System.currentTimeMillis() - startMs).coerceAtLeast(0L))
            parsed
        } catch (e: LlmProviderException) {
            throw e
        } catch (e: IOException) {
            val safe = sanitizeSecret(e.message ?: "Network error", apiKey)
            com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(ProviderType.GEMINI, safe)
            throw LlmProviderException(statusCode = 0, message = safe, retryable = true, cause = e)
        }
    }

    override suspend fun testConnection(settings: AiSettings): Result<String> = runCatching {
        val response = complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Reply with OK")),
            tools = emptyList(),
            settings = settings
        )
        val preview = response.text.trim().ifBlank { "OK" }.take(60)
        "Connected to ${response.providerUsed.displayName} (${response.modelUsed}): $preview"
    }

    internal fun buildRequestPayload(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>
    ): JsonObject = buildJsonObject {
        val systemParts = messages
            .filter { it.role.equals("system", ignoreCase = true) && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content.trim() }

        if (systemParts.isNotBlank()) {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemParts) })
                })
            })
        }

        val contents = buildGeminiContents(messages)
        put("contents", contents)

        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        tools.forEach { tool ->
                            add(buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                val schema = sanitizeGeminiSchema(parseSchemaObject(tool.parametersJsonSchema))
                                put("parameters", schema)
                            })
                        }
                    })
                })
            })
        }

        put("generationConfig", buildJsonObject {
            put("temperature", 0.2)
            put("maxOutputTokens", 2048)
        })
    }

    private fun buildGeminiContents(messages: List<LlmChatMessage>): JsonArray {
        val nonSystem = messages.filterNot { it.role.equals("system", ignoreCase = true) }
        val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()

        fun appendTurn(role: String, parts: List<JsonObject>) {
            if (parts.isEmpty()) return
            if (merged.isNotEmpty() && merged.last().first == role) {
                merged.last().second.addAll(parts)
            } else {
                merged.add(role to parts.toMutableList())
            }
        }

        for (msg in nonSystem) {
            when (msg.role.lowercase()) {
                "user" -> {
                    val parts = mutableListOf<JsonObject>()
                    if (msg.content.isNotBlank()) {
                        parts.add(buildJsonObject { put("text", msg.content) })
                    }
                    if (!msg.imageBase64.isNullOrBlank()) {
                        parts.add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", "image/jpeg")
                                put("data", msg.imageBase64.trim())
                            })
                        })
                    }
                    appendTurn("user", parts)
                }

                "assistant", "model" -> {
                    val parts = mutableListOf<JsonObject>()
                    if (msg.content.isNotBlank()) {
                        parts.add(buildJsonObject { put("text", msg.content) })
                    }
                    for (tc in msg.toolCalls) {
                        parts.add(buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("name", tc.toolName)
                                put("args", parseJsonObjectOrEmpty(tc.argsJson))
                            })
                        })
                    }
                    appendTurn("model", parts)
                }

                "tool", "function" -> {
                    val name = msg.toolName?.takeIf { it.isNotBlank() } ?: "tool_result"
                    val responseObj = parseToolResponseForGemini(msg.content)
                    val part = buildJsonObject {
                        put("functionResponse", buildJsonObject {
                            put("name", name)
                            put("response", responseObj)
                        })
                    }
                    appendTurn("user", listOf(part))
                }
            }
        }

        if (merged.isEmpty()) {
            merged.add("user" to mutableListOf(buildJsonObject { put("text", "Hello") }))
        }

        return buildJsonArray {
            merged.forEach { (role, parts) ->
                add(buildJsonObject {
                    put("role", role)
                    put("parts", JsonArray(parts))
                })
            }
        }
    }

    internal fun parseResponse(body: String, model: String): LlmResponse {
        val root = try {
            llmJson.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            throw LlmProviderException(
                statusCode = 502,
                message = "Gemini returned malformed JSON.",
                retryable = true,
                cause = e
            )
        }

        val candidates = root["candidates"]?.jsonArray
        if (candidates.isNullOrEmpty()) {
            val blockReason = root["promptFeedback"]
                ?.jsonObject
                ?.get("blockReason")
                ?.jsonPrimitive
                ?.contentOrNull
            if (blockReason != null) {
                return LlmResponse(
                    text = "Gemini blocked the request ($blockReason). Try rephrasing safely.",
                    rawFinishReason = blockReason,
                    providerUsed = ProviderType.GEMINI,
                    modelUsed = model
                )
            }
            return LlmResponse(
                text = "",
                rawFinishReason = "EMPTY",
                providerUsed = ProviderType.GEMINI,
                modelUsed = model
            )
        }

        val first = candidates.first().jsonObject
        val finishReason = first["finishReason"]?.jsonPrimitive?.contentOrNull
        val parts = first["content"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()

        val textBuilder = StringBuilder()
        val toolCalls = mutableListOf<ToolCallRequest>()

        for (element in parts) {
            val part = element.jsonObject
            val text = part["text"]?.jsonPrimitive?.contentOrNull
            if (!text.isNullOrEmpty()) {
                textBuilder.append(text)
            }
            val fnCall = part["functionCall"]?.jsonObject
            if (fnCall != null) {
                val toolName = fnCall["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (toolName.isNotBlank()) {
                    val argsElement = fnCall["args"]
                    val argsJson = when (argsElement) {
                        is JsonObject -> argsElement.toString()
                        else -> "{}"
                    }
                    toolCalls.add(
                        ToolCallRequest(
                            callId = "gem_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                            requestId = "",
                            toolName = toolName,
                            argsJson = argsJson
                        )
                    )
                }
            }
        }

        return LlmResponse(
            text = textBuilder.toString().trim(),
            toolCalls = toolCalls,
            rawFinishReason = finishReason,
            providerUsed = ProviderType.GEMINI,
            modelUsed = model
        )
    }

    private fun parseToolResponseForGemini(raw: String): JsonObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            runCatching { return llmJson.parseToJsonElement(trimmed).jsonObject }
        }
        return buildJsonObject {
            put("result", raw)
        }
    }

    private fun sanitizeGeminiSchema(schema: JsonObject): JsonObject = buildJsonObject {
        for ((key, value) in schema) {
            if (key == "\$schema" || key == "additionalProperties" || key == "default") continue
            val sanitized = when (value) {
                is JsonObject -> if (key == "properties") {
                    buildJsonObject {
                        for ((propName, propVal) in value) {
                            if (propVal is JsonObject) {
                                put(propName, sanitizeGeminiSchema(propVal))
                            } else {
                                put(propName, propVal)
                            }
                        }
                    }
                } else {
                    sanitizeGeminiSchema(value)
                }
                is JsonArray -> value
                else -> value
            }
            put(key, sanitized)
        }
        if (!schema.containsKey("type")) {
            put("type", "object")
        }
    }
}

/**
 * OpenAI-compatible Chat Completions client supporting **Groq**, **OpenRouter** (free models,
 * sets `HTTP-Referer` & `X-Title`), **Ollama**, and any custom OpenAI-compatible endpoint.
 */
class OpenAiCompatClient(
    private val okHttpClient: OkHttpClient = createDefaultLlmOkHttpClient(),
    override val providerType: ProviderType = ProviderType.OPENAI_COMPATIBLE
) : LlmProviderClient {

    override suspend fun complete(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        settings: AiSettings,
        onToken: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val activeProvider = settings.provider
        val apiKey = settings.apiKey.trim()
        if (activeProvider.requiresApiKey && apiKey.isBlank()) {
            throw LlmProviderException(
                statusCode = 401,
                message = "${activeProvider.displayName} API key is missing. Add one in Settings."
            )
        }

        val url = resolveChatCompletionsUrl(settings.baseUrl, activeProvider)
        val model = settings.model.trim().ifBlank { activeProvider.defaultModel }
        val useStream = onToken != null && tools.isEmpty()
        val payload = buildRequestPayload(messages, tools, model, stream = useStream)

        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", if (useStream) "text/event-stream, application/json" else "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (apiKey.isNotBlank()) {
            requestBuilder.addHeader("Authorization", "Bearer $apiKey")
        }

        if (activeProvider == ProviderType.OPENROUTER || url.contains("openrouter.ai", ignoreCase = true)) {
            requestBuilder.addHeader("HTTP-Referer", "https://github.com/shandilyaa349-cmd/ansu-ai")
            requestBuilder.addHeader("X-Title", "Ansu AI")
        }

        val startMs = System.currentTimeMillis()
        com.ansu.ai.core.metrics.RuntimeMetrics.recordApiRequest(activeProvider)

        try {
            if (useStream) {
                val (code, retryAfterMs, streamedText, rawBody) = executeStreamingRequest(
                    okHttpClient,
                    requestBuilder.build(),
                    apiKey,
                    startMs,
                    extractDelta = { data -> extractOpenAiSseDelta(data) },
                    onToken = onToken!!
                )
                if (code !in 200..299) {
                    val msg = extractApiError(code, rawBody, activeProvider.displayName, apiKey)
                    com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(
                        activeProvider,
                        msg,
                        isRateLimit = code == 429,
                        rateLimitedUntilMs = if (code == 429) {
                            System.currentTimeMillis() + retryAfterMs.coerceAtLeast(15_000L)
                        } else {
                            0L
                        }
                    )
                    throw LlmProviderException(statusCode = code, message = msg, retryAfterMs = retryAfterMs)
                }
                val parsed = if (streamedText.isNotEmpty()) {
                    LlmResponse(
                        text = streamedText.trim(),
                        providerUsed = activeProvider,
                        modelUsed = model
                    )
                } else {
                    parseResponse(rawBody, activeProvider, model).also {
                        if (it.text.isNotEmpty()) onToken(it.text)
                    }
                }
                com.ansu.ai.core.metrics.RuntimeMetrics.recordApiSuccess(
                    activeProvider,
                    (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                )
                return@withContext parsed
            }

            val (code, body, retryAfterMs) = executeRequest(okHttpClient, requestBuilder.build(), apiKey)
            if (code !in 200..299) {
                val msg = extractApiError(code, body, activeProvider.displayName, apiKey)
                com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(
                    activeProvider,
                    msg,
                    isRateLimit = code == 429,
                    rateLimitedUntilMs = if (code == 429) {
                        System.currentTimeMillis() + retryAfterMs.coerceAtLeast(15_000L)
                    } else {
                        0L
                    }
                )
                throw LlmProviderException(statusCode = code, message = msg, retryAfterMs = retryAfterMs)
            }

            val parsed = parseResponse(body, activeProvider, model)
            if (parsed.text.isNotEmpty()) {
                com.ansu.ai.core.metrics.RuntimeMetrics.recordLlmTtft((System.currentTimeMillis() - startMs).coerceAtLeast(0L))
                onToken?.invoke(parsed.text)
            }
            com.ansu.ai.core.metrics.RuntimeMetrics.recordApiSuccess(
                activeProvider,
                (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
            parsed
        } catch (e: LlmProviderException) {
            throw e
        } catch (e: IOException) {
            val hint = if (activeProvider == ProviderType.OLLAMA) {
                " Cannot reach Ollama at $url — verify it is running and reachable from this device."
            } else {
                ""
            }
            val safe = "${sanitizeSecret(e.message ?: "Network error", apiKey)}$hint"
            com.ansu.ai.core.metrics.RuntimeMetrics.recordApiError(activeProvider, safe)
            throw LlmProviderException(
                statusCode = 0,
                message = safe,
                retryable = true,
                cause = e
            )
        }
    }

    override suspend fun testConnection(settings: AiSettings): Result<String> = runCatching {
        val response = complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Reply with OK")),
            tools = emptyList(),
            settings = settings
        )
        val preview = response.text.trim().ifBlank { "OK" }.take(60)
        "Connected to ${response.providerUsed.displayName} (${response.modelUsed}): $preview"
    }

    internal fun resolveChatCompletionsUrl(rawBaseUrl: String, provider: ProviderType): String {
        val base = rawBaseUrl.trim().ifBlank { provider.defaultBaseUrl }.trimEnd('/')
        if (base.endsWith("/chat/completions", ignoreCase = true)) {
            return base
        }
        if (provider == ProviderType.OLLAMA && !base.endsWith("/v1", ignoreCase = true)) {
            return "$base/v1/chat/completions"
        }
        return "$base/chat/completions"
    }

    internal fun buildRequestPayload(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        model: String,
        stream: Boolean = false
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        if (stream) {
            put("stream", true)
        }

        put("messages", buildJsonArray {
            for (msg in messages) {
                add(buildJsonObject {
                    val role = msg.role.lowercase()
                    put("role", role)

                    when (role) {
                        "user" -> {
                            if (!msg.imageBase64.isNullOrBlank()) {
                                put("content", buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "text")
                                        put("text", msg.content.ifBlank { "Inspect this screen." })
                                    })
                                    add(buildJsonObject {
                                        put("type", "image_url")
                                        put("image_url", buildJsonObject {
                                            put("url", "data:image/jpeg;base64,${msg.imageBase64.trim()}")
                                        })
                                    })
                                })
                            } else {
                                put("content", msg.content)
                            }
                        }

                        "assistant" -> {
                            if (msg.content.isNotBlank() || msg.toolCalls.isEmpty()) {
                                put("content", msg.content)
                            } else {
                                put("content", JsonNull)
                            }
                            if (msg.toolCalls.isNotEmpty()) {
                                put("tool_calls", buildJsonArray {
                                    msg.toolCalls.forEach { tc ->
                                        add(buildJsonObject {
                                            put("id", tc.callId)
                                            put("type", "function")
                                            put("function", buildJsonObject {
                                                put("name", tc.toolName)
                                                put("arguments", tc.argsJson.ifBlank { "{}" })
                                            })
                                        })
                                    }
                                })
                            }
                        }

                        "tool" -> {
                            put("tool_call_id", msg.toolCallId ?: "call_unknown")
                            if (!msg.toolName.isNullOrBlank()) {
                                put("name", msg.toolName)
                            }
                            put("content", msg.content)
                        }

                        else -> put("content", msg.content)
                    }
                })
            }
        })

        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", parseSchemaObject(tool.parametersJsonSchema))
                        })
                    })
                }
            })
            put("tool_choice", "auto")
        }
    }

    internal fun parseResponse(
        body: String,
        provider: ProviderType,
        model: String
    ): LlmResponse {
        val root = try {
            llmJson.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            throw LlmProviderException(
                statusCode = 502,
                message = "${provider.displayName} returned malformed JSON.",
                retryable = true,
                cause = e
            )
        }

        val choices = root["choices"]?.jsonArray
        if (choices.isNullOrEmpty()) {
            return LlmResponse(
                text = "",
                rawFinishReason = "EMPTY",
                providerUsed = provider,
                modelUsed = model
            )
        }

        val choice = choices.first().jsonObject
        val finishReason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
        val message = choice["message"]?.jsonObject

        val text = extractMessageContent(message?.get("content"))
        val toolCalls = mutableListOf<ToolCallRequest>()

        val rawToolCalls = message?.get("tool_calls")?.jsonArray.orEmpty()
        for (item in rawToolCalls) {
            val obj = item.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: "oai_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            val fn = obj["function"]?.jsonObject ?: continue
            val name = fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val argsRaw = fn["arguments"]
            val argsJson = when (argsRaw) {
                is JsonObject -> argsRaw.toString()
                is JsonPrimitive -> argsRaw.contentOrNull?.ifBlank { "{}" } ?: "{}"
                else -> "{}"
            }
            if (name.isNotBlank()) {
                toolCalls.add(
                    ToolCallRequest(
                        callId = id,
                        requestId = "",
                        toolName = name,
                        argsJson = argsJson
                    )
                )
            }
        }

        return LlmResponse(
            text = text.trim(),
            toolCalls = toolCalls,
            rawFinishReason = finishReason,
            providerUsed = provider,
            modelUsed = model
        )
    }

    private fun extractMessageContent(element: JsonElement?): String = when (element) {
        null, is JsonNull -> ""
        is JsonPrimitive -> element.contentOrNull.orEmpty()
        is JsonArray -> element.mapNotNull { item ->
            runCatching { item.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.joinToString("")
        else -> ""
    }
}

/**
 * Facade [LlmProviderClient] that routes requests dynamically to [GeminiClient] or
 * [OpenAiCompatClient] based on current [AiSettings].
 */
class MultiProviderLlmClient(
    private val settingsRepository: SettingsRepository,
    okHttpClient: OkHttpClient = createDefaultLlmOkHttpClient()
) : LlmProviderClient {

    private val geminiClient = GeminiClient(okHttpClient)
    private val openAiCompatClient = OpenAiCompatClient(okHttpClient)

    override val providerType: ProviderType
        get() = settingsRepository.current().provider

    override suspend fun complete(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        settings: AiSettings,
        onToken: ((String) -> Unit)?
    ): LlmResponse {
        if (settings.provider == ProviderType.LOCAL_OFFLINE) {
            return LlmResponse(
                text = "Running in offline router mode.",
                rawFinishReason = "LOCAL",
                providerUsed = ProviderType.LOCAL_OFFLINE,
                modelUsed = ProviderType.LOCAL_OFFLINE.defaultModel
            )
        }

        val requiresVision = messages.any { !it.imageBase64.isNullOrBlank() }
        val candidates = selectProviderCandidates(settings, requiresVision)
        var lastError: LlmProviderException? = null

        for (candidate in candidates) {
            val scoped = settings.copy(
                provider = candidate,
                apiKey = settings.effectiveApiKey(candidate),
                baseUrl = settings.effectiveBaseUrl(candidate),
                model = settings.effectiveModel(candidate)
            )
            try {
                return dispatchSingleProvider(candidate, messages, tools, scoped, onToken)
            } catch (e: LlmProviderException) {
                lastError = e
                val shouldTryNext = settings.fallbackEnabled &&
                    candidates.size > 1 &&
                    (e.retryable || e.statusCode == 401 || e.statusCode == 403 || e.statusCode == 404 || e.statusCode == 429)
                if (!shouldTryNext) throw e
            }
        }

        throw lastError ?: LlmProviderException(
            statusCode = 0,
            message = "No compatible AI provider is currently available.",
            retryable = true
        )
    }

    override suspend fun testConnection(settings: AiSettings): Result<String> {
        return when (settings.provider) {
            ProviderType.GEMINI -> geminiClient.testConnection(settings)
            ProviderType.GROQ,
            ProviderType.OPENROUTER,
            ProviderType.OPENAI_COMPATIBLE,
            ProviderType.OLLAMA -> openAiCompatClient.testConnection(settings)
            ProviderType.LOCAL_OFFLINE -> Result.success(
                "Offline Assistant is ready — no API key required."
            )
        }
    }

    private suspend fun dispatchSingleProvider(
        provider: ProviderType,
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        scopedSettings: AiSettings,
        onToken: ((String) -> Unit)?
    ): LlmResponse = when (provider) {
        ProviderType.GEMINI -> geminiClient.complete(messages, tools, scopedSettings, onToken)
        ProviderType.GROQ,
        ProviderType.OPENROUTER,
        ProviderType.OPENAI_COMPATIBLE,
        ProviderType.OLLAMA -> openAiCompatClient.complete(messages, tools, scopedSettings, onToken)
        ProviderType.LOCAL_OFFLINE -> LlmResponse(
            text = "Running in offline router mode.",
            rawFinishReason = "LOCAL",
            providerUsed = ProviderType.LOCAL_OFFLINE,
            modelUsed = ProviderType.LOCAL_OFFLINE.defaultModel
        )
    }

    internal fun selectProviderCandidates(
        settings: AiSettings,
        requiresVision: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<ProviderType> {
        val primary = settings.provider
        if (!settings.fallbackEnabled) return listOf(primary)

        val healthMap = com.ansu.ai.core.metrics.RuntimeMetrics.currentSnapshot().providerHealth

        fun isConfiguredAndCompatible(provider: ProviderType): Boolean {
            if (provider == ProviderType.LOCAL_OFFLINE) return false
            if (provider.requiresApiKey && settings.effectiveApiKey(provider).isBlank()) return false
            if (requiresVision) {
                val model = settings.effectiveModel(provider)
                if (!com.ansu.ai.core.model.modelSupportsVision(provider, model)) return false
            }
            return true
        }

        val orderedUnique = LinkedHashSet<ProviderType>()
        if (isConfiguredAndCompatible(primary)) orderedUnique.add(primary)
        for (p in settings.fallbackOrder) {
            if (isConfiguredAndCompatible(p)) orderedUnique.add(p)
        }
        if (orderedUnique.isEmpty()) return listOf(primary)

        val healthy = mutableListOf<ProviderType>()
        val coolingDown = mutableListOf<ProviderType>()
        for (p in orderedUnique) {
            val until = healthMap[p]?.rateLimitedUntilMs ?: 0L
            if (until > nowMs) {
                coolingDown.add(p)
            } else {
                healthy.add(p)
            }
        }

        // Prefer primary first when healthy; order remaining healthy fallbacks by lowest measured latency.
        val sortedFallbacks = healthy
            .filter { it != primary }
            .sortedBy { healthMap[it]?.lastLatencyMs ?: Long.MAX_VALUE }

        val result = mutableListOf<ProviderType>()
        if (primary in healthy) result.add(primary)
        result.addAll(sortedFallbacks)
        if (result.isEmpty()) {
            // All candidates are in rate-limit cooldown — try the one whose cooldown expires earliest.
            result.addAll(coolingDown.sortedBy { healthMap[it]?.rateLimitedUntilMs ?: Long.MAX_VALUE })
        }
        return result
    }
}

private data class SseStreamResult(
    val statusCode: Int,
    val retryAfterMs: Long,
    val streamedText: String,
    val rawBody: String
)

private suspend fun executeRequest(
    client: OkHttpClient,
    request: Request,
    secretToRedact: String
): Triple<Int, String, Long> = suspendCancellableCoroutine { cont ->
    val call = client.newCall(request)
    cont.invokeOnCancellation { call.cancel() }

    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                val safeMsg = sanitizeSecret(e.message ?: "Network request failed", secretToRedact)
                cont.resumeWithException(IOException(safeMsg, e))
            }
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { res ->
                val retryAfterMs = parseRetryAfterMs(res.header("Retry-After"))
                val body = try {
                    res.body?.string().orEmpty()
                } catch (e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IOException(sanitizeSecret(e.message ?: "Failed reading response", secretToRedact), e)
                        )
                    }
                    return
                }
                if (cont.isActive) {
                    cont.resume(Triple(res.code, body, retryAfterMs))
                }
            }
        }
    })
}

private suspend fun executeStreamingRequest(
    client: OkHttpClient,
    request: Request,
    secretToRedact: String,
    startMs: Long,
    extractDelta: (String) -> String,
    onToken: (String) -> Unit
): SseStreamResult = suspendCancellableCoroutine { cont ->
    val call = client.newCall(request)
    cont.invokeOnCancellation { call.cancel() }

    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                val safeMsg = sanitizeSecret(e.message ?: "Network request failed", secretToRedact)
                cont.resumeWithException(IOException(safeMsg, e))
            }
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { res ->
                val retryAfterMs = parseRetryAfterMs(res.header("Retry-After"))
                val contentType = res.header("Content-Type").orEmpty()
                val body = res.body
                if (res.code !in 200..299 || !contentType.contains("text/event-stream", ignoreCase = true)) {
                    val raw = try {
                        body?.string().orEmpty()
                    } catch (e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWithException(
                                IOException(sanitizeSecret(e.message ?: "Failed reading response", secretToRedact), e)
                            )
                        }
                        return
                    }
                    if (cont.isActive) {
                        cont.resume(SseStreamResult(res.code, retryAfterMs, "", raw))
                    }
                    return
                }

                val accumulated = StringBuilder()
                val rawFallback = StringBuilder()
                var ttftRecorded = false

                try {
                    val source = body?.byteStream()?.bufferedReader(Charsets.UTF_8)
                    if (source != null) {
                        source.useLines { lines ->
                            for (line in lines) {
                                if (!cont.isActive) break
                                val trimmed = line.trim()
                                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                                if (trimmed.startsWith("data:")) {
                                    val data = trimmed.removePrefix("data:").trim()
                                    if (data == "[DONE]" || data.isEmpty()) continue
                                    val delta = extractDelta(data)
                                    if (delta.isNotEmpty()) {
                                        if (!ttftRecorded) {
                                            ttftRecorded = true
                                            com.ansu.ai.core.metrics.RuntimeMetrics.recordLlmTtft(
                                                (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                                            )
                                        }
                                        accumulated.append(delta)
                                        onToken(delta)
                                    }
                                } else {
                                    rawFallback.appendLine(line)
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (cont.isActive) {
                        if (accumulated.isNotEmpty()) {
                            cont.resume(SseStreamResult(res.code, retryAfterMs, accumulated.toString(), rawFallback.toString()))
                        } else {
                            cont.resumeWithException(
                                IOException(sanitizeSecret(e.message ?: "Stream interrupted", secretToRedact), e)
                            )
                        }
                    }
                    return
                }

                if (cont.isActive) {
                    cont.resume(SseStreamResult(res.code, retryAfterMs, accumulated.toString(), rawFallback.toString()))
                }
            }
        }
    })
}

internal fun extractGeminiSseDelta(data: String): String = runCatching {
    val root = llmJson.parseToJsonElement(data).jsonObject
    val parts = root["candidates"]?.jsonArray
        ?.firstOrNull()?.jsonObject
        ?.get("content")?.jsonObject
        ?.get("parts")?.jsonArray
        ?: return@runCatching ""
    buildString {
        for (part in parts) {
            val text = part.jsonObject["text"]?.jsonPrimitive?.contentOrNull
            if (!text.isNullOrEmpty()) append(text)
        }
    }
}.getOrDefault("")

internal fun extractOpenAiSseDelta(data: String): String = runCatching {
    val root = llmJson.parseToJsonElement(data).jsonObject
    val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@runCatching ""
    val deltaContent = choice["delta"]?.jsonObject?.get("content")
    when (deltaContent) {
        is JsonPrimitive -> deltaContent.contentOrNull.orEmpty()
        is JsonArray -> deltaContent.mapNotNull { item ->
            runCatching { item.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.joinToString("")
        else -> ""
    }
}.getOrDefault("")

internal fun parseRetryAfterMs(headerValue: String?): Long {
    val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
    val seconds = raw.toLongOrNull() ?: return 0L
    return (seconds.coerceIn(0L, 300L)) * 1000L
}

private fun parseSchemaObject(rawSchema: String): JsonObject {
    if (rawSchema.isBlank()) {
        return buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
    }
    return runCatching {
        llmJson.parseToJsonElement(rawSchema).jsonObject
    }.getOrElse {
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
    }
}

private fun parseJsonObjectOrEmpty(raw: String): JsonObject {
    if (raw.isBlank()) return JsonObject(emptyMap())
    return runCatching {
        llmJson.parseToJsonElement(raw).jsonObject
    }.getOrElse {
        JsonObject(emptyMap())
    }
}

private fun extractApiError(
    statusCode: Int,
    body: String,
    providerName: String,
    secretToRedact: String
): String {
    val parsedMessage = runCatching {
        val root = llmJson.parseToJsonElement(body).jsonObject
        val err = root["error"]
        when (err) {
            is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull
            is JsonPrimitive -> err.contentOrNull
            else -> root["message"]?.jsonPrimitive?.contentOrNull
        }
    }.getOrNull()

    val base = when (statusCode) {
        401, 403 -> "$providerName rejected the API key ($statusCode)."
        404 -> "$providerName model or endpoint was not found (404)."
        429 -> "$providerName rate limit reached (429). Please wait a moment and try again."
        in 500..599 -> "$providerName is temporarily unavailable ($statusCode)."
        else -> "$providerName request failed (HTTP $statusCode)."
    }

    val detail = parsedMessage?.trim()?.take(220)
    val combined = if (!detail.isNullOrBlank()) "$base $detail" else base
    return sanitizeSecret(combined, secretToRedact)
}

private fun sanitizeSecret(text: String, secret: String): String {
    var result = text
    if (secret.length >= 6) {
        result = result.replace(secret, "[REDACTED]")
    }
    result = result.replace(Regex("key=[^&\\s]+"), "key=[REDACTED]")
    result = result.replace(Regex("Bearer\\s+[^\\s]+", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
    return result
}
