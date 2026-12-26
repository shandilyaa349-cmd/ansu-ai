package com.ansu.ai.overlay

import android.content.Context
import com.ansu.ai.core.model.ApprovalRequest
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.OverlayAnnotation
import com.ansu.ai.core.model.OverlayController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Decoupled process-wide bridge connecting [FloatingAssistantService], the Compose app,
 * and the agent orchestrator without introducing circular references.
 */
object OverlayBridge {

    const val DEFAULT_TEXT_COLOR = "#E6FBFF"
    const val DEFAULT_BG_COLOR = "#E60F1420"
    const val DEFAULT_ACCENT_COLOR = "#00E5FF"

    internal interface AnnotationSink {
        fun showAnnotation(annotation: OverlayAnnotation)
        fun showAnnotations(annotations: List<OverlayAnnotation>)
        fun clearAnnotations()
    }

    private val _isOverlayVisible = MutableStateFlow(false)
    val isOverlayVisible: StateFlow<Boolean> = _isOverlayVisible.asStateFlow()

    private val _assistantState = MutableStateFlow(AssistantState.IDLE)
    val assistantState: StateFlow<AssistantState> = _assistantState.asStateFlow()

    private val _subtitle = MutableStateFlow<String?>(null)
    val subtitle: StateFlow<String?> = _subtitle.asStateFlow()

    private val _voiceLevel = MutableStateFlow(0f)
    val voiceLevel: StateFlow<Float> = _voiceLevel.asStateFlow()

    private val _activeAnnotations = MutableStateFlow<List<OverlayAnnotation>>(emptyList())
    val activeAnnotations: StateFlow<List<OverlayAnnotation>> = _activeAnnotations.asStateFlow()

    private val _pendingApproval = MutableStateFlow<ApprovalRequest?>(null)
    val pendingApproval: StateFlow<ApprovalRequest?> = _pendingApproval.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _isMinimized = MutableStateFlow(false)
    val isMinimized: StateFlow<Boolean> = _isMinimized.asStateFlow()

    private val _annotationTextColor = MutableStateFlow(DEFAULT_TEXT_COLOR)
    val annotationTextColor: StateFlow<String> = _annotationTextColor.asStateFlow()

    private val _annotationBgColor = MutableStateFlow(DEFAULT_BG_COLOR)
    val annotationBgColor: StateFlow<String> = _annotationBgColor.asStateFlow()

    private val _annotationAccentColor = MutableStateFlow(DEFAULT_ACCENT_COLOR)
    val annotationAccentColor: StateFlow<String> = _annotationAccentColor.asStateFlow()

    private val _orbTapEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val orbTapEvents: SharedFlow<Unit> = _orbTapEvents.asSharedFlow()

    private val _textSubmitEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val textSubmitEvents: SharedFlow<String> = _textSubmitEvents.asSharedFlow()

    private val _stopRequestedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val stopRequestedEvents: SharedFlow<Unit> = _stopRequestedEvents.asSharedFlow()

    private val _pauseToggledEvents = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val pauseToggledEvents: SharedFlow<Boolean> = _pauseToggledEvents.asSharedFlow()

