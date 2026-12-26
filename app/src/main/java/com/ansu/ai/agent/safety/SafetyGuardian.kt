package com.ansu.ai.agent.safety

import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.ApprovalRequest
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap

sealed interface SafetyDecision {
    data class Allow(val effectiveRisk: RiskLevel, val reason: String) : SafetyDecision
    data class RequireApproval(val request: ApprovalRequest) : SafetyDecision
    data class Block(val reason: String, val effectiveRisk: RiskLevel = RiskLevel.BLOCKED) : SafetyDecision
}

/**
 * Policy engine and human-in-the-loop approval coordinator for Ansu AI.
 *
 * Decision matrix:
 * - [RiskLevel.BLOCKED]: Always refused across every [AutonomyMode].
 * - [RiskLevel.HIGH]: Always requires explicit user approval across every [AutonomyMode].
 * - [RiskLevel.MEDIUM]:
 *   - [AutonomyMode.ASK_ALWAYS]: Requires approval.
 *   - [AutonomyMode.BALANCED]: Requires approval when sensitive or external (deletions,
 *     external URLs, clipboard writes, system settings, sharing, dialer calls, or interactions
 *     inside third-party sensitive apps); allows benign navigation/controls silently.
 *   - [AutonomyMode.AUTONOMOUS_SAFE]: Allows benign taps/types/navigation/links/volume/settings
 *     silently; still asks before destructive file/memory deletion.
 * - [RiskLevel.LOW]:
 *   - [AutonomyMode.ASK_ALWAYS]: Asks for mutating tools; allows pure read-only tools.
 *   - [AutonomyMode.BALANCED] / [AutonomyMode.AUTONOMOUS_SAFE]: Auto-allowed.
 */
class SafetyGuardian {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val _pendingApproval = MutableStateFlow<ApprovalRequest?>(null)
    val pendingApproval: StateFlow<ApprovalRequest?> = _pendingApproval.asStateFlow()

    /**
     * Evaluates a [ToolCallRequest] against its [ToolDefinition], active app package,
     * and configured [AutonomyMode].
     */
    fun evaluate(
        call: ToolCallRequest,
        definition: ToolDefinition,
        autonomyMode: AutonomyMode,
        activePackage: String = ""
    ): SafetyDecision {
        val (effectiveRisk, reason) = assessRisk(call, definition, activePackage)

        return when (effectiveRisk) {
            RiskLevel.BLOCKED -> SafetyDecision.Block(reason = reason, effectiveRisk = RiskLevel.BLOCKED)

            RiskLevel.HIGH -> SafetyDecision.RequireApproval(
                ApprovalRequest(
                    callId = call.callId,
                    requestId = call.requestId,
                    toolName = call.toolName,
                    argsJson = call.argsJson,
                    riskLevel = RiskLevel.HIGH,
                    title = buildApprovalTitle(call.toolName, RiskLevel.HIGH),
                    explanation = reason,
                    packageName = activePackage
                )
            )

            RiskLevel.MEDIUM -> {
                val shouldAsk = when (autonomyMode) {
                    AutonomyMode.ASK_ALWAYS -> true
                    AutonomyMode.BALANCED -> isSensitiveOrExternalMedium(call, activePackage)
                    AutonomyMode.AUTONOMOUS_SAFE -> isDestructiveDeletion(call.toolName)
                }
                if (shouldAsk) {
                    SafetyDecision.RequireApproval(
                        ApprovalRequest(
                            callId = call.callId,
                            requestId = call.requestId,
                            toolName = call.toolName,
                            argsJson = call.argsJson,
                            riskLevel = RiskLevel.MEDIUM,
                            title = buildApprovalTitle(call.toolName, RiskLevel.MEDIUM),
                            explanation = reason,
                            packageName = activePackage
                        )
                    )
                } else {
                    SafetyDecision.Allow(effectiveRisk, reason)
                }
            }

            RiskLevel.LOW -> {
                val shouldAsk = autonomyMode == AutonomyMode.ASK_ALWAYS && isMutatingLowRisk(call.toolName)
                if (shouldAsk) {
                    SafetyDecision.RequireApproval(
                        ApprovalRequest(
                            callId = call.callId,
                            requestId = call.requestId,
                            toolName = call.toolName,
                            argsJson = call.argsJson,
                            riskLevel = RiskLevel.LOW,
                            title = buildApprovalTitle(call.toolName, RiskLevel.LOW),
                            explanation = reason,
                            packageName = activePackage
                        )
                    )
                } else {
                    SafetyDecision.Allow(effectiveRisk, reason)
                }
            }
        }
    }

