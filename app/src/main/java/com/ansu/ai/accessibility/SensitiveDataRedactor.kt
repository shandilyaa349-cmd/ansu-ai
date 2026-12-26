package com.ansu.ai.accessibility

import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.UiNodeInfo

/**
 * Pure Kotlin sanitizer that masks passwords, Luhn-valid payment card numbers,
 * OTPs, PINs, CVVs, API keys, tokens, and other secret values (English + Devanagari/Hindi)
 * before screen trees or tool audit arguments are sent to an LLM or persisted.
 *
 * All long-value scanners (JSON strings, escaped JSON strings, card digit runs,
 * and unquoted secret assignments) run in O(n) time and O(1) call-stack depth
 * so large or adversarial inputs can never throw [StackOverflowError].
 */
object SensitiveDataRedactor {

    const val REDACTED_PLACEHOLDER = "[REDACTED]"
    const val REDACTED_PASSWORD = "[REDACTED_PASSWORD]"
    const val REDACTED_CARD = "[REDACTED_CARD]"

    data class RedactionResult(
        val text: String,
        val wasRedacted: Boolean
    )

    // Unicode digit class: ASCII 0-9, Devanagari ०-९, Arabic-Indic ٠-٩.
    private const val DIGIT = """[0-9\u0966-\u096F\u0660-\u0669]"""
    // Whitespace including non-breaking space (Java \s omits \u00A0).
    private const val WS = """[\s\u00A0]"""
    // Separators accepted inside grouped digits / cards.
    private const val DSEP = """[ \u00A0.\-–—]"""
    private val ZERO_WIDTH_REGEX = Regex("""[\u200B\u200C\u200D\uFEFF]""")

    private const val EN_KW_GROUP =
        """one[- ]time$WS+password|verification$WS+code|security$WS+code|auth$WS+code|passcode|password|mpin|tpin|otp|pin|cvv|cvc|secret|upi|2fa|khata|khate|code"""
    private const val HI_KW_GROUP =
        """पासवर्ड|ओटीपी|यूपीआई(?:$WS+पिन)?|पिन|सीवीवी|(?:खाता|खाते)(?:$WS+(?:का|की|के))?(?:$WS+(?:संख्या|नंबर|नम्बर))?|कार्ड(?:$WS+(?:का|की|के))?(?:$WS+(?:संख्या|नंबर|नम्बर))?"""
    private const val ALL_KW_GROUP = """$EN_KW_GROUP|$HI_KW_GROUP"""

    private const val JSON_SECRET_KEYS =
        """password|passwd|pwd|passcode|otp|mpin|tpin|pin|cvv|cvc|secret|token|api_key|apiKey|authorization|access_token|refresh_token|auth_token|पासवर्ड|ओटीपी|यूपीआई(?:$WS+पिन)?|पिन|सीवीवी"""

    // Unicode-safe boundary check including combining marks (\p{M}) so Devanagari matras/virama
    // do not trigger false partial matches.
    private const val B_START = """(?<![\p{L}\p{N}\p{M}])"""
    private const val B_END = """(?![\p{L}\p{N}\p{M}])"""

    private val SENSITIVE_KEYWORD_REGEX = Regex(
        pattern = """$B_START(?:$ALL_KW_GROUP)$B_END""",
        option = RegexOption.IGNORE_CASE
    )

    private val CVV_KEYWORD_REGEX = Regex(
        pattern = """$B_START(?:cvv|cvc|security$WS+code|सीवीवी)$B_END""",
        option = RegexOption.IGNORE_CASE
    )

    // --- API keys, Bearer tokens & JWTs (linear flat patterns) ---
    private val GEMINI_KEY_REGEX = Regex("""(?<![A-Za-z0-9_-])AIza[0-9A-Za-z_-]{20,}(?![A-Za-z0-9_-])""")
    private val GROQ_KEY_REGEX = Regex("""(?<![A-Za-z0-9_-])gsk_[0-9A-Za-z_-]{16,}(?![A-Za-z0-9_-])""")
    private val OPENAI_OR_KEY_REGEX = Regex("""(?<![A-Za-z0-9_-])sk-(?:or-v1-|proj-)?[0-9A-Za-z_-]{16,}(?![A-Za-z0-9_-])""")
    private val GITHUB_TOKEN_REGEX = Regex("""(?<![A-Za-z0-9_-])gh[pousr]_[0-9A-Za-z]{20,}(?![A-Za-z0-9_-])""")
    private val JWT_REGEX = Regex("""(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}(?![A-Za-z0-9_-])""")
    private val BEARER_TOKEN_REGEX = Regex("""($B_START[Bb]earer$WS+)([A-Za-z0-9._~+/=-]{16,})""")

