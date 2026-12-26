package com.ansu.ai.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

interface SettingsRepository {
    val settings: StateFlow<AiSettings>
    fun current(): AiSettings
    fun update(transform: (AiSettings) -> AiSettings)
    fun save(settings: AiSettings)
    fun resetToDefaults()
}

interface MemoryRepository {
    fun observeMessages(sessionId: String = "default"): Flow<List<ChatMessage>>
    suspend fun getRecentMessages(sessionId: String = "default", limit: Int = 30): List<ChatMessage>
    suspend fun addMessage(message: ChatMessage)
    suspend fun clearSession(sessionId: String = "default")

    fun observeMemories(): Flow<List<MemoryItem>>
    suspend fun searchMemories(query: String, limit: Int = 10): List<MemoryItem>
    suspend fun saveMemory(item: MemoryItem): MemoryItem
    suspend fun deleteMemory(id: String)
    suspend fun setMemoryPinned(id: String, pinned: Boolean)

    fun observeAuditLogs(limit: Int = 100): Flow<List<AuditLogEntry>>
    suspend fun logAudit(entry: AuditLogEntry)

    fun observeMacros(): Flow<List<WorkflowMacro>>
    suspend fun saveMacro(macro: WorkflowMacro)
    suspend fun deleteMacro(id: String)
    suspend fun incrementMacroUse(id: String)
}

interface ScreenController {
    val isConnected: StateFlow<Boolean>
    val currentSnapshot: StateFlow<ScreenSnapshot?>

    suspend fun captureSnapshot(includeScreenshot: Boolean = false): ScreenSnapshot?
    suspend fun tapNode(index: Int): Boolean
    suspend fun tapAt(x: Float, y: Float): Boolean
    suspend fun longPressAt(x: Float, y: Float, durationMs: Long = 600L): Boolean
    suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 350L
    ): Boolean
    suspend fun scroll(direction: String): Boolean
    suspend fun typeText(text: String, nodeIndex: Int? = null, submit: Boolean = false): Boolean
    suspend fun performGlobalAction(action: String): Boolean
    suspend fun findNodes(query: String): List<UiNodeInfo>
}

interface PhoneExecutor {
    suspend fun openApp(nameOrPackage: String): ToolExecutionResult
    suspend fun listInstalledApps(query: String? = null): List<Pair<String, String>>
    suspend fun openUrl(url: String): ToolExecutionResult
    suspend fun openSettings(section: String): ToolExecutionResult
    suspend fun placeCall(number: String, direct: Boolean = false): ToolExecutionResult
    suspend fun composeSms(recipient: String, body: String): ToolExecutionResult
    suspend fun composeEmail(to: String, subject: String, body: String): ToolExecutionResult
    suspend fun setClipboard(text: String): ToolExecutionResult
    suspend fun getClipboard(): ToolExecutionResult
    suspend fun toggleFlashlight(enabled: Boolean): ToolExecutionResult
    suspend fun adjustVolume(direction: String, stream: String = "media"): ToolExecutionResult
    suspend fun getBatteryAndDeviceStatus(): ToolExecutionResult
    suspend fun createAlarmOrTimer(
        label: String,
        hour: Int? = null,
        minute: Int? = null,
        durationSeconds: Int? = null
    ): ToolExecutionResult
    suspend fun shareText(text: String, title: String? = null): ToolExecutionResult
    suspend fun openTermuxCommand(command: String): ToolExecutionResult
}

@Serializable
enum class VoiceSessionState {
    IDLE,
    LISTENING,
    PROCESSING,
    SPEAKING,
    STOPPED,
    ERROR
}

interface VoiceController {
    val isListening: StateFlow<Boolean>
    val isSpeaking: StateFlow<Boolean>
    val partialTranscript: StateFlow<String>
    val voiceLevel: StateFlow<Float>

    fun startListening(onResult: (String) -> Unit, onError: (String) -> Unit = {})
    fun stopListening()
    fun speak(text: String, rate: Float = 1.0f, onDone: (() -> Unit)? = null)
    fun stopSpeaking()
    fun setLanguage(language: AssistantLanguage) {}
    fun setListeningMode(mode: ListeningMode) {}
    fun release()
}

interface OverlayController {
    val isOverlayRunning: StateFlow<Boolean>
    val annotations: StateFlow<List<OverlayAnnotation>>
    val assistantState: StateFlow<AssistantState>

    fun startOverlay(): Boolean
    fun stopOverlay()
    fun updateState(state: AssistantState, caption: String? = null)
    fun showAnnotations(annotations: List<OverlayAnnotation>)
    fun clearAnnotations()
    fun showApprovalCard(request: ApprovalRequest, onDecision: (approved: Boolean) -> Unit)
    fun hideApprovalCard()
    fun setMinimized(minimized: Boolean) {}
}

interface BrowserController {
    val state: StateFlow<BrowserState>

