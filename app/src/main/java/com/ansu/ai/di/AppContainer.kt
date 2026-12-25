package com.ansu.ai.di

import android.content.Context
import android.content.Intent
import com.ansu.ai.AnsuApp
import com.ansu.ai.MainActivity
import com.ansu.ai.accessibility.AnsuAccessibilityService
import com.ansu.ai.agent.llm.MultiProviderLlmClient
import com.ansu.ai.agent.orchestrator.AgentOrchestrator
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.browser.AgentBrowserEngine
import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AnnotationKind
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.OverlayAnnotation
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.PermissionStatus
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.settings.SettingsStore
import com.ansu.ai.data.db.AnsuDatabase
import com.ansu.ai.data.repository.MemoryRepositoryImpl
import com.ansu.ai.overlay.FloatingAssistantService
import com.ansu.ai.overlay.OverlayBridge
import com.ansu.ai.phone.PermissionChecker
import com.ansu.ai.phone.PhoneToolsExecutor
import com.ansu.ai.studio.CodeStudioEngine
import com.ansu.ai.voice.VoiceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Real composition root wiring every Ansu AI subsystem together with zero stubs or mocks.
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsStore: SettingsStore = if (AnsuApp.isInitialized) {
        AnsuApp.instance.settingsStore
    } else {
        SettingsStore(appContext)
    }

    val database: AnsuDatabase = AnsuDatabase.getInstance(appContext)
    val memoryRepository: MemoryRepositoryImpl = MemoryRepositoryImpl(database)

    val screenController: ScreenController = AnsuAccessibilityService.controller
    val phoneExecutor: PhoneToolsExecutor = PhoneToolsExecutor(appContext)
    val permissionChecker: PermissionChecker = PermissionChecker(appContext)

    val voiceEngine: VoiceEngine = VoiceEngine(appContext)
    val overlayController: OverlayController = OverlayBridge.asController(appContext)

    val browserEngine: AgentBrowserEngine = AgentBrowserEngine(appContext)
    val codeStudioEngine: CodeStudioEngine = CodeStudioEngine(appContext)

    val llmClient: MultiProviderLlmClient = MultiProviderLlmClient(settingsStore)
    val safetyGuardian: SafetyGuardian = SafetyGuardian()

    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events.asSharedFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private val _permissionStatus = MutableStateFlow(permissionChecker.checkStatus())
    val permissionStatus: StateFlow<PermissionStatus> = _permissionStatus.asStateFlow()

    private val _selectedTab = MutableStateFlow(MainTab.ASSISTANT)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _attachScreenNext = MutableStateFlow(false)
    val attachScreenNext: StateFlow<Boolean> = _attachScreenNext.asStateFlow()

    val toolRegistry: ToolRegistry = ToolRegistry(
        screenController = screenController,
        phoneExecutor = phoneExecutor,
        browserController = browserEngine,
        codeStudioController = codeStudioEngine,
        memoryRepository = memoryRepository,
        overlayController = overlayController,
        onEvent = { event -> handleToolEvent(event) }
    )

    val orchestrator: AgentOrchestrator = AgentOrchestrator(
        settingsRepository = settingsStore,
        memoryRepository = memoryRepository,
        llmClient = llmClient,
        toolRegistry = toolRegistry,
        safetyGuardian = safetyGuardian,
        voiceController = voiceEngine,
        overlayController = overlayController,
        screenController = screenController,
        autoMemoryExtractor = { text -> memoryRepository.extractAndSaveMemories(text) }
    )

    init {
        wireOverlayCallbacks()
        observeSubsystems()
        refreshPermissions()
        scope.launch(Dispatchers.IO) {
            runCatching { codeStudioEngine.refreshProjects() }
        }
    }

    private fun handleToolEvent(event: AgentEvent) {
        if (event is AgentEvent.NavigateTab) {
            _selectedTab.value = event.tab
        }
        _events.tryEmit(event)
    }

    private fun wireOverlayCallbacks() {
        OverlayBridge.onOrbTap = {
            scope.launch {
                if (OverlayBridge.isPaused.value) {
                    notifyUser("Floating orb is paused. Resume it from the notification.")
                    return@launch
                }
                toggleVoiceInteraction()
            }
        }

        OverlayBridge.onTextSubmit = { submitted ->
            submitPrompt(submitted, fromVoice = false)
        }

        OverlayBridge.onApprovalDecision = { callId, approved ->
            orchestrator.resolveApproval(callId, approved)
        }

        OverlayBridge.onStopRequested = {
            voiceEngine.stopListening()
            voiceEngine.stopSpeaking()
            orchestrator.cancelCurrentTask()
            OverlayBridge.updateState(AssistantState.IDLE, "Stopped")
        }

        OverlayBridge.onOpenAppRequested = {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            runCatching { appContext.startActivity(intent) }
        }

        OverlayBridge.onPauseToggled = { paused ->
            if (paused) {
                voiceEngine.stopListening()
                voiceEngine.stopSpeaking()
                OverlayBridge.updateState(AssistantState.IDLE, "Paused")
            } else {
                OverlayBridge.updateState(AssistantState.IDLE, "Ready")
            }
        }
    }

    private fun observeSubsystems() {
        // Mirror orchestrator events onto UI flow & OverlayBridge.
        scope.launch {
            orchestrator.events.collect { event ->
                when (event) {
                    is AgentEvent.StateChanged -> {
                        OverlayBridge.updateState(event.state, event.message)
                    }
                    is AgentEvent.PartialTranscript -> {
                        if (event.text.isNotBlank()) {
                            OverlayBridge.updateSubtitle(event.text)
                        }
                    }
                    is AgentEvent.FinalTranscript -> {
                        if (event.text.isNotBlank()) {
                            OverlayBridge.updateSubtitle(event.text)
                        }
                    }
                    is AgentEvent.ApprovalRequired -> {
                        OverlayBridge.showApproval(event.request) { approved ->
                            orchestrator.resolveApproval(event.request.callId, approved)
                        }
                    }
                    is AgentEvent.AnnotationRequested -> {
                        overlayController.showAnnotations(event.annotations)
                    }
                    AgentEvent.AnnotationCleared -> {
                        overlayController.clearAnnotations()
                    }
                    is AgentEvent.NavigateTab -> {
                        _selectedTab.value = event.tab
                    }
                    is AgentEvent.ErrorEvent -> {
                        OverlayBridge.updateState(AssistantState.ERROR, event.message)
                        _snackbarMessages.tryEmit(event.message)
                    }
                    is AgentEvent.Completed -> {
                        val preview = event.responseText.take(120).ifBlank { "Done" }
                        OverlayBridge.updateSubtitle(preview)
                    }
                    is AgentEvent.AssistantToken,
                    is AgentEvent.StepUpdated -> Unit
                }
                _events.tryEmit(event)
            }
        }

        // Keep OverlayBridge approval mirrored with SafetyGuardian.pendingApproval.
        scope.launch {
            orchestrator.pendingApproval.collect { request ->
                if (request == null) {
                    if (OverlayBridge.pendingApproval.value != null) {
                        OverlayBridge.hideApproval()
                    }
                } else if (OverlayBridge.pendingApproval.value?.callId != request.callId) {
                    OverlayBridge.showApproval(request) { approved ->
                        orchestrator.resolveApproval(request.callId, approved)
                    }
                }
            }
        }

        // Mirror voice amplitude onto Floating Orb.
        scope.launch {
            voiceEngine.amplitudeFlow.collect { level ->
                OverlayBridge.updateVoiceLevel(level)
            }
        }

        // Reflect voice listening / speaking states when orchestrator is idle.
        scope.launch {
            voiceEngine.isListening.collect { listening ->
                if (listening && !orchestrator.isRunning.value) {
                    OverlayBridge.updateState(AssistantState.LISTENING, "Listening...")
                } else if (!listening && !voiceEngine.isSpeaking.value &&
                    OverlayBridge.assistantState.value == AssistantState.LISTENING &&
                    !orchestrator.isRunning.value
                ) {
                    OverlayBridge.updateState(AssistantState.IDLE, null)
                }
            }
        }

        scope.launch {
            voiceEngine.isSpeaking.collect { speaking ->
                if (speaking && !orchestrator.isRunning.value) {
                    OverlayBridge.updateState(AssistantState.SPEAKING, "Speaking...")
                } else if (!speaking && !voiceEngine.isListening.value &&
                    OverlayBridge.assistantState.value == AssistantState.SPEAKING &&
                    !orchestrator.isRunning.value
                ) {
                    OverlayBridge.updateState(AssistantState.IDLE, null)
                }
            }
        }

        // Mirror partial speech transcripts to subtitle.
        scope.launch {
            voiceEngine.partialTranscript.collect { partial ->
                if (partial.isNotBlank() && voiceEngine.isListening.value) {
                    OverlayBridge.updateSubtitle(partial)
                }
            }
        }

        // Apply live voice settings updates.
        scope.launch {
            settingsStore.settings.collect { current ->
                voiceEngine.setAutoListen(current.autoListen && current.voiceEnabled)
                voiceEngine.setSpeechRate(current.speechRate)
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
    }

    fun setAttachScreenNext(enabled: Boolean) {
        _attachScreenNext.value = enabled
    }

    fun toggleVoiceInteraction() {
        val currentState = orchestrator.state.value
        when {
            voiceEngine.isListening.value -> {
                voiceEngine.stopListening()
                if (!orchestrator.isRunning.value) {
                    OverlayBridge.updateState(AssistantState.IDLE, null)
                }
            }
            voiceEngine.isSpeaking.value ||
                currentState == AssistantState.THINKING ||
                currentState == AssistantState.ACTING -> {
                // Barge-in: stop speech/task and begin listening immediately.
                voiceEngine.stopSpeaking()
                orchestrator.cancelCurrentTask()
                startVoiceCapture()
            }
            else -> startVoiceCapture()
        }
    }

    private fun startVoiceCapture() {
        if (!permissionChecker.isMicrophoneGranted()) {
            notifyUser("Microphone permission is required for voice commands.")
            _selectedTab.value = MainTab.SETUP
            return
        }
        OverlayBridge.updateState(AssistantState.LISTENING, "Listening...")
        voiceEngine.startListening(
            onResult = { transcript ->
                val clean = transcript.trim()
                if (clean.isNotEmpty()) {
                    OverlayBridge.updateSubtitle(clean)
                    submitPrompt(clean, fromVoice = true)
                }
            },
            onError = { message ->
                OverlayBridge.updateState(AssistantState.IDLE, message)
                notifyUser(message)
            }
        )
    }

    fun submitPrompt(
        text: String,
        sessionId: String = "default",
        attachScreen: Boolean = _attachScreenNext.value,
        fromVoice: Boolean = false,
        navigateToAssistant: Boolean = false
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (navigateToAssistant) {
            _selectedTab.value = MainTab.ASSISTANT
        }
        _attachScreenNext.value = false
        scope.launch(Dispatchers.IO) {
            if (attachScreen) {
                orchestrator.submitCommand(
                    text = clean,
                    sessionId = sessionId,
                    attachScreen = true
                )
            } else {
                orchestrator.submitUserMessage(
                    text = clean,
                    sessionId = sessionId,
                    fromVoice = fromVoice
                )
            }
        }
    }

    fun refreshPermissions(): PermissionStatus {
        val updated = permissionChecker.checkStatus()
        _permissionStatus.value = updated
        return updated
    }

    fun startOverlay(): Boolean {
        val started = FloatingAssistantService.start(appContext)
        refreshPermissions()
        if (!started) {
            notifyUser("Grant 'Display over other apps' permission to launch the floating orb.")
        }
        return started
    }

    fun stopOverlay() {
        FloatingAssistantService.stop(appContext)
        refreshPermissions()
    }

    fun showTestAnnotation() {
        val metrics = appContext.resources.displayMetrics
        val cx = metrics.widthPixels * 0.5f
        val cy = metrics.heightPixels * 0.42f
        val radius = 84f * metrics.density
        val annotations = listOf(
            OverlayAnnotation(
                id = "test_circle_${UUID.randomUUID().toString().take(6)}",
                kind = AnnotationKind.CIRCLE,
                x = cx,
                y = cy,
                width = radius * 2f,
                height = radius * 2f,
                label = "Ansu Live Vision",
                colorHex = "#00E5FF",
                durationMs = 3000L
            ),
            OverlayAnnotation(
                id = "test_label_${UUID.randomUUID().toString().take(6)}",
                kind = AnnotationKind.LABEL,
                x = cx,
                y = cy + radius + (24f * metrics.density),
                label = "Skydive annotation active",
                colorHex = "#8B5CF6",
                durationMs = 3000L
            )
        )
        if (!FloatingAssistantService.canDrawOverlays(appContext)) {
            notifyUser("Enable 'Display over other apps' first to preview annotations.")
            return
        }
        if (!OverlayBridge.isOverlayVisible.value) {
            FloatingAssistantService.start(appContext)
        }
        overlayController.showAnnotations(annotations)
        notifyUser("Showing sample screen annotation.")
    }

    fun notifyUser(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    /**
     * Releases voice resources when the Activity finishes permanently.
     * Deliberately does NOT stop [FloatingAssistantService] so the floating orb keeps running.
     */
    fun shutdown() {
        voiceEngine.shutdown()
        orchestrator.cancelCurrentTask()
        scope.cancel()
        if (cached === this) {
            cached = null
        }
        if (AnsuApp.isInitialized && AnsuApp.instance.appContainer === this) {
            AnsuApp.instance.appContainer = null
        }
    }

    companion object {
        @Volatile
        private var cached: AppContainer? = null

        fun getOrCreate(context: Context): AppContainer {
            val existingFromApp = if (AnsuApp.isInitialized) {
                AnsuApp.instance.appContainer as? AppContainer
            } else null
            if (existingFromApp != null) return existingFromApp

            val existing = cached
            if (existing != null) return existing

            return synchronized(this) {
                val appCheck = if (AnsuApp.isInitialized) {
                    AnsuApp.instance.appContainer as? AppContainer
                } else null
                appCheck ?: cached ?: AppContainer(context.applicationContext).also { created ->
                    cached = created
                    if (AnsuApp.isInitialized) {
                        AnsuApp.instance.appContainer = created
                    }
                }
            }
        }
    }
}
