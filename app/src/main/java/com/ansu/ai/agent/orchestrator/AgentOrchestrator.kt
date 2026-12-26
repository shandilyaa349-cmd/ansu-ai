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
import com.ansu.ai.core.model.ChatMessage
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
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.VoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
        _isRunning.value = true
        setState(AssistantState.THINKING, "Thinking...")
        val observeStep = emitStep(requestId, AgentRole.ORCHESTRATOR, "Observe", userText.take(100), StepStatus.RUNNING)

        try {
            // 1. Persist user message.
            memoryRepository.addMessage(
                ChatMessage(
                    id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    sessionId = sessionId,
                    role = MessageRole.USER,
                    content = userText
                )
            )

            // 2. Optional zero-API-key auto-memory extraction.
            // Note: autoMemoryExtractor (e.g. MemoryRepositoryImpl.extractAndSaveMemories) handles persistence directly.
            val extractor = autoMemoryExtractor
            if (settings.autoMemory && extractor != null) {
                runCatching {
                    extractor.invoke(userText)
                }
            }

            if (!isActive(requestId)) return

            // 3. Recall relevant memories and screen snapshot context.
            val recalledMemories = runCatching {
                memoryRepository.searchMemories(userText, limit = 6)
            }.getOrDefault(emptyList())

            val recentMessages = runCatching {
                memoryRepository.getRecentMessages(sessionId, limit = 16)
            }.getOrDefault(emptyList())

            val snapshot = captureContextSnapshot(attachScreen, settings)
            updateStepStatus(
                observeStep.id,
                StepStatus.DONE,
                buildString {
                    append("Recalled ${recalledMemories.size} memories")
                    if (snapshot != null && snapshot.packageName.isNotBlank()) {
                        append(" · App: ${snapshot.packageName}")
                    }
                }
            )

            if (!isActive(requestId)) return

            // 4. Execute either offline router or live LLM tool-calling loop.
            val useOffline = settings.provider == ProviderType.LOCAL_OFFLINE ||
                (settings.provider.requiresApiKey && settings.apiKey.isBlank())

            val finalResponse = if (useOffline) {
                runOfflineFlow(userText, settings, snapshot, requestId)
            } else {
                runLlmLoop(userText, recentMessages, recalledMemories, snapshot, settings, attachScreen, requestId)
            }

            if (!isActive(requestId)) return

            // 5. Persist assistant message & notify UI.
            val cleanReply = finalResponse.trim().ifBlank { "Done." }
            memoryRepository.addMessage(
                ChatMessage(
                    id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    sessionId = sessionId,
                    role = MessageRole.ASSISTANT,
                    content = cleanReply
                )
            )

            emitStep(requestId, AgentRole.ORCHESTRATOR, "Verify", cleanReply.take(120), StepStatus.DONE)
            _events.emit(AgentEvent.Completed(requestId, cleanReply))

            // 6. Optional spoken reply.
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

    private suspend fun runOfflineFlow(
        userText: String,
        settings: AiSettings,
        snapshot: ScreenSnapshot?,
        requestId: String
    ): String {
        val route = localRouter.route(userText, requestId)
        route.suggestedTab?.let { _events.emit(AgentEvent.NavigateTab(it)) }

        if (route.toolCalls.isEmpty()) {
            val base = route.directAnswer ?: route.spokenReply
            val keyHint = if (!route.matched && settings.provider.requiresApiKey && settings.apiKey.isBlank()) {
                "\n\nTip: Add a free API key for ${settings.provider.displayName} in Settings to unlock full AI reasoning."
            } else {
                ""
            }
            val text = base + keyHint
            _events.emit(AgentEvent.AssistantToken(requestId, text))
            return text
        }

        emitStep(
            requestId,
            AgentRole.ORCHESTRATOR,
            "Plan",
            route.toolCalls.joinToString(" → ") { it.toolName },
            StepStatus.DONE
        )

        val activePackage = snapshot?.packageName.orEmpty()
        val outcomes = mutableListOf<String>()
        var anyFailedOrBlocked = false

        for (call in route.toolCalls) {
            awaitIfPaused(requestId)
            if (!isActive(requestId)) return ""
            val result = executeWithSafety(call, settings, activePackage, requestId)
            if (result.success) {
                if (result.output.isNotBlank()) outcomes.add(result.output)
            } else {
                anyFailedOrBlocked = true
                outcomes.add(result.error ?: "Action '${call.toolName}' did not run.")
            }
            if (call.toolName in SCREEN_MUTATING_TOOLS && route.toolCalls.size > 1) {
                delay((450L / settings.actionSpeed.coerceIn(0.5f, 2.0f)).toLong().coerceIn(150L, 1200L))
            }
        }

        val combined = when {
            outcomes.isEmpty() -> route.spokenReply
            !anyFailedOrBlocked && outcomes.size == 1 -> outcomes.first()
            else -> outcomes.joinToString("\n")
        }
        _events.emit(AgentEvent.AssistantToken(requestId, combined))
        return combined
    }

    private suspend fun runLlmLoop(
        userText: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryItem>,
        snapshot: ScreenSnapshot?,
        settings: AiSettings,
        attachScreen: Boolean,
        requestId: String
    ): String {
        val systemPrompt = buildSystemPrompt(settings, memories, snapshot)
        val conversation = mutableListOf<LlmChatMessage>()
        conversation.add(LlmChatMessage(role = "system", content = systemPrompt))

        // Add prior messages (excluding the duplicate user message just persisted at the tail).
        val history = recentMessages.dropLastWhile {
            it.role == MessageRole.USER && it.content == userText
        }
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

        val definitions = toolRegistry.allDefinitions()
        val maxSteps = settings.maxSteps.coerceIn(1, 25)
        val useVision = settings.provider != ProviderType.LOCAL_OFFLINE &&
            (attachScreen || settings.continuousScreenWatch)
        var lastText = ""
        var activePackage = snapshot?.packageName.orEmpty()
        var lastScreenHash = computeScreenHash(snapshot)
        var lastStuckSignature: String? = null
        var consecutiveStuckCount = 0

        for (stepIndex in 1..maxSteps) {
            awaitIfPaused(requestId)
            if (!isActive(requestId)) return ""

            // Drain any live mid-task user corrections before calling the model.
            drainCorrectionsInto(conversation)

            setState(AssistantState.THINKING, if (stepIndex == 1) "Thinking..." else "Step $stepIndex/$maxSteps...")

            var emittedViaCallback = false
            val response = callLlmWithRetry(conversation, definitions, settings, requestId) {
                emittedViaCallback = true
            }
            if (!isActive(requestId)) return ""

            if (response.text.isNotBlank()) {
                lastText = response.text
                if (!emittedViaCallback) {
                    _events.emit(AgentEvent.AssistantToken(requestId, response.text))
                }
            }

            if (response.toolCalls.isEmpty()) {
                // If a correction arrived while the model was replying, continue loop to honor it!
                if (correctionQueue.isNotEmpty() && stepIndex < maxSteps) {
                    drainCorrectionsInto(conversation)
                    continue
                }
                return response.text.ifBlank { lastText }
            }

            // Record assistant tool-call message in conversation history.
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

            // Execute each requested tool through SafetyGuardian → ToolRegistry → AuditLog.
            for (call in normalizedCalls) {
                awaitIfPaused(requestId)
                if (!isActive(requestId)) return ""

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
                    val settleMs = (450L / settings.actionSpeed.coerceIn(0.5f, 2.0f)).toLong().coerceIn(150L, 1200L)
                    delay(settleMs)
                    awaitIfPaused(requestId)
                    if (!isActive(requestId)) return ""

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
                                    append("\n${updatedSnap.summary.take(1200)}")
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

                // Stuck-loop detection & smart recovery guidance.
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
                        return msg
                    }
                } else {
                    lastStuckSignature = null
                    consecutiveStuckCount = 0
                }
            }
        }

        return lastText.ifBlank {
            "I reached the maximum number of steps ($maxSteps) for this task. Here's where I stopped — ask me to continue if needed."
        }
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
        definitions: List<com.ansu.ai.core.model.ToolDefinition>,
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
        emitStep(requestId, AgentRole.ORCHESTRATOR, "Retrying provider", e.message ?: "Temporary error", StepStatus.RUNNING)
        delay(1500L)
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

        val result = toolRegistry.execute(call)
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
        snapshot: ScreenSnapshot?
    ): String = buildString {
        appendLine(settings.systemPersona.ifBlank { AiSettings.DEFAULT_SYSTEM_PERSONA })
        appendLine()
        val langGuidance = when (settings.language) {
            com.ansu.ai.core.model.AssistantLanguage.AUTO_HINGLISH ->
                "Language: Automatically match the user's language (English, Hindi/Devanagari, or Hinglish seamlessly)."
            com.ansu.ai.core.model.AssistantLanguage.HINDI_IN ->
                "Language: Respond in natural, clear Hindi (Devanagari) unless the user asks for English."
            com.ansu.ai.core.model.AssistantLanguage.ENGLISH_IN ->
                "Language: Respond in clear, natural English (India)."
            com.ansu.ai.core.model.AssistantLanguage.ENGLISH_US ->
                "Language: Respond in clear, natural English (US)."
        }
        appendLine(langGuidance)
        appendLine("Workflow: Follow Observe → Plan → Execute → Verify on every multi-step task. Verify screen changes after mutating actions before claiming completion.")
        appendLine("You coordinate specialist roles: SCREEN (read/tap/scroll/type), PHONE (apps/alarms/flashlight/battery/comms), BROWSER (navigate/search/extract/web_research), CODER (build live web apps in Code Studio), DOCS (create Word .docx, Excel .xlsx, PowerPoint .pptx, PDF, Markdown & HTML documents), FILES (sandboxed workspace files), MEMORY (remember/recall facts), and ORCHESTRATOR (floating annotations, cursor, minimize, speed, style & multi-step planning).")
        appendLine("Safety mode: ${settings.autonomyMode.name}. Action speed: ${"%.1f".format(settings.actionSpeed)}x. Continuous screen watch: ${settings.continuousScreenWatch}. Never ask for or enter passwords, OTPs, CVVs, or payment card numbers. If you receive a USER LIVE CORRECTION message, adapt immediately. Keep final answers concise and friendly for mobile voice playback.")

        if (memories.isNotEmpty()) {
            appendLine()
            appendLine("Relevant user memories:")
            memories.forEach { mem ->
                appendLine("- [${mem.category}] ${mem.content}")
            }
        }

        if (snapshot != null && (snapshot.packageName.isNotBlank() || snapshot.summary.isNotBlank())) {
            appendLine()
            appendLine("Current screen context:")
            if (snapshot.packageName.isNotBlank()) {
                appendLine("Active app: ${snapshot.packageName}")
            }
            if (snapshot.summary.isNotBlank()) {
                appendLine(snapshot.summary.take(1500))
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
            "browser_navigate",
            "browser_click",
            "browser_type",
            "browser_scroll"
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
    }
}
