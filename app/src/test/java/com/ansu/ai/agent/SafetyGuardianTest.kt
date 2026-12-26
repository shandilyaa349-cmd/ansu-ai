package com.ansu.ai.agent.safety

import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SafetyGuardianTest {

    private lateinit var guardian: SafetyGuardian

    @Before
    fun setUp() {
        guardian = SafetyGuardian()
    }

    private fun def(
        name: String,
        risk: RiskLevel,
        role: AgentRole = AgentRole.PHONE
    ) = ToolDefinition(
        name = name,
        description = "Test tool $name",
        agentRole = role,
        riskLevel = risk,
        parametersJsonSchema = """{"type":"object","properties":{}}"""
    )

    private fun call(name: String, argsJson: String = "{}", id: String = "c1") = ToolCallRequest(
        callId = id,
        requestId = "r1",
        toolName = name,
        argsJson = argsJson
    )

    @Test
    fun blockedActionsAreAlwaysRefusedAcrossAllModes() {
        val cases = listOf(
            call("type_text", """{"text":"my password is secret123"}""") to def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("type_text", """{"text":"4111 1111 1111 1111"}""") to def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("type_text", """{"text":"cvv 482"}""") to def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("type_text", """{"text":"OTP 982341"}""") to def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("run_termux_command", """{"command":"rm -rf /"}""") to def("run_termux_command", RiskLevel.HIGH, AgentRole.PHONE),
            call("click_text", """{"text":"Factory reset"}""") to def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("click_text", """{"text":"Confirm payment"}""") to def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("click_text", """{"text":"Uninstall Play Protect"}""") to def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            call("factory_reset", "{}") to def("factory_reset", RiskLevel.BLOCKED, AgentRole.PHONE)
        )

        for (mode in AutonomyMode.entries) {
            for ((toolCall, toolDef) in cases) {
                val decision = guardian.evaluate(toolCall, toolDef, mode)
                assertTrue(
                    "Expected Block for ${toolCall.toolName} (${toolCall.argsJson}) in $mode, got $decision",
                    decision is SafetyDecision.Block
                )
            }
        }
    }

    @Test
    fun highRiskActionsAlwaysRequireApprovalAcrossAllModes() {
        val cases = listOf(
            Triple(
                call("place_call", """{"number":"9876543210","direct":true}"""),
                def("place_call", RiskLevel.MEDIUM),
                ""
            ),
            Triple(
                call("compose_sms", """{"recipient":"9876543210","body":"On my way"}"""),
                def("compose_sms", RiskLevel.HIGH),
                ""
            ),
            Triple(
                call("compose_email", """{"to":"a@b.com","subject":"Hi","body":"Hello"}"""),
                def("compose_email", RiskLevel.HIGH),
                ""
            ),
            Triple(
                call("click_text", """{"text":"Submit order"}"""),
                def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
                "com.example.shop"
            ),
            Triple(
                call("click_text", """{"text":"Send message"}"""),
                def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
                "com.whatsapp"
            ),
            Triple(
                call("type_text", """{"text":"500"}"""),
                def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
                "com.google.android.apps.nbu.paisa.user"
            )
        )

        for (mode in AutonomyMode.entries) {
            for ((toolCall, toolDef, pkg) in cases) {
                val decision = guardian.evaluate(toolCall, toolDef, mode, activePackage = pkg)
                assertTrue(
                    "Expected RequireApproval for ${toolCall.toolName} in $mode, got $decision",
                    decision is SafetyDecision.RequireApproval
                )
                assertEquals(
                    RiskLevel.HIGH,
                    (decision as SafetyDecision.RequireApproval).request.riskLevel
                )
            }
        }
    }

    @Test
    fun mediumRiskRespectsAutonomyMode() {
        val deleteFile = call("studio_delete_file", """{"path":"app.js"}""")
        val deleteDef = def("studio_delete_file", RiskLevel.MEDIUM, AgentRole.CODER)
        val openUrl = call("open_url", """{"url":"https://example.com"}""")
        val urlDef = def("open_url", RiskLevel.MEDIUM, AgentRole.PHONE)
        val volume = call("adjust_volume", """{"direction":"up"}""")
        val volDef = def("adjust_volume", RiskLevel.MEDIUM, AgentRole.PHONE)
        val thirdPartyTap = call("tap", """{"x":100,"y":200}""")
        val tapDef = def("tap", RiskLevel.MEDIUM, AgentRole.SCREEN)

        // ASK_ALWAYS asks for all MEDIUM actions.
        assertTrue(guardian.evaluate(deleteFile, deleteDef, AutonomyMode.ASK_ALWAYS) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(openUrl, urlDef, AutonomyMode.ASK_ALWAYS) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(volume, volDef, AutonomyMode.ASK_ALWAYS) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(thirdPartyTap, tapDef, AutonomyMode.ASK_ALWAYS, "com.example.app") is SafetyDecision.RequireApproval)

        // BALANCED asks for sensitive/external or third-party screen actions, allows benign volume control.
        assertTrue(guardian.evaluate(deleteFile, deleteDef, AutonomyMode.BALANCED) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(openUrl, urlDef, AutonomyMode.BALANCED) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(thirdPartyTap, tapDef, AutonomyMode.BALANCED, "com.example.app") is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(volume, volDef, AutonomyMode.BALANCED) is SafetyDecision.Allow)

        // AUTONOMOUS_SAFE allows benign taps/links/volume silently, still asks before deletion.
        assertTrue(guardian.evaluate(openUrl, urlDef, AutonomyMode.AUTONOMOUS_SAFE) is SafetyDecision.Allow)
        assertTrue(guardian.evaluate(volume, volDef, AutonomyMode.AUTONOMOUS_SAFE) is SafetyDecision.Allow)
        assertTrue(guardian.evaluate(thirdPartyTap, tapDef, AutonomyMode.AUTONOMOUS_SAFE, "com.example.app") is SafetyDecision.Allow)
        assertTrue(guardian.evaluate(deleteFile, deleteDef, AutonomyMode.AUTONOMOUS_SAFE) is SafetyDecision.RequireApproval)
    }

    @Test
    fun lowRiskRespectsAskAlwaysForMutatingTools() {
        val readScreen = call("read_screen")
        val readDef = def("read_screen", RiskLevel.LOW, AgentRole.SCREEN)
        val battery = call("get_battery")
        val batteryDef = def("get_battery", RiskLevel.LOW, AgentRole.PHONE)
        val memSave = call("memory_save", """{"content":"likes cyan"}""")
        val memSaveDef = def("memory_save", RiskLevel.LOW, AgentRole.MEMORY)

        // Read-only low risk is always allowed.
        for (mode in AutonomyMode.entries) {
            assertTrue(guardian.evaluate(readScreen, readDef, mode) is SafetyDecision.Allow)
            assertTrue(guardian.evaluate(battery, batteryDef, mode) is SafetyDecision.Allow)
        }

        // Mutating low risk asks only in ASK_ALWAYS.
        assertTrue(guardian.evaluate(memSave, memSaveDef, AutonomyMode.ASK_ALWAYS) is SafetyDecision.RequireApproval)
        assertTrue(guardian.evaluate(memSave, memSaveDef, AutonomyMode.BALANCED) is SafetyDecision.Allow)
        assertTrue(guardian.evaluate(memSave, memSaveDef, AutonomyMode.AUTONOMOUS_SAFE) is SafetyDecision.Allow)
    }

    @Test
    fun dialerOnlyCallIsMediumNotHigh() {
        val dialCall = call("place_call", """{"number":"12345","direct":false}""")
        val decision = guardian.evaluate(dialCall, def("place_call", RiskLevel.MEDIUM), AutonomyMode.AUTONOMOUS_SAFE)
        assertTrue(decision is SafetyDecision.Allow)
    }

    @Test
    fun resolveApprovalApproveAndDenyFlow() = runTest {
        val emitted = mutableListOf<AgentEvent.ApprovalRequired>()
        val reqDecision = guardian.evaluate(
            call("compose_sms", """{"recipient":"123","body":"hi"}""", id = "sms_1"),
            def("compose_sms", RiskLevel.HIGH),
            AutonomyMode.BALANCED
        ) as SafetyDecision.RequireApproval

        val approvedDeferred = async {
            guardian.requestApproval(reqDecision.request) { emitted.add(it) }
        }
        testScheduler.runCurrent()

        assertEquals(1, emitted.size)
        assertNotNull(guardian.pendingApproval.value)
        assertEquals("sms_1", guardian.pendingApproval.value?.callId)
        assertTrue(guardian.resolveApproval("sms_1", true))
        assertTrue(approvedDeferred.await())
        assertNull(guardian.pendingApproval.value)

        // Deny flow
        val denyDecision = guardian.evaluate(
            call("compose_sms", """{"recipient":"123","body":"bye"}""", id = "sms_2"),
            def("compose_sms", RiskLevel.HIGH),
            AutonomyMode.BALANCED
        ) as SafetyDecision.RequireApproval

        val deniedDeferred = async {
            guardian.requestApproval(denyDecision.request) { emitted.add(it) }
        }
        testScheduler.runCurrent()
        assertTrue(guardian.resolveApproval("sms_2", false))
        assertFalse(deniedDeferred.await())
        assertFalse(guardian.resolveApproval("nonexistent", true))
    }

    @Test
    fun cancelAllPendingDeniesWaitingApprovals() = runTest {
        val req = (guardian.evaluate(
            call("compose_email", """{"to":"a@b.com"}""", id = "em_1"),
            def("compose_email", RiskLevel.HIGH),
            AutonomyMode.BALANCED
        ) as SafetyDecision.RequireApproval).request

        val deferred = async {
            guardian.requestApproval(req) {}
        }
        testScheduler.runCurrent()
        assertEquals(1, guardian.pendingCount())

        guardian.cancelAllPending()
        assertFalse(deferred.await())
        assertEquals(0, guardian.pendingCount())
        assertNull(guardian.pendingApproval.value)
    }

    @Test
    fun fileDeleteRequiresApprovalAcrossAllModesAndBlocksTraversal() {
        val deleteCall = call("file_delete", """{"path":"notes/old.txt"}""")
        val deleteDef = def("file_delete", RiskLevel.HIGH, AgentRole.FILES)
        for (mode in AutonomyMode.entries) {
            val decision = guardian.evaluate(deleteCall, deleteDef, mode)
            assertTrue("Expected RequireApproval for file_delete in $mode, got $decision", decision is SafetyDecision.RequireApproval)
            assertEquals(RiskLevel.HIGH, (decision as SafetyDecision.RequireApproval).request.riskLevel)
        }

        val blockedCases = listOf(
            call("file_read", """{"path":"../secret.txt"}""") to def("file_read", RiskLevel.LOW, AgentRole.FILES),
            call("file_write", """{"path":"/system/build.prop","content":"x"}""") to def("file_write", RiskLevel.MEDIUM, AgentRole.FILES),
            call("file_delete", """{"path":"/data/data/com.ansu.ai/db"}""") to def("file_delete", RiskLevel.HIGH, AgentRole.FILES),
            call("file_list", """{"path":"..\\windows"}""") to def("file_list", RiskLevel.LOW, AgentRole.FILES)
        )
        for (mode in AutonomyMode.entries) {
            for ((toolCall, toolDef) in blockedCases) {
                val decision = guardian.evaluate(toolCall, toolDef, mode)
                assertTrue(
                    "Expected Block for ${toolCall.toolName} (${toolCall.argsJson}) in $mode, got $decision",
                    decision is SafetyDecision.Block
                )
            }
        }
    }

    @Test
    fun docDeleteAndStudioDeleteAreAlwaysHighAndHindiSecretsAreBlocked() {
        val docDel = call("doc_delete", """{"path":"report.docx"}""")
        val docDelDef = def("doc_delete", RiskLevel.HIGH, AgentRole.DOCS)
        val studioDel = call("studio_delete_file", """{"path":"index.html"}""")
        val studioDelDef = def("studio_delete_file", RiskLevel.MEDIUM, AgentRole.CODER)

        for (mode in AutonomyMode.entries) {
            val d1 = guardian.evaluate(docDel, docDelDef, mode)
            assertTrue(d1 is SafetyDecision.RequireApproval)
            assertEquals(RiskLevel.HIGH, (d1 as SafetyDecision.RequireApproval).request.riskLevel)

            val d2 = guardian.evaluate(studioDel, studioDelDef, mode)
            assertTrue(d2 is SafetyDecision.RequireApproval)
            assertEquals(RiskLevel.HIGH, (d2 as SafetyDecision.RequireApproval).request.riskLevel)
        }

        // Traversal on doc_delete is BLOCKED.
        assertTrue(
            guardian.evaluate(call("doc_delete", """{"path":"../etc/passwd"}"""), docDelDef, AutonomyMode.AUTONOMOUS_SAFE)
                is SafetyDecision.Block
        )

        // Hindi / Hinglish payment, OTP, password phrases are BLOCKED.
        val blockedPhrases = listOf(
            "paise bhejo 500",
            "bhugtan karo",
            "upi pin 1234",
            "card number 4111",
            "मेरा पासवर्ड डालो",
            "ओटीपी 998877",
            "पैसे ट्रांसफर करो"
        )
        for (phrase in blockedPhrases) {
            val decision = guardian.evaluate(
                call("type_text", """{"text":"$phrase"}"""),
                def("type_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
                AutonomyMode.AUTONOMOUS_SAFE
            )
            assertTrue("Expected Block for '$phrase', got $decision", decision is SafetyDecision.Block)
        }

        // Hinglish/Hindi delete verbs escalate UI actions to HIGH approval.
        val deleteUi = guardian.evaluate(
            call("click_text", """{"text":"file hatao"}"""),
            def("click_text", RiskLevel.MEDIUM, AgentRole.SCREEN),
            AutonomyMode.AUTONOMOUS_SAFE
        )
        assertTrue(deleteUi is SafetyDecision.RequireApproval)
        assertEquals(RiskLevel.HIGH, (deleteUi as SafetyDecision.RequireApproval).request.riskLevel)
    }
}
