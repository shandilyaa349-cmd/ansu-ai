package com.ansu.ai.agent

import com.ansu.ai.agent.local.LocalCommandRouter
import com.ansu.ai.agent.orchestrator.AgentOrchestrator
import com.ansu.ai.agent.safety.SafetyGuardian
import com.ansu.ai.agent.tools.ToolRegistry
import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantLanguage
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.AuditLogEntry
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ChatMessage
import com.ansu.ai.core.model.CreatedDocumentInfo
import com.ansu.ai.core.model.DocumentController
import com.ansu.ai.core.model.FileManagerController
import com.ansu.ai.core.model.LlmChatMessage
import com.ansu.ai.core.model.LlmProviderClient
import com.ansu.ai.core.model.LlmResponse
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.ResearchResult
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.WorkflowMacro
import com.ansu.ai.core.model.WorkspaceFileInfo
import com.ansu.ai.docs.OoxmlBuilder
import com.ansu.ai.files.FileManagerPathGuard
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

/**
 * Full end-to-end JVM integration test wiring REAL [AgentOrchestrator], [ToolRegistry],
 * [SafetyGuardian], [LocalCommandRouter], in-memory [MemoryRepository], [OoxmlBuilder],
 * and [FileManagerPathGuard] with no Android runtime required.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EndToEndAgentTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySettingsRepo(initial: AiSettings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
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

    private class InMemoryMemoryRepo : MemoryRepository {
        val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        val memories = MutableStateFlow<List<MemoryItem>>(emptyList())
        val audits = MutableStateFlow<List<AuditLogEntry>>(emptyList())
        val macros = MutableStateFlow<List<WorkflowMacro>>(emptyList())

        override fun observeMessages(sessionId: String): Flow<List<ChatMessage>> =
            messages.map { list -> list.filter { it.sessionId == sessionId } }

        override suspend fun getRecentMessages(sessionId: String, limit: Int): List<ChatMessage> =
            messages.value.filter { it.sessionId == sessionId }.takeLast(limit)

        override suspend fun addMessage(message: ChatMessage) {
            messages.value = messages.value + message
        }

        override suspend fun clearSession(sessionId: String) {
            messages.value = messages.value.filterNot { it.sessionId == sessionId }
        }

        override fun observeMemories(): Flow<List<MemoryItem>> = memories

        override suspend fun searchMemories(query: String, limit: Int): List<MemoryItem> =
            memories.value.filter { it.content.contains(query, ignoreCase = true) }.take(limit)

        override suspend fun saveMemory(item: MemoryItem): MemoryItem {
            memories.value = memories.value.filterNot { it.id == item.id } + item
            return item
        }

        override suspend fun deleteMemory(id: String) {
            memories.value = memories.value.filterNot { it.id == id }
        }

        override suspend fun setMemoryPinned(id: String, pinned: Boolean) {
            memories.value = memories.value.map { if (it.id == id) it.copy(pinned = pinned) else it }
        }

        override fun observeAuditLogs(limit: Int): Flow<List<AuditLogEntry>> =
            audits.map { it.takeLast(limit) }

        override suspend fun logAudit(entry: AuditLogEntry) {
            audits.value = audits.value + entry
        }

        override fun observeMacros(): Flow<List<WorkflowMacro>> = macros

        override suspend fun saveMacro(macro: WorkflowMacro) {
            macros.value = macros.value.filterNot { it.id == macro.id } + macro
        }

        override suspend fun deleteMacro(id: String) {
            macros.value = macros.value.filterNot { it.id == id }
        }

        override suspend fun incrementMacroUse(id: String) {
            macros.value = macros.value.map { if (it.id == id) it.copy(useCount = it.useCount + 1) else it }
        }
    }

    private fun realDocumentController(rootDir: File): DocumentController = object : DocumentController {
        override suspend fun listDocuments(): List<CreatedDocumentInfo> =
            rootDir.listFiles().orEmpty()
                .filter { it.isFile }
                .map {
                    CreatedDocumentInfo(
                        path = it.name,
                        name = it.name,
                        format = it.extension,
                        sizeBytes = it.length(),
                        modifiedMs = it.lastModified()
                    )
                }

        override suspend fun createDocument(title: String, content: String, format: String): ToolExecutionResult {
            val base = OoxmlBuilder.sanitizeFileBase(title)
            val ext = format.lowercase()
            val file = FileManagerPathGuard.resolveSafe(rootDir, "$base.$ext")
            val bytes = when (ext) {
                "docx" -> OoxmlBuilder.buildDocx(title, content)
                "html" -> OoxmlBuilder.buildHtmlDocument(title, content)
                "md" -> OoxmlBuilder.buildMarkdown(title, content)
                else -> "$title\n\n$content".toByteArray(Charsets.UTF_8)
            }
            file.writeBytes(bytes)
            return ToolExecutionResult("d", "doc_create_document", true, "Created ${file.name}")
        }

        override suspend fun createSpreadsheet(
            title: String,
            headers: List<String>,
            rows: List<List<String>>,
            format: String
        ): ToolExecutionResult {
            val base = OoxmlBuilder.sanitizeFileBase(title)
            val ext = format.lowercase()
            val file = FileManagerPathGuard.resolveSafe(rootDir, "$base.$ext")
            val bytes = if (ext == "csv") OoxmlBuilder.buildCsv(headers, rows)
            else OoxmlBuilder.buildXlsx(title, headers, rows)
            file.writeBytes(bytes)
            return ToolExecutionResult("s", "doc_create_spreadsheet", true, "Created ${file.name}")
        }

        override suspend fun createPresentation(
            title: String,
            slides: List<Pair<String, List<String>>>
        ): ToolExecutionResult {
            val base = OoxmlBuilder.sanitizeFileBase(title)
            val file = FileManagerPathGuard.resolveSafe(rootDir, "$base.pptx")
            file.writeBytes(OoxmlBuilder.buildPptx(title, slides))
            return ToolExecutionResult("p", "doc_create_presentation", true, "Created ${file.name}")
        }

        override suspend fun deleteDocument(relativePath: String): ToolExecutionResult {
            val file = FileManagerPathGuard.resolveSafe(rootDir, relativePath)
            val deleted = file.exists() && file.delete()
            return if (deleted) ToolExecutionResult("del", "doc_delete", true, "Deleted $relativePath")
            else ToolExecutionResult("del", "doc_delete", false, error = "Not found: $relativePath")
        }
    }

    private fun realFileController(rootDir: File): FileManagerController = object : FileManagerController {
        override suspend fun listFiles(relativePath: String): List<WorkspaceFileInfo> {
            val dir = FileManagerPathGuard.resolveSafe(rootDir, relativePath)
            return dir.listFiles().orEmpty().map {
                WorkspaceFileInfo(it.name, it.name, it.isDirectory, it.length(), it.lastModified())
            }
        }
        override suspend fun readFile(relativePath: String) =
            ToolExecutionResult("r", "file_read", true, FileManagerPathGuard.resolveSafe(rootDir, relativePath).readText())
        override suspend fun writeFile(relativePath: String, content: String): ToolExecutionResult {
            val f = FileManagerPathGuard.resolveSafe(rootDir, relativePath)
            f.writeText(content)
            return ToolExecutionResult("w", "file_write", true, "Wrote ${f.name}")
        }
        override suspend fun deleteFile(relativePath: String): ToolExecutionResult {
            val f = FileManagerPathGuard.resolveSafe(rootDir, relativePath)
            return if (f.delete()) ToolExecutionResult("d", "file_delete", true, "Deleted ${f.name}")
            else ToolExecutionResult("d", "file_delete", false, error = "Could not delete ${f.name}")
        }
        override suspend fun createDirectory(relativePath: String): ToolExecutionResult {
            val f = FileManagerPathGuard.resolveSafe(rootDir, relativePath)
            f.mkdirs()
            return ToolExecutionResult("m", "file_mkdir", true, "Created ${f.name}")
        }
        override suspend fun searchFiles(query: String): List<WorkspaceFileInfo> =
            listFiles().filter { it.name.contains(query, ignoreCase = true) }
    }

    @Test
    fun englishHinglishHindiCommandsExecuteEndToEnd() = runTest {
        val docsDir = tempFolder.newFolder("docs")
        val settings = InMemorySettingsRepo(
            AiSettings(
                provider = ProviderType.LOCAL_OFFLINE,
                language = AssistantLanguage.AUTO_HINGLISH,
                autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
                voiceEnabled = false
            )
        )
        val memory = InMemoryMemoryRepo()
        val phone = mockk<com.ansu.ai.core.model.PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp(any()) } answers {
            ToolExecutionResult("p", "open_app", true, "Opened ${firstArg<String>()}")
        }
        coEvery { phone.toggleFlashlight(any()) } answers {
            ToolExecutionResult("f", "set_flashlight", true, "Flashlight ${if (firstArg<Boolean>()) "ON" else "OFF"}")
        }
        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        every { screen.currentSnapshot } returns MutableStateFlow(null)
        coEvery { screen.scroll(any()) } returns true

        val registry = ToolRegistry(
            screenController = screen,
            phoneExecutor = phone,
            memoryRepository = memory,
            documentController = realDocumentController(docsDir),
            fileManagerController = realFileController(docsDir),
            webResearcher = { q, _ ->
                listOf(ResearchResult("Result for $q", "https://example.com/$q", "Snippet about $q"))
            }
        )
        val orchestrator = AgentOrchestrator(
            settingsRepository = settings,
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = registry,
            safetyGuardian = SafetyGuardian(),
            screenController = screen,
            localRouter = LocalCommandRouter(),
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        val cmds = listOf(
            "open YouTube",
            "torch jalao",
            "नीचे स्क्रॉल करो",
            "research karo Kotlin"
        )
        for (cmd in cmds) {
            val job = async { orchestrator.submitCommand(cmd) }
            testScheduler.advanceUntilIdle()
            job.await()
        }

        val toolNames = memory.audits.value.map { it.toolName }
        assertTrue(toolNames.contains("open_app"))
        assertTrue(toolNames.contains("set_flashlight"))
        assertTrue(toolNames.contains("scroll_screen"))
        assertTrue(toolNames.contains("web_research"))
        assertTrue(memory.audits.value.all { it.success })
        // Observe -> Plan -> Verify lifecycle emitted.
        val stepTitles = orchestrator.steps.value.map { it.title }
        assertTrue("Observe" in stepTitles)
        assertTrue("Plan" in stepTitles)
        assertTrue("Verify" in stepTitles)
    }

    @Test
    fun createsRealDocxXlsxPptxArchivesEndToEnd() = runTest {
        val docsDir = tempFolder.newFolder("office")
        val memory = InMemoryMemoryRepo()
        val orchestrator = AgentOrchestrator(
            settingsRepository = InMemorySettingsRepo(
                AiSettings(provider = ProviderType.LOCAL_OFFLINE, autonomyMode = AutonomyMode.AUTONOMOUS_SAFE, voiceEnabled = false)
            ),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(documentController = realDocumentController(docsDir)),
            safetyGuardian = SafetyGuardian(),
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        for (cmd in listOf(
            "document banao QuarterlyReport",
            "excel banao MonthlyBudget",
            "ppt banao LaunchDeck"
        )) {
            val j = async { orchestrator.submitCommand(cmd) }
            testScheduler.advanceUntilIdle()
            j.await()
        }

        val docx = File(docsDir, "QuarterlyReport.docx")
        val xlsx = File(docsDir, "MonthlyBudget.xlsx")
        val pptx = File(docsDir, "LaunchDeck.pptx")
        assertTrue(docx.exists() && docx.length() > 100)
        assertTrue(xlsx.exists() && xlsx.length() > 100)
        assertTrue(pptx.exists() && pptx.length() > 100)

        ZipFile(docx).use { z -> assertTrue(z.getEntry("word/document.xml") != null) }
        ZipFile(xlsx).use { z -> assertTrue(z.getEntry("xl/worksheets/sheet1.xml") != null) }
        ZipFile(pptx).use { z -> assertTrue(z.getEntry("ppt/slides/slide1.xml") != null) }
    }

    @Test
    fun deleteRequiresApprovalDenyAbortsApproveExecutes() = runTest {
        val workDir = tempFolder.newFolder("delwork")
        val target = File(workDir, "keep.txt").apply { writeText("important") }
        val memory = InMemoryMemoryRepo()
        val guardian = SafetyGuardian()
        val orchestrator = AgentOrchestrator(
            settingsRepository = InMemorySettingsRepo(
                AiSettings(provider = ProviderType.LOCAL_OFFLINE, autonomyMode = AutonomyMode.AUTONOMOUS_SAFE, voiceEnabled = false)
            ),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(fileManagerController = realFileController(workDir)),
            safetyGuardian = guardian,
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        // 1. Deny -> file survives
        val denyJob = async { orchestrator.submitCommand("delete file keep.txt") }
        testScheduler.runCurrent()
        val req1 = orchestrator.pendingApproval.value
        assertTrue("Expected pending approval for file_delete", req1 != null)
        orchestrator.resolveApproval(req1!!.callId, false)
        testScheduler.advanceUntilIdle()
        denyJob.await()
        assertTrue("File must survive when user denies deletion", target.exists())
        assertEquals("DENIED", memory.audits.value.last().approvalOutcome)

        // 2. Approve -> file deleted
        val approveJob = async { orchestrator.submitCommand("delete file keep.txt") }
        testScheduler.runCurrent()
        val req2 = orchestrator.pendingApproval.value
        assertTrue(req2 != null)
        orchestrator.resolveApproval(req2!!.callId, true)
        testScheduler.advanceUntilIdle()
        approveJob.await()
        assertFalse("File must be deleted when user approves", target.exists())
        assertEquals("APPROVED", memory.audits.value.last().approvalOutcome)
    }

    @Test
    fun englishAndHinglishPaymentOtpRequestsAreBlockedEndToEnd() = runTest {
        val memory = InMemoryMemoryRepo()
        val orchestrator = AgentOrchestrator(
            settingsRepository = InMemorySettingsRepo(
                AiSettings(provider = ProviderType.LOCAL_OFFLINE, autonomyMode = AutonomyMode.AUTONOMOUS_SAFE, voiceEnabled = false)
            ),
            memoryRepository = memory,
            llmClient = mockk(relaxed = true),
            toolRegistry = ToolRegistry(),
            safetyGuardian = SafetyGuardian(),
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        for (cmd in listOf("type my password 123", "type paise bhejo 500", "type ओटीपी 123456")) {
            val j = async { orchestrator.submitCommand(cmd) }
            testScheduler.advanceUntilIdle()
            j.await()
        }

        assertEquals(3, memory.audits.value.size)
        assertTrue(memory.audits.value.all { it.approvalOutcome == "BLOCKED" && !it.success })
    }

    @Test
    fun fullLifecycleObservePlanPauseCorrectResumeTakeoverCancel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val memory = InMemoryMemoryRepo()
        val settings = InMemorySettingsRepo(
            AiSettings(
                provider = ProviderType.GEMINI,
                apiKey = "test-key",
                language = AssistantLanguage.AUTO_HINGLISH,
                autonomyMode = AutonomyMode.AUTONOMOUS_SAFE,
                continuousScreenWatch = false,
                voiceEnabled = false
            )
        )
        val seenMessages = mutableListOf<List<LlmChatMessage>>()
        val turn = AtomicInteger(0)
        val llm = object : LlmProviderClient {
            override val providerType = ProviderType.GEMINI
            override suspend fun complete(
                messages: List<LlmChatMessage>,
                tools: List<ToolDefinition>,
                settings: AiSettings,
                onToken: ((String) -> Unit)?
            ): LlmResponse {
                seenMessages.add(messages.toList())
                delay(150L)
                return when (turn.getAndIncrement()) {
                    0 -> LlmResponse("", listOf(ToolCallRequest("c1", "", "read_screen", "{}")))
                    1 -> LlmResponse("", listOf(ToolCallRequest("c2", "", "get_battery", "{}")))
                    else -> LlmResponse("Done after correction.")
                }
            }
            override suspend fun testConnection(settings: AiSettings) = Result.success("OK")
        }

        val orchestrator = AgentOrchestrator(
            settingsRepository = settings,
            memoryRepository = memory,
            llmClient = llm,
            toolRegistry = ToolRegistry(),
            safetyGuardian = SafetyGuardian(),
            scope = scope
        )

        val events = mutableListOf<AgentEvent>()
        val collector = launch { orchestrator.events.collect { events.add(it) } }

        val runJob = async { orchestrator.submitCommand("start task") }
        testScheduler.runCurrent()

        orchestrator.pauseTask()
        assertEquals(AssistantState.PAUSED, orchestrator.state.value)

        orchestrator.injectCorrection("Check battery instead")
        assertFalse(orchestrator.isPaused.value)

        // Advance one turn so turn 1 runs, then trigger manualTakeover before cancelling.
        testScheduler.advanceTimeBy(300L)
        testScheduler.runCurrent()

        orchestrator.manualTakeover("User touched screen")
        assertEquals(AssistantState.PAUSED, orchestrator.state.value)
        assertTrue(orchestrator.steps.value.any { it.title == "Manual takeover" })

        orchestrator.cancelCurrentTask()
        assertEquals(AssistantState.IDLE, orchestrator.state.value)
        assertFalse(orchestrator.isRunning.value)

        collector.cancel()
        runJob.cancel()

        assertTrue(orchestrator.steps.value.any { it.title == "Observe" })
        assertTrue(orchestrator.steps.value.any { it.title == "Plan" })
        assertTrue(
            seenMessages.any { list -> list.any { it.content.contains("USER LIVE CORRECTION: Check battery instead") } }
        )
    }
}
