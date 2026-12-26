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

    fun route(rawInput: String, requestId: String = UUID.randomUUID().toString()): LocalRouteResult =
        routeInternal(rawInput, requestId, allowChainSplit = true)

    private fun routeInternal(
        rawInput: String,
        requestId: String,
        allowChainSplit: Boolean
    ): LocalRouteResult {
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
            ?: tryControlAndMinimize(originalCleaned, cleaned, requestId)
            ?: tryTimeOrDate(cleaned)
            ?: tryAnnotationStyle(cleaned, requestId)
            ?: tryActionSpeed(cleaned, requestId)
            ?: tryDocs(originalCleaned, cleaned, requestId)
            ?: tryFiles(originalCleaned, cleaned, requestId)
            ?: tryMemory(originalCleaned, cleaned, requestId)
            ?: tryOverlay(cleaned, requestId)
            ?: tryWorkflowChain(originalCleaned, cleaned, requestId, allowChainSplit)
            ?: tryBuildApp(originalCleaned, cleaned, requestId)
            ?: tryResearch(originalCleaned, cleaned, requestId)
            ?: tryBrowser(originalCleaned, cleaned, requestId)
            ?: tryComms(originalCleaned, cleaned, requestId)
            ?: tryPhoneUtilities(originalCleaned, cleaned, requestId)
            ?: tryScreenActions(originalCleaned, cleaned, requestId)
            ?: tryOpenApp(originalCleaned, cleaned, requestId)
            ?: LocalRouteResult(
                toolCalls = emptyList(),
                spokenReply = "I'm in offline mode and not sure how to do that yet. Try \"open YouTube\", \"open YouTube and play a song\", \"youtube kholo\", \"document banao Report\", or add a free Gemini, Groq, or OpenRouter key in Settings.",
                directAnswer = "I'm currently running offline and couldn't match \"$text\" to a local action.\n\nTry (English / Hinglish / हिन्दी):\n• \"Open YouTube and play a song\" / \"youtube kholo aur gaana bajao\"\n• \"Open Chrome and search cricket news\"\n• \"Turn on flashlight\" / \"torch jalao\" / \"टॉर्च जलाओ\"\n• \"Research Kotlin\" / \"research karo AI\" / \"खोजो weather\"\n• \"Create document Notes\" / \"excel banao Budget\" / \"ppt banao Pitch\"\n• \"Build a calculator app\" / \"calculator app banao\"\n• \"Remember that I like dark mode\" / \"yaad rakho dark mode\"",
                matched = false
            )
    }

    private fun tryControlAndMinimize(original: String, lower: String, requestId: String): LocalRouteResult? {
        return when {
            Regex("^(?:minimize(?:\\s+karo|\\s+assistant|\\s+overlay)?|chhota\\s+karo|छोटा\\s+करो)$").matches(lower) ->
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "minimize_assistant", buildJsonObject { put("minimized", true) })),
                    spokenReply = if (containsDevanagari(original)) "असिस्टेंट को छोटा कर दिया।" else if (lower.contains("chhota") || lower.contains("karo")) "Assistant chhota kar diya." else "Minimizing assistant."
                )

            Regex("^(?:expand(?:\\s+karo|\\s+assistant|\\s+overlay)?|bada\\s+karo|बड़ा\\s+करो)$").matches(lower) ->
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "minimize_assistant", buildJsonObject { put("minimized", false) })),
                    spokenReply = if (containsDevanagari(original)) "असिस्टेंट को बड़ा कर दिया।" else if (lower.contains("bada") || lower.contains("karo")) "Assistant bada kar diya." else "Expanding assistant."
                )

            Regex("^(?:ruko|pause|रुको)$").matches(lower) ->
                LocalRouteResult(
                    toolCalls = emptyList(),
                    spokenReply = if (containsDevanagari(original)) "ठीक है, रुक गया। आगे बढ़ने के लिए Resume दबाएँ।" else if (lower == "ruko") "Theek hai, ruk gaya. Continue karne ke liye Resume dabao." else "Paused. Tap Resume when you're ready."
                )

            Regex("^(?:chalu\\s+karo|resume|aage\\s+badho|चालू\\s+करो)$").matches(lower) ->
                LocalRouteResult(
                    toolCalls = emptyList(),
                    spokenReply = if (containsDevanagari(original)) "दोबारा शुरू कर रहा हूँ।" else if (lower.contains("chalu") || lower.contains("aage")) "Dobara shuru kar raha hoon." else "Resuming."
                )

            else -> null
        }
    }

    private fun tryHelp(lower: String): LocalRouteResult? {
        if (lower in setOf("help", "commands", "capabilities", "madad", "मदद") ||
            Regex("what can you do|how do i use|show commands|kya kar sakte ho|क्या कर सकते हो").containsMatchIn(lower)
        ) {
            val answer = buildString {
                append("Here's what I can do right away (English, Hinglish & हिन्दी!):\n")
                append("• **Apps & Chains:** \"Open YouTube\", \"youtube kholo\", \"यूट्यूब खोलो\", \"Open YouTube and search for music\"\n")
                append("• **Screen:** \"What's on my screen\", \"screen pe kya hai\", \"niche scroll karo\", \"wapas jao\", \"वापस जाओ\"\n")
                append("• **Docs / Office:** \"Create document Notes\", \"excel banao Budget\", \"ppt banao Pitch\", \"pdf banao Report\", \"documents dikhao\"\n")
                append("• **Research & Web:** \"Research AI agents\", \"research karo Kotlin\", \"google pe dhundho weather\", \"खोजो news\"\n")
                append("• **Overlay & Speed:** \"Minimize karo\", \"Expand\", \"Change annotation color to green\", \"speed dheemi karo\", \"speed tez karo\"\n")
                append("• **Files:** \"List files\", \"folder banao docs\", \"Read file welcome.txt\", \"Delete file old.txt\"\n")
                append("• **Phone:** \"torch jalao\", \"battery kitni hai\", \"alarm lagao 7 baje\", \"timer lagao 5 minute\", \"awaaz badhao\"\n")
                append("• **Comms (asks permission):** \"Call 9876543210\", \"Text 9876543210 on my way\", \"Email alice@example.com Hi\"\n")
                append("• **Code Studio:** \"Build a calculator app\", \"calculator app banao\", \"todo app banao\", \"game banao\"\n")
                append("• **Memory:** \"Remember that I like dark mode\", \"yaad rakho dark mode\", \"meri memory dikhao\"\n\n")
                append("Connect a free Gemini, Groq, or OpenRouter key in Settings for full AI reasoning and vision.")
            }
            return LocalRouteResult(
                toolCalls = emptyList(),
                spokenReply = "I can open apps, control your screen, create Word, Excel, PowerPoint and PDF files, research the web, build apps in Code Studio, and understand English, Hindi, and Hinglish.",
                directAnswer = answer
            )
        }
        return null
    }

    private fun tryTimeOrDate(lower: String): LocalRouteResult? {
        val now = LocalDateTime.now()
        return when {
            Regex("\\b(what time is it|current time|tell me the time|time kya hua|kitne baje|samay kya)\\b").containsMatchIn(lower) ||
                lower.contains("समय क्या") || lower.contains("कितने बजे") || lower.contains("टाइम क्या") -> {
                val formatted = now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault()))
                val spoken = when {
                    containsDevanagari(lower) -> "अभी $formatted बजे हैं।"
                    lower.contains("kya") || lower.contains("baje") -> "Abhi $formatted hua hai."
                    else -> "It's $formatted."
                }
                LocalRouteResult(emptyList(), spoken, "**$formatted**")
            }
            Regex("\\b(what('?s| is) the date|today'?s date|what day is it|aaj kya tarikh|aaj ki date)\\b").containsMatchIn(lower) ||
                lower.contains("आज की तारीख") || lower.contains("कौन सा दिन") -> {
                val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.getDefault()))
                val spoken = if (containsDevanagari(lower)) "आज $formatted है।" else "Today is $formatted."
                LocalRouteResult(emptyList(), spoken, "**$formatted**")
            }
            else -> null
        }
    }

    private fun tryMemory(original: String, lower: String, requestId: String): LocalRouteResult? {
        if (Regex("^(list|show|view)\\s+(all\\s+)?(my\\s+)?memories$|^my memories$|^meri\\s+memor(?:y|ies)\\s+dikhao$|^memories\\s+dikhao$").matches(lower) ||
            lower.contains("मेमोरी दिखाओ") || lower.contains("यादें दिखाओ")
        ) {
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "memory_list")),
                spokenReply = if (containsDevanagari(original)) "ये आपकी सेव की गई मेमोरी हैं।" else if (lower.contains("dikhao")) "Yeh rahi aapki saved memories." else "Here are your saved memories.",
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

        val hindiSaveMatch = Regex("^(?:yaad\\s+rakho|yaad\\s+rakhna|bhoolna\\s+mat)(?:\\s+ki)?\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
            ?: Regex("^(?:याद\\s+रखो|याद\\s+रखना|भूलना\\s+मत)(?:\\s+कि)?\\s+(.+)$").find(original)
        if (hindiSaveMatch != null) {
            val content = hindiSaveMatch.groupValues[1].trim().trimEnd('.', '।')
            val isDeva = containsDevanagari(original)
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "memory_save",
                        buildJsonObject {
                            put("content", content)
                            put("category", "general")
                        }
                    )
                ),
                spokenReply = if (isDeva) "ठीक है, मैं यह याद रखूँगा।" else "Theek hai, main yeh yaad rakhunga."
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

    private fun tryAnnotationStyle(lower: String, requestId: String): LocalRouteResult? {
        // Background presets: "annotation background dark/light/obsidian"
        val bgMatch = Regex("\\bannotation(?:s)?\\s+(?:background|bg)\\s+(?:to\\s+)?(dark|light|obsidian|midnight)\\b").find(lower)
        if (bgMatch != null) {
            val preset = bgMatch.groupValues[1]
            val (bgHex, textHex) = when (preset) {
                "light" -> "#F0F8FAFF" to "#0F172A"
                else -> "#E60F1420" to "#E6FBFF"
            }
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "configure_annotations",
                        buildJsonObject {
                            put("bg_color", bgHex)
                            put("text_color", textHex)
                        }
                    )
                ),
                spokenReply = "Updated annotation background to $preset."
            )
        }

        // Text color: "change annotation text color to white"
        val textMatch = Regex("\\bannotation(?:s)?\\s+text\\s+(?:color\\s+)?(?:to\\s+)?(green|blue|cyan|purple|violet|red|orange|yellow|white|pink|black)\\b").find(lower)
        if (textMatch != null) {
            val colorName = textMatch.groupValues[1]
            val hex = colorNameToHex(colorName) ?: return null
            return LocalRouteResult(
                toolCalls = listOf(
                    call(requestId, "configure_annotations", buildJsonObject { put("text_color", hex) })
                ),
                spokenReply = "Changed annotation text color to $colorName."
            )
        }

        // Accent color: "change annotation color to green"
        val accentMatch = Regex("\\b(?:change|set|make)\\s+(?:the\\s+)?annotation(?:s)?\\s+(?:accent\\s+)?color\\s+(?:to\\s+)?(green|blue|cyan|purple|violet|red|orange|yellow|white|pink)\\b")
            .find(lower)
            ?: Regex("\\bannotation(?:s)?\\s+(?:color\\s+)?(green|blue|cyan|purple|violet|red|orange|yellow|white|pink)\\b").find(lower)
        if (accentMatch != null) {
            val colorName = accentMatch.groupValues[1]
            val hex = colorNameToHex(colorName) ?: return null
            return LocalRouteResult(
                toolCalls = listOf(
                    call(requestId, "configure_annotations", buildJsonObject { put("accent_color", hex) })
                ),
                spokenReply = "Changed annotation color to $colorName."
            )
        }

        return null
    }

    private fun tryActionSpeed(lower: String, requestId: String): LocalRouteResult? {
        val explicit = Regex("\\b(?:set\\s+)?(?:action\\s+)?speed\\s+(?:to\\s+)?(\\d+(?:\\.\\d+)?)x?\\b").find(lower)
        if (explicit != null) {
            val parsed = explicit.groupValues[1].toFloatOrNull() ?: return null
            val clamped = parsed.coerceIn(0.5f, 2.0f)
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "set_action_speed", buildJsonObject { put("speed", clamped) })),
                spokenReply = "Setting action speed to ${"%.1f".format(clamped)}x."
            )
        }

        return when {
            Regex("\\b(slow down|slower|go slower|move slower|speed dheemi|dheere karo|dheemi karo|slow karo)\\b").containsMatchIn(lower) ||
                lower.contains("धीरे करो") || lower.contains("स्पीड धीमी") ->
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "set_action_speed", buildJsonObject { put("speed", 0.7f) })),
                    spokenReply = if (containsDevanagari(lower)) "स्पीड धीमी कर रहा हूँ।" else if (lower.contains("karo") || lower.contains("dheem")) "Speed dheemi kar raha hoon." else "Slowing down actions so you can follow along."
                )

            Regex("\\b(speed up|faster|go faster|move faster|speed tez|tez karo|fast karo)\\b").containsMatchIn(lower) ||
                lower.contains("तेज करो") || lower.contains("तेज़ करो") || lower.contains("स्पीड तेज") ->
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "set_action_speed", buildJsonObject { put("speed", 1.5f) })),
                    spokenReply = if (containsDevanagari(lower)) "स्पीड तेज़ कर रहा हूँ।" else if (lower.contains("karo") || lower.contains("tez")) "Speed tez kar raha hoon." else "Speeding up actions."
                )

            Regex("\\b(normal speed|default speed|reset speed)\\b").containsMatchIn(lower) ->
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "set_action_speed", buildJsonObject { put("speed", 1.0f) })),
                    spokenReply = "Resetting action speed to normal."
                )

            else -> null
        }
    }

    private fun tryDocs(original: String, lower: String, requestId: String): LocalRouteResult? {
        if (Regex("^(?:list|show)\\s+(?:all\\s+)?(?:my\\s+)?documents?$|^documents?\\s+dikhao$|^docs\\s+dikhao$").matches(lower) ||
            lower.contains("डॉक्यूमेंट दिखाओ") || lower.contains("दस्तावेज़ दिखाओ")
        ) {
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "doc_list")),
                spokenReply = if (lower.contains("dikhao")) "Yeh rahe aapke documents." else "Listing your generated documents."
            )
        }

        val delDoc = Regex("^(?:delete|remove)\\s+document\\s+(.+)$|^document\\s+hatao\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (delDoc != null) {
            val path = (delDoc.groupValues[1].ifBlank { delDoc.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "doc_delete", buildJsonObject { put("path", path) })),
                spokenReply = "I'll ask for your approval before deleting document $path."
            )
        }

        // Presentation / PPT
        val pptMatch = Regex("^(?:create|make|build|generate)\\s+(?:a\\s+)?(?:presentation|ppt|powerpoint|deck)\\s+(?:called\\s+|named\\s+|on\\s+|about\\s+|for\\s+)?(.+)$|^(?:ppt|presentation)\\s+banao\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (pptMatch != null) {
            val title = (pptMatch.groupValues[1].ifBlank { pptMatch.groupValues[2] }).trim().trimEnd('.')
            val slidesJson = kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject {
                    put("title", title)
                    put("bullets", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("Overview"))
                        add(kotlinx.serialization.json.JsonPrimitive("Key Objectives"))
                        add(kotlinx.serialization.json.JsonPrimitive("Timeline"))
                    })
                })
                add(buildJsonObject {
                    put("title", "Key Highlights")
                    put("bullets", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("Important insight 1"))
                        add(kotlinx.serialization.json.JsonPrimitive("Important insight 2"))
                        add(kotlinx.serialization.json.JsonPrimitive("Action items"))
                    })
                })
                add(buildJsonObject {
                    put("title", "Next Steps")
                    put("bullets", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("Review details"))
                        add(kotlinx.serialization.json.JsonPrimitive("Assign owners"))
                        add(kotlinx.serialization.json.JsonPrimitive("Share deck"))
                    })
                })
            }.toString()
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "doc_create_presentation",
                        buildJsonObject {
                            put("title", title)
                            put("slides", slidesJson)
                        }
                    )
                ),
                spokenReply = if (lower.contains("banao")) "Presentation $title bana raha hoon." else "Creating presentation $title."
            )
        }

        // Spreadsheet / Excel
        val sheetMatch = Regex("^(?:create|make|build|generate)\\s+(?:a\\s+)?(?:spreadsheet|excel(?:\\s+sheet)?|xlsx|csv|sheet)\\s+(?:called\\s+|named\\s+|for\\s+|on\\s+)?(.+)$|^(?:excel|spreadsheet|sheet)\\s+banao\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (sheetMatch != null) {
            val title = (sheetMatch.groupValues[1].ifBlank { sheetMatch.groupValues[2] }).trim().trimEnd('.')
            val fmt = if (lower.contains("csv")) "csv" else "xlsx"
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "doc_create_spreadsheet",
                        buildJsonObject {
                            put("title", title)
                            put("headers", "Item,Category,Amount,Notes")
                            put("rows", "Sample Entry|General|0|Edit as needed")
                            put("format", fmt)
                        }
                    )
                ),
                spokenReply = if (lower.contains("banao")) "Spreadsheet $title bana raha hoon." else "Creating spreadsheet $title."
            )
        }

        // PDF
        val pdfMatch = Regex("^(?:create|make|build|generate)\\s+(?:a\\s+)?pdf\\s+(?:called\\s+|named\\s+|for\\s+|on\\s+|about\\s+)?(.+)$|^pdf\\s+banao\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (pdfMatch != null) {
            val title = (pdfMatch.groupValues[1].ifBlank { pdfMatch.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "doc_create_document",
                        buildJsonObject {
                            put("title", title)
                            put("content", "# $title\n\n- Created by Ansu AI\n- Ready to edit or share.")
                            put("format", "pdf")
                        }
                    )
                ),
                spokenReply = if (lower.contains("banao")) "PDF $title bana raha hoon." else "Creating PDF $title."
            )
        }

        // Word Document / DOCX
        val docMatch = Regex("^(?:create|make|build|generate)\\s+(?:a\\s+)?(?:document|word\\s+doc(?:ument)?|docx|report)\\s+(?:called\\s+|named\\s+|for\\s+|on\\s+|about\\s+)?(.+)$|^(?:document|doc|report)\\s+banao\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (docMatch != null) {
            val title = (docMatch.groupValues[1].ifBlank { docMatch.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(
                    call(
                        requestId,
                        "doc_create_document",
                        buildJsonObject {
                            put("title", title)
                            put("content", "# $title\n\n- Created by Ansu AI\n- Add details or ask Ansu to expand this document.")
                            put("format", "docx")
                        }
                    )
                ),
                spokenReply = if (lower.contains("banao")) "Document $title bana raha hoon." else "Creating document $title."
            )
        }

        return null
    }

    private fun tryResearch(original: String, lower: String, requestId: String): LocalRouteResult? {
        val researchMatch = Regex(
            "^(?:research\\s+karo|research(?:\\s+about|\\s+on)?|google\\s+pe\\s+dhundho|search\\s+karo)\\s+(.+)$|^(.+?)\\s+(?:research\\s+karo|search\\s+karo)$",
            RegexOption.IGNORE_CASE
        ).find(original)
            ?: Regex("^(?:खोजो|रिसर्च\\s+करो)\\s+(.+)$|^(.+?)\\s+(?:खोजो|रिसर्च\\s+करो)$").find(original)

        if (researchMatch != null) {
            val query = (researchMatch.groupValues[1].ifBlank { researchMatch.groupValues[2] }).trim().trimEnd('?', '.', '।')
            if (query.isNotEmpty()) {
                val spoken = when {
                    containsDevanagari(original) -> "$query के बारे में खोज रहा हूँ।"
                    lower.contains("karo") || lower.contains("dhundho") -> "$query ke baare mein research kar raha hoon."
                    else -> "Researching $query."
                }
                return LocalRouteResult(
                    toolCalls = listOf(call(requestId, "web_research", buildJsonObject { put("query", query) })),
                    spokenReply = spoken
                )
            }
        }
        return null
    }

    private fun tryFiles(original: String, lower: String, requestId: String): LocalRouteResult? {
        val listInMatch = Regex("^(?:list|show|browse)\\s+files\\s+in\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (listInMatch != null) {
            val dir = listInMatch.groupValues[1].trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_list", buildJsonObject { put("path", dir) })),
                spokenReply = "Listing files in $dir."
            )
        }
        if (Regex("^(?:list|show|browse)\\s+(?:my\\s+|workspace\\s+)?files$|^files?\\s+dikhao$").matches(lower) ||
            lower.contains("फाइल दिखाओ") || lower.contains("फ़ाइल दिखाओ")
        ) {
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_list")),
                spokenReply = if (lower.contains("dikhao")) "Yeh rahi aapki workspace files." else "Listing your workspace files."
            )
        }

        val mkdirMatch = Regex("^(?:create|make|new)\\s+(?:a\\s+)?(?:folder|directory)\\s+(?:called\\s+|named\\s+)?(.+)$|^mkdir\\s+(.+)$|^folder\\s+banao\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (mkdirMatch != null) {
            val path = listOf(mkdirMatch.groupValues[1], mkdirMatch.groupValues[2], mkdirMatch.groupValues[3])
                .firstOrNull { it.isNotBlank() }?.trim()?.trimEnd('.') ?: return null
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_mkdir", buildJsonObject { put("path", path) })),
                spokenReply = if (lower.contains("banao")) "Folder $path bana raha hoon." else "Creating folder $path."
            )
        }

        val downloadsMatch = Regex("^(?:find|search|list|show|check)\\s+(?:my\\s+)?downloads?(?:\\s+(?:files?|for|named|matching)\\s+(.+))?$|^downloaded\\s+files?\\s*(?:for\\s+(.+))?$|^downloads?\\s+dikhao$|^डाउनलोड(?:\\s+फाइल|\\s+फ़ाइल)?\\s*(?:दिखाओ|खोजो)?$", RegexOption.IGNORE_CASE)
            .find(original)
        if (downloadsMatch != null) {
            val q = (downloadsMatch.groupValues[1].ifBlank { downloadsMatch.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_search_downloads", buildJsonObject { if (q.isNotBlank()) put("query", q) })),
                spokenReply = if (q.isNotBlank()) "Searching your Downloads for $q." else "Checking your downloaded files."
            )
        }

        val searchMatch = Regex("^(?:search|find)\\s+files?\\s+(?:for\\s+|matching\\s+|named\\s+)?(.+)$", RegexOption.IGNORE_CASE)
            .find(original)
        if (searchMatch != null) {
            val query = searchMatch.groupValues[1].trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_search", buildJsonObject { put("query", query) })),
                spokenReply = "Searching workspace files for $query."
            )
        }

        val readMatch = Regex("^(?:read|open|show|view)\\s+file\\s+(.+)$|^file\\s+padho\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (readMatch != null) {
            val path = (readMatch.groupValues[1].ifBlank { readMatch.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_read", buildJsonObject { put("path", path) })),
                spokenReply = "Reading $path."
            )
        }

        val deleteMatch = Regex("^(?:delete|remove)\\s+file\\s+(.+)$|^file\\s+hatao\\s+(.+)$", RegexOption.IGNORE_CASE).find(original)
        if (deleteMatch != null) {
            val path = (deleteMatch.groupValues[1].ifBlank { deleteMatch.groupValues[2] }).trim().trimEnd('.')
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "file_delete", buildJsonObject { put("path", path) })),
                spokenReply = "I'll ask for your approval before deleting $path."
            )
        }

        return null
    }

    private fun tryWorkflowChain(
        original: String,
        lower: String,
        requestId: String,
        allowChainSplit: Boolean
    ): LocalRouteResult? {
        // 0. YouTube play / start / "on any songs" chains (EN / Hinglish / Hindi)
        val youtubePlayResult = tryYouTubePlayChain(original, lower, requestId)
        if (youtubePlayResult != null) return youtubePlayResult

        // 1. "open browser and search for <q>"
        val browserSearchChain = Regex(
            "^(?:open|launch)\\s+(?:the\\s+)?browser\\s+(?:and|then|and\\s+then|aur)\\s+(?:search(?:\\s+for)?|google|look\\s+up)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (browserSearchChain != null) {
            val query = browserSearchChain.groupValues[1].trim()
            return LocalRouteResult(
                toolCalls = listOf(call(requestId, "browser_search", buildJsonObject { put("query", query) })),
                spokenReply = "Opening the browser and searching for $query.",
                suggestedTab = MainTab.BROWSER
            )
        }

        // 2. "open chrome and go to <url>"
        val appNavChain = Regex(
            "^(?:open|launch)\\s+(chrome|firefox|brave|edge|browser)\\s+(?:and|then|and\\s+then|aur)\\s+(?:go\\s+to|navigate\\s+to|open|visit)\\s+(\\S+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (appNavChain != null) {
            val app = appNavChain.groupValues[1].trim()
            val rawTarget = appNavChain.groupValues[2].trim().trimEnd('.')
            val url = if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) rawTarget else "https://$rawTarget"
            return if (app.equals("browser", ignoreCase = true)) {
                LocalRouteResult(
                    toolCalls = listOf(call(requestId, "browser_navigate", buildJsonObject { put("url", url) })),
                    spokenReply = "Opening $rawTarget in the built-in browser.",
                    suggestedTab = MainTab.BROWSER
                )
            } else {
                LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_app", buildJsonObject { put("app", app) }),
                        call(requestId, "open_url", buildJsonObject { put("url", url) })
                    ),
                    spokenReply = "Opening $app and navigating to $rawTarget."
                )
            }
        }

        // 3. "open <app> and search for <q>" (uses direct deep-link URLs when reliable)
        val appSearchChain = Regex(
            "^(?:open|launch)\\s+([a-z0-9 ]+?)\\s+(?:and|then|and\\s+then|aur)\\s+(?:search(?:\\s+for)?|find|look\\s+up)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (appSearchChain != null) {
            val app = appSearchChain.groupValues[1].trim()
            val appLower = app.lowercase(Locale.ROOT)
            val query = appSearchChain.groupValues[2].trim().trimEnd('.', '।')
            val encoded = encodeQuery(query)
            return when (appLower) {
                "youtube", "yt", "यूट्यूब" -> LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_url", buildJsonObject {
                            put("url", "https://www.youtube.com/results?search_query=$encoded")
                        })
                    ),
                    spokenReply = "Opening YouTube and searching for $query."
                )
                "chrome", "firefox", "brave", "edge", "google" -> LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_url", buildJsonObject {
                            put("url", "https://www.google.com/search?q=$encoded")
                        })
                    ),
                    spokenReply = "Opening $app and searching for $query."
                )
                "maps", "google maps" -> LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_url", buildJsonObject {
                            put("url", "https://www.google.com/maps/search/?api=1&query=$encoded")
                        })
                    ),
                    spokenReply = "Searching Maps for $query."
                )
                "play store" -> LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_url", buildJsonObject {
                            put("url", "https://play.google.com/store/search?q=$encoded&c=apps")
                        })
                    ),
                    spokenReply = "Searching Play Store for $query."
                )
                else -> LocalRouteResult(
                    toolCalls = listOf(
                        call(requestId, "open_app", buildJsonObject { put("app", app) }),
                        call(requestId, "click_text", buildJsonObject { put("text", "Search") }),
                        call(
                            requestId,
                            "type_text",
                            buildJsonObject {
                                put("text", query)
                                put("submit", true)
                            }
                        )
                    ),
                    spokenReply = "Opening $app and searching for $query."
                )
            }
        }

        // 4. "open <app> and scroll down/up/left/right"
        val appScrollChain = Regex(
            "^(?:open|launch)\\s+([a-z0-9 ]+?)\\s+(?:and|then|and\\s+then|aur)\\s+scroll\\s+(down|up|left|right)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (appScrollChain != null) {
            val app = appScrollChain.groupValues[1].trim()
            val dir = appScrollChain.groupValues[2].lowercase(Locale.ROOT)
            return LocalRouteResult(
                toolCalls = listOf(
                    call(requestId, "open_app", buildJsonObject { put("app", app) }),
                    call(requestId, "scroll_screen", buildJsonObject { put("direction", dir) })
                ),
                spokenReply = "Opening $app and scrolling $dir."
            )
        }

        // 5. "open <app> and tap/click <target>"
        val appTapChain = Regex(
            "^(?:open|launch)\\s+([a-z0-9 ]+?)\\s+(?:and|then|and\\s+then|aur)\\s+(?:tap|click)(?:\\s+on)?\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (appTapChain != null) {
            val app = appTapChain.groupValues[1].trim()
            val target = appTapChain.groupValues[2].trim()
            return LocalRouteResult(
                toolCalls = listOf(
                    call(requestId, "open_app", buildJsonObject { put("app", app) }),
                    call(requestId, "click_text", buildJsonObject { put("text", target) })
                ),
                spokenReply = "Opening $app and tapping $target."
            )
        }

        // 6. "open <app> and read screen"
        val appReadChain = Regex(
            "^(?:open|launch)\\s+([a-z0-9 ]+?)\\s+(?:and|then|and\\s+then|aur)\\s+(?:read|inspect|describe)\\s+(?:the\\s+|my\\s+)?screen$",
            RegexOption.IGNORE_CASE
        ).find(original)
        if (appReadChain != null) {
            val app = appReadChain.groupValues[1].trim()
            return LocalRouteResult(
                toolCalls = listOf(
                    call(requestId, "open_app", buildJsonObject { put("app", app) }),
                    call(requestId, "read_screen")
                ),
                spokenReply = "Opening $app and reading the screen."
            )
        }

        // 7. "build a <type> app and preview it"
        if (lower.contains("and preview") || lower.contains("and open preview")) {
            val stripped = original.replace(Regex("\\s+and\\s+(?:open\\s+)?preview(?:\\s+it)?$", RegexOption.IGNORE_CASE), "").trim()
            val built = tryBuildApp(stripped, stripped.lowercase(Locale.ROOT), requestId)
            if (built != null) return built
        }

        // 8. Generic recursive decomposition for compound commands (EN/Hinglish/Hindi).
        // Only succeeds when EVERY clause maps to concrete local toolCalls; otherwise returns null
        // so cloud LLM agents handle the full multi-step intent instead of silently running only step 1.
        if (allowChainSplit && MULTI_STEP_SPLIT_REGEX.containsMatchIn(original)) {
            val parts = original.split(MULTI_STEP_SPLIT_REGEX)
                .map { it.trim().trimEnd('.', ',', ';', '।') }
                .filter { it.isNotEmpty() }
            if (parts.size in 2..4) {
                val combinedCalls = mutableListOf<ToolCallRequest>()
                val replies = mutableListOf<String>()
                var suggestedTab: MainTab? = null
                var allMatched = true
                for (part in parts) {
                    val sub = routeInternal(part, requestId, allowChainSplit = false)
                    if (!sub.matched || sub.toolCalls.isEmpty()) {
                        allMatched = false
                        break
                    }
                    combinedCalls.addAll(sub.toolCalls)
                    replies.add(sub.spokenReply.trimEnd('.', '।'))
                    if (suggestedTab == null && sub.suggestedTab != null) {
                        suggestedTab = sub.suggestedTab
                    }
                }
                if (allMatched && combinedCalls.size >= 2) {
                    return LocalRouteResult(
                        toolCalls = combinedCalls,
                        spokenReply = replies.joinToString(". then ").replace(". then ", ", then ") + ".",
                        suggestedTab = suggestedTab
                    )
                }
            }
        }

        return null
    }

    private fun tryYouTubePlayChain(
        original: String,
        lower: String,
        requestId: String
    ): LocalRouteResult? {
        val enOpenPlay = Regex(
            "^(?:open|launch)\\s+(?:the\\s+)?(?:youtube|yt|youtube\\s+app)\\s+(?:and|then|and\\s+then|after\\s+that|aur|phir|fir)\\s+(?:play|put\\s+on|turn\\s+on|on|start|run|listen\\s+to|chalao|bajao|lagao|laga\\s+do)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        val enPlayOnYt = Regex(
            "^(?:play|put\\s+on|turn\\s+on|start)\\s+(.+?)\\s+(?:on|in)\\s+(?:youtube|yt)$",
            RegexOption.IGNORE_CASE
        ).find(original)
        val hiOpenPlay = Regex(
            "^(?:youtube|yt|यूट्यूब)\\s+(?:kholo|khol\\s+do|open\\s+karo|खोलो)\\s+(?:aur|phir|fir|and|और|फिर)\\s+(.+?)(?:\\s+(?:play\\s+karo|play|on\\s+karo|on|chalao|chala\\s+do|bajao|baja\\s+do|lagao|laga\\s+do|चलाओ|बजाओ|लगाओ|लगा\\s+दो))?$",
            RegexOption.IGNORE_CASE
        ).find(original)
        val hiOnYt = Regex(
            "^(?:youtube|yt|यूट्यूब)\\s+(?:par|pe|mein|पर|में)\\s+(.+?)\\s+(?:play\\s+karo|chalao|chala\\s+do|bajao|baja\\s+do|lagao|laga\\s+do|चलाओ|बजाओ|लगाओ|लगा\\s+दो)$",
            RegexOption.IGNORE_CASE
        ).find(original)

        val match = enOpenPlay ?: enPlayOnYt ?: hiOpenPlay ?: hiOnYt ?: return null
        val rawSong = match.groupValues[1].trim().trimEnd('.', '।', '!', '?')
        if (rawSong.isEmpty()) return null

        val isHindi = hiOpenPlay != null || hiOnYt != null || containsDevanagari(original)
        val normalizedQuery = normalizeSongQuery(rawSong, isHindi)
        val encoded = encodeQuery(normalizedQuery)
        val ytSearchUrl = "https://www.youtube.com/results?search_query=$encoded"

        return LocalRouteResult(
            toolCalls = listOf(
                call(requestId, "open_url", buildJsonObject { put("url", ytSearchUrl) }),
                call(requestId, "click_first_video", buildJsonObject {
                    put("query", normalizedQuery)
                    put("max_wait_ms", 5400)
                })
            ),
            spokenReply = when {
                containsDevanagari(original) -> "यूट्यूब पर $normalizedQuery खोलकर चला रहा हूँ।"
                isHindi -> "YouTube par $normalizedQuery kholkar chala raha hoon."
                else -> "Opening YouTube and playing $normalizedQuery."
            }
        )
    }

    private fun normalizeSongQuery(raw: String, preferHindi: Boolean): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("^(?:play|on|start|put\\s+on|koi\\s+bhi|koi|any|some|a|an|the)\\s+"), "")
            .replace(Regex("\\s+(?:on\\s+youtube|in\\s+youtube|please|bhai|yaar|now)$"), "")
            .trim()
        val genericOnly = cleaned in setOf(
            "", "song", "songs", "music", "gaana", "gana", "gane", "gaane", "track", "tracks", "video", "videos"
        )
        return if (genericOnly) {
            if (preferHindi) "hindi trending songs" else "trending songs"
        } else {
            raw.replace(Regex("^(?:play|on|start|put\\s+on|any|some|koi\\s+bhi|koi)\\s+", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifBlank { if (preferHindi) "hindi trending songs" else "trending songs" }
        }
    }

    private fun encodeQuery(query: String): String =
        java.net.URLEncoder.encode(query.trim(), Charsets.UTF_8.name())

    private fun colorNameToHex(name: String): String? = when (name.lowercase(Locale.ROOT)) {
        "green" -> "#10B981"
        "blue" -> "#3B82F6"
        "cyan" -> "#00E5FF"
        "purple", "violet" -> "#8B5CF6"
        "red" -> "#EF4444"
        "orange" -> "#F97316"
        "yellow" -> "#FACC15"
        "white" -> "#F8FAFC"
        "pink" -> "#EC4899"
        "black" -> "#0F172A"
        else -> null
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
        val hindiBuildRegex = Regex(
            "^(.+?)\\s+(?:app\\s+)?(?:banao|bana\\s+do|बनाओ|बना\\s+दो)$",
            RegexOption.IGNORE_CASE
        )
        val hasAppKeyword = Regex("\\b(app|website|web app|game|calculator|todo|to-do|pomodoro|notes|portfolio|landing page|dashboard|project|python|compose)\\b")
            .containsMatchIn(lower) || lower.contains("ऐप") || lower.contains("गेम") || lower.contains("कैलकुलेटर")
        if (!hasAppKeyword) return null

        val enMatch = buildRegex.find(original)
        val hiMatch = if (enMatch == null) hindiBuildRegex.find(original) else null
        if (enMatch == null && hiMatch == null) return null

        val descriptor = (enMatch?.groupValues?.get(1) ?: hiMatch?.groupValues?.get(1)).orEmpty().trim()
        val explicitName = enMatch?.groupValues?.get(2)?.trim()?.trimEnd('.').orEmpty()
        val isHindiStyle = hiMatch != null

        val (template, defaultName) = when {
            lower.contains("calculator") || lower.contains("calc") || lower.contains("कैलकुलेटर") -> "calculator" to "Smart Calculator"
            lower.contains("todo") || lower.contains("to-do") || lower.contains("task") -> "todo" to "Task Flow"
            lower.contains("game") || lower.contains("snake") || lower.contains("tic tac") || lower.contains("गेम") -> "game" to "Arcade Game"
            lower.contains("python") || lower.contains("cli") -> "python_cli" to "Python CLI"
            lower.contains("compose") || lower.contains("android") -> "android_compose" to "Compose App"
            lower.contains("pomodoro") || lower.contains("focus timer") -> "web_app" to "Focus Timer"
            lower.contains("note") -> "web_app" to "Quick Notes"
            lower.contains("portfolio") || lower.contains("landing") -> "web_app" to "Portfolio Site"
            lower.contains("dashboard") -> "web_app" to "Live Dashboard"
            else -> "web_app" to descriptor
                .replace(Regex("\\b(web|simple|new|cool|nice)\\b", RegexOption.IGNORE_CASE), "")
                .trim()
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
                .ifBlank { "My Web App" }
        }

        val projectName = explicitName.ifBlank { defaultName }.take(40)
        val spoken = when {
            containsDevanagari(original) -> "$projectName बना रहा हूँ और लाइव प्रीव्यू खोल रहा हूँ।"
            isHindiStyle -> "$projectName Code Studio mein bana raha hoon aur preview khol raha hoon."
            else -> "Creating $projectName in Code Studio and opening the live preview."
        }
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
            spokenReply = spoken,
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
        if (Regex("\\b(turn on|enable|switch on|activate)\\s+(?:the\\s+)?(flashlight|torch|light)\\b|^flashlight on$|^torch on$|\\b(flashlight|torch)\\s+(on karo|chalu karo|jalao)\\b").containsMatchIn(lower) ||
            lower.contains("टॉर्च जलाओ") || lower.contains("टॉर्च चालू") || lower.contains("फ्लैशलाइट चालू")
        ) {
            val spoken = when {
                containsDevanagari(original) -> "टॉर्च चालू कर रहा हूँ।"
                lower.contains("jalao") || lower.contains("karo") -> "Torch on kar raha hoon."
                else -> "Turning on the flashlight."
            }
            return LocalRouteResult(
                listOf(call(requestId, "set_flashlight", buildJsonObject { put("enabled", true) })),
                spoken
            )
        }
        if (Regex("\\b(turn off|disable|switch off|deactivate)\\s+(?:the\\s+)?(flashlight|torch|light)\\b|^flashlight off$|^torch off$|\\b(flashlight|torch)\\s+(off karo|band karo|bujhao)\\b").containsMatchIn(lower) ||
            lower.contains("टॉर्च बंद") || lower.contains("फ्लैशलाइट बंद")
        ) {
            val spoken = when {
                containsDevanagari(original) -> "टॉर्च बंद कर रहा हूँ।"
                lower.contains("band") || lower.contains("karo") -> "Torch band kar raha hoon."
                else -> "Turning off the flashlight."
            }
            return LocalRouteResult(
                listOf(call(requestId, "set_flashlight", buildJsonObject { put("enabled", false) })),
                spoken
            )
        }

        // Battery / Device info
        if (Regex("\\b(battery|charge level|how much battery|battery kitni)\\b").containsMatchIn(lower) ||
            lower.contains("बैटरी")
        ) {
            val spoken = when {
                containsDevanagari(original) -> "आपकी बैटरी देख रहा हूँ।"
                lower.contains("kitni") -> "Battery check kar raha hoon."
                else -> "Checking your battery level."
            }
            return LocalRouteResult(listOf(call(requestId, "get_battery")), spoken)
        }
        if (Regex("\\b(device info|phone info|system info|phone status)\\b").containsMatchIn(lower)) {
            return LocalRouteResult(listOf(call(requestId, "get_device_info")), "Checking device status.")
        }

        // Alarm (English + Hinglish "alarm lagao 7 baje")
        if (lower.contains("alarm") || lower.contains("wake me up") || lower.contains("अलार्म")) {
            val timeMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?|baje|बजे)?", RegexOption.IGNORE_CASE)
                .find(lower)
            if (timeMatch != null) {
                var hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
                val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
                val meridiem = timeMatch.groupValues[3].lowercase().replace(".", "")
                if (meridiem == "pm" && hour < 12) hour += 12
                if (meridiem == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    val label = "Alarm ${"%02d:%02d".format(hour, minute)}"
                    val spoken = when {
                        containsDevanagari(original) -> "%d:%02d का अलार्म लगा रहा हूँ।".format(hour, minute)
                        lower.contains("lagao") || lower.contains("baje") -> "%d:%02d ka alarm laga raha hoon.".format(hour, minute)
                        else -> "Setting an alarm for %d:%02d.".format(hour, minute)
                    }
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
                        spoken
                    )
                }
            }
        }

        // Timer (English + Hinglish "timer lagao 5 minute")
        if (lower.contains("timer") || lower.contains("countdown") || lower.contains("टाइमर")) {
            val seconds = parseDurationSeconds(lower)
            if (seconds != null && seconds > 0) {
                val spoken = when {
                    containsDevanagari(original) -> "${formatDuration(seconds)} का टाइमर शुरू कर रहा हूँ।"
                    lower.contains("lagao") -> "${formatDuration(seconds)} ka timer laga raha hoon."
                    else -> "Starting a timer for ${formatDuration(seconds)}."
                }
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
                    spoken
                )
            }
        }

        // Volume
        return when {
            Regex("\\b(volume up|turn up volume|louder|increase volume|awaaz badhao|awaz badhao|volume badhao)\\b").containsMatchIn(lower) ||
                lower.contains("आवाज बढ़ाओ") || lower.contains("आवाज़ बढ़ाओ") ->
                LocalRouteResult(
                    listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "up") })),
                    if (lower.contains("badhao")) "Awaaz badha raha hoon." else "Turning volume up."
                )
            Regex("\\b(volume down|turn down volume|quieter|lower volume|decrease volume|awaaz kam|awaz kam|volume kam)\\b").containsMatchIn(lower) ||
                lower.contains("आवाज कम") || lower.contains("आवाज़ कम") ->
                LocalRouteResult(
                    listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "down") })),
                    if (lower.contains("kam")) "Awaaz kam kar raha hoon." else "Turning volume down."
                )
            Regex("\\b(unmute)\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "unmute") })), "Unmuting volume.")
            Regex("\\b(mute|chup karo)\\b").containsMatchIn(lower) || lower.contains("म्यूट") ->
                LocalRouteResult(
                    listOf(call(requestId, "adjust_volume", buildJsonObject { put("direction", "mute") })),
                    if (lower.contains("karo")) "Mute kar raha hoon." else "Muting volume."
                )
            Regex("\\b(read|get|show|what'?s in)\\s+(?:my\\s+)?clipboard\\b").containsMatchIn(lower) ->
                LocalRouteResult(listOf(call(requestId, "get_clipboard")), "Checking your clipboard.")
            Regex("\\b(list|show)\\s+(?:installed\\s+)?apps\\b|^apps dikhao$").containsMatchIn(lower) ->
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
        if (Regex("\\b(what'?s on my screen|read (?:my |the )?screen|describe (?:my |the )?screen|inspect (?:my |the )?screen|screen pe kya hai|screen padho)\\b").containsMatchIn(lower) ||
            lower.contains("स्क्रीन पढ़ो") || lower.contains("स्क्रीन पर क्या है")
        ) {
            val spoken = when {
                containsDevanagari(original) -> "स्क्रीन पढ़ रहा हूँ।"
                lower.contains("padho") || lower.contains("pe kya") -> "Screen padh raha hoon."
                else -> "Reading what's on your screen."
            }
            return LocalRouteResult(listOf(call(requestId, "read_screen")), spoken)
        }

        // Scroll (English + Hinglish + Hindi)
        val scrollMatch = Regex("\\bscroll\\s+(down|up|left|right)\\b").find(lower)
        if (scrollMatch != null) {
            val dir = scrollMatch.groupValues[1]
            return LocalRouteResult(
                listOf(call(requestId, "scroll_screen", buildJsonObject { put("direction", dir) })),
                "Scrolling $dir."
            )
        }
        when {
            Regex("\\b(niche|neeche)\\s+(?:scroll|jao|karo)\\b").containsMatchIn(lower) ||
                lower.contains("नीचे स्क्रॉल") || lower.contains("नीचे जाओ") ->
                return LocalRouteResult(
                    listOf(call(requestId, "scroll_screen", buildJsonObject { put("direction", "down") })),
                    if (containsDevanagari(original)) "नीचे स्क्रॉल कर रहा हूँ।" else "Niche scroll kar raha hoon."
                )
            Regex("\\b(upar|oopar)\\s+(?:scroll|jao|karo)\\b").containsMatchIn(lower) ||
                lower.contains("ऊपर स्क्रॉल") || lower.contains("ऊपर जाओ") ->
                return LocalRouteResult(
                    listOf(call(requestId, "scroll_screen", buildJsonObject { put("direction", "up") })),
                    if (containsDevanagari(original)) "ऊपर स्क्रॉल कर रहा हूँ।" else "Upar scroll kar raha hoon."
                )
        }

        // Global navigation (English + Hinglish + Hindi)
        when {
            Regex("^(?:go (?:to )?|press |navigate )?back$|^wapas\\s+jao$|^piche\\s+jao$|^peeche\\s+jao$").matches(lower) ||
                lower.contains("वापस जाओ") || lower.contains("पीछे जाओ") ->
                return LocalRouteResult(
                    listOf(call(requestId, "press_back")),
                    if (containsDevanagari(original)) "वापस जा रहा हूँ।" else if (lower.contains("wapas") || lower.contains("piche") || lower.contains("peeche")) "Wapas ja raha hoon." else "Going back."
                )
            Regex("^(?:(?:go|navigate) (?:to )?(?:the )?|press )?home(?: screen)?$|^home\\s+jao$").matches(lower) ||
                lower.contains("होम जाओ") ->
                return LocalRouteResult(
                    listOf(call(requestId, "press_home")),
                    if (containsDevanagari(original)) "होम स्क्रीन पर जा रहा हूँ।" else if (lower.contains("jao")) "Home screen pe ja raha hoon." else "Going to the home screen."
                )
            Regex("\\b(show recents|recent apps|open recents|app switcher|recents dikhao)\\b").containsMatchIn(lower) ->
                return LocalRouteResult(
                    listOf(call(requestId, "open_recents")),
                    if (lower.contains("dikhao")) "Recent apps dikha raha hoon." else "Opening recent apps."
                )
            Regex("\\b(open notifications|show notifications|notification shade|notifications dikhao)\\b").containsMatchIn(lower) ->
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
        val enMatch = Regex("^(?:open|launch|start)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$", RegexOption.IGNORE_CASE)
            .find(original)
        val hiMatch = if (enMatch == null) {
            Regex("^(.+?)\\s+(?:app\\s+)?(?:kholo|khol\\s+do|chalu\\s+karo|chaloo\\s+karo|open\\s+karo)$", RegexOption.IGNORE_CASE)
                .find(original)
                ?: Regex("^(.+?)\\s+(?:ऐप\\s+)?(?:खोलो|चालू\\s+करो)$").find(original)
        } else null

        val match = enMatch ?: hiMatch ?: return null
        val target = match.groupValues[1].trim().trimEnd('.', '।')
        if (target.isEmpty()) return null
        val targetLower = target.lowercase(Locale.ROOT)
        // Avoid misrouting generic agent phrases like "start task" or "start working" as app names.
        if (targetLower in NON_APP_OPEN_TARGETS ||
            targetLower.startsWith("my task") ||
            targetLower.startsWith("a task") ||
            targetLower.startsWith("the task") ||
            MULTI_STEP_SPLIT_REGEX.containsMatchIn(target)
        ) {
            return null
        }
        val isDeva = containsDevanagari(original)
        val isHinglish = hiMatch != null && !isDeva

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
                if (isDeva) "$target खोल रहा हूँ।" else if (isHinglish) "$target khol raha hoon." else "Opening $target."
            )
        }

        return LocalRouteResult(
            listOf(call(requestId, "open_app", buildJsonObject { put("app", target) })),
            if (isDeva) "$target खोल रहा हूँ।" else if (isHinglish) "$target khol raha hoon." else "Opening $target."
        )
    }

    private fun parseDurationSeconds(lower: String): Int? {
        var total = 0
        Regex("(\\d+)\\s*(?:h|hr|hrs|hour|hours|ghanta|ghante)\\b").findAll(lower).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 3600
        }
        Regex("(\\d+)\\s*(?:m|min|mins|minute|minutes|मिनट)\\b").findAll(lower).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 60
        }
        Regex("(\\d+)\\s*(?:s|sec|secs|second|seconds|सेकंड)\\b").findAll(lower).forEach {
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

    private fun containsDevanagari(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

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

    companion object {
        private val MULTI_STEP_SPLIT_REGEX = Regex(
            """\s*(?:;|,\s*(?:and\s+then|then|after\s+that|aur|phir|fir|and)\b|\b(?:and\s+then|and\s+also|after\s+that|uske\s+baad|then|phir|fir|aur|and)\b|उसके\s+बाद|और|फिर)\s*""",
            RegexOption.IGNORE_CASE
        )

        private val NON_APP_OPEN_TARGETS = setOf(
            "task",
            "tasks",
            "working",
            "work",
            "process",
            "automation",
            "workflow",
            "routine",
            "plan",
            "step",
            "this",
            "it",
            "something",
            "now",
            "again"
        )
    }
}