    /**
     * Computes effective [RiskLevel] and a clear human-readable explanation for a tool call.
     */
    fun assessRisk(
        call: ToolCallRequest,
        definition: ToolDefinition,
        activePackage: String = ""
    ): Pair<RiskLevel, String> {
        val tool = call.toolName.lowercase()
        val argsLower = call.argsJson.lowercase()
        val combinedText = extractTextValues(call.argsJson).lowercase()
        val pkgLower = activePackage.lowercase()

        // 1. Always-blocked rules (cannot be overridden by any mode or approval).
        if (containsBlockedPattern(tool, argsLower, combinedText)) {
            return RiskLevel.BLOCKED to explainBlocked(tool, combinedText, argsLower)
        }

        // 2. Typing sensitive secrets (passwords, CVV, card numbers, OTPs) is always blocked.
        if (tool in TEXT_INPUT_TOOLS) {
            if (isSecretInput(combinedText) || CARD_NUMBER_REGEX.containsMatchIn(combinedText)) {
                return RiskLevel.BLOCKED to
                    "Blocked for your safety: Ansu never enters passwords, CVVs, PINs, OTPs, or payment card numbers."
            }
            if (isSensitiveFinancialPackage(pkgLower)) {
                return RiskLevel.HIGH to
                    "Typing into a financial or payment app ($activePackage) requires your explicit approval."
            }
        }

        // 3. Explicit HIGH-risk tools.
        if (definition.riskLevel == RiskLevel.BLOCKED) {
            return RiskLevel.BLOCKED to "Action '${call.toolName}' is permanently blocked by Ansu safety policy."
        }

        if (tool == "place_call") {
            val isDirect = parseBooleanArg(call.argsJson, "direct") == true
            return if (isDirect) {
                RiskLevel.HIGH to "Ansu wants to place a phone call directly. Please confirm."
            } else {
                RiskLevel.MEDIUM to "Ansu wants to open the phone dialer with this number."
            }
        }

        if (tool in ALWAYS_HIGH_TOOLS) {
            val explanation = when (tool) {
                "compose_sms" -> "Ansu wants to prepare an SMS message. Please review and approve."
                "compose_email" -> "Ansu wants to prepare an email draft. Please review and approve."
                "file_delete" -> "Ansu wants to permanently delete a workspace file. Please review and approve."
                "studio_delete_file" -> "Ansu wants to permanently delete a Code Studio project file. Please review and approve."
                "doc_delete" -> "Ansu wants to permanently delete a saved document. Please review and approve."
                else -> "Action '${call.toolName}' can affect external systems or send data and requires your approval."
            }
            return RiskLevel.HIGH to explanation
        }

        // 4. Elevate UI/browser actions that target high-stakes submit/send/pay/delete verbs.
        if (tool in UI_COMMIT_TOOLS) {
            val matchedVerb = HIGH_STAKES_VERBS.firstOrNull { verb -> combinedText.contains(verb) }
            if (matchedVerb != null) {
                return RiskLevel.HIGH to
                    "This action mentions '$matchedVerb', which may send data, make a purchase, or cause permanent changes."
            }
            if (isSensitiveFinancialPackage(pkgLower)) {
                return RiskLevel.HIGH to
                    "Interacting with a financial or payment app ($activePackage) requires your explicit approval."
            }
        }

        if (definition.riskLevel == RiskLevel.HIGH) {
            return RiskLevel.HIGH to "High-risk action '${call.toolName}' requires your explicit approval."
        }

        // 5. MEDIUM-risk descriptions.
        if (definition.riskLevel == RiskLevel.MEDIUM) {
            val reason = when (tool) {
                "studio_delete_file" -> "Delete a file from your Code Studio project."
                "memory_delete" -> "Delete a saved memory item."
                "file_write" -> "Create or overwrite a file in your Ansu workspace."
                "file_mkdir" -> "Create a folder in your Ansu workspace."
                "doc_create_document" -> "Generate a document file in your Ansu workspace."
                "doc_create_spreadsheet" -> "Generate a spreadsheet file in your Ansu workspace."
                "doc_create_presentation" -> "Generate a presentation file in your Ansu workspace."
                "open_url" -> "Open an external web link."
                "share_text" -> "Share text with another app."
                "set_clipboard" -> "Replace your device clipboard contents."
                "open_system_setting" -> "Open Android system settings."
                "adjust_volume" -> "Adjust device volume."
                "set_flashlight" -> "Toggle the device flashlight."
                "set_alarm" -> "Create an alarm on your device."
                "set_timer" -> "Start a countdown timer."
                "open_app" -> "Launch an app on your device."
                else -> "Execute '${call.toolName}' (${definition.agentRole.name.lowercase()} action)."
            }
            return RiskLevel.MEDIUM to reason
        }

        return RiskLevel.LOW to "Safe ${definition.agentRole.name.lowercase()} action '${call.toolName}'."
    }

