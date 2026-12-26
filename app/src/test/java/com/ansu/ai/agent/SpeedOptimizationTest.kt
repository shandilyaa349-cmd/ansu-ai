package com.ansu.ai.agent

import com.ansu.ai.agent.llm.MultiProviderLlmClient
import com.ansu.ai.agent.llm.extractGeminiSseDelta
import com.ansu.ai.agent.llm.extractOpenAiSseDelta
import com.ansu.ai.agent.llm.parseRetryAfterMs
import com.ansu.ai.agent.local.LocalCommandRouter
import com.ansu.ai.agent.orchestrator.AgentOrchestrator
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.core.metrics.RuntimeMetrics
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ExecutionSpeedMode
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.LlmResponse
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.PhoneExecutor
import com.ansu.ai.core.model.ProviderHealth
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SpeedOptimizationTest {

    @Before
    fun setUp() {
        RuntimeMetrics.reset()
    }

    @After
    fun tearDown() {
        RuntimeMetrics.reset()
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
    fun autoModeResolvesTurboBalancedAndDeepAccurately() {
        val autoSettings = AiSettings(speedMode = ExecutionSpeedMode.AUTO)
        assertEquals(ExecutionSpeedMode.TURBO, AgentOrchestrator.resolveEffectiveSpeedMode("Open Chrome", autoSettings))
        assertEquals(ExecutionSpeedMode.TURBO, AgentOrchestrator.resolveEffectiveSpeedMode("scroll down", autoSettings))
        assertEquals(ExecutionSpeedMode.BALANCED, AgentOrchestrator.resolveEffectiveSpeedMode("Open Chrome and then open YouTube", autoSettings))
        assertEquals(ExecutionSpeedMode.BALANCED, AgentOrchestrator.resolveEffectiveSpeedMode("What is on my screen right now?", autoSettings))
        assertEquals(ExecutionSpeedMode.DEEP, AgentOrchestrator.resolveEffectiveSpeedMode("Build a todo website using HTML and CSS", autoSettings))
        assertEquals(ExecutionSpeedMode.DEEP, AgentOrchestrator.resolveEffectiveSpeedMode("Create an Excel spreadsheet report for sales", autoSettings))

        // Explicit user override always wins.
        val turboOverride = AiSettings(speedMode = ExecutionSpeedMode.TURBO)
        assertEquals(ExecutionSpeedMode.TURBO, AgentOrchestrator.resolveEffectiveSpeedMode("Build a todo app", turboOverride))
    }

    @Test
    fun deterministicFastPathBypassesCloudLlmEvenWhenApiKeyIsConfigured() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "dummy-key-for-fast-path-test",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            speedMode = ExecutionSpeedMode.AUTO,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("Chrome") } returns ToolExecutionResult(
            callId = "fast_1",
            toolName = "open_app",
            success = true,
            output = "Opened Chrome."
        )

        val llmCalls = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                llmCalls.incrementAndGet()
                return LlmResponse(text = "LLM should not be called")
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(phoneExecutor = phone),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        orchestrator.submitCommand("Open Chrome")
        testScheduler.advanceUntilIdle()

        assertEquals("Expected deterministic fast-path to skip cloud LLM completely", 0, llmCalls.get())
        io.mockk.coVerify(exactly = 1) { phone.openApp("Chrome") }
    }

    @Test
    fun dynamicToolSubsetReducesSchemaPayloadSignificantly() {
        val allDefs = ToolRegistry().allDefinitions()
        val deepTools = AgentOrchestrator.selectRelevantTools("Open Chrome", ExecutionSpeedMode.DEEP, allDefs)
        val turboTools = AgentOrchestrator.selectRelevantTools("Open Chrome", ExecutionSpeedMode.TURBO, allDefs)
        val browserTools = AgentOrchestrator.selectRelevantTools("Search Google for weather news", ExecutionSpeedMode.BALANCED, allDefs)
        val docsTools = AgentOrchestrator.selectRelevantTools("Create a PowerPoint presentation", ExecutionSpeedMode.BALANCED, allDefs)

        assertEquals(allDefs.size, deepTools.size)
        assertTrue("Expected TURBO subset (${turboTools.size}) < half of all tools (${allDefs.size})", turboTools.size < allDefs.size / 2)
        assertTrue(browserTools.any { it.name == "browser_navigate" || it.name == "web_research" })
        assertTrue(docsTools.any { it.name.startsWith("doc_") || it.name.startsWith("create_") })

        val fullBytes = allDefs.sumOf { (it.name.length + it.description.length + it.parametersJsonSchema.length) }
        val turboBytes = turboTools.sumOf { (it.name.length + it.description.length + it.parametersJsonSchema.length) }
        val reductionPct = ((fullBytes - turboBytes) * 100.0) / fullBytes
        println("BENCHMARK_TOOL_SCHEMA: full=${allDefs.size} tools (${fullBytes}B), turbo=${turboTools.size} tools (${turboBytes}B), reduction=${String.format(java.util.Locale.US, "%.1f", reductionPct)}%")
        assertTrue(turboBytes < fullBytes)
    }

    @Test
    fun pruneOldScreenshotsRetainsOnlyLatestNFrames() {
        val conv = mutableListOf(
            LlmChatMessage(role = "user", content = "step 1", imageBase64 = "img1"),
            LlmChatMessage(role = "assistant", content = "ok 1"),
            LlmChatMessage(role = "user", content = "step 2", imageBase64 = "img2"),
            LlmChatMessage(role = "user", content = "step 3", imageBase64 = "img3")
        )
        AgentOrchestrator.pruneOldScreenshots(conv, maxImagesKept = 1)
        assertNull(conv[0].imageBase64)
        assertNull(conv[2].imageBase64)
        assertEquals("img3", conv[3].imageBase64)
    }

    @Test
    fun settleDelayScalesByModeAndActionSpeed() {
        val turbo = AgentOrchestrator.settleDelayMs(ExecutionSpeedMode.TURBO, 1.0f)
        val balanced = AgentOrchestrator.settleDelayMs(ExecutionSpeedMode.BALANCED, 1.0f)
        val deep = AgentOrchestrator.settleDelayMs(ExecutionSpeedMode.DEEP, 1.0f)
        assertTrue("Expected turbo ($turbo) < balanced ($balanced) < deep ($deep)", turbo < balanced && balanced < deep)
        assertTrue(AgentOrchestrator.settleDelayMs(ExecutionSpeedMode.BALANCED, 2.0f) < balanced)
    }

    @Test
    fun sseDeltaParsersAndRetryAfterWorkProperly() {
        val geminiChunk = """{"candidates":[{"content":{"parts":[{"text":"Hel"},{"text":"lo"}]}}]}"""
        assertEquals("Hello", extractGeminiSseDelta(geminiChunk))
        assertEquals("", extractGeminiSseDelta("{invalid"))

        val openAiChunk = """{"choices":[{"delta":{"content":"World"}}]}"""
        assertEquals("World", extractOpenAiSseDelta(openAiChunk))
        assertEquals("", extractOpenAiSseDelta("""{"choices":[{"delta":{}}]}"""))

        assertEquals(2_000L, parseRetryAfterMs("2"))
        assertEquals(300_000L, parseRetryAfterMs("9999"))
        assertEquals(0L, parseRetryAfterMs("invalid"))
        assertEquals(0L, parseRetryAfterMs(null))
    }

    @Test
    fun providerFallbackRespectsCooldownLatencyAndVision() {
        val now = 100_000L
        RuntimeMetrics.updateProviderHealth(
            ProviderHealth(ProviderType.GEMINI, "RATE_LIMITED", lastLatencyMs = 800L, rateLimitedUntilMs = now + 30_000L)
        )
        RuntimeMetrics.updateProviderHealth(
            ProviderHealth(ProviderType.GROQ, "HEALTHY", lastLatencyMs = 220L)
        )
        RuntimeMetrics.updateProviderHealth(
            ProviderHealth(ProviderType.OPENROUTER, "HEALTHY", lastLatencyMs = 650L)
        )

        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            fallbackEnabled = true,
            fallbackOrder = listOf(ProviderType.GEMINI, ProviderType.OPENROUTER, ProviderType.GROQ, ProviderType.LOCAL_OFFLINE),
            providerApiKeys = mapOf(
                ProviderType.GEMINI to "g-key",
                ProviderType.GROQ to "q-key",
                ProviderType.OPENROUTER to "r-key"
            ),
            providerModels = mapOf(
                ProviderType.GEMINI to "gemini-3.5-flash-lite",
                ProviderType.GROQ to "openai/gpt-oss-120b",
                ProviderType.OPENROUTER to "openrouter/free"
            )
        )

        val facade = MultiProviderLlmClient(settingsRepo(settings))

        // Text-only request: skips rate-limited Gemini, picks faster healthy Groq ahead of OpenRouter, never LOCAL_OFFLINE.
        val textCandidates = facade.selectProviderCandidates(settings, requiresVision = false, nowMs = now)
        assertEquals(listOf(ProviderType.GROQ, ProviderType.OPENROUTER), textCandidates)
        assertFalse(textCandidates.contains(ProviderType.LOCAL_OFFLINE))

        // Vision request: excludes text-only Groq gpt-oss-120b; picks vision-capable OpenRouter first while Gemini cools down.
        val visionCandidates = facade.selectProviderCandidates(settings, requiresVision = true, nowMs = now)
        assertEquals(listOf(ProviderType.OPENROUTER), visionCandidates)
    }

    @Test
    fun localRouterBenchmarksUnder100msTarget() {
        val router = LocalCommandRouter()
        val commands = listOf(
            "Open Chrome",
            "scroll down",
            "go back",
            "turn on flashlight",
            "check battery",
            "search youtube for lo-fi beats",
            "set alarm for 7 am"
        )
        // Warmup
        commands.forEach { router.route(it) }

        val samplesUs = mutableListOf<Long>()
        repeat(200) {
            for (cmd in commands) {
                val t0 = System.nanoTime()
                router.route(cmd)
                samplesUs.add((System.nanoTime() - t0) / 1_000L)
            }
        }
        samplesUs.sort()
        val avgMs = samplesUs.average() / 1_000.0
        val p50Ms = samplesUs[samplesUs.size / 2] / 1_000.0
        val p95Ms = samplesUs[(samplesUs.size * 95) / 100] / 1_000.0
        println("BENCHMARK_LOCAL_ROUTER: n=${samplesUs.size}, avg=${String.format(java.util.Locale.US, "%.3f", avgMs)}ms, p50=${String.format(java.util.Locale.US, "%.3f", p50Ms)}ms, p95=${String.format(java.util.Locale.US, "%.3f", p95Ms)}ms")
        assertTrue("Expected p95 routing latency < 100ms, got ${p95Ms}ms", p95Ms < 100.0)
    }
}
