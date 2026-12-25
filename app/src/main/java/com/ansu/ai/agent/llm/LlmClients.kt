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
import java.net.URLEncoder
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
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(45, TimeUnit.SECONDS)
    .writeTimeout(20, TimeUnit.SECONDS)
    .callTimeout(60, TimeUnit.SECONDS)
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
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Google Gemini REST API client (`generateContent`) supporting system instructions,
 * multi-turn history, function calling (`functionDeclarations` / `functionCall` /
 * `functionResponse`), and vision images (`inlineData` JPEG base64).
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
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val url = "$baseUrl/models/$model:generateContent?key=$encodedKey"

        val requestBodyJson = buildRequestPayload(messages, tools)
        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .post(requestBodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val (code, body) = executeRequest(okHttpClient, request, apiKey)
        if (code !in 200..299) {
            throw LlmProviderException(
                statusCode = code,
                message = extractApiError(code, body, "Gemini", apiKey)
            )
        }

        val parsed = parseResponse(body, model)
        if (parsed.text.isNotEmpty()) {
            onToken?.invoke(parsed.text)
        }
        parsed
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
        val payload = buildRequestPayload(messages, tools, model)

        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (apiKey.isNotBlank()) {
            requestBuilder.addHeader("Authorization", "Bearer $apiKey")
        }

        if (activeProvider == ProviderType.OPENROUTER || url.contains("openrouter.ai", ignoreCase = true)) {
            requestBuilder.addHeader("HTTP-Referer", "https://github.com/shandilyaa349-cmd/ansu-ai")
            requestBuilder.addHeader("X-Title", "Ansu AI")
        }

        val (code, body) = try {
            executeRequest(okHttpClient, requestBuilder.build(), apiKey)
        } catch (e: IOException) {
            val hint = if (activeProvider == ProviderType.OLLAMA) {
                " Cannot reach Ollama at $url — verify it is running and reachable from this device."
            } else {
                ""
            }
            throw LlmProviderException(
                statusCode = 0,
                message = "${sanitizeSecret(e.message ?: "Network error", apiKey)}$hint",
                retryable = true,
                cause = e
            )
        }

        if (code !in 200..299) {
            throw LlmProviderException(
                statusCode = code,
                message = extractApiError(code, body, activeProvider.displayName, apiKey)
            )
        }

        val parsed = parseResponse(body, activeProvider, model)
        if (parsed.text.isNotEmpty()) {
            onToken?.invoke(parsed.text)
        }
        parsed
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
        model: String
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("temperature", 0.2)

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
        return when (settings.provider) {
            ProviderType.GEMINI -> geminiClient.complete(messages, tools, settings, onToken)
            ProviderType.GROQ,
            ProviderType.OPENROUTER,
            ProviderType.OPENAI_COMPATIBLE,
            ProviderType.OLLAMA -> openAiCompatClient.complete(messages, tools, settings, onToken)
            ProviderType.LOCAL_OFFLINE -> LlmResponse(
                text = "Running in offline router mode.",
                rawFinishReason = "LOCAL",
                providerUsed = ProviderType.LOCAL_OFFLINE,
                modelUsed = ProviderType.LOCAL_OFFLINE.defaultModel
            )
        }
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
}

private suspend fun executeRequest(
    client: OkHttpClient,
    request: Request,
    secretToRedact: String
): Pair<Int, String> = suspendCancellableCoroutine { cont ->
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
                    cont.resume(res.code to body)
                }
            }
        }
    })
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
