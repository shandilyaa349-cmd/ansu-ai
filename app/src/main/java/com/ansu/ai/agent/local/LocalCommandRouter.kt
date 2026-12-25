package com.ansu.ai.agent.local

import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.ToolCallRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class LocalRouteResult(
    val toolCalls: List<ToolCallRequest>,
    val spokenReply: String,
    val directAnswer: String? = null,
    val suggestedTab: MainTab? = null,
    val matched: Boolean = true
)

/**
 * Zero-API-key offline natural-language router so Ansu AI works immediately on first install.
 * Converts voice/text commands into concrete multi-step [ToolCallRequest] lists that still flow
 * through SafetyGuardian and ToolRegistry.
 */
class LocalCommandRouter {

    fun route(rawInput: String, requestId: String = UUID.randomUUID().toString()): LocalRouteResult {
        val text = rawInput.trim()
        if (text.isEmpty()) {
            return LocalRouteResult(
                toolCalls = emptyList(),
                spokenReply = "I didn't catch that. Try saying \"open YouTube\" or \"build a calculator app\".",
                directAnswer = "Please type or speak a command.",
                matched = false
            )
        }

        val lower = text.lowercase(Locale.ROOT)
        val cleaned = lower.replace(Regex("^(hey|hi|ok|okay)\\s+ansu[,\\s]*"), "").trim()
        val originalCleaned = stripWakeWord(text)

        return tryHelp(cleaned)
            ?: tryTimeOrDate(cleaned)
            ?: tryMemory(originalCleaned, cleaned, requestId)
            ?: tryOverlay(cleaned, requestId)
            ?: tryBuildApp(originalCleaned, cleaned, requestId)
            ?: tryBrowser(originalCleaned, cleaned, requestId)
            ?: tryComms(originalCleaned, cleaned, requestId)
            ?: tryPhoneUtilities(originalCleaned, cleaned, requestId)
            ?: tryScreenActions(originalCleaned, cleaned, requestId)
            ?: tryOpenApp(originalCleaned, cleaned, requestId)
            ?: LocalRouteResult(
                toolCalls = emptyList(),
                spokenReply = "I'm in offline mode and not sure how to do that yet. Try \"open YouTube\", \"set a timer for 5 minutes\", \"build a todo app\", or add a free Gemini, Groq, or OpenRouter key in Settings.",
                directAnswer = "I'm currently running offline and couldn't match \"$text\" to a local action.\n\nTry:\n• \"Open YouTube\" or \"Turn on flashlight\"\n• \"Set alarm for 7:30 am\" or \"Set timer for 5 minutes\"\n• \"What's on my screen\" or \"Scroll down\"\n• \"Search for Kotlin tutorials\"\n• \"Build a calculator app\"\n• \"Remember that I prefer dark mode\"",
                matched = false
            )
    }

    private fun tryHelp(lower: String): LocalRouteResult? {
        if (lower in setOf("help", "commands", "capabilities") ||
            Regex("what can you do|how do i use|show commands").containsMatchIn(lower)
        ) {
            val answer = buildString {
                append("Here's what I can do right away (even offline!):\n")
                append("• **Apps:** \"Open YouTube\", \"Launch WhatsApp\", \"List apps\"\n")
                append("• **Screen:** \"What's on my screen\", \"Scroll down\", \"Tap Login\", \"Go back\", \"Go home\"\n")
                append("• **Overlay:** \"Start floating orb\", \"Highlight Submit\", \"Clear annotations\"\n")
                append("• **Phone:** \"Turn on flashlight\", \"Battery level\", \"Set alarm for 7:30 am\", \"Set timer for 5 minutes\", \"Volume up\"\n")
                append("• **Comms (asks permission):** \"Call 9876543210\", \"Text 9876543210 on my way\", \"Email alice@example.com Hi\"\n")
                append("• **Web:** \"Search for weather\", \"Go to wikipedia.org\"\n")
                append("• **Code Studio:** \"Build a calculator app\", \"Create a todo app\", \"Make a game\"\n")
                append("• **Memory:** \"Remember that I like dark mode\", \"What do you remember about mode\"\n\n")
                append("Connect a free Gemini, Groq, or OpenRouter key in Settings for full AI reasoning and vision.")
            }
            return LocalRouteResult(
                toolCalls = emptyList(),
                spokenReply = "I can open apps, read and control your screen, set alarms and timers, browse the web, build working web apps in Code Studio, and remember notes for you.",
                directAnswer = answer
            )
        }
        return null
    }

