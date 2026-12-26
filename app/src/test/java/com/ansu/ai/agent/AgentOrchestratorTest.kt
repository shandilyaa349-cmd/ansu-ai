package com.ansu.ai.agent.orchestrator

import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.LlmResponse
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AgentOrchestratorTest {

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
    fun pauseAndResumeGateExecution() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "test-key",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            continuousScreenWatch = false,
            voiceEnabled = false,
            speedMode = com.ansu.ai.core.model.ExecutionSpeedMode.DEEP
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        every { screen.currentSnapshot } returns MutableStateFlow(null)
        coEvery { screen.scroll(any()) } returns true

        val turn = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                delay(100L)
                return if (turn.getAndIncrement() == 0) {
                    LlmResponse(
                        text = "",
                        toolCalls = listOf(ToolCallRequest("c1", "", "scroll_screen", """{"direction":"down"}"""))
                    )
                } else {
                    LlmResponse(text = "Finished scrolling.")
                }
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(screenController = screen),
            safetyGuardian = SafetyGuardian(),
            screenController = screen,
            scope = scope
        )

        val job = async { orchestrator.submitCommand("scroll down") }
        testScheduler.runCurrent()

        orchestrator.pauseTask()
        assertTrue(orchestrator.isPaused.value)
        assertEquals(AssistantState.PAUSED, orchestrator.state.value)

        // Advance time while paused; orchestrator must remain paused and must not execute the tool.
        testScheduler.advanceTimeBy(600L)
        testScheduler.runCurrent()
        assertTrue(orchestrator.isPaused.value)
        assertFalse(job.isCompleted)
        io.mockk.coVerify(exactly = 0) { screen.scroll(any()) }

        orchestrator.resumeTask()
        assertFalse(orchestrator.isPaused.value)
        testScheduler.advanceUntilIdle()
        job.await()

        assertEquals(AssistantState.IDLE, orchestrator.state.value)
        io.mockk.coVerify(exactly = 1) { screen.scroll("down") }
        assertTrue(turn.get() >= 2)
    }

    @Test
    fun injectCorrectionSteersNextLlmTurnAndResumesIfPaused() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "test-key",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            continuousScreenWatch = false,
            voiceEnabled = false
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val observedMessages = mutableListOf<List<LlmChatMessage>>()
        val turn = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                observedMessages.add(messages.toList())
                delay(200L)
                return if (turn.getAndIncrement() == 0) {
                    LlmResponse(
                        text = "",
                        toolCalls = listOf(ToolCallRequest("c1", "", "read_screen", "{}"))
                    )
                } else {
                    LlmResponse(text = "Adjusted to your correction.")
                }
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        val job = async { orchestrator.submitCommand("check screen") }
        testScheduler.runCurrent()

        orchestrator.pauseTask()
        assertTrue(orchestrator.isPaused.value)

        orchestrator.injectCorrection("Focus on the Settings button instead")
        assertFalse(orchestrator.isPaused.value)

        testScheduler.advanceUntilIdle()
        job.await()

        val sawCorrection = observedMessages.any { list ->
            list.any { it.role == "user" && it.content.contains("USER LIVE CORRECTION: Focus on the Settings button instead") }
        }
        assertTrue("Expected injected correction in LLM messages, got $observedMessages", sawCorrection)
    }

    @Test
    fun stuckLoopDetectorEmitsRecoveryHintAndStopsAfterThreeFailures() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "test-key",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            continuousScreenWatch = false,
            voiceEnabled = false,
            maxSteps = 10,
            speedMode = com.ansu.ai.core.model.ExecutionSpeedMode.DEEP
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        every { screen.currentSnapshot } returns MutableStateFlow(null)
        coEvery { screen.findNodes("Missing") } returns emptyList()

        val sawRecoveryHint = mutableListOf<Boolean>()
        val calls = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                sawRecoveryHint.add(messages.any { it.content.contains("RECOVERY HINT:") })
                val idx = calls.incrementAndGet()
                return LlmResponse(
                    text = "",
                    toolCalls = listOf(ToolCallRequest("c$idx", "", "click_text", """{"text":"Missing"}"""))
                )
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(screenController = screen),
            safetyGuardian = SafetyGuardian(),
            screenController = screen,
            scope = scope
        )

        val job = async { orchestrator.submitCommand("tap missing button") }
        testScheduler.advanceUntilIdle()
        job.await()

        assertEquals(3, calls.get())
        assertTrue("Expected RECOVERY HINT on turn 3", sawRecoveryHint.last())
        assertTrue(orchestrator.steps.value.any { it.title == "Stuck-loop stop" })
    }

    @Test
    fun stuckLoopDetectorStopsWhenMutatingActionLeavesScreenUnchanged() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val settings = AiSettings(
            provider = ProviderType.GEMINI,
            apiKey = "test-key",
            autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
            continuousScreenWatch = true,
            actionSpeed = 2.0f,
            voiceEnabled = false,
            maxSteps = 10
        )
        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.searchMemories(any(), any()) } returns emptyList()
        coEvery { memory.getRecentMessages(any(), any()) } returns emptyList()

        val staticSnap = ScreenSnapshot(packageName = "com.example", summary = "Same screen")
        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        every { screen.currentSnapshot } returns MutableStateFlow(staticSnap)
        coEvery { screen.captureSnapshot(any()) } returns staticSnap
        coEvery { screen.tapAt(any(), any()) } returns true

        val calls = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                val idx = calls.incrementAndGet()
                return LlmResponse(
                    text = "",
                    toolCalls = listOf(ToolCallRequest("t$idx", "", "tap", """{"x":100,"y":200}"""))
                )
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settingsRepo(settings),
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(screenController = screen),
            safetyGuardian = SafetyGuardian(),
            screenController = screen,
            scope = scope
        )

        val job = async { orchestrator.submitCommand("keep tapping") }
        testScheduler.advanceUntilIdle()
        job.await()

        assertEquals(3, calls.get())
        assertTrue(orchestrator.steps.value.any { it.title == "Stuck-loop stop" })
    }
}