    // --- JSON secret key prefix triggers (value itself is scanned linearly in O(n)/O(1) stack!) ---
    private val ESCAPED_JSON_KEY_PREFIX_REGEX = Regex(
        pattern = """\\"(?:$JSON_SECRET_KEYS)\\"$WS*:$WS*""",
        option = RegexOption.IGNORE_CASE
    )
    private val FLAT_JSON_KEY_PREFIX_REGEX = Regex(
        pattern = """"(?:$JSON_SECRET_KEYS)"$WS*:$WS*""",
        option = RegexOption.IGNORE_CASE
    )

    // Expanded grouped numeric codes (4-2, 1x6, 3-3, 4-4, 2-2-2, 2-2, 4..19 contiguous).
    private const val GROUPED_DIGITS =
        """(?:$DIGIT{4}(?:$DSEP$DIGIT{4}){2,3}|$DIGIT(?:$DSEP$DIGIT){5}|$DIGIT{4}$DSEP$DIGIT{2}|$DIGIT{4}$DSEP$DIGIT{4}|$DIGIT{3}$DSEP$DIGIT{3}|$DIGIT{2}$DSEP$DIGIT{2}$DSEP$DIGIT{2}|$DIGIT{2}$DSEP$DIGIT{2}|$DIGIT{4,19})"""

    private val KEYWORD_THEN_DIGITS_REGEX = Regex(
        pattern = """($B_START(?:$ALL_KW_GROUP)$B_END(?:$WS+(?:is|was|hai|है|for(?:$WS+\w+){1,4}$WS+(?:is|was|hai|है)|number(?:$WS+is)?|no\.?|संख्या|नंबर|नम्बर|कोड))?[\s\u00A0:=\-–—]{0,20})($GROUPED_DIGITS)(?![\p{L}\p{N}])""",
        option = RegexOption.IGNORE_CASE
    )

    private val DIGITS_THEN_KEYWORD_REGEX = Regex(
        pattern = """(?<![\p{L}\p{N}])($GROUPED_DIGITS)((?:[\s\u00A0:=\-–—]{1,6}(?:(?:is$WS+(?:your|the|my|a)(?:$WS+[a-z0-9-]+){0,2})|(?:(?:aapka|aapki|aapke|mera|meri|mere|आपका|आपकी|आपके|यह)(?:$WS+[a-z0-9-]+){0,2}))$WS+|[\s\u00A0:=\-–—]{1,6})$B_START(?:$ALL_KW_GROUP)$B_END)""",
        option = RegexOption.IGNORE_CASE
    )

    private val CVV_THEN_DIGITS_REGEX = Regex(
        pattern = """($B_START(?:cvv|cvc|security$WS+code|सीवीवी)$B_END(?:$WS+(?:is|was|hai|है))?[\s\u00A0:=\-–—]{0,8})($DIGIT{3,4})(?![\p{L}\p{N}])""",
        option = RegexOption.IGNORE_CASE
    )

    private val DIGITS_THEN_CVV_REGEX = Regex(
        pattern = """(?<![\p{L}\p{N}])($DIGIT{3,4})([\s\u00A0:=\-–—]{1,6}(?:(?:is$WS+(?:your|the|my)|aapka|aapki|mera|meri|आपका|आपकी|यह)$WS+)?$B_START(?:cvv|cvc|सीवीवी)$B_END)""",
        option = RegexOption.IGNORE_CASE
    )

    // Secret assignment prefix triggers (value is scanned linearly in O(n)/O(1) stack!).
    private const val SECRET_ASSIGN_KW =
        """password|passwd|pwd|passcode|secret|api_key|apiKey|token|access_token|refresh_token|auth_token|authorization|पासवर्ड"""
    private val SECRET_ASSIGN_PREFIX_REGEX = Regex(
        pattern = """$B_START(?:$SECRET_ASSIGN_KW)$B_END$WS*[:=]$WS*""",
        option = RegexOption.IGNORE_CASE
    )
    private val SECRET_ASSIGN_PROSE_PREFIX_REGEX = Regex(
        pattern = """$B_START(?:$SECRET_ASSIGN_KW)$B_END$WS+(?:is|hai|है)$WS+""",
        option = RegexOption.IGNORE_CASE
    )

