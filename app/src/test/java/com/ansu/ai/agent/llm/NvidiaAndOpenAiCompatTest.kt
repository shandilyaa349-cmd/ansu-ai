package com.ansu.ai.agent.llm

import com.ansu.ai.core.metrics.RuntimeMetrics
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.ProviderType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class NvidiaAndOpenAiCompatTest {

    private class FakeRequest(
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private class FakeResponse(
        val statusCode: Int,
        val contentType: String,
        val body: String,
        val statusText: String = when (statusCode) {
            200 -> "OK"
            401 -> "Unauthorized"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            503 -> "Service Unavailable"
            else -> "Response"
        }
    )

    private class LoopbackServer(private val handler: (FakeRequest) -> FakeResponse) {
        private val running = AtomicBoolean(true)
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        init {
            pool.execute {
                while (running.get()) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    pool.execute {
                        client.use { conn ->
                            runCatching {
                                val input = BufferedInputStream(conn.getInputStream())
                                val headerBytes = ArrayList<Byte>(512)
                                var state = 0
                                while (true) {
                                    val b = input.read()
                                    if (b == -1) break
                                    headerBytes.add(b.toByte())
                                    state = when {
                                        state == 0 && b == '\r'.code -> 1
                                        state == 1 && b == '\n'.code -> 2
                                        state == 2 && b == '\r'.code -> 3
                                        state == 3 && b == '\n'.code -> 4
                                        b == '\r'.code -> 1
                                        else -> 0
                                    }
                                    if (state == 4) break
                                }
                                val rawHeaders = String(headerBytes.toByteArray(), Charsets.UTF_8)
                                val lines = rawHeaders.split("\r\n").filter { it.isNotEmpty() }
                                if (lines.isEmpty()) return@runCatching
                                val requestLine = lines.first().split(" ")
                                val path = requestLine.getOrNull(1).orEmpty()
                                val headers = LinkedHashMap<String, String>()
                                for (line in lines.drop(1)) {
                                    val idx = line.indexOf(':')
                                    if (idx > 0) {
                                        headers[line.substring(0, idx).trim().lowercase()] =
                                            line.substring(idx + 1).trim()
                                    }
                                }
                                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                                val bodyBuf = ByteArray(contentLength)
                                var read = 0
                                while (read < contentLength) {
                                    val n = input.read(bodyBuf, read, contentLength - read)
                                    if (n <= 0) break
                                    read += n
                                }
                                val resp = handler(FakeRequest(path, headers, String(bodyBuf, 0, read, Charsets.UTF_8)))
                                val respBytes = resp.body.toByteArray(Charsets.UTF_8)
                                val out = conn.getOutputStream()
                                val head = buildString {
                                    append("HTTP/1.1 ${resp.statusCode} ${resp.statusText}\r\n")
                                    append("Content-Type: ${resp.contentType}\r\n")
                                    append("Content-Length: ${respBytes.size}\r\n")
                                    append("Connection: close\r\n")
                                    append("\r\n")
                                }.toByteArray(Charsets.UTF_8)
                                out.write(head)
                                out.write(respBytes)
                                out.flush()
                            }
                        }
                    }
                }
            }
        }

        fun stop() {
            running.set(false)
            runCatching { socket.close() }
            pool.shutdownNow()
        }
    }

    private var server: LoopbackServer? = null
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        RuntimeMetrics.reset()
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
        RuntimeMetrics.reset()
    }

    private fun startLoopbackServer(handler: (FakeRequest) -> FakeResponse): String {
        server?.stop()
        return LoopbackServer(handler).also { server = it }.baseUrl
    }

    @Test
    fun defaultOkHttpClientHas30sConnectAnd120sReadTimeouts() {
        val client = createDefaultLlmOkHttpClient()
        assertEquals(30_000, client.connectTimeoutMillis)
        assertEquals(120_000, client.readTimeoutMillis)
        assertEquals(30_000, client.writeTimeoutMillis)
        assertEquals(150_000, client.callTimeoutMillis)
    }

    @Test
    fun nvidiaProviderDefaultsAndUrlNormalizationNeverDuplicateV1() {
        assertEquals("https://integrate.api.nvidia.com/v1", ProviderType.NVIDIA.defaultBaseUrl)
        assertEquals("thinkingmachines/inkling-2-mini", ProviderType.NVIDIA.defaultModel)
        assertTrue(ProviderType.NVIDIA.requiresApiKey)

        val client = OpenAiCompatClient()
        val expected = "https://integrate.api.nvidia.com/v1/chat/completions"

        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1/", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1/v1", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1/chat/completions", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1/v1/chat/completions/", ProviderType.NVIDIA))
        assertEquals(expected, client.resolveChatCompletionsUrl("https://integrate.api.nvidia.com/v1", ProviderType.OPENAI_COMPATIBLE))

        // Preserve existing OpenAI / Groq / OpenRouter / Ollama integrations.
        assertEquals("https://api.openai.com/v1/chat/completions", client.resolveChatCompletionsUrl("https://api.openai.com/v1", ProviderType.OPENAI_COMPATIBLE))
        assertEquals("https://api.openai.com/v1/chat/completions", client.resolveChatCompletionsUrl("https://api.openai.com", ProviderType.OPENAI_COMPATIBLE))
        assertEquals("https://api.groq.com/openai/v1/chat/completions", client.resolveChatCompletionsUrl("https://api.groq.com/openai/v1", ProviderType.GROQ))
        assertEquals("https://openrouter.ai/api/v1/chat/completions", client.resolveChatCompletionsUrl("https://openrouter.ai/api/v1", ProviderType.OPENROUTER))
        assertEquals("http://127.0.0.1:11434/v1/chat/completions", client.resolveChatCompletionsUrl("http://127.0.0.1:11434", ProviderType.OLLAMA))
    }

    @Test
    fun testConnectionUsesStreamFalseMaxTokens128ReasoningLowAndBearerHeader() = runTest {
        var capturedPath = ""
        var capturedAuth = ""
        var capturedBody = ""

        val base = startLoopbackServer { req ->
            capturedPath = req.path
            capturedAuth = req.headers["authorization"].orEmpty()
            capturedBody = req.body
            FakeResponse(
                statusCode = 200,
                contentType = "application/json",
                body = """
                    {
                      "choices": [{
                        "index": 0,
                        "finish_reason": "stop",
                        "message": {
                          "role": "assistant",
                          "reasoning_content": "User asked for OK.",
                          "content": "OK"
                        }
                      }]
                    }
                """.trimIndent()
            )
        }

        val client = OpenAiCompatClient(maxRetries = 1, initialBackoffMs = 10L)
        val settings = AiSettings(
            provider = ProviderType.NVIDIA,
            apiKey = "nvapi-test-secret-123456",
            baseUrl = "$base/v1",
            model = "thinkingmachines/inkling-2-mini"
        )

        val result = client.testConnection(settings)
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals("/v1/chat/completions", capturedPath)
        assertEquals("Bearer nvapi-test-secret-123456", capturedAuth)

        val parsed = json.parseToJsonElement(capturedBody).jsonObject
        assertEquals("thinkingmachines/inkling-2-mini", parsed["model"]?.jsonPrimitive?.content)
        assertFalse("testConnection must NOT set stream=true", parsed["stream"]?.jsonPrimitive?.boolean == true)
        assertEquals(128, parsed["max_tokens"]?.jsonPrimitive?.int)
        assertEquals("low", parsed["reasoning_effort"]?.jsonPrimitive?.content)
        assertTrue(result.getOrNull().orEmpty().contains("OK"))
    }

    @Test
    fun testConnectionNeverFakesSuccessOnEmptyReply() = runTest {
        val base = startLoopbackServer {
            FakeResponse(
                statusCode = 200,
                contentType = "application/json",
                body = """{"choices":[{"message":{"role":"assistant","content":""},"finish_reason":"stop"}]}"""
            )
        }
        val client = OpenAiCompatClient(maxRetries = 0)
        val result = client.testConnection(
            AiSettings(
                provider = ProviderType.NVIDIA,
                apiKey = "nvapi-test-secret-123456",
                baseUrl = "$base/v1",
                model = "thinkingmachines/inkling-2-mini"
            )
        )
        assertTrue("Expected failure on empty response", result.isFailure)
    }

    @Test
    fun sseStreamingSeparatesReasoningContentFromFinalAnswer() = runTest {
        var capturedBody = ""
        val base = startLoopbackServer { req ->
            capturedBody = req.body
            val sse = buildString {
                appendLine(": keepalive")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"reasoning_content":"Thinking step 1. "}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"reasoning_content":"Step 2."}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"content":"Final "}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"content":"answer!"}}]}""")
                appendLine()
                appendLine("data: [DONE]")
                appendLine()
            }
            FakeResponse(
                statusCode = 200,
                contentType = "text/event-stream; charset=utf-8",
                body = sse
            )
        }

        val streamedTokens = mutableListOf<String>()
        val client = OpenAiCompatClient(maxRetries = 1, initialBackoffMs = 10L)
        val response = client.complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Say hi")),
            tools = emptyList(),
            settings = AiSettings(
                provider = ProviderType.NVIDIA,
                apiKey = "nvapi-test-secret-123456",
                baseUrl = "$base/v1",
                model = "thinkingmachines/inkling-2-mini"
            ),
            onToken = { streamedTokens.add(it) }
        )

        val parsedReq = json.parseToJsonElement(capturedBody).jsonObject
        assertTrue(parsedReq["stream"]?.jsonPrimitive?.boolean == true)
        assertEquals("low", parsedReq["reasoning_effort"]?.jsonPrimitive?.content)

        // Reasoning must NEVER leak into streamed onToken callbacks or final text!
        assertEquals(listOf("Final ", "answer!"), streamedTokens)
        assertEquals("Final answer!", response.text)
        assertEquals("Thinking step 1. Step 2.", response.reasoningContent)
    }

    @Test
    fun retriesTemporaryFailuresWithExponentialBackoffAndStopsOn401() = runTest {
        val transientAttempts = AtomicInteger(0)
        val base1 = startLoopbackServer {
            when (transientAttempts.incrementAndGet()) {
                1 -> FakeResponse(503, "application/json", """{"error":{"message":"Service busy"}}""")
                2 -> FakeResponse(429, "application/json", """{"error":{"message":"Rate limit"}}""")
                else -> FakeResponse(
                    200,
                    "application/json",
                    """{"choices":[{"message":{"role":"assistant","content":"Recovered!"},"finish_reason":"stop"}]}"""
                )
            }
        }

        val client = OpenAiCompatClient(maxRetries = 2, initialBackoffMs = 10L)
        val recovered = client.complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Ping")),
            tools = emptyList(),
            settings = AiSettings(
                provider = ProviderType.NVIDIA,
                apiKey = "nvapi-secret-xyz",
                baseUrl = "$base1/v1",
                model = "thinkingmachines/inkling-2-mini"
            )
        )
        assertEquals(3, transientAttempts.get())
        assertEquals("Recovered!", recovered.text)

        // Now verify HTTP 401 plain-text NVIDIA error does NOT retry and surfaces exact message safely.
        val authAttempts = AtomicInteger(0)
        val base2 = startLoopbackServer {
            authAttempts.incrementAndGet()
            FakeResponse(401, "text/plain", "Unauthorized access")
        }
        val authFail = client.testConnection(
            AiSettings(
                provider = ProviderType.NVIDIA,
                apiKey = "nvapi-secret-xyz",
                baseUrl = "$base2/v1",
                model = "thinkingmachines/inkling-2-mini"
            )
        )
        assertTrue(authFail.isFailure)
        assertEquals(1, authAttempts.get())
        val errMsg = authFail.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected HTTP 401 in '$errMsg'", errMsg.contains("HTTP 401"))
        assertTrue("Expected server message in '$errMsg'", errMsg.contains("Unauthorized access"))
        assertFalse("API key must never appear in error message", errMsg.contains("nvapi-secret-xyz"))
    }

    @Test
    fun extractApiErrorHandlesNvidiaPlainTextAndRfc7807Detail() {
        val plain = extractApiError(401, "Unauthorized access", "NVIDIA NIM", "nvapi-abcdef")
        assertTrue(plain.contains("HTTP 401"))
        assertTrue(plain.contains("Unauthorized access"))

        val detail = extractApiError(404, """{"title":"Not Found","detail":"Function not found"}""", "NVIDIA NIM", "nvapi-abcdef")
        assertTrue(detail.contains("HTTP 404"))
        assertTrue(detail.contains("Function not found"))

        val leaked = extractApiError(403, "Bad Bearer nvapi-abcdef123456", "NVIDIA NIM", "nvapi-abcdef123456")
        assertFalse(leaked.contains("nvapi-abcdef123456"))
        assertTrue(leaked.contains("[REDACTED]"))
    }

    @Test
    fun nonStreamingParseResponseKeepsReasoningSeparate() {
        val body = """
            {
              "choices": [{
                "finish_reason": "stop",
                "message": {
                  "role": "assistant",
                  "reasoning_content": "Internal chain of thought",
                  "content": "42"
                }
              }]
            }
        """.trimIndent()
        val parsed = OpenAiCompatClient().parseResponse(body, ProviderType.NVIDIA, "thinkingmachines/inkling-2-mini")
        assertEquals("42", parsed.text)
        assertEquals("Internal chain of thought", parsed.reasoningContent)

        val noReasoning = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Hi"}}]}"""
        assertNull(OpenAiCompatClient().parseResponse(noReasoning, ProviderType.GROQ, "openai/gpt-oss-120b").reasoningContent)
    }

    @Test
    fun exponentialBackoffRespectsRetryAfterAndCaps() {
        assertEquals(800L, OpenAiCompatClient.computeRetryDelayMs(attempt = 0, retryAfterMs = 0L, initialBackoffMs = 800L))
        assertEquals(1600L, OpenAiCompatClient.computeRetryDelayMs(attempt = 1, retryAfterMs = 0L, initialBackoffMs = 800L))
        assertEquals(3200L, OpenAiCompatClient.computeRetryDelayMs(attempt = 2, retryAfterMs = 0L, initialBackoffMs = 800L))
        assertEquals(10_000L, OpenAiCompatClient.computeRetryDelayMs(attempt = 10, retryAfterMs = 0L, initialBackoffMs = 800L))
        assertEquals(5_000L, OpenAiCompatClient.computeRetryDelayMs(attempt = 0, retryAfterMs = 5_000L, initialBackoffMs = 800L))
    }
}
