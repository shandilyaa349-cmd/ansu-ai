package com.ansu.ai

import android.view.accessibility.AccessibilityEvent
import com.ansu.ai.accessibility.ScreenControllerHolder
import com.ansu.ai.agent.llm.OpenAiCompatClient
import com.ansu.ai.agent.llm.extractOpenAiSseDeltaParts
import com.ansu.ai.agent.orchestrator.AgentOrchestrator
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.core.metrics.RuntimeMetrics
import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ExecutionSpeedMode
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.LlmResponse
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.PhoneExecutor
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.StepStatus
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.UiNodeInfo
import com.ansu.ai.core.model.VoiceSessionState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
class CoreReliabilityTest {

    private class RawLoopbackServer(
        private val writer: (attempt: Int, path: String, body: String, conn: java.net.Socket) -> Unit
    ) {
        private val running = AtomicBoolean(true)
        private val counter = AtomicInteger(0)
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
                                val path = lines.first().split(" ").getOrNull(1).orEmpty()
                                var contentLength = 0
                                for (line in lines.drop(1)) {
                                    val idx = line.indexOf(':')
                                    if (idx > 0 && line.substring(0, idx).trim().equals("content-length", true)) {
                                        contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                                    }
                                }
                                val bodyBuf = ByteArray(contentLength)
                                var read = 0
                                while (read < contentLength) {
                                    val n = input.read(bodyBuf, read, contentLength - read)
                                    if (n <= 0) break
                                    read += n
                                }
                                writer(counter.incrementAndGet(), path, String(bodyBuf, 0, read, Charsets.UTF_8), conn)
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

    private var server: RawLoopbackServer? = null

    @Before
    fun setUp() {
        RuntimeMetrics.reset()
        setHolderField("_currentSnapshot", MutableStateFlow<ScreenSnapshot?>(null))
        setHolderField("_lastEventTimestampMs", MutableStateFlow(0L))
        setHolderField("_foregroundPackage", MutableStateFlow(""))
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
        RuntimeMetrics.reset()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setHolderField(name: String, value: T) {
        val field = ScreenControllerHolder::class.java.getDeclaredField(name)
        field.isAccessible = true
        val flow = field.get(ScreenControllerHolder) as MutableStateFlow<Any?>
        val source = value as MutableStateFlow<Any?>
        flow.value = source.value
    }

    private fun settingsRepo(settings: AiSettings): SettingsRepository {
        val flow = MutableStateFlow(settings)
        return object : SettingsRepository {
            override val settings = flow
            override fun current() = flow.value
            override fun update(transform: (AiSettings) -> AiSettings) {
                flow.value = transform(flow.value)
            }
            override fun save(settings: AiSettings) {
                flow.value = settings
            }
            override fun resetToDefaults() {
                flow.value = AiSettings()
            }
        }
    }

    @Test
    fun voiceSessionStateContainsAllRequiredExplicitStates() {
        val names = VoiceSessionState.entries.map { it.name }.toSet()
        assertEquals(
            setOf("IDLE", "LISTENING", "PROCESSING", "SPEAKING", "STOPPED", "ERROR"),
            names
        )
    }

    @Test
    fun extractOpenAiSseDeltaPartsParsesFragmentedToolCalls() {
        val chunk1 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_abc","function":{"name":"open_","arguments":"{\"app\":"}}]}}]}"""
        val chunk2 = """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"app","arguments":"\"Chrome\"}"}}]}}]}"""
        val p1 = extractOpenAiSseDeltaParts(chunk1)
        val p2 = extractOpenAiSseDeltaParts(chunk2)

        assertEquals(1, p1.toolCallDeltas.size)
        assertEquals(0, p1.toolCallDeltas[0].index)
        assertEquals("call_abc", p1.toolCallDeltas[0].id)
        assertEquals("open_", p1.toolCallDeltas[0].name)
        assertEquals("""{"app":""", p1.toolCallDeltas[0].argumentsFragment)

        assertEquals(1, p2.toolCallDeltas.size)
        assertEquals("app", p2.toolCallDeltas[0].name)
        assertEquals(""""Chrome"}""", p2.toolCallDeltas[0].argumentsFragment)
    }

    @Test
    fun openAiCompatClientStreamsToolCallsAcrossMultipleSseChunks() = runTest {
        val srv = RawLoopbackServer { _, _, body, conn ->
            assertTrue("Expected stream:true even with tools", body.contains("\"stream\":true"))
            val sse = buildString {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"Opening \"}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"open_\",\"arguments\":\"{\\\"name\\\":\\\"Ch\"}}]}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"app\",\"arguments\":\"rome\\\"}\"}}]}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"call_2\",\"function\":{\"name\":\"scroll\",\"arguments\":\"{\\\"direction\\\":\\\"down\\\"}\"}}]}}]}\n\n")
                append("data: [DONE]\n\n")
            }
            val bytes = sse.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            conn.getOutputStream().apply {
                write(head.toByteArray(Charsets.UTF_8))
                write(bytes)
                flush()
            }
        }
        server = srv

        val client = OpenAiCompatClient(initialBackoffMs = 1L)
        val tokens = mutableListOf<String>()
        val tools = listOf(
            ToolDefinition(
                name = "open_app",
                description = "Open an app",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = """{"type":"object"}"""
            ),
            ToolDefinition(
                name = "scroll",
                description = "Scroll screen",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = """{"type":"object"}"""
            )
        )
        val settings = AiSettings(
            provider = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = srv.baseUrl,
            apiKey = "sk-test-" + "stream",
            model = "gpt-test"
        )
        val res = client.complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Open Chrome and scroll")),
            tools = tools,
            settings = settings,
            onToken = { tokens.add(it) }
        )

        assertEquals("Opening", res.text)
        assertEquals(listOf("Opening "), tokens)
        assertEquals(2, res.toolCalls.size)
        assertEquals("call_1", res.toolCalls[0].callId)
        assertEquals("open_app", res.toolCalls[0].toolName)
        assertEquals("""{"name":"Chrome"}""", res.toolCalls[0].argsJson)
        assertEquals("call_2", res.toolCalls[1].callId)
        assertEquals("scroll", res.toolCalls[1].toolName)
        assertEquals("""{"direction":"down"}""", res.toolCalls[1].argsJson)
    }

    @Test
    fun openAiCompatClientRetriesWhenSseToolCallJsonIsTruncatedByDisconnect() = runTest {
        val attempts = AtomicInteger(0)
        val srv = RawLoopbackServer { attempt, _, _, conn ->
            attempts.set(attempt)
            if (attempt == 1) {
                // Claim large Content-Length, send truncated tool call JSON, then close socket abruptly to force IOException.
                val partial = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_cut\",\"function\":{\"name\":\"open_app\",\"arguments\":\"{\\\"name\\\":\\\"Chr\"}}]}}]}\n\n"
                val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 4096\r\nConnection: close\r\n\r\n"
                conn.getOutputStream().apply {
                    write(head.toByteArray(Charsets.UTF_8))
                    write(partial.toByteArray(Charsets.UTF_8))
                    flush()
                }
            } else {
                val sse = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_ok\",\"function\":{\"name\":\"open_app\",\"arguments\":\"{\\\"name\\\":\\\"Chrome\\\"}\"}}]}}]}\n\ndata: [DONE]\n\n"
                val bytes = sse.toByteArray(Charsets.UTF_8)
                val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                conn.getOutputStream().apply {
                    write(head.toByteArray(Charsets.UTF_8))
                    write(bytes)
                    flush()
                }
            }
        }
        server = srv

        val client = OpenAiCompatClient(initialBackoffMs = 1L)
        val settings = AiSettings(
            provider = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = srv.baseUrl,
            apiKey = "sk-test-" + "retry",
            model = "gpt-test"
        )
        val res = client.complete(
            messages = listOf(LlmChatMessage(role = "user", content = "Open Chrome")),
            tools = listOf(
                ToolDefinition(
                    name = "open_app",
                    description = "Open app",
                    agentRole = AgentRole.PHONE,
                    riskLevel = RiskLevel.LOW,
                    parametersJsonSchema = """{"type":"object"}"""
                )
            ),
            settings = settings,
            onToken = { }
        )

        assertEquals(2, attempts.get())
        assertEquals(1, res.toolCalls.size)
        assertEquals("call_ok", res.toolCalls[0].callId)
        assertEquals("""{"name":"Chrome"}""", res.toolCalls[0].argsJson)
    }

    @Test
    fun orchestratorFastPathFailureNeverReportsSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "dummy-key-" + "fastfail",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            speedMode = ExecutionSpeedMode.AUTO,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("NonExistentApp") } returns ToolExecutionResult(
            callId = "fail_1",
            toolName = "open_app",
            success = false,
            error = "Could not find an installed app matching 'NonExistentApp'."
        )
        val llm = mockk<LlmProviderClient>(relaxed = true)
        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(
                screenController = mockk(relaxed = true),
                phoneExecutor = phone,
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = null
            ),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        val events = mutableListOf<AgentEvent>()
        val collectJob = launch(dispatcher) { orchestrator.events.collect { events.add(it) } }
        orchestrator.submitCommand("Open NonExistentApp")
        testScheduler.advanceUntilIdle()
        collectJob.cancel()

        assertTrue("Expected ErrorEvent", events.any { it is AgentEvent.ErrorEvent })
        assertFalse("Must never emit Completed on failed action", events.any { it is AgentEvent.Completed })
        assertEquals(AssistantState.ERROR, orchestrator.state.value)
        assertTrue(orchestrator.steps.value.any { it.title == "Verify" && it.status == StepStatus.FAILED })
    }

    @Test
    fun orchestratorOfflineFailureNeverReportsSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.LOCAL_OFFLINE,
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            speedMode = ExecutionSpeedMode.DEEP,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("MissingApp") } returns ToolExecutionResult(
            callId = "fail_off",
            toolName = "open_app",
            success = false,
            error = "App not installed."
        )
        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(
                screenController = mockk(relaxed = true),
                phoneExecutor = phone,
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = null
            ),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        val events = mutableListOf<AgentEvent>()
        val collectJob = launch(dispatcher) { orchestrator.events.collect { events.add(it) } }
        orchestrator.submitCommand("Open MissingApp")
        testScheduler.advanceUntilIdle()
        collectJob.cancel()

        assertTrue(events.any { it is AgentEvent.ErrorEvent })
        assertFalse(events.any { it is AgentEvent.Completed })
        assertEquals(AssistantState.ERROR, orchestrator.state.value)
    }

    @Test
    fun orchestratorStuckLoopAbortReportsErrorNeverCompleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "dummy-key-" + "stuck",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            speedMode = ExecutionSpeedMode.DEEP,
            voiceEnabled = false,
            continuousScreenWatch = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("BrokenApp") } returns ToolExecutionResult(
            callId = "s",
            toolName = "open_app",
            success = false,
            error = "Launch failed."
        )
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse = LlmResponse(
                text = "",
                toolCalls = listOf(
                    ToolCallRequest(
                        callId = "stuck_call",
                        requestId = "",
                        toolName = "open_app",
                        argsJson = """{"name":"BrokenApp"}"""
                    )
                )
            )
            override suspend fun testConnection(settings: AiSettings) = Result.success("ok")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(
                screenController = mockk(relaxed = true),
                phoneExecutor = phone,
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = null
            ),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        val events = mutableListOf<AgentEvent>()
        val collectJob = launch(dispatcher) { orchestrator.events.collect { events.add(it) } }
        orchestrator.submitCommand("Try opening BrokenApp repeatedly")
        testScheduler.advanceUntilIdle()
        collectJob.cancel()

        assertTrue(events.any { it is AgentEvent.ErrorEvent })
        assertFalse(events.any { it is AgentEvent.Completed })
        assertEquals(AssistantState.ERROR, orchestrator.state.value)
        assertTrue(orchestrator.steps.value.any { it.title == "Stuck-loop stop" && it.status == StepStatus.FAILED })
    }

    @Test
    fun orchestratorClearsAnnotationsOnPauseTakeoverAndCancel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val overlay = mockk<OverlayController>(relaxed = true)
        val gate = CompletableDeferred<LlmResponse>()
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse = gate.await()
            override suspend fun testConnection(settings: AiSettings) = Result.success("ok")
        }
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "dummy-key-" + "pause",
            speedMode = ExecutionSpeedMode.DEEP,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(
                screenController = mockk(relaxed = true),
                phoneExecutor = mockk(relaxed = true),
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = overlay
            ),
            safetyGuardian = SafetyGuardian(),
            overlayController = overlay,
            scope = scope
        )

        val runJob = launch(dispatcher) { orchestrator.submitCommand("Analyze my screen deeply") }
        testScheduler.advanceTimeBy(100L)
        testScheduler.runCurrent()

        orchestrator.pauseTask()
        orchestrator.manualTakeover("user touch")
        orchestrator.cancel()
        gate.complete(LlmResponse(text = "done"))
        testScheduler.advanceUntilIdle()
        runJob.cancel()

        verify(atLeast = 3) { overlay.clearAnnotations() }
    }

    @Test
    fun screenControllerHolderDetectsStaleSnapshotsAndForegroundUpdates() {
        // No snapshot -> stale
        assertTrue(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 10_000L))

        // Fresh snapshot with no newer events -> not stale
        setHolderField(
            "_currentSnapshot",
            MutableStateFlow<ScreenSnapshot?>(
                ScreenSnapshot(
                    packageName = "com.android.chrome",
                    activityName = "Main",
                    timestampMs = 10_000L,
                    width = 1080,
                    height = 2400,
                    nodes = emptyList(),
                    summary = "Chrome"
                )
            )
        )
        assertFalse(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 12_000L))

        // Older than maxAgeMs -> stale
        assertTrue(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 15_000L))

        // Newer window state change -> updates foregroundPackage and marks snapshot stale
        ScreenControllerHolder.onWindowEvent(
            eventPackage = "com.google.android.youtube",
            eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            nowMs = 11_000L
        )
        assertEquals("com.google.android.youtube", ScreenControllerHolder.foregroundPackage.value)
        assertTrue(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 12_000L))

        // Content change event after a newer snapshot also marks it stale without wiping foregroundPackage
        setHolderField(
            "_currentSnapshot",
            MutableStateFlow<ScreenSnapshot?>(
                ScreenSnapshot(
                    packageName = "com.google.android.youtube",
                    activityName = "Home",
                    timestampMs = 12_000L,
                    width = 1080,
                    height = 2400,
                    nodes = emptyList(),
                    summary = "YouTube"
                )
            )
        )
        assertFalse(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 12_500L))
        ScreenControllerHolder.onWindowEvent(
            eventPackage = "com.google.android.youtube",
            eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            nowMs = 12_100L
        )
        assertEquals("com.google.android.youtube", ScreenControllerHolder.foregroundPackage.value)
        assertTrue(ScreenControllerHolder.isSnapshotStale(maxAgeMs = 4000L, nowMs = 12_500L))
    }

    @Test
    fun findBestVideoResultNodeSkipsChromeAndAdsAndPicksFirstVideo() {
        val chromeOnly = ScreenSnapshot(
            packageName = "com.google.android.youtube",
            width = 1080,
            height = 2400,
            nodes = listOf(
                UiNodeInfo(index = 0, text = "YouTube", left = 40, top = 80, right = 300, bottom = 160, isClickable = true),
                UiNodeInfo(index = 1, contentDescription = "Search YouTube", left = 800, top = 80, right = 920, bottom = 160, isClickable = true),
                UiNodeInfo(index = 2, text = "Shorts", left = 220, top = 2200, right = 420, bottom = 2320, isClickable = true),
                UiNodeInfo(index = 3, text = "Sponsored - Install Music App", left = 0, top = 400, right = 1080, bottom = 800, isClickable = true)
            )
        )
        assertNull(ToolRegistry.findBestVideoResultNode(chromeOnly, listOf("arijit")))

        val withResults = chromeOnly.copy(
            nodes = chromeOnly.nodes + listOf(
                UiNodeInfo(
                    index = 4,
                    contentDescription = "Kesariya Official Song - 4 minutes 28 seconds - 500M views - play video",
                    left = 0,
                    top = 860,
                    right = 1080,
                    bottom = 1480,
                    isClickable = true
                ),
                UiNodeInfo(
                    index = 5,
                    contentDescription = "Other Track - 3 minutes 10 seconds - 2M views",
                    left = 0,
                    top = 1520,
                    right = 1080,
                    bottom = 2050,
                    isClickable = true
                )
            )
        )
        val picked = ToolRegistry.findBestVideoResultNode(withResults, listOf("kesariya"))
        assertEquals(4, picked?.index)
    }

    @Test
    fun orchestratorRetriesUiClickAfterAppLaunchAndStopsDependentTypeOnPermanentFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.LOCAL_OFFLINE,
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            speedMode = ExecutionSpeedMode.AUTO,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("instagram") } returns ToolExecutionResult(
            callId = "open_ig",
            toolName = "open_app",
            success = true,
            output = "Opened Instagram.",
            artifacts = mapOf("packageName" to "com.instagram.android")
        )

        val sc = mockk<ScreenController>(relaxed = true)
        every { sc.isConnected } returns MutableStateFlow(true)
        every { sc.currentSnapshot } returns MutableStateFlow<ScreenSnapshot?>(null)
        coEvery { sc.captureSnapshot(any()) } returns null
        val calls = AtomicInteger(0)
        // Return no nodes on first two attempts (cold start), then return Search on attempt 3!
        coEvery { sc.findNodes("Search") } answers {
            if (calls.incrementAndGet() >= 3) {
                listOf(UiNodeInfo(index = 7, text = "Search", left = 100, top = 200, right = 400, bottom = 300, isClickable = true))
            } else {
                emptyList()
            }
        }
        coEvery { sc.tapNode(7) } returns true
        coEvery { sc.typeText("cats", any(), true) } returns true

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(
                screenController = sc,
                phoneExecutor = phone,
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = null
            ),
            safetyGuardian = SafetyGuardian(),
            screenController = sc,
            scope = scope
        )

        val events = mutableListOf<AgentEvent>()
        val job = launch(dispatcher) { orchestrator.events.collect { events.add(it) } }
        orchestrator.submitCommand("open instagram and search for cats")
        testScheduler.advanceUntilIdle()
        job.cancel()

        assertTrue(
            "Expected retry after app launch to succeed; state=${orchestrator.state.value} calls=${calls.get()} events=$events steps=${orchestrator.steps.value}",
            events.any { it is AgentEvent.Completed }
        )
        assertTrue("Expected at least 3 findNodes attempts", calls.get() >= 3)
        coVerify(exactly = 1) { sc.typeText("cats", any(), true) }

        // Now verify dependent step type_text does NOT execute if click_text fails permanently.
        val scFail = mockk<ScreenController>(relaxed = true)
        every { scFail.isConnected } returns MutableStateFlow(true)
        every { scFail.currentSnapshot } returns MutableStateFlow<ScreenSnapshot?>(null)
        coEvery { scFail.captureSnapshot(any()) } returns null
        coEvery { scFail.findNodes("Search") } returns emptyList()
        val failOrchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(
                screenController = scFail,
                phoneExecutor = phone,
                browserController = mockk(relaxed = true),
                codeStudioController = mockk(relaxed = true),
                memoryRepository = memory,
                overlayController = null
            ),
            safetyGuardian = SafetyGuardian(),
            screenController = scFail,
            scope = scope
        )
        val failEvents = mutableListOf<AgentEvent>()
        val failJob = launch(dispatcher) { failOrchestrator.events.collect { failEvents.add(it) } }
        failOrchestrator.submitCommand("open instagram and search for cats")
        testScheduler.advanceUntilIdle()
        failJob.cancel()

        assertTrue(failEvents.any { it is AgentEvent.ErrorEvent })
        assertFalse(failEvents.any { it is AgentEvent.Completed })
        coVerify(exactly = 0) { scFail.typeText(any(), any(), any()) }
    }
}
