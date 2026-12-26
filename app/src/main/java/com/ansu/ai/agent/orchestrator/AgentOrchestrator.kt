package com.ansu.ai.agent.orchestrator

import com.ansu.ai.agent.llm.LlmProviderException
import com.ansu.ai.agent.local.LocalCommandRouter
import com.ansu.ai.agent.safety.SafetyDecision
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AgentOrchestratorApi
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.AgentStep
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.ApprovalRequest
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.AuditLogEntry
import com.ansu.ai.core.metrics.RuntimeMetrics
import com.ansu.ai.core.model.ChatMessage
import com.ansu.ai.core.model.ExecutionSpeedMode
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.MessageRole
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ScreenCaptureProvider
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.StepStatus
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.VoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-agent orchestrator coordinating Ansu AI's perception, live screen watch, memory recall,
 * safety gating, offline command routing, pause/resume/mid-task correction, LLM tool-calling loop,
 * stuck-loop recovery, audit logging, overlay feedback, and speech.
 */
class AgentOrchestrator(
    private val settingsRepository: SettingsRepository,
    private val memoryRepository: MemoryRepository,
    private val llmClient: LlmProviderClient,
    private val toolRegistry: ToolRegistry,
    private val safetyGuardian: SafetyGuardian,
    private val voiceController: VoiceController? = null,
    private val overlayController: OverlayController? = null,
    private val screenController: ScreenController? = null,
    private val localRouter: LocalCommandRouter = LocalCommandRouter(),
    private val autoMemoryExtractor: (suspend (String) -> List<MemoryItem>)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val screenCaptureProvider: ScreenCaptureProvider? = null
) : AgentOrchestratorApi {

    private val _state = MutableStateFlow(AssistantState.IDLE)
    override val state: StateFlow<AssistantState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<AgentEvent> = _events.asSharedFlow()

    private val _steps = MutableStateFlow<List<AgentStep>>(emptyList())
    override val steps: StateFlow<List<AgentStep>> = _steps.asStateFlow()

    override val pendingApproval: StateFlow<ApprovalRequest?> = safetyGuardian.pendingApproval

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    override val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val correctionQueue = ConcurrentLinkedQueue<String>()
    private val activeRequestId = AtomicReference<String?>(null)
    @Volatile
    private var activeJob: Job? = null

    override suspend fun submitUserMessage(
        text: String,
        sessionId: String,
        fromVoice: Boolean
    ) {
        submitCommand(
            text = text,
            sessionId = sessionId,
            attachScreen = shouldAutoAttachScreen(text)
        )
    }

    /**
     * Submits a user command with explicit control over screenshot attachment for vision models.
     * Immediately cancels any previous in-flight run (barge-in safe).
     */
    suspend fun submitCommand(
        text: String,
        sessionId: String = "default",
        attachScreen: Boolean = false
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        // Direct lifecycle voice/text controls execute immediately without wiping active task state.
        val lower = trimmed.lowercase().trimEnd('.', '!', '।')
        when {
            DIRECT_PAUSE_REGEX.matches(lower) -> {
                if (_isRunning.value || activeRequestId.get() != null) {
                    pauseTask()
                } else {
                    setState(AssistantState.IDLE, "Nothing is running right now.")
                }
                return
            }
            DIRECT_RESUME_REGEX.matches(lower) -> {
                if (_isPaused.value) {
                    resumeTask()
                } else {
                    setState(AssistantState.IDLE, "No paused task to resume.")
                }
                return
            }
            DIRECT_STOP_REGEX.matches(lower) -> {
                cancelCurrentTask()
                return
            }
        }

        // Barge-in: halt speech, reset pause/corrections, cancel prior run, clear waiting approvals.
        voiceController?.stopSpeaking()
        val previousJob = activeJob
        val requestId = "req_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        activeRequestId.set(requestId)
        _isPaused.value = false
        correctionQueue.clear()
        safetyGuardian.cancelAllPending()
        overlayController?.hideApprovalCard()
        previousJob?.cancel()

        val job = scope.launch {
            runOrchestration(trimmed, sessionId, attachScreen, requestId)
        }
        activeJob = job
        job.join()
    }

    override fun resolveApproval(callId: String, approved: Boolean) {
        overlayController?.hideApprovalCard()
        safetyGuardian.resolveApproval(callId, approved)
    }

    override fun pauseTask() {
        if (!_isRunning.value && activeRequestId.get() == null) return
        _isPaused.value = true
        voiceController?.stopSpeaking()
        voiceController?.stopListening()
        overlayController?.clearAnnotations()
        setState(AssistantState.PAUSED, "Paused — tap Resume to continue")
        activeRequestId.get()?.let { reqId ->
            emitStep(reqId, AgentRole.ORCHESTRATOR, "Paused", "Waiting for resume or live correction.", StepStatus.PENDING)
        }
    }

    /**
     * Triggered when the user manually touches/scrolls the screen or taps Take Over.
     * Pauses execution immediately without losing task state.
     */
    fun manualTakeover(reason: String = "Manual takeover — paused") {
        if (!_isRunning.value && activeRequestId.get() == null) return
        _isPaused.value = true
        voiceController?.stopSpeaking()
        voiceController?.stopListening()
        overlayController?.clearAnnotations()
        setState(AssistantState.PAUSED, reason)
        activeRequestId.get()?.let { reqId ->
            emitStep(reqId, AgentRole.ORCHESTRATOR, "Manual takeover", reason, StepStatus.AWAITING_APPROVAL)
        }
    }

    override fun resumeTask() {
        if (!_isPaused.value) return
        _isPaused.value = false
        if (activeRequestId.get() != null) {
            setState(AssistantState.THINKING, "Resuming...")
            activeRequestId.get()?.let { reqId ->
                emitStep(reqId, AgentRole.ORCHESTRATOR, "Resumed", "Continuing task.", StepStatus.RUNNING)
            }
        }
    }

    override fun injectCorrection(feedback: String) {
        val trimmed = feedback.trim()
        if (trimmed.isEmpty()) return
        correctionQueue.add(trimmed)
        voiceController?.stopSpeaking()
        activeRequestId.get()?.let { reqId ->
            emitStep(reqId, AgentRole.ORCHESTRATOR, "Live correction", trimmed.take(120), StepStatus.RUNNING)
        }
        if (_isPaused.value) {
            resumeTask()
        }
    }

    override fun cancelCurrentTask() {
        cancel()
    }

    fun cancel() {
        activeRequestId.set(null)
        _isPaused.value = false
        correctionQueue.clear()
        voiceController?.stopSpeaking()
        safetyGuardian.cancelAllPending()
        overlayController?.hideApprovalCard()
        overlayController?.clearAnnotations()
        activeJob?.cancel()
        activeJob = null
        _isRunning.value = false
        setState(AssistantState.IDLE, "Cancelled")
    }

    override fun clearSteps() {
        _steps.value = emptyList()
    }

    private suspend fun awaitIfPaused(requestId: String) {
        while (_isPaused.value && isActive(requestId)) {
            delay(150L)
        }
    }

    private suspend fun runOrchestration(
        userText: String,
        sessionId: String,
        attachScreen: Boolean,
        requestId: String
    ) {
        val settings = settingsRepository.current()
        val effectiveMode = resolveEffectiveSpeedMode(userText, settings, attachScreen)
        _isRunning.value = true
        setState(AssistantState.THINKING, when (effectiveMode) {
            ExecutionSpeedMode.TURBO -> "⚡ Fast route..."
            ExecutionSpeedMode.DEEP -> "Deep planning..."
            else -> "Thinking..."
        })
        val observeStep = emitStep(requestId, AgentRole.ORCHESTRATOR, "Observe", userText.take(100), StepStatus.RUNNING)

        try {
            val useOffline = settings.provider == ProviderType.LOCAL_OFFLINE ||
                (settings.provider.requiresApiKey && settings.apiKey.isBlank())

            // Deterministic fast-path: execute simple phone/app/navigation commands immediately
            // without waiting on SQLite memory search or cloud LLM round-trips.
            val wantsFastRoute = !attachScreen && effectiveMode != ExecutionSpeedMode.DEEP
            if (wantsFastRoute) {
                val routeStartMs = System.currentTimeMillis()
                val fastRoute = localRouter.route(userText, requestId)
                if (fastRoute.toolCalls.isNotEmpty()) {
                    val activePackage = screenController?.currentSnapshot?.value?.packageName.orEmpty()
                    updateStepStatus(
                        observeStep.id,
                        StepStatus.DONE,
                        "Fast route (${effectiveMode.shortLabel}) · ${(System.currentTimeMillis() - routeStartMs).coerceAtLeast(0L)}ms"
                    )
                    // Persist user message & auto-memory asynchronously so action dispatch starts right away.
                    persistUserContextAsync(userText, sessionId, settings)

                    val (fastReply, anyFailed) = executeLocalRoute(fastRoute, settings, activePackage, effectiveMode, requestId)
                    if (!isActive(requestId)) return

                    val cleanReply = fastReply.trim().ifBlank { if (anyFailed) "Action failed." else "Done." }
                    persistAssistantMessageAsync(cleanReply, sessionId)
                    if (anyFailed) {
                        emitStep(requestId, AgentRole.ORCHESTRATOR, "Verify", cleanReply.take(120), StepStatus.FAILED)
                        _events.emit(AgentEvent.ErrorEvent(cleanReply, requestId))
                        setState(AssistantState.ERROR, cleanReply.take(80))
                    } else {
                        emitStep(requestId, AgentRole.ORCHESTRATOR, "Verify", cleanReply.take(120), StepStatus.DONE)
                        _events.emit(AgentEvent.Completed(requestId, cleanReply))
                        speakIfEnabled(cleanReply, settings, requestId)
                    }
                    return
                }
            }

            // Persist user message & optional auto-memory while recalling memories/history/screen concurrently.
            val extractor = autoMemoryExtractor
            val memoryLimit = when (effectiveMode) {
                ExecutionSpeedMode.TURBO -> 3
                ExecutionSpeedMode.BALANCED -> 5
                ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> 6
            }
            val historyLimit = historyLimitFor(effectiveMode)

            val (recalledMemories, recentMessages, snapshot) = coroutineScope {
                val persistDeferred = async {
                    runCatching {
                        memoryRepository.addMessage(
                            ChatMessage(
                                id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                                sessionId = sessionId,
                                role = MessageRole.USER,
                                content = userText
                            )
                        )
                    }
                    if (settings.autoMemory && extractor != null) {
                        runCatching { extractor.invoke(userText) }
                    }
                }
                val memDeferred = async {
                    runCatching {
                        memoryRepository.searchMemories(userText, limit = memoryLimit)
                    }.getOrDefault(emptyList())
                }
                val histDeferred = async {
                    runCatching {
                        memoryRepository.getRecentMessages(sessionId, limit = historyLimit)
                    }.getOrDefault(emptyList())
                }
                val snapDeferred = async {
                    if (useOffline && !attachScreen) {
                        screenController?.currentSnapshot?.value
                    } else {
                        captureContextSnapshot(attachScreen, settings)
                    }
                }
                val mems = memDeferred.await()
                val hist = histDeferred.await()
                val snap = snapDeferred.await()
                persistDeferred.await()
                Triple(mems, hist, snap)
            }

            if (!isActive(requestId)) return

            updateStepStatus(
                observeStep.id,
                StepStatus.DONE,
                buildString {
                    append("${effectiveMode.shortLabel} · Recalled ${recalledMemories.size} memories")
                    if (snapshot != null && snapshot.packageName.isNotBlank()) {
                        append(" · App: ${snapshot.packageName}")
                    }
                }
            )

            // Execute either offline router or live LLM tool-calling loop.
            val (finalResponse, anyFailed) = if (useOffline) {
                runOfflineFlow(userText, settings, snapshot, effectiveMode, requestId)
            } else {
                runLlmLoop(userText, recentMessages, recalledMemories, snapshot, settings, attachScreen, effectiveMode, requestId)
            }

            if (!isActive(requestId)) return

            val cleanReply = finalResponse.trim().ifBlank { if (anyFailed) "Action failed." else "Done." }
            memoryRepository.addMessage(
                ChatMessage(
                    id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    content = cleanReply
                )
            )

            if (anyFailed) {
                emitStep(requestId, AgentRole.ORCHESTRATOR, "Verify", cleanReply.take(120), StepStatus.FAILED)
                _events.emit(AgentEvent.ErrorEvent(cleanReply, requestId))
                setState(AssistantState.ERROR, cleanReply.take(80))
            } else {
                emitStep(requestId, AgentRole.ORCHESTRATOR, "Verify", cleanReply.take(120), StepStatus.DONE)
                _events.emit(AgentEvent.Completed(requestId, cleanReply))
                speakIfEnabled(cleanReply, settings, requestId)
            }
        } catch (_: CancellationException) {
            if (activeRequestId.get() == requestId) {
                setState(AssistantState.IDLE)
            }
        } catch (t: Throwable) {
            if (!isActive(requestId)) return
            val friendly = buildFriendlyError(t, settings)
            emitStep(requestId, AgentRole.ORCHESTRATOR, "Error", friendly, StepStatus.FAILED)
            _events.emit(AgentEvent.ErrorEvent(friendly, requestId))
            setState(AssistantState.ERROR, friendly)
        } finally {
            if (activeRequestId.get() == requestId) {
                _isRunning.value = false
            }
        }
    }

    private fun persistUserContextAsync(userText: String, sessionId: String, settings: AiSettings) {
        val extractor = autoMemoryExtractor
        scope.launch {
            runCatching {
                memoryRepository.addMessage(
                    ChatMessage(
                        id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                        sessionId = sessionId,
                        role = MessageRole.USER,
                        content = userText
                    )
                )
            }
            if (settings.autoMemory && extractor != null) {
                runCatching { extractor.invoke(userText) }
            }
        }
    }

    private fun persistAssistantMessageAsync(reply: String, sessionId: String) {
        scope.launch {
            runCatching {
                memoryRepository.addMessage(
                    ChatMessage(
                        id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        content = reply
                    )
                )
            }
        }
    }

    private fun speakIfEnabled(cleanReply: String, settings: AiSettings, requestId: String) {
        if (settings.voiceEnabled && voiceController != null) {
            setState(AssistantState.SPEAKING, cleanReply.take(80))
            val speakText = cleanForSpeech(cleanReply)
            voiceController.speak(speakText, settings.speechRate) {
                if (activeRequestId.get() == requestId) {
                    setState(AssistantState.IDLE)
                }
            }
        } else {
            setState(AssistantState.IDLE)
        }
    }

    private suspend fun executeLocalRoute(
        route: com.ansu.ai.agent.local.LocalRouteResult,
        settings: AiSettings,
        activePackage: String,
        effectiveMode: ExecutionSpeedMode,
        requestId: String
    ): Pair<String, Boolean> {
        route.suggestedTab?.let { _events.emit(AgentEvent.NavigateTab(it)) }
        emitStep(
            requestId,
            AgentRole.ORCHESTRATOR,
            "Plan",
            route.toolCalls.joinToString(" → ") { it.toolName },
            StepStatus.DONE
        )

        val outcomes = mutableListOf<String>()
        var anyFailedOrBlocked = false
        var currentPackage = activePackage
        var previousTool: String? = null

        for ((index, call) in route.toolCalls.withIndex()) {
            awaitIfPaused(requestId)
            if (!isActive(requestId)) return "" to false

            val afterAppLaunch = previousTool == "open_app" || previousTool == "open_url"
            val isUiFollowUp = call.toolName in UI_INTERACTION_TOOLS

            // Retry transient UI misses immediately after launching an app (cold start rendering lag).
            val maxAttempts = if (afterAppLaunch && call.toolName in RETRYABLE_AFTER_LAUNCH_TOOLS) 4 else 1
            var result: ToolExecutionResult? = null
            for (attempt in 1..maxAttempts) {
                if (attempt > 1) {
                    delay(appLaunchRetryDelayMs(settings.actionSpeed))
                    awaitIfPaused(requestId)
                    if (!isActive(requestId)) return "" to false
                    runCatching { screenController?.captureSnapshot(includeScreenshot = false) }
                }
                val attemptResult = executeWithSafety(call, settings, currentPackage, requestId)
                result = attemptResult
                if (attemptResult.success) break
                val errLower = attemptResult.error.orEmpty().lowercase()
                val deniedOrOff = errLower.contains("denied") ||
                    errLower.contains("not enabled") ||
                    errLower.contains("not available") ||
                    errLower.contains("blocked") ||
                    errLower.contains("cancelled")
                if (deniedOrOff) break
            }

            val finalResult = result ?: ToolExecutionResult(call.callId, call.toolName, false, error = "Action failed.")
            if (finalResult.success) {
                currentPackage = finalResult.artifacts["foregroundPackage"]
                    ?.takeIf { it.isNotBlank() }
                    ?: finalResult.artifacts["packageName"]?.takeIf { it.isNotBlank() }
                    ?: currentPackage
                if (finalResult.output.isNotBlank()) outcomes.add(finalResult.output)
            } else {
                anyFailedOrBlocked = true
                outcomes.add(finalResult.error ?: "Action '${call.toolName}' did not run.")
                // Stop dependent UI steps (e.g., don't type_text into the wrong screen if open_app/click_text failed).
                val nextTool = route.toolCalls.getOrNull(index + 1)?.toolName
                if (nextTool != null && nextTool in UI_INTERACTION_TOOLS) {
                    break
                }
            }

            previousTool = call.toolName
            val hasNext = index < route.toolCalls.lastIndex
            if (hasNext) {
                val nextTool = route.toolCalls[index + 1].toolName
                val needsLaunchSettle = (call.toolName == "open_app" || call.toolName == "open_url") &&
                    nextTool in UI_INTERACTION_TOOLS && nextTool != "click_first_video"
                if (needsLaunchSettle) {
                    delay(appLaunchSettleDelayMs(settings.actionSpeed))
                    runCatching { screenController?.captureSnapshot(includeScreenshot = false) }
                } else if (call.toolName in SCREEN_MUTATING_TOOLS || isUiFollowUp) {
                    delay(settleDelayMs(effectiveMode, settings.actionSpeed))
                }
            }
        }

        val combined = when {
            outcomes.isEmpty() -> route.spokenReply
            !anyFailedOrBlocked && outcomes.size == 1 -> outcomes.first()
            else -> outcomes.joinToString("\n")
        }
        _events.emit(AgentEvent.AssistantToken(requestId, combined))
        return combined to anyFailedOrBlocked
    }

    private suspend fun runOfflineFlow(
        userText: String,
        settings: AiSettings,
        snapshot: ScreenSnapshot?,
        effectiveMode: ExecutionSpeedMode,
        requestId: String
    ): Pair<String, Boolean> {
        val route = localRouter.route(userText, requestId)
        if (route.toolCalls.isEmpty()) {
            route.suggestedTab?.let { _events.emit(AgentEvent.NavigateTab(it)) }
            val base = route.directAnswer ?: route.spokenReply
            val keyHint = if (!route.matched && settings.provider.requiresApiKey && settings.apiKey.isBlank()) {
                "\n\nTip: Add a free API key for ${settings.provider.displayName} in Settings to unlock full AI reasoning."
            } else {
                ""
            }
            val text = base + keyHint
            _events.emit(AgentEvent.AssistantToken(requestId, text))
            return text to false
        }
        return executeLocalRoute(route, settings, snapshot?.packageName.orEmpty(), effectiveMode, requestId)
    }

    private suspend fun runLlmLoop(
        userText: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryItem>,
        snapshot: ScreenSnapshot?,
        settings: AiSettings,
        attachScreen: Boolean,
        effectiveMode: ExecutionSpeedMode,
        requestId: String
    ): Pair<String, Boolean> {
        val systemPrompt = buildSystemPrompt(settings, memories, snapshot, effectiveMode)
        val conversation = mutableListOf<LlmChatMessage>()
        conversation.add(LlmChatMessage(role = "system", content = systemPrompt))

        // Add pruned prior messages (excluding duplicate user message just persisted at the tail).
        val maxHistory = historyLimitFor(effectiveMode)
        val history = recentMessages
            .dropLastWhile { it.role == MessageRole.USER && it.content == userText }
            .takeLast(maxHistory)
        for (msg in history) {
            val role = when (msg.role) {
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
                MessageRole.TOOL -> "tool"
                MessageRole.SYSTEM -> "system"
            }
            if (role == "user" || role == "assistant") {
                conversation.add(LlmChatMessage(role = role, content = msg.content))
            }
        }

        val attachedImage = if (attachScreen) snapshot?.screenshotBase64 else null
        conversation.add(
            LlmChatMessage(
                role = "user",
                content = userText,
                imageBase64 = attachedImage
            )
        )

        val definitions = selectRelevantTools(userText, effectiveMode, toolRegistry.allDefinitions())
        val maxImagesKept = when (effectiveMode) {
            ExecutionSpeedMode.TURBO -> 1
            ExecutionSpeedMode.BALANCED -> 1
            ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> 2
        }
        val maxSteps = when (effectiveMode) {
            ExecutionSpeedMode.TURBO -> settings.maxSteps.coerceIn(1, 8)
            ExecutionSpeedMode.BALANCED -> settings.maxSteps.coerceIn(1, 14)
            ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> settings.maxSteps.coerceIn(1, 25)
        }
        val useVision = settings.provider != ProviderType.LOCAL_OFFLINE &&
            (attachScreen || (settings.continuousScreenWatch && effectiveMode != ExecutionSpeedMode.TURBO))
        var lastText = ""
        var activePackage = snapshot?.packageName.orEmpty()
        var lastScreenHash = computeScreenHash(snapshot)
        var lastStuckSignature: String? = null
        var consecutiveStuckCount = 0

        for (stepIndex in 1..maxSteps) {
            awaitIfPaused(requestId)
            if (!isActive(requestId)) return "" to false

            // Drain any live mid-task user corrections before calling the model.
            drainCorrectionsInto(conversation)
            pruneOldScreenshots(conversation, maxImagesKept)

            setState(
                AssistantState.THINKING,
                if (stepIndex == 1) "${effectiveMode.shortLabel} · Thinking..." else "${effectiveMode.shortLabel} · Step $stepIndex/$maxSteps..."
            )

            var emittedViaCallback = false
            val response = callLlmWithRetry(conversation, definitions, settings, requestId) {
                emittedViaCallback = true
            }
            if (!isActive(requestId)) return "" to false

            if (response.text.isNotBlank()) {
                lastText = response.text
                if (!emittedViaCallback) {
                    _events.emit(AgentEvent.AssistantToken(requestId, response.text))
                }
            }

            if (response.toolCalls.isEmpty()) {
                if (correctionQueue.isNotEmpty() && stepIndex < maxSteps) {
                    drainCorrectionsInto(conversation)
                    continue
                }
                return response.text.ifBlank { lastText } to false
            }

            val normalizedCalls = response.toolCalls.map { it.copy(requestId = requestId) }
            emitStep(
                requestId,
                AgentRole.ORCHESTRATOR,
                "Plan",
                normalizedCalls.joinToString(" → ") { it.toolName },
                StepStatus.DONE
            )
            conversation.add(
                LlmChatMessage(
                    role = "assistant",
                    content = response.text,
                    toolCalls = normalizedCalls
                )
            )

            for (call in normalizedCalls) {
                awaitIfPaused(requestId)
                if (!isActive(requestId)) return "" to false

                val previousScreenHash = lastScreenHash
                val result = executeWithSafety(call, settings, activePackage, requestId)
                if (call.toolName == "read_screen" && result.success) {
                    activePackage = result.artifacts["package"] ?: activePackage
                }
                val content = if (result.success) {
                    result.output.ifBlank { "Success." }
                } else {
                    "ERROR: ${result.error ?: "Tool failed."}"
                }
                conversation.add(
                    LlmChatMessage(
                        role = "tool",
                        content = content,
                        toolCallId = call.callId,
                        toolName = call.toolName
                    )
                )

                val isMutatingScreen = call.toolName in SCREEN_MUTATING_TOOLS
                var newScreenHash = previousScreenHash
                if (isMutatingScreen) {
                    delay(settleDelayMs(effectiveMode, settings.actionSpeed))
                    awaitIfPaused(requestId)
                    if (!isActive(requestId)) return "" to false

                    if (settings.continuousScreenWatch) {
                        val updatedSnap = captureContextSnapshot(useVision, settings)
                        if (updatedSnap != null) {
                            activePackage = updatedSnap.packageName.ifBlank { activePackage }
                            newScreenHash = computeScreenHash(updatedSnap)
                            val liveNote = buildString {
                                append("LIVE SCREEN UPDATE after '${call.toolName}':")
                                if (updatedSnap.packageName.isNotBlank()) {
                                    append(" app=${updatedSnap.packageName}")
                                }
                                if (updatedSnap.summary.isNotBlank()) {
                                    append("\n${updatedSnap.summary.take(1000)}")
                                }
                            }
                            conversation.add(
                                LlmChatMessage(
                                    role = "user",
                                    content = liveNote,
                                    imageBase64 = if (useVision) updatedSnap.screenshotBase64 else null
                                )
                            )
                        }
                    }
                }
                lastScreenHash = newScreenHash

                val signature = "${call.toolName}|${call.argsJson.trim()}"
                val screenUnchanged = isMutatingScreen &&
                    settings.continuousScreenWatch &&
                    previousScreenHash.isNotEmpty() &&
                    newScreenHash == previousScreenHash
                val isStuckAttempt = !result.success || screenUnchanged

                if (isStuckAttempt) {
                    if (signature == lastStuckSignature) {
                        consecutiveStuckCount++
                    } else {
                        lastStuckSignature = signature
                        consecutiveStuckCount = 1
                    }

                    if (consecutiveStuckCount == 2) {
                        val hint = "RECOVERY HINT: Previous action '${call.toolName}' did not change the screen or failed twice — try reading updated nodes, scrolling, or using a different control."
                        conversation.add(LlmChatMessage(role = "user", content = hint))
                        emitStep(requestId, AgentRole.ORCHESTRATOR, "Recovery hint", "Trying alternate strategy after 2 stuck attempts.", StepStatus.RUNNING)
                    } else if (consecutiveStuckCount >= 3) {
                        val msg = "I stopped because '${call.toolName}' got stuck (failed or did not change the screen 3 times in a row). Tell me how you'd like to proceed."
                        emitStep(requestId, AgentRole.ORCHESTRATOR, "Stuck-loop stop", msg, StepStatus.FAILED)
                        return msg to true
                    }
                } else {
                    lastStuckSignature = null
                    consecutiveStuckCount = 0
                }
            }
        }

        val incomplete = lastText.isBlank()
        return lastText.ifBlank {
            "I reached the maximum number of steps ($maxSteps) for this task. Here's where I stopped — ask me to continue if needed."
        } to incomplete
    }

    private fun drainCorrectionsInto(conversation: MutableList<LlmChatMessage>) {
        while (true) {
            val feedback = correctionQueue.poll() ?: break
            conversation.add(
                LlmChatMessage(
                    role = "user",
                    content = "USER LIVE CORRECTION: $feedback"
                )
            )
        }
    }

    private suspend fun callLlmWithRetry(
        conversation: List<LlmChatMessage>,
        definitions: List<ToolDefinition>,
        settings: AiSettings,
        requestId: String,
        onTokenDelivered: () -> Unit
    ) = try {
        llmClient.complete(conversation, definitions, settings) { token ->
            if (isActive(requestId)) {
                onTokenDelivered()
                _events.tryEmit(AgentEvent.AssistantToken(requestId, token))
            }
        }
    } catch (e: LlmProviderException) {
        if (!e.retryable) throw e
        val waitMs = if (e.retryAfterMs > 0L) e.retryAfterMs.coerceIn(500L, 10_000L) else 1200L
        emitStep(requestId, AgentRole.ORCHESTRATOR, "Retrying provider", "${e.message ?: "Temporary error"} (${waitMs}ms)", StepStatus.RUNNING)
        delay(waitMs)
        llmClient.complete(conversation, definitions, settings) { token ->
            if (isActive(requestId)) {
                onTokenDelivered()
                _events.tryEmit(AgentEvent.AssistantToken(requestId, token))
            }
        }
    }

    private suspend fun executeWithSafety(
        call: ToolCallRequest,
        settings: AiSettings,
        activePackage: String,
        requestId: String
    ): ToolExecutionResult {
        val definition = toolRegistry.findDefinition(call.toolName)
            ?: return ToolExecutionResult(
                callId = call.callId,
                toolName = call.toolName,
                success = false,
                error = "Unknown tool '${call.toolName}'."
            )

        val decision = safetyGuardian.evaluate(
            call = call,
            definition = definition,
            autonomyMode = settings.autonomyMode,
            activePackage = activePackage
        )

        var approvalOutcome = "AUTO_ALLOWED"
        val effectiveRisk: RiskLevel

        when (decision) {
            is SafetyDecision.Block -> {
                effectiveRisk = decision.effectiveRisk
                approvalOutcome = "BLOCKED"
                emitStep(requestId, AgentRole.SAFETY, "Blocked: ${call.toolName}", decision.reason, StepStatus.FAILED)
                val blocked = ToolExecutionResult(
                    callId = call.callId,
                    toolName = call.toolName,
                    success = false,
                    error = decision.reason
                )
                logAudit(requestId, call, effectiveRisk, approvalOutcome, blocked)
                return blocked
            }

            is SafetyDecision.RequireApproval -> {
                effectiveRisk = decision.request.riskLevel
                setState(AssistantState.AWAITING_APPROVAL, decision.request.title)
                val step = emitStep(
                    requestId,
                    AgentRole.SAFETY,
                    decision.request.title,
                    decision.request.explanation,
                    StepStatus.AWAITING_APPROVAL
                )
                overlayController?.showApprovalCard(decision.request) { approved ->
                    resolveApproval(decision.request.callId, approved)
                }

                val approved = safetyGuardian.requestApproval(decision.request) { evt ->
                    _events.tryEmit(evt)
                }
                overlayController?.hideApprovalCard()

                if (!approved) {
                    approvalOutcome = "DENIED"
                    updateStepStatus(step.id, StepStatus.SKIPPED, "User denied action.")
                    val denied = ToolExecutionResult(
                        callId = call.callId,
                        toolName = call.toolName,
                        success = false,
                        error = "Action '${call.toolName}' was denied by the user."
                    )
                    logAudit(requestId, call, effectiveRisk, approvalOutcome, denied)
                    return denied
                }
                approvalOutcome = "APPROVED"
                updateStepStatus(step.id, StepStatus.DONE, "Approved by user.")
            }

            is SafetyDecision.Allow -> {
                effectiveRisk = decision.effectiveRisk
            }
        }

        if (!isActive(requestId)) {
            return ToolExecutionResult(call.callId, call.toolName, false, error = "Cancelled.")
        }

        setState(AssistantState.ACTING, "Running ${call.toolName}...")
        val actionStep = emitStep(
            requestId,
            definition.agentRole,
            formatToolTitle(call.toolName),
            call.argsJson.take(120),
            StepStatus.RUNNING
        )

        val execStartMs = System.currentTimeMillis()
        val result = toolRegistry.execute(call)
        RuntimeMetrics.recordAction((System.currentTimeMillis() - execStartMs).coerceAtLeast(0L))
        updateStepStatus(
            actionStep.id,
            if (result.success) StepStatus.DONE else StepStatus.FAILED,
            if (result.success) result.output.take(140) else result.error.orEmpty().take(140)
        )
        logAudit(requestId, call, effectiveRisk, approvalOutcome, result)
        return result
    }

    private suspend fun logAudit(
        requestId: String,
        call: ToolCallRequest,
        riskLevel: RiskLevel,
        approvalOutcome: String,
        result: ToolExecutionResult
    ) {
        runCatching {
            val safeArgs = com.ansu.ai.accessibility.SensitiveDataRedactor.redactForLog(call.argsJson).take(500)
            val rawOut = if (result.success) result.output else result.error.orEmpty()
            val safeOut = com.ansu.ai.accessibility.SensitiveDataRedactor.redactForLog(rawOut).take(240)
            memoryRepository.logAudit(
                AuditLogEntry(
                    id = "aud_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    requestId = requestId,
                    toolName = call.toolName,
                    argsJson = safeArgs,
                    riskLevel = riskLevel,
                    approvalOutcome = approvalOutcome,
                    success = result.success,
                    outputSummary = safeOut
                )
            )
        }
    }

    private suspend fun captureContextSnapshot(
        attachScreen: Boolean,
        settings: AiSettings
    ): ScreenSnapshot? {
        val sc = screenController
        val isLocalServer = settings.provider == ProviderType.OLLAMA
        val visionSupported = com.ansu.ai.core.model.modelSupportsVision(
            settings.provider,
            settings.effectiveModel(settings.provider)
        )
        val consentGranted = isLocalServer || settings.allowRemoteScreenUpload
        val canUseVision = attachScreen &&
            settings.provider != ProviderType.LOCAL_OFFLINE &&
            visionSupported &&
            consentGranted

        val liveFrame = if (canUseVision) {
            val provider = screenCaptureProvider
            if (provider != null && provider.isCapturing.value) {
                val age = System.currentTimeMillis() - provider.lastFrameTimestampMs.value
                if (age in 0..5000L) provider.latestFrameBase64.value else null
            } else null
        } else null

        if (sc == null) {
            return if (!liveFrame.isNullOrBlank()) {
                ScreenSnapshot(screenshotBase64 = liveFrame, summary = "Live MediaProjection frame captured.")
            } else null
        }

        if (!sc.isConnected.value) {
            val existing = sc.currentSnapshot.value
            return if (!liveFrame.isNullOrBlank()) {
                (existing ?: ScreenSnapshot()).copy(screenshotBase64 = liveFrame)
            } else existing
        }

        val captured = if (canUseVision) {
            runCatching { sc.captureSnapshot(includeScreenshot = liveFrame == null) }.getOrNull() ?: sc.currentSnapshot.value
        } else if (settings.continuousScreenWatch) {
            runCatching { sc.captureSnapshot(includeScreenshot = false) }.getOrNull() ?: sc.currentSnapshot.value
        } else {
            sc.currentSnapshot.value
        }

        return if (!liveFrame.isNullOrBlank()) {
            (captured ?: ScreenSnapshot()).copy(screenshotBase64 = liveFrame)
        } else {
            captured
        }
    }

    private fun computeScreenHash(snapshot: ScreenSnapshot?): String {
        if (snapshot == null) return ""
        val key = "${snapshot.packageName}|${snapshot.summary.take(500)}|${snapshot.nodes.size}|${snapshot.screenshotBase64?.length ?: 0}"
        return if (key == "||0|0") "" else key
    }

    private fun buildSystemPrompt(
        settings: AiSettings,
        memories: List<MemoryItem>,
        snapshot: ScreenSnapshot?,
        effectiveMode: ExecutionSpeedMode = settings.speedMode
    ): String = buildString {
        appendLine(settings.systemPersona.ifBlank { AiSettings.DEFAULT_SYSTEM_PERSONA })
        appendLine()
        val langGuidance = when (settings.language) {
            com.ansu.ai.core.model.AssistantLanguage.AUTO_HINGLISH ->
                "Language: Match the user's language (English, Hindi, or Hinglish)."
            com.ansu.ai.core.model.AssistantLanguage.HINDI_IN ->
                "Language: Respond in clear Hindi (Devanagari) unless asked for English."
            com.ansu.ai.core.model.AssistantLanguage.ENGLISH_IN ->
                "Language: Respond in clear English (India)."
            com.ansu.ai.core.model.AssistantLanguage.ENGLISH_US ->
                "Language: Respond in clear English (US)."
        }
        appendLine(langGuidance)
        if (effectiveMode == ExecutionSpeedMode.TURBO) {
            appendLine("Mode: TURBO — act immediately with minimal words; verify risky actions only.")
        } else {
            appendLine("Workflow: Observe → Plan → Execute → Verify. Verify screen changes after mutating actions before claiming completion.")
            appendLine("Roles: SCREEN, PHONE, BROWSER, CODER, DOCS (.docx/.xlsx/.pptx/.pdf/.md/.html), FILES, MEMORY, ORCHESTRATOR.")
        }
        val formattedSpeed = String.format(java.util.Locale.US, "%.1f", settings.actionSpeed)
        appendLine("Safety: ${settings.autonomyMode.name}. Speed: ${formattedSpeed}x (${effectiveMode.shortLabel}). Never enter passwords/OTPs/CVVs/payment details. Adapt immediately to USER LIVE CORRECTION.")

        if (memories.isNotEmpty()) {
            appendLine()
            appendLine("Relevant memories:")
            memories.forEach { mem ->
                appendLine("- [${mem.category}] ${mem.content}")
            }
        }

        val summaryCap = when (effectiveMode) {
            ExecutionSpeedMode.TURBO -> 600
            ExecutionSpeedMode.BALANCED -> 1000
            ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> 1500
        }
        if (snapshot != null && (snapshot.packageName.isNotBlank() || snapshot.summary.isNotBlank())) {
            appendLine()
            appendLine("Screen context:")
            if (snapshot.packageName.isNotBlank()) {
                appendLine("App: ${snapshot.packageName}")
            }
            if (snapshot.summary.isNotBlank()) {
                appendLine(snapshot.summary.take(summaryCap))
            }
        }
    }

    private fun shouldAutoAttachScreen(text: String): Boolean {
        val lower = text.lowercase()
        return SCREEN_VISION_HINTS.any { lower.contains(it) }
    }

    private fun isActive(requestId: String): Boolean = activeRequestId.get() == requestId

    private fun setState(newState: AssistantState, message: String? = null) {
        _state.value = newState
        overlayController?.updateState(newState, message)
        _events.tryEmit(AgentEvent.StateChanged(newState, message))
    }

    private fun emitStep(
        requestId: String,
        role: AgentRole,
        title: String,
        detail: String,
        status: StepStatus
    ): AgentStep {
        val step = AgentStep(
            id = "stp_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            requestId = requestId,
            role = role,
            title = title,
            detail = detail,
            status = status
        )
        _steps.update { current -> (current + step).takeLast(60) }
        _events.tryEmit(AgentEvent.StepUpdated(step))
        return step
    }

    private fun updateStepStatus(stepId: String, status: StepStatus, detail: String) {
        var updated: AgentStep? = null
        _steps.update { list ->
            list.map {
                if (it.id == stepId) {
                    val copy = it.copy(status = status, detail = detail.ifBlank { it.detail })
                    updated = copy
                    copy
                } else it
            }
        }
        updated?.let { _events.tryEmit(AgentEvent.StepUpdated(it)) }
    }

    private fun formatToolTitle(toolName: String): String =
        toolName.replace("_", " ").replaceFirstChar { it.uppercase() }

    private fun cleanForSpeech(text: String): String = text
        .replace(Regex("[*_`#]+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(360)

    private fun buildFriendlyError(t: Throwable, settings: AiSettings): String {
        val raw = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return when {
            t is LlmProviderException && t.statusCode == 401 ->
                "$raw Open Settings to check your ${settings.provider.displayName} API key."
            t is LlmProviderException && t.statusCode == 429 ->
                "$raw You can switch to Offline Assistant or try again shortly."
            else ->
                "Something went wrong: $raw"
        }
    }

    companion object {
        private val SCREEN_MUTATING_TOOLS = setOf(
            "tap",
            "long_press",
            "swipe",
            "scroll_screen",
            "click_text",
            "click_node",
            "type_text",
            "press_back",
            "press_home",
            "open_recents",
            "open_app",
            "open_url",
            "click_first_video",
            "browser_navigate",
            "browser_click",
            "browser_type",
            "browser_scroll"
        )

        private val UI_INTERACTION_TOOLS = setOf(
            "click_text",
            "click_node",
            "click_first_video",
            "type_text",
            "scroll_screen",
            "swipe",
            "tap",
            "long_press",
            "read_screen"
        )

        private val RETRYABLE_AFTER_LAUNCH_TOOLS = setOf(
            "click_text",
            "click_node",
            "type_text"
        )

        private val CORE_FAST_TOOLS = setOf(
            "read_screen",
            "click_text",
            "click_node",
            "click_first_video",
            "tap",
            "type_text",
            "scroll_screen",
            "swipe",
            "press_back",
            "press_home",
            "open_recents",
            "open_app",
            "get_battery",
            "get_time",
            "set_alarm",
            "set_timer",
            "toggle_flashlight",
            "search_web",
            "open_url"
        )

        private val BALANCED_ANNOTATION_TOOLS = setOf(
            "annotate_screen",
            "clear_annotations"
        )

        private val DIRECT_PAUSE_REGEX = Regex(
            """^(?:ruko|pause(?:\s+karo|\s+task)?|hold\s+on|रुको)$"""
        )
        private val DIRECT_RESUME_REGEX = Regex(
            """^(?:chalu\s+karo|resume(?:\s+karo|\s+task)?|aage\s+badho|continue|चालू\s+करो)$"""
        )
        private val DIRECT_STOP_REGEX = Regex(
            """^(?:stop(?:\s+working|\s+karo|\s+task|\s+now)?|band\s+karo|cancel(?:\s+task)?|बंद\s+करो)$"""
        )

        private val MULTI_STEP_CONNECTOR_REGEX = Regex(
            """(?:;|(?:\b(?:and then|and also|after that|uske baad|then|phir|fir|aur|and)\b)|उसके\s+बाद|और|फिर)""",
            RegexOption.IGNORE_CASE
        )

        private val COMPLEX_PROMPT_HINTS = listOf(
            "code", "html", "css", "javascript", "website", "web app", "build app",
            "create app", "spreadsheet", "excel", "xlsx", "presentation", "powerpoint",
            "pptx", "document", "docx", "word doc", "pdf", "report", "research",
            "compare", "analyze", "analyse", "summarize", "summarise", "workflow",
            "multi-step", "step by step", "debug", "refactor", "script", "project"
        )

        private val BROWSER_HINTS = listOf("browse", "browser", "website", "url", "http", "search", "google", "research", "web", "page", "buy", "price", "news", "youtube", "खोज")
        private val CODER_HINTS = listOf("code", "html", "css", "js", "javascript", "app", "project", "preview", "build", "debug", "script", "studio")
        private val DOCS_HINTS = listOf("doc", "docx", "word", "excel", "xlsx", "sheet", "spreadsheet", "ppt", "pptx", "slide", "presentation", "pdf", "csv", "markdown", "report")
        private val FILE_HINTS = listOf("file", "folder", "download", "storage", "directory", "save", "read", "delete", "rename", "copy", "move", "zip", "फाइल", "फोल्डर")
        private val MEMORY_HINTS = listOf("remember", "recall", "memory", "forget", "note", "yaad", "याद", "my name", "i prefer", "i like")
        private val COMMS_PHONE_HINTS = listOf("call", "sms", "text", "message", "whatsapp", "email", "mail", "gmail", "contact", "calendar", "alarm", "timer", "volume", "brightness", "wifi", "bluetooth", "flashlight", "torch", "battery", "settings", "phone", "कॉल", "मैसेज", "ईमेल")
        private val OVERLAY_HINTS = listOf("highlight", "circle", "arrow", "point", "annotate", "draw", "cursor", "minimize", "overlay", "character", "orb", "speed")

        private val SCREEN_VISION_HINTS = listOf(
            "on my screen",
            "on screen",
            "this screen",
            "what is this",
            "what's this",
            "look at",
            "screenshot",
            "see on my",
            "screen pe kya",
            "screen dekho",
            "स्क्रीन पर",
            "स्क्रीन देखो"
        )

        internal fun resolveEffectiveSpeedMode(
            userText: String,
            settings: AiSettings,
            attachScreen: Boolean = false
        ): ExecutionSpeedMode {
            if (settings.speedMode != ExecutionSpeedMode.AUTO) return settings.speedMode
            val trimmed = userText.trim()
            val lower = trimmed.lowercase()
            if (trimmed.length > 120 || COMPLEX_PROMPT_HINTS.any { lower.contains(it) }) {
                return ExecutionSpeedMode.DEEP
            }
            if (trimmed.length <= 45 &&
                !attachScreen &&
                !MULTI_STEP_CONNECTOR_REGEX.containsMatchIn(trimmed) &&
                SCREEN_VISION_HINTS.none { lower.contains(it) }
            ) {
                return ExecutionSpeedMode.TURBO
            }
            return ExecutionSpeedMode.BALANCED
        }

        internal fun historyLimitFor(mode: ExecutionSpeedMode): Int = when (mode) {
            ExecutionSpeedMode.TURBO -> 4
            ExecutionSpeedMode.BALANCED -> 8
            ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> 16
        }

        internal fun settleDelayMs(mode: ExecutionSpeedMode, actionSpeed: Float): Long {
            val speed = actionSpeed.coerceIn(0.5f, 2.0f)
            return when (mode) {
                ExecutionSpeedMode.TURBO -> (120L / speed).toLong().coerceIn(80L, 600L)
                ExecutionSpeedMode.BALANCED -> (260L / speed).toLong().coerceIn(120L, 900L)
                ExecutionSpeedMode.DEEP, ExecutionSpeedMode.AUTO -> (450L / speed).toLong().coerceIn(150L, 1200L)
            }
        }

        internal fun appLaunchSettleDelayMs(actionSpeed: Float): Long {
            val speed = actionSpeed.coerceIn(0.5f, 2.0f)
            return (1200L / speed).toLong().coerceIn(600L, 2400L)
        }

        internal fun appLaunchRetryDelayMs(actionSpeed: Float): Long {
            val speed = actionSpeed.coerceIn(0.5f, 2.0f)
            return (650L / speed).toLong().coerceIn(350L, 1300L)
        }

        internal fun selectRelevantTools(
            userText: String,
            effectiveMode: ExecutionSpeedMode,
            allDefs: List<ToolDefinition>
        ): List<ToolDefinition> {
            if (effectiveMode == ExecutionSpeedMode.DEEP) return allDefs
            val lower = userText.lowercase()
            val roles = mutableSetOf<AgentRole>()
            if (BROWSER_HINTS.any { lower.contains(it) }) roles.add(AgentRole.BROWSER)
            if (CODER_HINTS.any { lower.contains(it) }) roles.add(AgentRole.CODER)
            if (DOCS_HINTS.any { lower.contains(it) }) roles.add(AgentRole.DOCS)
            if (FILE_HINTS.any { lower.contains(it) }) roles.add(AgentRole.FILES)
            if (MEMORY_HINTS.any { lower.contains(it) }) roles.add(AgentRole.MEMORY)
            if (COMMS_PHONE_HINTS.any { lower.contains(it) }) roles.add(AgentRole.PHONE)
            if (OVERLAY_HINTS.any { lower.contains(it) }) roles.add(AgentRole.ORCHESTRATOR)

            val selected = allDefs.filter { def ->
                def.name in CORE_FAST_TOOLS ||
                    (effectiveMode == ExecutionSpeedMode.BALANCED && def.name in BALANCED_ANNOTATION_TOOLS) ||
                    def.agentRole in roles
            }
            return selected.ifEmpty { allDefs }
        }

        internal fun pruneOldScreenshots(
            conversation: MutableList<LlmChatMessage>,
            maxImagesKept: Int
        ) {
            var seenImages = 0
            for (i in conversation.indices.reversed()) {
                val msg = conversation[i]
                if (!msg.imageBase64.isNullOrBlank()) {
                    seenImages++
                    if (seenImages > maxImagesKept) {
                        conversation[i] = msg.copy(imageBase64 = null)
                    }
                }
            }
        }
    }
}