    private val CONTEXT_NUMERIC_REGEX = Regex(
        pattern = """(?<![\p{L}\p{N}])(?:$DIGIT{4,8}|$DIGIT(?:$DSEP$DIGIT){5}|$DIGIT{4}$DSEP$DIGIT{2}|$DIGIT{3}$DSEP$DIGIT{3}|$DIGIT{4}$DSEP$DIGIT{4}|$DIGIT{2}$DSEP$DIGIT{2}$DSEP$DIGIT{2}|$DIGIT{2}$DSEP$DIGIT{2})(?![\p{L}\p{N}])"""
    )

    private val CONTEXT_CVV_REGEX = Regex(
        pattern = """(?<![\p{L}\p{N}])$DIGIT{3,4}(?![\p{L}\p{N}])"""
    )

    private val SENSITIVE_RESOURCE_ID_HINTS = listOf(
        "password",
        "passcode",
        "otp",
        "pin",
        "cvv",
        "cvc",
        "secret",
        "mpin",
        "tpin",
        "card_number",
        "cardnumber",
        "cc_number",
        "upi",
        "account_number"
    )

    private fun isUnicodeDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in '\u0966'..'\u096F' || ch in '\u0660'..'\u0669' || ch.isDigit()

    private fun toAsciiDigit(ch: Char): Char? = when (ch) {
        in '0'..'9' -> ch
        in '\u0966'..'\u096F' -> ('0'.code + (ch.code - '\u0966'.code)).toChar()
        in '\u0660'..'\u0669' -> ('0'.code + (ch.code - '\u0660'.code)).toChar()
        else -> {
            val d = Character.digit(ch, 10)
            if (d in 0..9) ('0'.code + d).toChar() else null
        }
    }