    private val _approvalDecisionEvents = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 8)
    val approvalDecisionEvents: SharedFlow<Pair<String, Boolean>> = _approvalDecisionEvents.asSharedFlow()

    // Direct callback hooks for lightweight wiring from AppContainer / MainActivity.
    @Volatile var onOrbTap: (() -> Unit)? = null
    @Volatile var onTextSubmit: ((String) -> Unit)? = null
    @Volatile var onCorrectSubmit: ((String) -> Unit)? = null
    @Volatile var onApprovalDecision: ((callId: String, approved: Boolean) -> Unit)? = null
    @Volatile var onStopRequested: (() -> Unit)? = null
    @Volatile var onOpenAppRequested: (() -> Unit)? = null
    @Volatile var onPauseToggled: ((paused: Boolean) -> Unit)? = null
    @Volatile var onTakeOverRequested: (() -> Unit)? = null

    @Volatile
    private var approvalCallback: ((approved: Boolean) -> Unit)? = null

    @Volatile
    internal var annotationSink: AnnotationSink? = null

    fun updateState(state: AssistantState, subtitle: String? = _subtitle.value) {
        _assistantState.value = state
        if (state == AssistantState.PAUSED) {
            _isPaused.value = true
        } else if (state == AssistantState.LISTENING || state == AssistantState.ACTING || state == AssistantState.THINKING) {
            _isPaused.value = false
        }
        if (subtitle != null || state == AssistantState.IDLE) {
            _subtitle.value = subtitle
        }
    }

    fun updateSubtitle(text: String?) {
        _subtitle.value = text
    }

    /**
     * Shows a transient overlay message/subtitle even when MainActivity is in background.
     */
    fun showOverlayMessage(message: String) {
        val clean = message.trim()
        if (clean.isNotEmpty()) {
            _subtitle.value = clean
        }
    }

    fun updateVoiceLevel(level: Float) {
        _voiceLevel.value = level.coerceIn(0f, 1f)
    }

    fun updateAnnotationStyle(
        textColor: String? = null,
        bgColor: String? = null,
        accentColor: String? = null
    ) {
        if (!textColor.isNullOrBlank()) _annotationTextColor.value = textColor.trim()
        if (!bgColor.isNullOrBlank()) _annotationBgColor.value = bgColor.trim()
        if (!accentColor.isNullOrBlank()) _annotationAccentColor.value = accentColor.trim()
    }

    /**
     * Updates pause state from the orchestrator without firing [onPauseToggled] back into it.
     */
    fun setPausedFromOrchestrator(paused: Boolean) {
        _isPaused.value = paused
        if (paused && _assistantState.value != AssistantState.IDLE) {
            _assistantState.value = AssistantState.PAUSED
        } else if (!paused && _assistantState.value == AssistantState.PAUSED) {
            _assistantState.value = AssistantState.IDLE
        }
    }

    fun showAnnotation(annotation: OverlayAnnotation) {
        val sink = annotationSink
        if (sink != null) {
            sink.showAnnotation(annotation)
        } else {
            _activeAnnotations.value = _activeAnnotations.value
                .filterNot { it.id == annotation.id } + annotation
        }
    }

    fun showAnnotations(annotations: List<OverlayAnnotation>) {
        if (annotations.isEmpty()) return
        val sink = annotationSink
        if (sink != null) {
            sink.showAnnotations(annotations)
        } else {
            val newIds = annotations.map { it.id }.toSet()
            _activeAnnotations.value = _activeAnnotations.value
                .filterNot { it.id in newIds } + annotations
        }
    }

    fun clearAnnotations() {
        val sink = annotationSink
        if (sink != null) {
            sink.clearAnnotations()
        } else {
            _activeAnnotations.value = emptyList()
        }
    }

    fun showApproval(
        request: ApprovalRequest,
        onDecision: ((approved: Boolean) -> Unit)? = null
    ) {
        approvalCallback = onDecision
        _pendingApproval.value = request
        _assistantState.value = AssistantState.AWAITING_APPROVAL
        _subtitle.value = request.title
    }

    fun hideApproval() {
        approvalCallback = null
        _pendingApproval.value = null
    }

    fun setMinimized(minimized: Boolean) {
        _isMinimized.value = minimized
    }

    fun emitTakeOver() {
        onTakeOverRequested?.invoke()
    }

    /**
     * Convenience [OverlayController] adapter backed by [FloatingAssistantService] and [OverlayBridge].
     */
    fun asController(context: Context): OverlayController {
        val appContext = context.applicationContext
        return object : OverlayController {
            override val isOverlayRunning: StateFlow<Boolean> = isOverlayVisible
            override val annotations: StateFlow<List<OverlayAnnotation>> = activeAnnotations
            override val assistantState: StateFlow<AssistantState> = this@OverlayBridge.assistantState

            override fun startOverlay(): Boolean = FloatingAssistantService.start(appContext)

            override fun stopOverlay() {
                FloatingAssistantService.stop(appContext)
            }

            override fun updateState(state: AssistantState, caption: String?) {
                this@OverlayBridge.updateState(state, caption)
            }

            override fun showAnnotations(annotations: List<OverlayAnnotation>) {
                this@OverlayBridge.showAnnotations(annotations)
            }

            override fun clearAnnotations() {
                this@OverlayBridge.clearAnnotations()
            }

            override fun showApprovalCard(
                request: ApprovalRequest,
                onDecision: (approved: Boolean) -> Unit
            ) {
                showApproval(request, onDecision)
            }

            override fun hideApprovalCard() {
                hideApproval()
            }

            override fun setMinimized(minimized: Boolean) {
                this@OverlayBridge.setMinimized(minimized)
            }
        }
    }

    internal fun setOverlayVisible(visible: Boolean) {
        _isOverlayVisible.value = visible
        if (!visible) {
            _isPaused.value = false
            _isMinimized.value = false
        }
    }

    internal fun setActiveAnnotations(list: List<OverlayAnnotation>) {
        _activeAnnotations.value = list
    }

    internal fun setPaused(paused: Boolean) {
        _isPaused.value = paused
        if (paused) {
            _assistantState.value = AssistantState.PAUSED
        } else if (_assistantState.value == AssistantState.PAUSED) {
            _assistantState.value = AssistantState.IDLE
        }
        _pauseToggledEvents.tryEmit(paused)
        onPauseToggled?.invoke(paused)
    }

    internal fun emitOrbTap() {
        _orbTapEvents.tryEmit(Unit)
        onOrbTap?.invoke()
    }

    internal fun emitTextSubmit(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _textSubmitEvents.tryEmit(trimmed)
        onTextSubmit?.invoke(trimmed)
    }

    internal fun emitCorrectSubmit(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        onCorrectSubmit?.invoke(trimmed)
    }

    internal fun emitStopRequested() {
        _stopRequestedEvents.tryEmit(Unit)
        onStopRequested?.invoke()
    }

    internal fun emitApprovalDecision(callId: String, approved: Boolean) {
        val callback = approvalCallback
        approvalCallback = null
        _pendingApproval.value = null
        callback?.invoke(approved)
        _approvalDecisionEvents.tryEmit(callId to approved)
        onApprovalDecision?.invoke(callId, approved)
    }

    internal fun requestOpenApp() {
        onOpenAppRequested?.invoke()
    }
}
