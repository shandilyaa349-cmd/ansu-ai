package com.ansu.ai.agent.tools

import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.BrowserController
import com.ansu.ai.core.model.BrowserState
import com.ansu.ai.core.model.CodeProject
import com.ansu.ai.core.model.CodeStudioController
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.PhoneExecutor
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.ToolHandler
import com.ansu.ai.core.model.UiNodeInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun allDefaultDefinitionsAreUniqueValidAndCoverAllRequiredRoles() {
        val registry = ToolRegistry()
        val defs = registry.allDefinitions()

        assertEquals("Expected 69 registered tools", 69, defs.size)

        val names = defs.map { it.name }
        assertEquals("Tool names must be unique", names.size, names.toSet().size)

        val rolesPresent = defs.map { it.agentRole }.toSet()
        assertTrue(AgentRole.SCREEN in rolesPresent)
        assertTrue(AgentRole.PHONE in rolesPresent)
        assertTrue(AgentRole.BROWSER in rolesPresent)
        assertTrue(AgentRole.CODER in rolesPresent)
        assertTrue(AgentRole.DOCS in rolesPresent)
        assertTrue(AgentRole.MEMORY in rolesPresent)
        assertTrue(AgentRole.FILES in rolesPresent)
        assertTrue(AgentRole.ORCHESTRATOR in rolesPresent)

        val expectedNewTools = listOf(
            "file_list", "file_read", "file_write", "file_delete", "file_mkdir", "file_search",
            "file_search_downloads",
            "configure_annotations", "set_action_speed", "minimize_assistant",
            "web_research",
            "doc_create_document", "doc_create_spreadsheet", "doc_create_presentation", "doc_list", "doc_delete"
        )
        for (toolName in expectedNewTools) {
            assertTrue("Expected tool '$toolName' to be registered", toolName in names)
        }

        for (def in defs) {
            assertTrue("Blank description for ${def.name}", def.description.isNotBlank())
            val schema = json.parseToJsonElement(def.parametersJsonSchema).jsonObject
            assertEquals("Schema type for ${def.name}", "object", schema["type"]?.jsonPrimitive?.content)
            val props = schema["properties"]?.jsonObject
            assertNotNull("Missing properties object for ${def.name}", props)
            val required = schema["required"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            for (reqKey in required) {
                assertTrue(
                    "Required key '$reqKey' missing from properties of ${def.name}",
                    props!!.containsKey(reqKey)
                )
            }
        }
    }

    @Test
    fun dispatchesFileToolsStyleConfigActionSpeedAndVirtualCursor() = runTest {
        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        coEvery { screen.tapAt(any(), any()) } returns true

        val files = mockk<com.ansu.ai.core.model.FileManagerController>(relaxed = true)
        coEvery { files.listFiles(any()) } returns listOf(
            com.ansu.ai.core.model.WorkspaceFileInfo("welcome.txt", "welcome.txt", false, 42L, 0L)
        )
        coEvery { files.readFile("welcome.txt") } returns ToolExecutionResult("r", "file_read", true, "Hello!")
        coEvery { files.createDirectory("docs") } returns ToolExecutionResult("m", "file_mkdir", true, "Created docs")
        coEvery { files.deleteFile("old.txt") } returns ToolExecutionResult("d", "file_delete", true, "Deleted old.txt")

        val emittedEvents = mutableListOf<AgentEvent>()
        var updatedSpeed: Float? = null
        val registry = ToolRegistry(
            screenController = screen,
            onEvent = { emittedEvents.add(it) },
            fileManagerController = files,
            onActionSpeedChanged = { updatedSpeed = it }
        )

        val listRes = registry.execute(ToolCallRequest("f1", "r1", "file_list", "{}"))
        assertTrue(listRes.success)
        assertTrue(listRes.output.contains("welcome.txt"))

        val readRes = registry.execute(ToolCallRequest("f2", "r1", "file_read", """{"path":"welcome.txt"}"""))
        assertTrue(readRes.success)

        val mkdirRes = registry.execute(ToolCallRequest("f3", "r1", "file_mkdir", """{"path":"docs"}"""))
        assertTrue(mkdirRes.success)

        val delRes = registry.execute(ToolCallRequest("f4", "r1", "file_delete", """{"path":"old.txt"}"""))
        assertTrue(delRes.success)

        val styleRes = registry.execute(
            ToolCallRequest("s1", "r1", "configure_annotations", """{"accent_color":"#10B981","text_color":"#FFFFFF"}""")
        )
        assertTrue(styleRes.success)
        assertTrue(emittedEvents.any { it is AgentEvent.AnnotationStyleChanged && it.accentColor == "#10B981" })

        val speedRes = registry.execute(ToolCallRequest("sp1", "r1", "set_action_speed", """{"speed":3.0}"""))
        assertTrue(speedRes.success)
        assertEquals(2.0f, updatedSpeed)
        assertEquals("2.0", speedRes.artifacts["action_speed"])

        val tapRes = registry.execute(ToolCallRequest("t1", "r1", "tap", """{"x":120,"y":340}"""))
        assertTrue(tapRes.success)
        val annotationEvents = emittedEvents.filterIsInstance<AgentEvent.AnnotationRequested>()
        assertTrue(annotationEvents.any { evt -> evt.annotations.any { it.kind == com.ansu.ai.core.model.AnnotationKind.CURSOR } })
    }

    @Test
    fun dispatchesScreenPhoneBrowserCoderMemoryAndOverlayTools() = runTest {
        val screen = mockk<ScreenController>(relaxed = true)
        every { screen.isConnected } returns MutableStateFlow(true)
        coEvery { screen.captureSnapshot(any()) } returns ScreenSnapshot(
            packageName = "com.example.app",
            summary = "Home screen with Login button",
            nodes = listOf(UiNodeInfo(index = 0, text = "Login", isClickable = true, right = 200, bottom = 100))
        )
        coEvery { screen.findNodes("Login") } returns listOf(
            UiNodeInfo(index = 0, text = "Login", isClickable = true, right = 200, bottom = 100)
        )
        coEvery { screen.tapNode(0) } returns true

        val phone = mockk<PhoneExecutor>(relaxed = true)
        coEvery { phone.openApp("YouTube") } returns ToolExecutionResult("1", "open_app", true, "Opened YouTube")

        val browser = mockk<BrowserController>(relaxed = true)
        coEvery { browser.searchWeb("kotlin") } returns BrowserState(url = "https://duckduckgo.com/?q=kotlin", title = "kotlin")

        val studio = mockk<CodeStudioController>(relaxed = true)
        val project = CodeProject(id = "p1", name = "Calc", templateType = "calculator")
        coEvery { studio.createProject("Calc", "calculator", any()) } returns project
        coEvery { studio.generateStarterFiles("calculator", "Calc") } returns emptyList()
        every { studio.activeFiles } returns MutableStateFlow(emptyList())
        coEvery { studio.buildPreviewHtml("p1") } returns "<html><body>Calc</body></html>"

        val memory = mockk<MemoryRepository>(relaxed = true)
        coEvery { memory.saveMemory(any()) } answers { firstArg() }
        every { memory.observeMemories() } returns flowOf(
            listOf(MemoryItem(id = "m1", category = "preference", content = "Prefers dark mode"))
        )

        val overlay = mockk<OverlayController>(relaxed = true)
        every { overlay.isOverlayRunning } returns MutableStateFlow(false)
        every { overlay.startOverlay() } returns true

        val emittedEvents = mutableListOf<AgentEvent>()
        val registry = ToolRegistry(
            screenController = screen,
            phoneExecutor = phone,
            browserController = browser,
            codeStudioController = studio,
            memoryRepository = memory,
            overlayController = overlay,
            onEvent = { emittedEvents.add(it) }
        )

        val readRes = registry.execute(ToolCallRequest("c1", "r1", "read_screen", "{}"))
        assertTrue(readRes.success)
        assertTrue(readRes.output.contains("Login"))

        val clickRes = registry.execute(ToolCallRequest("c2", "r1", "click_text", """{"text":"Login"}"""))
        assertTrue(clickRes.success)
        coVerify { screen.tapNode(0) }

        val appRes = registry.execute(ToolCallRequest("c3", "r1", "open_app", """{"app":"YouTube"}"""))
        assertTrue(appRes.success)

        val searchRes = registry.execute(ToolCallRequest("c4", "r1", "browser_search", """{"query":"kotlin"}"""))
        assertTrue(searchRes.success)
        assertTrue(emittedEvents.contains(AgentEvent.NavigateTab(MainTab.BROWSER)))

        val createRes = registry.execute(ToolCallRequest("c5", "r1", "studio_create_project", """{"name":"Calc","template_type":"calculator"}"""))
        assertTrue(createRes.success)
        assertEquals("p1", createRes.artifacts["projectId"])

        val previewRes = registry.execute(ToolCallRequest("c6", "r1", "studio_open_preview", """{"project_id":"p1"}"""))
        assertTrue(previewRes.success)
        assertTrue(emittedEvents.contains(AgentEvent.NavigateTab(MainTab.STUDIO)))

        val memSaveRes = registry.execute(ToolCallRequest("c7", "r1", "memory_save", """{"content":"Likes Kotlin","category":"preference"}"""))
        assertTrue(memSaveRes.success)

        val memListRes = registry.execute(ToolCallRequest("c8", "r1", "memory_list", "{}"))
        assertTrue(memListRes.success)
        assertTrue(memListRes.output.contains("Prefers dark mode"))

        val orbRes = registry.execute(ToolCallRequest("c9", "r1", "toggle_floating_orb", """{"enabled":true}"""))
        assertTrue(orbRes.success)
    }

    @Test
    fun handlesUnknownToolsCustomRegistrationAndExceptionsSafely() = runTest {
        val registry = ToolRegistry()

        val unknown = registry.execute(ToolCallRequest("c0", "r1", "does_not_exist", "{}"))
        assertFalse(unknown.success)
        assertTrue(unknown.error.orEmpty().contains("Unknown tool"))

        val failingHandler = object : ToolHandler {
            override val definitions = listOf(
                ToolDefinition(
                    name = "boom_tool",
                    description = "Always throws",
                    agentRole = AgentRole.ORCHESTRATOR,
                    riskLevel = RiskLevel.LOW,
                    parametersJsonSchema = """{"type":"object","properties":{}}"""
                )
            )
            override fun canHandle(toolName: String) = toolName == "boom_tool"
            override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
                throw IllegalStateException("Something exploded")
            }
        }
        registry.register(failingHandler)

        val failed = registry.execute(ToolCallRequest("c1", "r1", "boom_tool", "{}"))
        assertFalse(failed.success)
        assertEquals("Something exploded", failed.error)
    }
}
