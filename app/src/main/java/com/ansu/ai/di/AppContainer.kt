package com.ansu.ai.di

import android.content.Context
import android.content.Intent
import com.ansu.ai.AnsuApp
import com.ansu.ai.MainActivity
import com.ansu.ai.accessibility.AnsuAccessibilityService
import com.ansu.ai.accessibility.ScreenControllerHolder
import com.ansu.ai.agent.llm.MultiProviderLlmClient
import com.ansu.ai.agent.orchestrator.AgentOrchestrator
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.browser.AgentBrowserEngine
import com.ansu.ai.capture.ScreenCaptureService
import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AnnotationKind
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.OverlayAnnotation
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.PermissionStatus
import com.ansu.ai.core.model.ScreenCaptureProvider
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.VoiceSessionState
import com.ansu.ai.core.settings.SettingsStore
import com.ansu.ai.data.db.AnsuDatabase
import com.ansu.ai.data.repository.MemoryRepositoryImpl
import com.ansu.ai.docs.DocumentStudioEngine
import com.ansu.ai.files.FileManagerEngine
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
    val screenCaptureProvider: ScreenCaptureProvider = ScreenCaptureService.holder
    val phoneExecutor: PhoneToolsExecutor = PhoneToolsExecutor(
        context = appContext,
        foregroundPackageVerifier = {
            if (ScreenControllerHolder.isConnected.value) {
                ScreenControllerHolder.foregroundPackage.value.ifBlank { null }
            } else null
        }
    )
    val permissionChecker: PermissionChecker = PermissionChecker(appContext)

    val voiceEngine: VoiceEngine = VoiceEngine(appContext)
    val overlayController: OverlayController = OverlayBridge.asController(appContext)

    val browserEngine: AgentBrowserEngine = AgentBrowserEngine(appContext)
    val codeStudioEngine: CodeStudioEngine = CodeStudioEngine(appContext)
    val fileManagerEngine: FileManagerEngine = FileManagerEngine(appContext)
    val documentStudioEngine: DocumentStudioEngine = DocumentStudioEngine(appContext)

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
        onEvent = { event -> handleToolEvent(event) },
        fileManagerController = fileManagerEngine,
        screenCaptureProvider = screenCaptureProvider,
        onActionSpeedChanged = { speed ->
            val clamped = speed.coerceIn(0.5f, 2.0f)
            settingsStore.update { it.copy(actionSpeed = clamped) }
            ScreenControllerHolder.setActionSpeed(clamped)
        },
        documentController = documentStudioEngine,
        webResearcher = { query, maxResults -> browserEngine.researchWeb(query, maxResults) }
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
        screenCaptureProvider = screenCaptureProvider,
        autoMemoryExtractor = { text -> memoryRepository.extractAndSaveMemories(text) }
    )

    init {
        wireOverlayCallbacks()
        wireManualTakeover()
        observeSubsystems()
        refreshPermissions()
        scope.launch(Dispatchers.IO) {
            runCatching { codeStudioEngine.refreshProjects() }
        }
    }

    private fun wireManualTakeover() {
        ScreenControllerHolder.isAgentActingProvider = {
            orchestrator.state.value == AssistantState.ACTING
        }
        ScreenControllerHolder.onManualTakeoverDetected = {
            orchestrator.manualTakeover("Manual touch detected — paused")
            OverlayBridge.showOverlayMessage("Manual takeover — paused")
            notifyUser("Manual touch detected — Ansu paused.")
        }
    }

    private fun handleToolEvent(event: AgentEvent) {
        when (event) {
            is AgentEvent.NavigateTab -> _selectedTab.value = event.tab
            is AgentEvent.AnnotationStyleChanged -> applyAnnotationStyle(event)
            else -> Unit
        }
        _events.tryEmit(event)
    }

    private fun applyAnnotationStyle(event: AgentEvent.AnnotationStyleChanged) {
        settingsStore.update { current ->
            current.copy(
                annotationTextColor = event.textColor ?: current.annotationTextColor,
                annotationBgColor = event.bgColor ?: current.annotationBgColor,
                annotationAccentColor = event.accentColor ?: current.annotationAccentColor
            )
        }
        OverlayBridge.updateAnnotationStyle(
            textColor = event.textColor,
            bgColor = event.bgColor,
            accentColor = event.accentColor
        )
    }

    private fun wireOverlayCallbacks() {
        OverlayBridge.onOrbTap = {
            scope.launch {
                if (OverlayBridge.isPaused.value || orchestrator.isPaused.value) {
                    OverlayBridge.showOverlayMessage("Paused — tap Resume in notification or command bar")
                    return@launch
                }
                toggleVoiceInteraction()
            }
        }

        OverlayBridge.onTextSubmit = { submitted ->
            submitPrompt(submitted, fromVoice = false)
        }

        OverlayBridge.onCorrectSubmit = { feedback ->
            val clean = feedback.trim()
            if (clean.isNotEmpty()) {
                orchestrator.injectCorrection(clean)
                OverlayBridge.showOverlayMessage("Steering: ${clean.take(60)}")
            }
        }

        OverlayBridge.onTakeOverRequested = {
            orchestrator.manualTakeover("You took control — paused")
            OverlayBridge.showOverlayMessage("Manual takeover — paused")
            notifyUser("Manual takeover — Ansu paused.")
        }

        OverlayBridge.onApprovalDecision = { callId, approved ->
            orchestrator.resolveApproval(callId, approved)
        }

        OverlayBridge.onStopRequested = {
            voiceEngine.stopListening()
            voiceEngine.stopSpeaking()
            orchestrator.cancelCurrentTask()
            stopScreenCapture()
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
            voiceEngine.setPaused(paused)
            if (paused) {
                voiceEngine.stopListening()
                voiceEngine.stopSpeaking()
                orchestrator.pauseTask()
                OverlayBridge.updateState(AssistantState.PAUSED, "Paused — tap Resume to continue")
            } else {
                orchestrator.resumeTask()
                if (!orchestrator.isRunning.value) {
                    OverlayBridge.updateState(AssistantState.IDLE, "Ready")
                }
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
                    is AgentEvent.AnnotationStyleChanged -> {
                        applyAnnotationStyle(event)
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

        // Mirror orchestrator pause state onto OverlayBridge & VoiceEngine without callback loops.
        scope.launch {
            orchestrator.isPaused.collect { paused ->
                voiceEngine.setPaused(paused)
                OverlayBridge.setPausedFromOrchestrator(paused)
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

        // Refresh PermissionStatus whenever live MediaProjection capture starts or stops.
        scope.launch {
            screenCaptureProvider.isCapturing.collect {
                refreshPermissions()
            }
        }

        // Sync adaptive capture detail level with the user's selected ExecutionSpeedMode.
        scope.launch {
            settingsStore.settings.collect { current ->
                com.ansu.ai.capture.ScreenCaptureHolder.setHighDetail(
                    current.speedMode == com.ansu.ai.core.model.ExecutionSpeedMode.DEEP
                )
            }
        }

        // Mirror voice amplitude onto Floating Companion.
        scope.launch {
            voiceEngine.amplitudeFlow.collect { level ->
                OverlayBridge.updateVoiceLevel(level)
            }
        }

        // Reflect explicit voice session states when orchestrator is idle.
        scope.launch {
            voiceEngine.sessionState.collect { sessionState ->
                if (orchestrator.isRunning.value || orchestrator.isPaused.value) return@collect
                when (sessionState) {
                    VoiceSessionState.LISTENING -> {
                        OverlayBridge.updateState(AssistantState.LISTENING, "Listening...")
                    }
                    VoiceSessionState.PROCESSING -> {
                        val partial = voiceEngine.partialTranscript.value.trim()
                        OverlayBridge.updateState(
                            AssistantState.THINKING,
                            partial.ifEmpty { "Processing..." }
                        )
                    }
                    VoiceSessionState.SPEAKING -> {
                        OverlayBridge.updateState(AssistantState.SPEAKING, "Speaking...")
                    }
                    VoiceSessionState.STOPPED -> {
                        OverlayBridge.updateState(AssistantState.IDLE, "Stopped")
                    }
                    VoiceSessionState.ERROR -> {
                        val err = voiceEngine.lastError.value?.takeIf { it.isNotBlank() }
                            ?: "Voice recognition error"
                        OverlayBridge.updateState(AssistantState.ERROR, err)
                    }
                    VoiceSessionState.IDLE -> {
                        val current = OverlayBridge.assistantState.value
                        if (current == AssistantState.LISTENING ||
                            current == AssistantState.SPEAKING ||
                            current == AssistantState.THINKING
                        ) {
                            OverlayBridge.updateState(AssistantState.IDLE, null)
                        }
                    }
                }
            }
        }

        // Mirror partial speech transcripts to subtitle during listening and processing.
        scope.launch {
            voiceEngine.partialTranscript.collect { partial ->
                val state = voiceEngine.sessionState.value
                if (partial.isNotBlank() &&
                    (state == VoiceSessionState.LISTENING || state == VoiceSessionState.PROCESSING)
                ) {
                    OverlayBridge.updateSubtitle(partial)
                }
            }
        }

        // Apply live voice, language, gesture speed, manual takeover, annotation style, and screen-watch interval settings.
        scope.launch {
            settingsStore.settings.collect { current ->
                voiceEngine.setAutoListen(current.autoListen && current.voiceEnabled)
                voiceEngine.setSpeechRate(current.speechRate)
                voiceEngine.setLanguage(current.language)
                ScreenControllerHolder.setActionSpeed(current.actionSpeed)
                ScreenControllerHolder.manualTakeoverEnabled = current.manualTakeoverAutoPause
                ScreenCaptureService.updateInterval(current.screenWatchIntervalMs)
                OverlayBridge.updateAnnotationStyle(
                    textColor = current.annotationTextColor,
                    bgColor = current.annotationBgColor,
                    accentColor = current.annotationAccentColor
                )
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
    }

    fun setAttachScreenNext(enabled: Boolean) {
        _attachScreenNext.value = enabled
    }

    fun setOverlayMinimized(minimized: Boolean) {
        overlayController.setMinimized(minimized)
    }

    fun openAssistant() {
        val started = startOverlay()
        if (!started) {
            _selectedTab.value = MainTab.SETUP
        } else {
            OverlayBridge.showOverlayMessage("Ansu is ready! Tap me to talk.")
        }
    }

    fun startScreenCapture(resultCode: Int, data: Intent): Boolean {
        val interval = settingsStore.current().screenWatchIntervalMs
        val started = ScreenCaptureService.start(appContext, resultCode, data, interval)
        refreshPermissions()
        return started
    }

    fun stopScreenCapture() {
        ScreenCaptureService.stop(appContext)
        refreshPermissions()
    }

    fun toggleVoiceInteraction() {
        val currentState = orchestrator.state.value
        val voiceState = voiceEngine.sessionState.value
        when {
            voiceState == VoiceSessionState.LISTENING || voiceState == VoiceSessionState.PROCESSING -> {
                voiceEngine.stopListening()
                if (!orchestrator.isRunning.value && !orchestrator.isPaused.value) {
                    OverlayBridge.updateState(AssistantState.IDLE, "Stopped")
                }
            }
            voiceState == VoiceSessionState.SPEAKING ||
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
            val msg = "Microphone permission is required for voice commands."
            OverlayBridge.updateState(AssistantState.ERROR, msg)
            notifyUser(msg)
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
                OverlayBridge.updateState(AssistantState.ERROR, message)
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

        // Live mid-task steering / correction when Ansu is already working or paused.
        if (orchestrator.isRunning.value || orchestrator.isPaused.value) {
            orchestrator.injectCorrection(clean)
            OverlayBridge.showOverlayMessage("Got it — adjusting: ${clean.take(60)}")
            notifyUser("Sent live correction to Ansu.")
            return
        }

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
            notifyUser("Grant 'Display over other apps' permission to launch the floating assistant.")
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
        val accent = settingsStore.current().annotationAccentColor
        val annotations = listOf(
            OverlayAnnotation(
                id = "test_circle_${UUID.randomUUID().toString().take(6)}",
                kind = AnnotationKind.CIRCLE,
                x = cx,
                y = cy,
                width = radius * 2f,
                height = radius * 2f,
                label = "Ansu Live Vision",
                colorHex = accent,
                durationMs = 3000L
            ),
            OverlayAnnotation(
                id = "test_cursor_${UUID.randomUUID().toString().take(6)}",
                kind = AnnotationKind.CURSOR,
                x = cx,
                y = cy,
                x2 = cx - radius * 0.9f,
                y2 = cy + radius * 0.8f,
                label = "AI Pointer",
                colorHex = accent,
                durationMs = 2600L
            ),
            OverlayAnnotation(
                id = "test_label_${UUID.randomUUID().toString().take(6)}",
                kind = AnnotationKind.LABEL,
                x = cx,
                y = cy + radius + (24f * metrics.density),
                label = "Skydive annotation active",
                colorHex = accent,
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
        notifyUser("Showing sample screen annotation & AI cursor.")
    }

    fun notifyUser(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    /**
     * Releases voice resources when the Activity finishes permanently and no overlay is active.
     */
    fun shutdown() {
        voiceEngine.shutdown()
        orchestrator.cancelCurrentTask()
        stopScreenCapture()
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