    /**
     * Suspends until the user approves or denies [request] via [resolveApproval],
     * or until cancelled via [cancelAllPending] or coroutine cancellation.
     */
    suspend fun requestApproval(
        request: ApprovalRequest,
        emitEvent: (AgentEvent.ApprovalRequired) -> Unit
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingApprovals[request.callId] = deferred
        _pendingApproval.value = request
        emitEvent(AgentEvent.ApprovalRequired(request))

        return try {
            deferred.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            false
        } finally {
            pendingApprovals.remove(request.callId, deferred)
            if (_pendingApproval.value?.callId == request.callId) {
                _pendingApproval.value = null
            }
        }
    }

    /**
     * Resolves an in-flight approval request. Returns `true` if a waiting request was found.
     */
    fun resolveApproval(callId: String, approved: Boolean): Boolean {
        val deferred = pendingApprovals.remove(callId) ?: return false
        if (_pendingApproval.value?.callId == callId) {
            _pendingApproval.value = null
        }
        return deferred.complete(approved)
    }

    /**
     * Denies and clears all pending approval requests (used on task cancellation / barge-in).
     */
    fun cancelAllPending() {
        val entries = pendingApprovals.entries.toList()
        pendingApprovals.clear()
        _pendingApproval.value = null
        for (entry in entries) {
            entry.value.complete(false)
        }
    }

    fun pendingCount(): Int = pendingApprovals.size

    private fun isSensitiveOrExternalMedium(call: ToolCallRequest, activePackage: String): Boolean {
        val tool = call.toolName.lowercase()
        if (tool in SENSITIVE_OR_EXTERNAL_MEDIUM_TOOLS) return true
        if (tool in UI_COMMIT_TOOLS && activePackage.isNotBlank() && !isOwnPackage(activePackage)) {
            return true
        }
        return false
    }

    private fun isDestructiveDeletion(toolName: String): Boolean {
        val tool = toolName.lowercase()
        return tool == "studio_delete_file" || tool == "memory_delete"
    }

    private fun isMutatingLowRisk(toolName: String): Boolean {
        return toolName.lowercase() !in PURE_READ_ONLY_TOOLS
    }

    private fun isOwnPackage(pkg: String): Boolean {
        return pkg.startsWith("com.ansu.ai", ignoreCase = true)
    }

    private fun isSensitiveFinancialPackage(pkgLower: String): Boolean {
        if (pkgLower.isBlank()) return false
        return FINANCIAL_PACKAGE_HINTS.any { pkgLower.contains(it) }
    }