    private fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch.isDigit()) {
                val ascii = toAsciiDigit(ch) ?: return ""
                sb.append(ascii)
            }
        }
        return sb.toString()
    }

    private fun isPlaceholder(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed == REDACTED_PLACEHOLDER ||
            trimmed == REDACTED_CARD ||
            trimmed == REDACTED_PASSWORD ||
            trimmed.startsWith("[REDACTED")
    }

    /**
     * Validates a numeric string with the Luhn (mod-10) checksum algorithm across ASCII,
     * Devanagari, and Arabic-Indic digits while rejecting non-normalizable digits and all-zeros.
     */
    fun isValidLuhn(digits: String): Boolean {
        val sb = StringBuilder(digits.length)
        for (ch in digits) {
            if (ch.isDigit()) {
                val ascii = toAsciiDigit(ch) ?: return false
                sb.append(ascii)
            }
        }
        val clean = sb.toString()
        if (clean.length !in 13..19) return false
        if (clean.all { it == '0' }) return false

        var sum = 0
        var doubleDigit = false
        for (i in clean.length - 1 downTo 0) {
            var d = clean[i] - '0'
            if (doubleDigit) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleDigit = !doubleDigit
        }
        return sum % 10 == 0
    }

    fun containsSensitiveKeyword(text: String): Boolean {
        if (text.isBlank()) return false
        return SENSITIVE_KEYWORD_REGEX.containsMatchIn(stripZeroWidth(text))
    }

    /**
     * Convenience helper returning only the redacted string (ideal for audit logs & diagnostics).
     */
    fun redactForLog(input: String): String = redactText(input).text

    fun redactText(text: String, nearbyContext: String = ""): RedactionResult {
        if (text.isEmpty()) return RedactionResult(text = text, wasRedacted = false)

        var current = text
        var redacted = false

        fun applyGroup(regex: Regex, groupIndex: Int, replacementText: String = REDACTED_PLACEHOLDER, skipPlaceholder: Boolean = true) {
            val (next, changed) = replaceGroupPreservingZeroWidth(current, regex, groupIndex, replacementText, skipPlaceholder)
            current = next
            if (changed) redacted = true
        }

        fun applyWhole(regex: Regex, replacementText: String = REDACTED_PLACEHOLDER) {
            val (next, changed) = replaceWholePreservingZeroWidth(current, regex) { replacementText }
            current = next
            if (changed) redacted = true
        }

        // 1. Mask API keys, GitHub tokens, JWTs, and Bearer tokens first (preserves surrounding JSON quotes).
        applyWhole(GEMINI_KEY_REGEX)
        applyWhole(GROQ_KEY_REGEX)
        applyWhole(OPENAI_OR_KEY_REGEX)
        applyWhole(GITHUB_TOKEN_REGEX)
        applyWhole(JWT_REGEX)
        applyGroup(BEARER_TOKEN_REGEX, groupIndex = 2)

        // 2. Linear-time JSON-safe secret key-value redaction (escaped/nested AND flat).
        val (afterEscJson, escChanged) = redactJsonSecretsLinear(current, escaped = true)
        current = afterEscJson
        if (escChanged) redacted = true

        val (afterFlatJson, flatChanged) = redactJsonSecretsLinear(current, escaped = false)
        current = afterFlatJson
        if (flatChanged) redacted = true

        // 3. Linear-time Luhn-valid payment card redaction (handles ZWSP/ZWJ, multi-card, OTP-adjacent).
        val (afterCards, cardsChanged) = replaceCardsLinear(current)
        current = afterCards
        if (cardsChanged) redacted = true

        // 4. Mask CVV / CVC / सीवीवी 3-4 digit values.
        applyGroup(CVV_THEN_DIGITS_REGEX, groupIndex = 2)
        applyGroup(DIGITS_THEN_CVV_REGEX, groupIndex = 1)

        // 5. Mask OTP/PIN/code/UPI/खाता/कार्ड/khata numeric values near sensitive keywords.
        applyGroup(KEYWORD_THEN_DIGITS_REGEX, groupIndex = 2)
        applyGroup(DIGITS_THEN_KEYWORD_REGEX, groupIndex = 1)

        // 6. Linear-time explicit secret assignments (escaped-quoted, double/single-quoted, unquoted, prose).
        val (afterAssign, assignChanged) = redactSecretAssignmentsLinear(current)
        current = afterAssign
        if (assignChanged) redacted = true

        // 7. Context-driven numeric redaction (strip ZW chars before checking CVV context too).
        val cleanContext = if (nearbyContext.isNotBlank()) stripZeroWidth(nearbyContext) else ""
        if (cleanContext.isNotBlank() && SENSITIVE_KEYWORD_REGEX.containsMatchIn(cleanContext)) {
            if (CVV_KEYWORD_REGEX.containsMatchIn(cleanContext)) {
                applyWhole(CONTEXT_CVV_REGEX)
            } else {
                applyWhole(CONTEXT_NUMERIC_REGEX)
            }
        }

        return RedactionResult(text = current, wasRedacted = redacted)
    }

    /**
     * Linear O(n) / O(1)-stack scanner for flat (`"key":"val"`) and escaped (`\"key\":\"val\"`)
     * JSON secret pairs. Preserves surrounding quotes and inner escape validity.
     */
    private fun redactJsonSecretsLinear(input: String, escaped: Boolean): Pair<String, Boolean> {
        val prefixRegex = if (escaped) ESCAPED_JSON_KEY_PREFIX_REGEX else FLAT_JSON_KEY_PREFIX_REGEX
        val edits = mutableListOf<Triple<Int, Int, String>>()
        var cursor = 0
        val len = input.length

        while (cursor < len) {
            val match = prefixRegex.find(input, cursor) ?: break
            val valueStart = match.range.last + 1
            if (valueStart >= len) break

            if (escaped) {
                if (valueStart + 1 < len && input[valueStart] == '\\' && input[valueStart + 1] == '"') {
                    val contentStart = valueStart + 2
                    val contentEnd = scanEscapedJsonStringEnd(input, contentStart)
                    if (contentEnd > contentStart) {
                        val raw = input.substring(contentStart, contentEnd)
                        if (!isPlaceholder(raw)) {
                            edits += Triple(contentStart, contentEnd, REDACTED_PLACEHOLDER)
                        }
                        cursor = (contentEnd + 2).coerceAtMost(len)
                        continue
                    }
                } else {
                    val numEnd = scanDigitRunEnd(input, valueStart)
                    if (numEnd > valueStart && isJsonValueBoundary(input, numEnd)) {
                        edits += Triple(valueStart, numEnd, """\"$REDACTED_PLACEHOLDER\"""")
                        cursor = numEnd
                        continue
                    }
                }
            } else {
                if (input[valueStart] == '"') {
                    val contentStart = valueStart + 1
                    val contentEnd = scanFlatJsonStringEnd(input, contentStart)
                    if (contentEnd > contentStart) {
                        val raw = input.substring(contentStart, contentEnd)
                        if (!isPlaceholder(raw)) {
                            edits += Triple(contentStart, contentEnd, REDACTED_PLACEHOLDER)
                        }
                        cursor = (contentEnd + 1).coerceAtMost(len)
                        continue
                    }
                } else {
                    val numEnd = scanDigitRunEnd(input, valueStart)
                    if (numEnd > valueStart && isJsonValueBoundary(input, numEnd)) {
                        edits += Triple(valueStart, numEnd, "\"$REDACTED_PLACEHOLDER\"")
                        cursor = numEnd
                        continue
                    }
                }
            }
            cursor = valueStart.coerceAtLeast(match.range.first + 1)
        }

        if (edits.isEmpty()) return input to false
        return applyEdits(input, edits) to true
    }

    private fun scanFlatJsonStringEnd(input: String, start: Int): Int {
        var i = start
        val len = input.length
        while (i < len) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < len) {
                i += 2
            } else if (ch == '"') {
                return i
            } else {
                i++
            }
        }
        return -1
    }

    private fun scanEscapedJsonStringEnd(input: String, start: Int): Int {
        var i = start
        val len = input.length
        while (i < len) {
            if (input[i] == '\\') {
                // In escaped JSON inside a JSON string:
                // - \" closes the inner string
                // - \\\" is an escaped quote inside the inner string
                // - \\\\ is a literal backslash
                var bsCount = 0
                while (i + bsCount < len && input[i + bsCount] == '\\') bsCount++
                val after = i + bsCount
                if (after < len && input[after] == '"') {
                    if (bsCount % 2 == 1 && bsCount == 1) {
                        return i
                    }
                    i = after + 1
                    continue
                }
                i = after
            } else {
                i++
            }
        }
        return -1
    }

    private fun scanDigitRunEnd(input: String, start: Int): Int {
        var i = start
        while (i < input.length && isUnicodeDigit(input[i])) i++
        return i
    }

    private fun isJsonValueBoundary(input: String, index: Int): Boolean {
        var i = index
        while (i < input.length && (input[i].isWhitespace() || input[i] == '\u00A0')) i++
        return i < input.length && (input[i] == ',' || input[i] == '}' || input[i] == ']')
    }

    /**
     * Linear O(n) / O(1)-stack scanner for explicit secret assignments (`password: ...`,
     * `api_key=...`, `token: '...'`, `password is ...`). Never consumes JSON escape backslashes
     * and supports arbitrarily long passphrases/tokens without overflowing the stack.
     */
    private fun redactSecretAssignmentsLinear(input: String): Pair<String, Boolean> {
        val (normalized, map) = if (ZERO_WIDTH_REGEX.containsMatchIn(input)) {
            stripZeroWidthWithMap(input, zwspAsSpace = false)
        } else {
            input to IntArray(0)
        }
        val hasMap = map.isNotEmpty()
        val edits = mutableListOf<Triple<Int, Int, String>>()
        for (regex in listOf(SECRET_ASSIGN_PREFIX_REGEX, SECRET_ASSIGN_PROSE_PREFIX_REGEX)) {
            val isProse = regex === SECRET_ASSIGN_PROSE_PREFIX_REGEX
            var cursor = 0
            while (cursor < normalized.length) {
                val match = regex.find(normalized, cursor) ?: break
                val valStart = match.range.last + 1
                if (valStart >= normalized.length) break
                // Avoid double-editing a region already queued.
                if (edits.any { valStart >= it.first && valStart < it.second }) {
                    cursor = valStart
                    continue
                }

                // 1. Escaped double-quoted value inside JSON string: password: \"...\"
                if (valStart + 1 < normalized.length && normalized[valStart] == '\\' && normalized[valStart + 1] == '"') {
                    val contentStart = valStart + 2
                    val contentEnd = scanEscapedJsonStringEnd(normalized, contentStart)
                    if (contentEnd > contentStart) {
                        if (!isPlaceholder(normalized.substring(contentStart, contentEnd))) {
                            edits += Triple(contentStart, contentEnd, REDACTED_PLACEHOLDER)
                        }
                        cursor = (contentEnd + 2).coerceAtMost(normalized.length)
                        continue
                    }
                }

                // 2. Double-quoted value: password: "..."
                if (normalized[valStart] == '"') {
                    val contentStart = valStart + 1
                    val contentEnd = scanFlatJsonStringEnd(normalized, contentStart)
                    if (contentEnd > contentStart) {
                        if (!isPlaceholder(normalized.substring(contentStart, contentEnd))) {
                            edits += Triple(contentStart, contentEnd, REDACTED_PLACEHOLDER)
                        }
                        cursor = (contentEnd + 1).coerceAtMost(normalized.length)
                        continue
                    }
                }

                // 3. Single-quoted value: password: '...'
                if (normalized[valStart] == '\'') {
                    val contentStart = valStart + 1
                    var i = contentStart
                    var contentEnd = -1
                    while (i < normalized.length) {
                        if (normalized[i] == '\\' && i + 1 < normalized.length) {
                            i += 2
                        } else if (normalized[i] == '\'') {
                            contentEnd = i
                            break
                        } else {
                            i++
                        }
                    }
                    if (contentEnd > contentStart) {
                        if (!isPlaceholder(normalized.substring(contentStart, contentEnd))) {
                            edits += Triple(contentStart, contentEnd, REDACTED_PLACEHOLDER)
                        }
                        cursor = (contentEnd + 1).coerceAtMost(normalized.length)
                        continue
                    }
                }

                // 4. Unquoted value: stop at newline, quote, JSON closer, escaped quote (\"),
                //    or sentence delimiter followed by whitespace/end.
                val end = scanUnquotedSecretEnd(normalized, valStart, allowSpaces = !isProse)
                if (end > valStart) {
                    val raw = normalized.substring(valStart, end)
                    if (!isPlaceholder(raw)) {
                        edits += Triple(valStart, end, REDACTED_PLACEHOLDER)
                    }
                    cursor = end
                    continue
                }
                cursor = valStart
            }
        }
        if (edits.isEmpty()) return input to false
        // Merge/sort ascending, drop overlaps, and map back to original indices.
        val sorted = edits.sortedBy { it.first }
        val nonOverlapping = mutableListOf<Triple<Int, Int, String>>()
        for (edit in sorted) {
            val prev = nonOverlapping.lastOrNull()
            if (prev == null || edit.first >= prev.second) {
                val origStart = if (hasMap) map[edit.first] else edit.first
                val origEnd = (if (hasMap) map[edit.second - 1] else edit.second - 1) + 1
                nonOverlapping += Triple(origStart, origEnd, edit.third)
            }
        }
        return applyEdits(input, nonOverlapping) to true
    }

    private fun scanUnquotedSecretEnd(input: String, start: Int, allowSpaces: Boolean): Int {
        var i = start
        val len = input.length
        var lastNonTrailingPunct = start
        while (i < len) {
            val ch = input[i]
            // Never eat escaped quote \" or escaped backslash \\ in JSON strings!
            if (ch == '\\' && i + 1 < len && (input[i + 1] == '"' || input[i + 1] == '\\' || input[i + 1] == 'n' || input[i + 1] == 'r')) {
                break
            }
            if (ch == '\n' || ch == '\r' || ch == '\t' || ch == '"' || ch == '\'' || ch == '}' || ch == ']' || ch == '।') {
                break
            }
            if (!allowSpaces && (ch == ' ' || ch == '\u00A0')) {
                break
            }
            if ((ch == ',' || ch == ';') && (i + 1 >= len || input[i + 1].isWhitespace() || input[i + 1] == '\u00A0')) {
                break
            }
            if (ch == '.' && (i + 1 >= len || input[i + 1].isWhitespace() || input[i + 1] == '\u00A0' || input[i + 1] == '"' || input[i + 1] == '}' || input[i + 1] == ']')) {
                break
            }
            i++
            if (ch != ' ' && ch != '\u00A0' && ch != '.' && ch != ',' && ch != ';') {
                lastNonTrailingPunct = i
            }
        }
        return lastNonTrailingPunct
    }

    /**
     * Linear O(n) / O(1)-stack card scanner that normalizes zero-width characters
     * with index mapping and handles single cards, multi-card strings, and
     * OTP-adjacent contiguous cards without partially redacting 20+ digit IDs.
     */
    private fun replaceCardsLinear(input: String): Pair<String, Boolean> {
        val (normalized, map) = if (ZERO_WIDTH_REGEX.containsMatchIn(input)) {
            stripZeroWidthWithMap(input, zwspAsSpace = false)
        } else {
            input to IntArray(0)
        }
        val hasMap = map.isNotEmpty()
        val edits = mutableListOf<Triple<Int, Int, String>>()

        var i = 0
        val len = normalized.length
        while (i < len) {
            if (!isUnicodeDigit(normalized[i])) {
                i++
                continue
            }
            // Enforce left boundary (not preceded by letter/digit).
            if (i > 0 && (normalized[i - 1].isLetterOrDigit())) {
                while (i < len && normalized[i].isLetterOrDigit()) i++
                continue
            }

            // Scan maximal sequence of digits separated by 1..2 spaces or single dash/dot.
            val runStart = i
            var runEnd = i
            var totalDigits = 0
            val chunks = mutableListOf<Triple<Int, Int, String>>() // start, end, normalizedDigits
            val curDigits = StringBuilder()
            var chunkStart = i

            while (i < len) {
                if (isUnicodeDigit(normalized[i])) {
                    val ascii = toAsciiDigit(normalized[i])
                    if (ascii == null) break
                    curDigits.append(ascii)
                    totalDigits++
                    i++
                    runEnd = i
                } else {
                    // Check for separator followed by another digit.
                    val sepEnd = scanCardSepEnd(normalized, i)
                    if (sepEnd > i && sepEnd < len && isUnicodeDigit(normalized[sepEnd])) {
                        if (curDigits.isNotEmpty()) {
                            chunks += Triple(chunkStart, i, curDigits.toString())
                            curDigits.clear()
                        }
                        i = sepEnd
                        chunkStart = i
                    } else {
                        break
                    }
                }
            }
            if (curDigits.isNotEmpty()) {
                chunks += Triple(chunkStart, runEnd, curDigits.toString())
            }

            // Enforce right boundary (not immediately followed by letter/digit).
            if (runEnd < len && normalized[runEnd].isLetterOrDigit()) {
                i = runEnd + 1
                continue
            }

            if (totalDigits in 13..19) {
                val allDigits = chunks.joinToString("") { it.third }
                if (isValidLuhn(allDigits)) {
                    val origStart = if (hasMap) map[runStart] else runStart
                    val origEnd = (if (hasMap) map[runEnd - 1] else runEnd - 1) + 1
                    edits += Triple(origStart, origEnd, REDACTED_CARD)
                }
            } else if (totalDigits > 19) {
                // Check contiguous 13-19 digit chunks (handles "482910 4111111111111111" and
                // "4111111111111111 4111111111111111") and spaced 13-19 digit runs (4+4+4+4)
                // followed by a separate token, without chopping a single 20-digit spaced ID like 4+4+4+4+4.
                var handledContiguous = false
                for ((cStart, cEnd, cDigits) in chunks) {
                    if (cDigits.length in 13..19 && isValidLuhn(cDigits)) {
                        val origStart = if (hasMap) map[cStart] else cStart
                        val origEnd = (if (hasMap) map[cEnd - 1] else cEnd - 1) + 1
                        edits += Triple(origStart, origEnd, REDACTED_CARD)
                        handledContiguous = true
                    }
                }
                if (!handledContiguous && chunks.size >= 5) {
                    // Check if the first 4 chunks form a 16-digit Luhn card and the trailing chunk is >= 5 digits (e.g. OTP 482910).
                    val first4Digits = chunks.take(4).joinToString("") { it.third }
                    val tailDigits = chunks.drop(4).joinToString("") { it.third }
                    if (first4Digits.length in 13..19 && isValidLuhn(first4Digits) && tailDigits.length >= 5) {
                        val s = chunks[0].first
                        val e = chunks[3].second
                        val origStart = if (hasMap) map[s] else s
                        val origEnd = (if (hasMap) map[e - 1] else e - 1) + 1
                        edits += Triple(origStart, origEnd, REDACTED_CARD)
                    }
                }
            }
        }

        if (edits.isEmpty()) return input to false
        return applyEdits(input, edits) to true
    }

    private fun scanCardSepEnd(input: String, index: Int): Int {
        if (index >= input.length) return index
        val ch = input[index]
        return when {
            ch == ' ' || ch == '\u00A0' -> {
                if (index + 1 < input.length && (input[index + 1] == ' ' || input[index + 1] == '\u00A0')) {
                    index + 2
                } else {
                    index + 1
                }
            }
            ch == '.' || ch == '-' || ch == '–' || ch == '—' -> index + 1
            else -> index
        }
    }

    private fun isZeroWidthChar(ch: Char): Boolean =
        ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF'

    private fun isZeroWidthSpaceChar(ch: Char): Boolean =
        ch == '\u200B' || ch == '\uFEFF'

    private fun stripZeroWidth(input: String): String {
        if (!ZERO_WIDTH_REGEX.containsMatchIn(input)) return input
        return ZERO_WIDTH_REGEX.replace(input, "")
    }

    private fun stripZeroWidthWithMap(
        input: String,
        zwspAsSpace: Boolean = false
    ): Pair<String, IntArray> {
        val sb = StringBuilder(input.length)
        val map = IntArray(input.length)
        var outLen = 0
        for (i in input.indices) {
            val ch = input[i]
            when {
                zwspAsSpace && isZeroWidthSpaceChar(ch) -> {
                    sb.append(' ')
                    map[outLen++] = i
                }
                !isZeroWidthChar(ch) -> {
                    sb.append(ch)
                    map[outLen++] = i
                }
            }
        }
        return sb.toString() to map.copyOf(outLen)
    }

    private fun applyEdits(input: String, edits: List<Triple<Int, Int, String>>): String {
        val sb = StringBuilder(input)
        for (i in edits.size - 1 downTo 0) {
            val (start, end, repl) = edits[i]
            sb.replace(start, end, repl)
        }
        return sb.toString()
    }

    private fun replaceWholePreservingZeroWidth(
        input: String,
        regex: Regex,
        replacement: (MatchResult) -> String
    ): Pair<String, Boolean> {
        if (!ZERO_WIDTH_REGEX.containsMatchIn(input)) {
            var changed = false
            val out = regex.replace(input) { match ->
                changed = true
                replacement(match)
            }
            return out to changed
        }
        var current = input
        var changed = false
        for (zwspAsSpace in booleanArrayOf(false, true)) {
            if (zwspAsSpace && current.none(::isZeroWidthSpaceChar)) continue
            val (normalized, map) = stripZeroWidthWithMap(current, zwspAsSpace)
            val edits = mutableListOf<Triple<Int, Int, String>>()
            for (match in regex.findAll(normalized)) {
                if (match.range.isEmpty()) continue
                val origStart = map[match.range.first]
                val origEnd = map[match.range.last] + 1
                edits += Triple(origStart, origEnd, replacement(match))
            }
            if (edits.isNotEmpty()) {
                current = applyEdits(current, edits)
                changed = true
            }
        }
        return current to changed
    }

    private fun replaceGroupPreservingZeroWidth(
        input: String,
        regex: Regex,
        groupIndex: Int,
        replacementText: String,
        skipPlaceholder: Boolean
    ): Pair<String, Boolean> {
        if (!ZERO_WIDTH_REGEX.containsMatchIn(input)) {
            var changed = false
            val out = regex.replace(input) { match ->
                val group = match.groups[groupIndex] ?: return@replace match.value
                val candidate = group.value
                if (skipPlaceholder && isPlaceholder(candidate)) {
                    return@replace match.value
                }
                changed = true
                val relStart = group.range.first - match.range.first
                val relEnd = group.range.last - match.range.first + 1
                match.value.substring(0, relStart) + replacementText + match.value.substring(relEnd)
            }
            return out to changed
        }
        var current = input
        var changed = false
        for (zwspAsSpace in booleanArrayOf(false, true)) {
            if (zwspAsSpace && current.none(::isZeroWidthSpaceChar)) continue
            val (normalized, map) = stripZeroWidthWithMap(current, zwspAsSpace)
            val edits = mutableListOf<Triple<Int, Int, String>>()
            for (match in regex.findAll(normalized)) {
                val group = match.groups[groupIndex] ?: continue
                if (group.range.isEmpty()) continue
                if (skipPlaceholder && isPlaceholder(group.value)) continue
                val origStart = map[group.range.first]
                val origEnd = map[group.range.last] + 1
                edits += Triple(origStart, origEnd, replacementText)
            }
            if (edits.isNotEmpty()) {
                current = applyEdits(current, edits)
                changed = true
            }
        }
        return current to changed
    }

    fun redactNode(node: UiNodeInfo, nearbyContext: String = ""): UiNodeInfo {
        val resourceLower = node.resourceId.lowercase()
        val resourceIsSensitive = SENSITIVE_RESOURCE_ID_HINTS.any { resourceLower.contains(it) }
        val combinedContext = buildString {
            if (nearbyContext.isNotBlank()) append(nearbyContext).append(' ')
            if (resourceIsSensitive) append(node.resourceId.replace('_', ' '))
        }.trim()

        if (node.isPassword) {
            val maskedText = if (node.text.isNotEmpty()) REDACTED_PASSWORD else ""
            val maskedDesc = if (node.contentDescription.isNotEmpty()) REDACTED_PASSWORD else ""
            return node.copy(
                text = maskedText,
                contentDescription = maskedDesc,
                isSensitive = true
            )
        }

        val textResult = redactText(node.text, combinedContext)
        val descResult = redactText(node.contentDescription, combinedContext)
        val shouldFlagSensitive = node.isSensitive ||
            textResult.wasRedacted ||
            descResult.wasRedacted

        return if (shouldFlagSensitive || textResult.text != node.text || descResult.text != node.contentDescription) {
            node.copy(
                text = textResult.text,
                contentDescription = descResult.text,
                isSensitive = shouldFlagSensitive
            )
        } else {
            node
        }
    }

    fun redactSnapshot(snapshot: ScreenSnapshot): ScreenSnapshot {
        val redactedNodes = snapshot.nodes.map { redactNode(it) }
        val summaryResult = redactText(snapshot.summary)
        return snapshot.copy(
            nodes = redactedNodes,
            summary = summaryResult.text
        )
    }
}