    private fun tryTimeOrDate(lower: String): LocalRouteResult? {
        val now = LocalDateTime.now()
        return when {
            Regex("\\b(what time is it|current time|tell me the time)\\b").containsMatchIn(lower) -> {
                val formatted = now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault()))
                LocalRouteResult(emptyList(), "It's $formatted.", "It's currently **$formatted**.")
            }
            Regex("\\b(what('?s| is) the date|today'?s date|what day is it)\\b").containsMatchIn(lower) -> {
                val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.getDefault()))
                LocalRouteResult(emptyList(), "Today is $formatted.", "Today is **$formatted**.")
            }
            else -> null
        }
    }

    private fun tryMemory(original: String, lower: String, requestId: String): LocalRouteResult? {
        if (Regex("^(list|show|view)\\s+(all\\s+)?(my\\s+)?memories$|^my memories$").matches(lower)) {
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "memory_list")),
                spokenReply = "Here are your saved memories.",
                suggestedTab = MainTab.MEMORY
            )
        }

        val searchMatch = Regex("^(?:what do you remember about|recall|search memor(?:y|ies) for|do you remember)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (searchMatch != null) {
            val query = searchMatch.groupValues[1].trim().trimEnd('?', '.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "memory_search", buildJsonObject { put("query", query) })),
                spokenReply = "Searching my memory for $query."
            )
        }

        val saveMatch = Regex("^(?:remember that|remember|don'?t forget(?: that)?|save memory|note that)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (saveMatch != null) {
            val content = saveMatch.groupValues[1].trim().trimEnd('.')
            val category = when {
                lower.contains("prefer") || lower.contains("favorite") || lower.contains("like") -> "preference"
                lower.contains("my name") || lower.contains("call me") || lower.contains("i live") -> "personal"
                lower.contains("work") || lower.contains("office") || lower.contains("meeting") -> "work"
                else -> "general"
            }
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "memory_save",
                        buildJsonObject {
                            put("content", content)
                            put("category", category)
                        }
                    )
                ),
                spokenReply = "Got it, I'll remember that."
            )
        }
        return null
    }

    private fun tryOverlay(lower: String, requestId: String): LocalRouteResult? {
        return when {
            Regex("\\b(clear|remove|hide)\\s+annotations?\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "clear_annotations")), "Cleared screen annotations.")

            Regex("\\b(start|enable|show|open|turn on)\\s+(?:the\\s+)?(floating\\s+orb|floating\\s+assistant|overlay|bubble)\\b").containsMatchIn(lower) ->
                LocalRouteResult(
                    listOf(call(requestId, "toggle_floating_orb", buildJsonObject { put("enabled", true) })),
                    "Starting the floating Ansu orb."
                )

            Regex("\\b(stop|disable|hide|close|turn off)\\s+(?:the\\s+)?(floating\\s+orb|floating\\s+assistant|overlay|bubble)\\b").containsMatchIn(lower) ->
                LocalRouteResult(
                    listOf(call(requestId, "toggle_floating_orb", buildJsonObject { put("enabled", false) })),
                    "Hiding the floating Ansu orb."
                )

            else -> null
        }
    }

    private fun tryBuildApp(original: String, lower: String, requestId: String): LocalRouteResult? {
        if (Regex("^(?:open|show|go to)\\s+(?:code\\s+)?studio$|^list\\s+projects$").matches(lower)) {
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "studio_list_projects")),
                spokenReply = "Opening your Code Studio projects.",
                suggestedTab = MainTab.STUDIO
            )
        }

        val buildRegex = Regex(
            "^(?:build|create|make|generate|code)\\s+(?:me\\s+)?(?:a|an)?\\s*(.+?)(?:\\s+(?:web\\s+)?(?:app|website|page|project|game|tool))?(?:\\s+called\\s+(.+))?$",
            RegexOption.IGNORE_CASE
        )
        val hasAppKeyword = Regex("\\b(app|website|web app|game|calculator|todo|to-do|pomodoro|notes|portfolio|landing page|dashboard|project)\\b")
            .containsMatchIn(lower)
        if (!hasAppKeyword) return null

        val match = buildRegex.find(original) ?: return null
        val descriptor = match.groupValues[1].trim()
        val explicitName = match.groupValues[2].trim().trimEnd('.')

        val (template, defaultName) = when {
            lower.contains("calculator") || lower.contains("calc") -> "calculator" to "Smart Calculator"
            lower.contains("todo") || lower.contains("to-do") || lower.contains("task") -> "todo" to "Task Flow"
            lower.contains("game") || lower.contains("snake") || lower.contains("tic tac") -> "game" to "Arcade Game"
            lower.contains("pomodoro") || lower.contains("focus timer") -> "pomodoro" to "Focus Timer"
            lower.contains("note") -> "notes" to "Quick Notes"
            lower.contains("portfolio") || lower.contains("landing") -> "portfolio" to "Portfolio Site"
            lower.contains("dashboard") -> "dashboard" to "Live Dashboard"
            else -> "webapp" to descriptor
                .replace(Regex("\\b(web|simple|new|cool|nice)\\b", RegexOption.IGNORE_CASE), "")
                .trim()
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
                .ifBlank { "My Web App" }
        }

        val projectName = explicitName.ifBlank { defaultName }.take(40)
        return LocalRouteResult(
            toolCalls = listOf(
                call(
                    requestId,
                    "studio_create_project",
                    buildJsonObject {
                        put("name", projectName)
                        put("template_type", template)
                        put("description", original)
                    }
                ),
                call(requestId, "studio_open_preview")
            ),
            spokenReply = "Creating $projectName in Code Studio and opening the live preview.",
            suggestedTab = MainTab.STUDIO
        )
    }

    private fun tryBrowser(original: String, lower: String, requestId: String): LocalRouteResult? {
        val searchMatch = Regex("^(?:search\\s+(?:the\\s+web\\s+)?(?:for\\s+)?|google\\s+|look\\s+up\\s+)(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (searchMatch != null) {
            val query = searchMatch.groupValues[1].trim()
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "browser_search", buildJsonObject { put("query", query) })),
                spokenReply = "Searching for $query.",
                suggestedTab = MainTab.BROWSER
            )
        }

        val navMatch = Regex("^(?:go\\s+to|navigate\\s+to|browse(?:\\s+to)?|open\\s+website|open\\s+site)\\s+(\\S+).*$", RegexOption.IGNORE_CASE)
            .find(original)
        if (navMatch != null) {
            val target = navMatch.groupValues[1].trim().trimEnd('.', ',')
            val looksLikeUrl = target.startsWith("http://", ignoreCase = true) ||
                target.startsWith("https://", ignoreCase = true) ||
                target.startsWith("localhost", ignoreCase = true) ||
                Regex("^[a-z0-9-]+\\.[a-z]{2,}(?::\\d+)?(?:/\\S*)?$", RegexOption.IGNORE_CASE).matches(target)
            if (looksLikeUrl) {
                val url = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
                return LocalRouteResult(
                    toolCalls = listOf(call(requestId, "browser_navigate", buildJsonObject { put("url", url) })),
                    spokenReply = "Opening $target in the browser.",
                    suggestedTab = MainTab.BROWSER
                )
            }
        }

        // Bare URL with "open https://..." or "open example.com"
        val bareDomain = Regex("^open\\s+((?:https?://)?[a-z0-9-]+\\.[a-z]{2,}(?:/\\S*)?)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (bareDomain != null) {
            val raw = bareDomain.groupValues[1]
            val url = if (raw.startsWith("http")) raw else "https://$raw"
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "browser_navigate", buildJsonObject { put("url", url) })),
                spokenReply = "Opening $raw in the browser.",
                suggestedTab = MainTab.BROWSER
            )
        }

        return null
    }

    private fun tryComms(original: String, lower: String, requestId: String): LocalRouteResult? {
        val smsMatch = Regex("^(?:text|sms|send\\s+(?:an?\\s+)?sms\\s+to|message)\\s+(\\+?[\\d\\s()-]{3,}|\\S+)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (smsMatch != null) {
            val recipient = smsMatch.groupValues[1].trim()
            val body = smsMatch.groupValues[2].trim()
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "compose_sms",
                        buildJsonObject {
                            put("recipient", recipient)
                            put("body", body)
                        }
                    )
                ),
                spokenReply = "I'll ask for your approval before preparing that SMS to $recipient."
            )
        }

        val emailMatch = Regex("^(?:email|mail|send\\s+(?:an?\\s+)?email\\s+to)\\s+(\\S+@\\S+|\\S+)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (emailMatch != null) {
            val to = emailMatch.groupValues[1].trim()
            val rest = emailMatch.groupValues[2].trim()
            val subject = rest.take(50)
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "compose_email",
                        buildJsonObject {
                            put("to", to)
                            put("subject", subject)
                            put("body", rest)
                        }
                    )
                ),
                spokenReply = "I'll ask for your approval before composing that email to $to."
            )
        }

        val dialOnly = lower.startsWith("dial ")
        val callMatch = Regex("^(?:call|dial|phone)\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (callMatch != null && !lower.contains("call me ")) {
            val target = callMatch.groupValues[1].replace(Regex("\\s+directly$", RegexOption.IGNORE_CASE), "").trim()
            val direct = !dialOnly
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "place_call",
                        buildJsonObject {
                            put("number", target)
                            put("direct", direct)
                        }
                    )
                ),
                spokenReply = if (direct) "Please confirm before I call $target." else "Opening the dialer for $target."
            )
        }

        return null
    }

    private fun tryPhoneUtilities(original: String, lower: String, requestId: String): LocalRouteResult? {
        // Flashlight
        if (Regex("\\b(turn on|enable|switch on|activate)\\s+(?:the\\s+)?(flashlight|torch|light)\\b|^flashlight on$|^torch on$").containsMatchIn(lower)) {
            return LocalRouteResult(
                listOf(call(requestId, "set_flashlight", buildJsonObject { put("enabled", true) })),
                "Turning on the flashlight."
            )
        }
        if (Regex("\\b(turn off|disable|switch off|deactivate)\\s+(?:the\\s+)?(flashlight|torch|light)\\b|^flashlight off$|^torch off$").containsMatchIn(lower)) {
            return LocalRouteResult(
                listOf(call(requestId, "set_flashlight", buildJsonObject { put("enabled", false) })),
                "Turning off the flashlight."
            )
        }

        // Battery / Device info
        if (Regex("\\b(battery|charge level|how much battery)\\b").containsMatchIn(lower)) {
            return LocalRouteResult(listOf(call(requestId, "get_battery")), "Checking your battery level.")
        }
        if (Regex("\\b(device info|phone info|system info|phone status)\\b").containsMatchIn(lower)) {
            return LocalRouteResult(listOf(call(requestId, "get_device_info")), "Checking device status.")
        }

        // Alarm
        if (lower.contains("alarm") || lower.contains("wake me up")) {
            val timeMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?", RegexOption.IGNORE_CASE)
                .find(lower)
            if (timeMatch != null) {
                var hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
                val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
                val meridiem = timeMatch.groupValues[3].lowercase().replace(".", "")
                if (meridiem == "pm" && hour < 12) hour += 12
                if (meridiem == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    val label = "Alarm ${"%02d:%02d".format(hour, minute)}"
                    return LocalRouteResult(
                        listOf(
                            call(
                                requestId,
                                "set_alarm",
                                buildJsonObject {
                                    put("hour", hour)
                                    put("minute", minute)
                                    put("label", label)
                                }
                            )
                        ),
                        "Setting an alarm for %d:%02d.".format(hour, minute)
                    )
                }
            }
        }

        // Timer
        if (lower.contains("timer") || lower.contains("countdown")) {
            val seconds = parseDurationSeconds(lower)
            if (seconds != null && seconds > 0) {
                return LocalRouteResult(
                    listOf(
                        call(
                            requestId,
                            "set_timer",
                            buildJsonObject {
                                put("duration_seconds", seconds)
                                put("label", "Ansu Timer")
                            }
                        )
                    ),
                    "Starting a timer for ${formatDuration(seconds)}."
                )
            }
        }

        // Volume
        return when {
            Regex("\\b(volume up|turn up volume|louder|increase volume)\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "up") })), "Turning volume up.")
            Regex("\\b(volume down|turn down volume|quieter|lower volume|decrease volume)\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "down") })), "Turning volume down.")
            Regex("\\b(unmute)\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "unmute") })), "Unmuting volume.")
            Regex("\\b(mute)\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "mute") })), "Muting volume.")
            Regex("\\b(read|get|show|what'?s in)\\s+(?:my\\s+)?clipboard\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "get_clipboard")), "Checking your clipboard.")
            Regex("\\b(list|show)\\s+(?:installed\\s+)?apps\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "list_apps")), "Listing your installed apps.")
            Regex("^copy\\s+(.+)$", RegexOption.IGNORE_CASE).containsMatchIn(original) -> {
                val content = original.substringAfter(" ").trim()
                LocalRouteResult(
                    listOf(call(requestId, "set_clipboard", buildJsonObject { put("text", content) })),
                    "Copied to your clipboard."
                )
            }
            else -> null
        }
    }

    private fun tryScreenActions(original: String, lower: String, requestId: String): LocalRouteResult? {
        // Read screen
        if (Regex("\\b(what'?s on my screen|read (?:my |the )?screen|describe (?:my |the )?screen|inspect (?:my |the )?screen)\\b").containsMatchIn(lower)) {
            return LocalRouteResult(listOf(call(requestId, "read_screen")), "Reading what's on your screen.")
        }

        // Scroll
        val scrollMatch = Regex("\\bscroll\\s+(down|up|left|right)\\b").find(lower)
        if (scrollMatch != null) {
            val dir = scrollMatch.groupValues[1]
            return LocalRouteResult(
                listOf(call(requestId, "scroll_screen", buildJsonObject { put("direction", dir) })),
                "Scrolling $dir."
            )
        }

        // Global navigation
        when {
            Regex("^(?:go (?:to )?|press |navigate )?back$").matches(lower) ->
                return LocalRouteResult(listOf(call(requestId, "press_back")), "Going back.")
            Regex("^(?:(?:go|navigate) (?:to )?(?:the )?|press )?home(?: screen)?$").matches(lower) ->
                return LocalRouteResult(listOf(call(requestId, "press_home")), "Going to the home screen.")
            Regex("\\b(show recents|recent apps|open recents|app switcher)\\b").containsMatchIn(lower) ->
                return LocalRouteResult(listOf(call(requestId, "open_recents")), "Opening recent apps.")
            Regex("\\b(open notifications|show notifications|notification shade)\\b").containsMatchIn(lower) ->
                return LocalRouteResult(listOf(call(requestId, "open_notifications")), "Opening notifications.")
            Regex("^lock( the)? screen$").matches(lower) ->
                return LocalRouteResult(listOf(call(requestId, "lock_screen")), "Locking the screen.")
        }

        // Annotate / Highlight / Circle
        val highlightMatch = Regex("^(?:highlight|circle|point at|mark|show me)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (highlightMatch != null) {
            val target = highlightMatch.groupValues[1].trim().trim('"')
            return LocalRouteResult(
                listOf(
                    call(requestId, "read_screen"),
                    call(
                        requestId,
                        "annotate_screen",
                        buildJsonObject {
                            put("kind", if (lower.startsWith("circle")) "CIRCLE" else "RECT")
                            put("target_text", target)
                            put("label", target)
                        }
                    )
                ),
                "Highlighting $target on your screen."
            )
        }

        // Tap / Click
        val tapMatch = Regex("^(?:tap|click|press)(?:\\s+on)?\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (tapMatch != null) {
            val target = tapMatch.groupValues[1].trim().trim('"')
            return LocalRouteResult(
                listOf(call(requestId, "click_text", buildJsonObject { put("text", target) })),
                "Tapping $target."
            )
        }

        // Type
        val typeMatch = Regex("^(?:type|enter|write)\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (typeMatch != null) {
            val text = typeMatch.groupValues[1].trim().trim('"')
            return LocalRouteResult(
                listOf(call(requestId, "type_text", buildJsonObject { put("text", text) })),
                "Typing that now."
            )
        }

        return null
    }

    private fun tryOpenApp(original: String, lower: String, requestId: String): LocalRouteResult? {
        val openMatch = Regex("^(?:open|launch|start)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$", RegexOption.IGNORE_CASE)
            .find(original) ?: return null
        val target = openMatch.groupValues[1].trim().trimEnd('.')
        val targetLower = target.lowercase(Locale.ROOT)

        // Check specific system settings shortcuts
        val settingsSection = when {
            targetLower in setOf("wifi settings", "wi-fi settings", "wifi") -> "wifi"
            targetLower in setOf("bluetooth settings", "bluetooth") -> "bluetooth"
            targetLower in setOf("display settings") -> "display"
            targetLower in setOf("accessibility settings", "accessibility") -> "accessibility"
            targetLower in setOf("battery settings") -> "battery_optimization"
            else -> null
        }
        if (settingsSection != null) {
            return LocalRouteResult(
                listOf(call(requestId, "open_system_setting", buildJsonObject { put("section", settingsSection) })),
                "Opening $target."
            )
        }

        return LocalRouteResult(
            listOf(call(requestId, "open_app", buildJsonObject { put("app", target) })),
            "Opening $target."
        )
    }

    private fun parseDurationSeconds(lower: String): Int? {
        var total = 0
        Regex("(\\d+)\\s*(?:h|hr|hrs|hour|hours)\\b").findAll(lower).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 3600
        }
        Regex("(\\d+)\\s*(?:m|min|mins|minute|minutes)\\b").findAll(lower).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 60
        }
        Regex("(\\d+)\\s*(?:s|sec|secs|second|seconds)\\b").findAll(lower).forEach {
            total += it.groupValues[1].toIntOrNull() ?: 0
        }
        if (total > 0) return total
        return null
    }

    private fun formatDuration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return buildList {
            if (h > 0) add("$h hour${if (h > 1) "s" else ""}")
            if (m > 0) add("$m minute${if (m > 1) "s" else ""}")
            if (s > 0) add("$s second${if (s > 1) "s" else ""}")
        }.joinToString(" ").ifBlank { "$seconds seconds" }
    }

    private fun stripWakeWord(text: String): String =
        text.replace(Regex("^(hey|hi|ok|okay)\\s+ansu[,\\s]*", RegexOption.IGNORE_CASE), "").trim()

    private fun call(
        requestId: String,
        toolName: String,
        args: JsonObject = JsonObject(emptyMap())
    ): ToolCallRequest = ToolCallRequest(
        callId = "loc_${UUID.randomUUID().toString().replace("-", "").take(10)}",
        requestId = requestId,
        toolName = toolName,
        argsJson = args.toString()
    )
}