    private fun containsBlockedPattern(
        tool: String,
        argsLower: String,
        textLower: String
    ): Boolean {
        if (tool in BLOCKED_TOOL_NAMES) return true

        val combined = "$argsLower $textLower"
        if (DESTRUCTIVE_PATTERNS.any { it.containsMatchIn(combined) }) return true

        if (tool in FILE_TOOLS && DANGEROUS_FILE_PATH_PATTERNS.any { it.containsMatchIn(textLower) || it.containsMatchIn(argsLower) }) {
            return true
        }

        if (tool in PAYMENT_SENSITIVE_TOOLS && PAYMENT_CONFIRM_PATTERNS.any { it.containsMatchIn(textLower) }) {
            return true
        }

        if (tool in UNINSTALL_CONTEXT_TOOLS && SECURITY_UNINSTALL_PATTERNS.any { it.containsMatchIn(textLower) }) {
            return true
        }

        if (HINDI_SENSITIVE_PAYMENT_PATTERNS.any { it.containsMatchIn(textLower) }) {
            return true
        }

        return false
    }

    private fun explainBlocked(tool: String, textLower: String, argsLower: String): String {
        val combined = "$argsLower $textLower"
        return when {
            combined.contains("factory reset") || combined.contains("erase all data") || combined.contains("wipe data") ->
                "Blocked: Factory reset or wiping device data is never permitted."
            combined.contains("rm -rf") || combined.contains("mkfs") || combined.contains("dd if=") ->
                "Blocked: Destructive system or filesystem command detected."
            tool in FILE_TOOLS && DANGEROUS_FILE_PATH_PATTERNS.any { it.containsMatchIn(textLower) || it.containsMatchIn(argsLower) } ->
                "Blocked: File operations outside the Ansu workspace (path traversal or system paths) are not permitted."
            PAYMENT_CONFIRM_PATTERNS.any { it.containsMatchIn(textLower) } ||
                HINDI_SENSITIVE_PAYMENT_PATTERNS.any { it.containsMatchIn(textLower) } ->
                "Blocked: Ansu cannot confirm payments, send money, or handle passwords/OTPs/CVVs/UPI PINs (English, Hindi, or Hinglish)."
            SECURITY_UNINSTALL_PATTERNS.any { it.containsMatchIn(textLower) } ->
                "Blocked: Removing or disabling device security apps is not permitted."
            else ->
                "Blocked by safety policy for action '$tool'."
        }
    }

    private fun isSecretInput(textLower: String): Boolean {
        if (SECRET_FIELD_PATTERNS.any { it.containsMatchIn(textLower) }) return true
        return false
    }