    suspend fun navigate(url: String): BrowserState
    suspend fun goBack(): BrowserState
    suspend fun goForward(): BrowserState
    suspend fun reload(): BrowserState
    suspend fun extractPage(maxChars: Int = 8000): BrowserState
    suspend fun clickElement(index: Int): ToolExecutionResult
    suspend fun fillElement(index: Int, text: String, submit: Boolean = false): ToolExecutionResult
    suspend fun scrollPage(direction: String, amount: Int = 600): ToolExecutionResult
    suspend fun evaluateJs(script: String): ToolExecutionResult
    suspend fun searchWeb(query: String): BrowserState
}

interface CodeStudioController {
    val projects: StateFlow<List<CodeProject>>
    val activeProject: StateFlow<CodeProject?>
    val activeFiles: StateFlow<List<CodeFile>>

    suspend fun refreshProjects()
    suspend fun createProject(
        name: String,
        templateType: String,
        description: String = ""
    ): CodeProject
    suspend fun openProject(projectId: String): CodeProject?
    suspend fun deleteProject(projectId: String)
    suspend fun readFile(projectId: String, path: String): CodeFile?
    suspend fun writeFile(
        projectId: String,
        path: String,
        content: String,
        language: String? = null
    ): CodeFile
    suspend fun deleteFile(projectId: String, path: String): Boolean
    suspend fun buildPreviewHtml(projectId: String): String
    suspend fun exportProjectZip(projectId: String): ToolExecutionResult
    suspend fun generateStarterFiles(templateType: String, projectName: String): List<Pair<String, String>>
}

interface ToolHandler {
    val definitions: List<ToolDefinition>
    fun canHandle(toolName: String): Boolean
    suspend fun execute(call: ToolCallRequest): ToolExecutionResult
}

interface ScreenCaptureProvider {
    val isCapturing: StateFlow<Boolean>
    val latestFrameBase64: StateFlow<String?>
    val lastFrameTimestampMs: StateFlow<Long>

    fun stopCapture()
}

interface FileManagerController {
    suspend fun listFiles(relativePath: String = ""): List<WorkspaceFileInfo>
    suspend fun readFile(relativePath: String): ToolExecutionResult
    suspend fun writeFile(relativePath: String, content: String): ToolExecutionResult
    suspend fun deleteFile(relativePath: String): ToolExecutionResult
    suspend fun createDirectory(relativePath: String): ToolExecutionResult
    suspend fun searchFiles(query: String): List<WorkspaceFileInfo>
    suspend fun searchDownloads(query: String, maxResults: Int = 20): List<String> = emptyList()
}

interface DocumentController {
    suspend fun listDocuments(): List<CreatedDocumentInfo>
    suspend fun createDocument(
        title: String,
        content: String,
        format: String = "docx"
    ): ToolExecutionResult
    suspend fun createSpreadsheet(
        title: String,
        headers: List<String>,
        rows: List<List<String>>,
        format: String = "xlsx"
    ): ToolExecutionResult
    suspend fun createPresentation(
        title: String,
        slides: List<Pair<String, List<String>>>
    ): ToolExecutionResult
    suspend fun deleteDocument(relativePath: String): ToolExecutionResult
    suspend fun saveToDownloads(relativePath: String): ToolExecutionResult = ToolExecutionResult(
        callId = "",
        toolName = "doc_download",
        success = false,
        error = "Export to Downloads is not supported by this controller."
    )
    suspend fun shareDocument(relativePath: String): Boolean = false
}

interface AgentOrchestratorApi {
    val state: StateFlow<AssistantState>
    val events: SharedFlow<AgentEvent>
    val steps: StateFlow<List<AgentStep>>
    val pendingApproval: StateFlow<ApprovalRequest?>
    val isRunning: StateFlow<Boolean>
    val isPaused: StateFlow<Boolean>

    suspend fun submitUserMessage(
        text: String,
        sessionId: String = "default",
        fromVoice: Boolean = false
    )
    fun resolveApproval(callId: String, approved: Boolean)
    fun pauseTask()
    fun resumeTask()
    suspend fun resumeLastTask(sessionId: String = "default") {}
    fun injectCorrection(feedback: String)
    fun cancelCurrentTask()
    fun clearSteps()
}

@Serializable
data class LlmChatMessage(
    val role: String,
    val content: String,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val imageBase64: String? = null
)

@Serializable
data class LlmResponse(
    val text: String,
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val rawFinishReason: String? = null,
    val providerUsed: ProviderType = ProviderType.LOCAL_OFFLINE,
    val modelUsed: String = "",
    val reasoningContent: String? = null
)

interface LlmProviderClient {
    val providerType: ProviderType

    suspend fun complete(
        messages: List<LlmChatMessage>,
        tools: List<ToolDefinition>,
        settings: AiSettings,
        onToken: ((String) -> Unit)? = null
    ): LlmResponse

    suspend fun testConnection(settings: AiSettings): Result<String>
}
