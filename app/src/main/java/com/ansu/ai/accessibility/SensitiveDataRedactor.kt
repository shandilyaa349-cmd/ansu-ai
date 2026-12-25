package com.ansu.ai.accessibility

import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.UiNodeInfo

/**
 * Pure Kotlin sanitizer that masks passwords, payment card numbers, OTPs, PINs,
 * CVVs, and other secret values before screen trees are sent to an LLM.
 */
object SensitiveDataRedactor {

    const val REDACTED_PLACEHOLDER = "[REDACTED]"
    const val REDACTED_PASSWORD = "[REDACTED_PASSWORD]"
    const val REDACTED_CARD = "[REDACTED_CARD]"

    data class RedactionResult(
        val text: String,
        val wasRedacted: Boolean
    )

    private val SENSITIVE_KEYWORDS = listOf(
        "otp",
        "one-time password",
        "one time password",
        "verification code",
        "security code",
        "auth code",
        "passcode",
        "password",
        "mpin",
        "tpin",
        "pin",
        "cvv",
        "cvc",
        "secret",
        "upi",
        "2fa",
        "code"
    )

    private val SENSITIVE_KEYWORD_REGEX = Regex(
        pattern = """\b(?:one[- ]time\s+password|verification\s+code|security\s+code|auth\s+code|passcode|password|mpin|tpin|otp|pin|cvv|cvc|secret|upi|2fa|code)\b""",
        option = RegexOption.IGNORE_CASE
    )