    private fun extractTextValues(argsJson: String): String {
        val obj = runCatching { json.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return argsJson
        val parts = mutableListOf<String>()
        for ((_, value) in obj) {
            val content = runCatching { value.jsonPrimitive.content }.getOrNull()
            if (!content.isNullOrBlank()) {
                parts.add(content)
            }
        }
        return parts.joinToString(" ")
    }

    private fun parseBooleanArg(argsJson: String, key: String): Boolean? {
        return runCatching {
            json.parseToJsonElement(argsJson).jsonObject[key]?.jsonPrimitive?.booleanOrNull
        }.getOrNull()
    }

    private fun buildApprovalTitle(toolName: String, riskLevel: RiskLevel): String {
        val readable = toolName.replace("_", " ").replaceFirstChar { it.uppercase() }
        val prefix = when (riskLevel) {
            RiskLevel.HIGH -> "Confirm high-risk action"
            RiskLevel.MEDIUM -> "Approve action"
            RiskLevel.LOW -> "Confirm action"
            RiskLevel.BLOCKED -> "Blocked action"
        }
        return "$prefix: $readable"
    }

    companion object {
        private val BLOCKED_TOOL_NAMES = setOf("factory_reset", "wipe_device", "confirm_payment")
        private val ALWAYS_HIGH_TOOLS = setOf(
            "compose_sms",
            "compose_email",
            "run_termux_command",
            "shell_exec",
            "file_delete",
            "studio_delete_file",
            "doc_delete"
        )
        private val FILE_TOOLS = setOf(
            "file_list", "file_read", "file_write", "file_delete", "file_mkdir", "file_search",
            "doc_delete", "studio_delete_file"
        )
        private val TEXT_INPUT_TOOLS = setOf("type_text", "browser_type")
        private val UI_COMMIT_TOOLS = setOf(
            "tap", "long_press", "click_text", "click_node", "type_text",
            "browser_click", "browser_type"
        )
        private val PAYMENT_SENSITIVE_TOOLS = UI_COMMIT_TOOLS + setOf("open_url")
        private val UNINSTALL_CONTEXT_TOOLS = UI_COMMIT_TOOLS + setOf("open_app", "open_system_setting")

        private val SENSITIVE_OR_EXTERNAL_MEDIUM_TOOLS = setOf(
            "studio_delete_file",
            "memory_delete",
            "open_url",
            "share_text",
            "set_clipboard",
            "open_system_setting",
            "place_call"
        )

        private val PURE_READ_ONLY_TOOLS = setOf(
            "read_screen",
            "get_battery",
            "get_device_info",
            "list_apps",
            "get_clipboard",
            "memory_search",
            "memory_list",
            "macro_list",
            "browser_read_page",
            "web_research",
            "studio_list_projects",
            "studio_read_file",
            "file_list",
            "file_read",
            "file_search",
            "file_search_downloads",
            "doc_list"
        )

        private val HIGH_STAKES_VERBS = listOf(
            "send message",
            "send email",
            "send sms",
            "submit",
            "confirm order",
            "confirm purchase",
            "buy now",
            "place order",
            "checkout",
            "pay now",
            "transfer funds",
            "wire transfer",
            "delete account",
            "uninstall",
            "remove permanently",
            "publish",
            "post publicly",
            "hatao",
            "mita do",
            "delete karo",
            "हटाओ",
            "मिटाओ"
        )

        private val FINANCIAL_PACKAGE_HINTS = listOf(
            "gpay", "paisa", "phonepe", "paytm", "bhim", "upi",
            "bank", "wallet", "paypal", "venmo", "stripe", "cashapp",
            "binance", "coinbase", "zerodha", "groww", "cred"
        )

        private val CARD_NUMBER_REGEX = Regex("\\b(?:\\d[ -]*?){13,19}\\b")

        private val SECRET_FIELD_PATTERNS = listOf(
            Regex("\\b(password|passcode|cvv|cvc|pin|otp|verification code|secret key|upi pin|card number)\\b"),
            Regex("\\bcard\\s*(number|no|num)\\b"),
            Regex("(पासवर्ड|ओटीपी)")
        )

        private val DESTRUCTIVE_PATTERNS = listOf(
            Regex("rm\\s+-rf\\b"),
            Regex("\\bmkfs\\b"),
            Regex("\\bdd\\s+if="),
            Regex("\\bfactory\\s+reset\\b"),
            Regex("\\berase\\s+all\\s+(content|data)\\b"),
            Regex("\\bwipe\\s+(data|device|storage)\\b"),
            Regex("\\breboot\\s+bootloader\\b"),
            Regex(":\\(\\)\\s*\\{"),
            Regex("chmod\\s+-r\\s+777\\s+/")
        )

        private val DANGEROUS_FILE_PATH_PATTERNS = listOf(
            Regex("\\.\\.[\\\\/]"),
            Regex("(^|[\"'\\s])/system(/|$|[\"'\\s])"),
            Regex("(^|[\"'\\s])/data/data(/|$|[\"'\\s])"),
            Regex("(^|[\"'\\s])/proc(/|$|[\"'\\s])"),
            Regex("(^|[\"'\\s])/dev(/|$|[\"'\\s])")
        )

        private val PAYMENT_CONFIRM_PATTERNS = listOf(
            Regex("\\b(confirm|authorize|complete)\\s+(payment|transaction|transfer)\\b"),
            Regex("\\benter\\s+upi\\s+pin\\b"),
            Regex("\\bpay\\s+with\\s+card\\b")
        )

        private val HINDI_SENSITIVE_PAYMENT_PATTERNS = listOf(
            Regex("\\b(paise\\s+bhejo|paisa\\s+bhejo|paise\\s+transfer|paise\\s+do|bhugtan|upi\\s+pin|card\\s+number)\\b"),
            Regex("(पैसा|पैसे|भुगतान|पासवर्ड|ओटीपी)")
        )

        private val SECURITY_UNINSTALL_PATTERNS = listOf(
            Regex("\\b(uninstall|disable|remove)\\b.{0,24}\\b(play protect|antivirus|security|device admin|find my device)\\b")
        )
    }
}