    private val CVV_KEYWORD_REGEX = Regex(
        pattern = """\b(?:cvv|cvc|security\s+code)\b""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches 13-19 digits optionally separated by single spaces or hyphens.
    private val CARD_CANDIDATE_REGEX = Regex(
        pattern = """(?<![A-Za-z0-9])(?:\d[ -]?){12,18}\d(?![A-Za-z0-9])"""
    )

    // Matches keyword followed closely by a 4-8 digit numeric code (optionally grouped like "123 456").
    private val KEYWORD_THEN_DIGITS_REGEX = Regex(
        pattern = """(\b(?:one[- ]time\s+password|verification\s+code|security\s+code|auth\s+code|passcode|password|mpin|tpin|otp|pin|secret|upi|2fa|code)\b(?:\s+(?:is|was|for\s+\w+\s+is|number\s+is))?[\s:=\-]{0,20})((?:\d{4,8}|\d{3}[ -]\d{3}|\d{4}[ -]\d{4}))(?![\dA-Za-z])""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches a 4-8 digit code appearing just before a sensitive keyword (e.g. "482910 is your OTP").
    private val DIGITS_THEN_KEYWORD_REGEX = Regex(
        pattern = """(?<![\dA-Za-z])((?:\d{4,8}|\d{3}[ -]\d{3}|\d{4}[ -]\d{4}))([\s:=\-]{1,6}(?:is\s+(?:your|the)\s+(?:[a-z0-9-]+\s+){0,2})?\b(?:one[- ]time\s+password|verification\s+code|security\s+code|auth\s+code|passcode|password|mpin|tpin|otp|pin|secret|upi|2fa|code)\b)""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches CVV/CVC followed by 3-4 digits (e.g. "CVV: 842").
    private val CVV_THEN_DIGITS_REGEX = Regex(
        pattern = """(\b(?:cvv|cvc|security\s+code)\b(?:\s+is)?[\s:=\-]{0,8})(\d{3,4})(?!\d)""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches 3-4 digits right before CVV/CVC (e.g. "842 is your CVV").
    private val DIGITS_THEN_CVV_REGEX = Regex(
        pattern = """(?<![\dA-Za-z])(\d{3,4})([\s:=\-]{1,6}(?:is\s+(?:your|the)\s+)?\b(?:cvv|cvc)\b)""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches explicit assignment of non-numeric secret after password/passcode/secret.
    private val SECRET_ASSIGNMENT_REGEX = Regex(
        pattern = """(\b(?:password|passcode|secret)\b(?:\s*[:=]\s*|\s+is\s+))([^\s,;.]+)""",
        option = RegexOption.IGNORE_CASE
    )

    // Used when nearby label/sibling context indicates the node itself holds an OTP/PIN/CVV/password value.
    private val CONTEXT_NUMERIC_REGEX = Regex(
        pattern = """(?<![\dA-Za-z])(?:\d{4,8}|\d{3}[ -]\d{3}|\d{4}[ -]\d{4})(?![\dA-Za-z])"""
    )

    private val CONTEXT_CVV_REGEX = Regex(
        pattern = """(?<![\dA-Za-z])\d{3,4}(?![\dA-Za-z])"""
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
        "cc_number"
    )

    fun containsSensitiveKeyword(text: String): Boolean {
        if (text.isBlank()) return false
        return SENSITIVE_KEYWORD_REGEX.containsMatchIn(text) ||
            SENSITIVE_KEYWORDS.any { text.contains(it, ignoreCase = true) }
    }

    fun redactText(text: String, nearbyContext: String = ""): RedactionResult {
        if (text.isEmpty()) return RedactionResult(text = text, wasRedacted = false)

        var current = text
        var redacted = false

        // 1. Mask credit-card-like digit sequences (13-19 digits).
        val afterCards = CARD_CANDIDATE_REGEX.replace(current) { match ->
            val digitCount = match.value.count { it.isDigit() }
            if (digitCount in 13..19) {
                redacted = true
                REDACTED_CARD
            } else {
                match.value
            }
        }
        current = afterCards

        // 2. Mask CVV / CVC 3-4 digit values.
        val afterCvvForward = CVV_THEN_DIGITS_REGEX.replace(current) { match ->
            redacted = true
            "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
        }
        current = afterCvvForward

        val afterCvvBackward = DIGITS_THEN_CVV_REGEX.replace(current) { match ->
            redacted = true
            "$REDACTED_PLACEHOLDER${match.groupValues[2]}"
        }
        current = afterCvvBackward

        // 3. Mask OTP/PIN/code/UPI 4-8 digit values near sensitive keywords.
        val afterKwForward = KEYWORD_THEN_DIGITS_REGEX.replace(current) { match ->
            redacted = true
            "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
        }
        current = afterKwForward

        val afterKwBackward = DIGITS_THEN_KEYWORD_REGEX.replace(current) { match ->
            redacted = true
            "$REDACTED_PLACEHOLDER${match.groupValues[2]}"
        }
        current = afterKwBackward

        // 4. Mask explicit secret assignments like "password: MySecret!123".
        val afterSecretAssign = SECRET_ASSIGNMENT_REGEX.replace(current) { match ->
            val candidate = match.groupValues[2]
            if (candidate == REDACTED_PLACEHOLDER || candidate == REDACTED_CARD || candidate == REDACTED_PASSWORD) {
                match.value
            } else {
                redacted = true
                "${match.groupValues[1]}$REDACTED_PLACEHOLDER"
            }
        }
        current = afterSecretAssign

        // 5. If nearby context (e.g., sibling label or resourceId) signals a secret input, mask standalone numeric values.
        if (!redacted && nearbyContext.isNotBlank() && containsSensitiveKeyword(nearbyContext)) {
            val isCvvContext = CVV_KEYWORD_REGEX.containsMatchIn(nearbyContext)
            if (isCvvContext) {
                val replaced = CONTEXT_CVV_REGEX.replace(current) {
                    redacted = true
                    REDACTED_PLACEHOLDER
                }
                current = replaced
            } else {
                val replaced = CONTEXT_NUMERIC_REGEX.replace(current) {
                    redacted = true
                    REDACTED_PLACEHOLDER
                }
                current = replaced
            }
        }

        return RedactionResult(text = current, wasRedacted = redacted)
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
            val maskedDesc = if (node.contentDescription.isNotEmpty()) {
                val descRes = redactText(node.contentDescription, combinedContext)
                if (descRes.wasRedacted) descRes.text else node.contentDescription
            } else {
                ""
            }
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
