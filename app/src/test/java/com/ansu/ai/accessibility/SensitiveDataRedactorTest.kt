package com.ansu.ai.accessibility

import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.UiNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveDataRedactorTest {

    @Test
    fun `password node masks text and marks sensitive`() {
        val node = UiNodeInfo(
            index = 0,
            text = "SuperSecret!42",
            className = "android.widget.EditText",
            isEditable = true,
            isPassword = true
        )

        val result = SensitiveDataRedactor.redactNode(node)

        assertTrue(result.isSensitive)
        assertEquals(SensitiveDataRedactor.REDACTED_PASSWORD, result.text)
    }

    @Test
    fun `empty password node is still marked sensitive`() {
        val node = UiNodeInfo(index = 1, text = "", isPassword = true)

        val result = SensitiveDataRedactor.redactNode(node)

        assertTrue(result.isSensitive)
        assertEquals("", result.text)
    }

    @Test
    fun `credit card numbers of 13 to 19 digits are redacted`() {
        val samples = listOf(
            "Card 4111 1111 1111 1111",
            "Number: 1234-5678-9012-3456",
            "Amex 378282246310005",
            "13-digit 4111111111111",
            "19-digit 4111 1111 1111 1111 123"
        )

        for (sample in samples) {
            val result = SensitiveDataRedactor.redactText(sample)
            assertTrue("Expected redaction for: $sample", result.wasRedacted)
            assertTrue("Expected placeholder in: ${result.text}", result.text.contains(SensitiveDataRedactor.REDACTED_CARD))
        }
    }

    @Test
    fun `otp verification and upi codes near keywords are redacted`() {
        val samples = listOf(
            "Your OTP is 482910" to "482910",
            "OTP: 1234" to "1234",
            "482910 is your verification code" to "482910",
            "Use code 918273 to sign in" to "918273",
            "UPI PIN 4567" to "4567",
            "upi 884422" to "884422",
            "Enter passcode: 2580" to "2580",
            "CVV: 842" to "842",
            "password: MySecret!9" to "MySecret!9",
            "secret=778899" to "778899"
        )

        for ((input, leakedValue) in samples) {
            val result = SensitiveDataRedactor.redactText(input)
            assertTrue("Expected redaction for: $input", result.wasRedacted)
            assertFalse("Secret '$leakedValue' leaked in: ${result.text}", result.text.contains(leakedValue))
            assertTrue("Expected redacted placeholder in: ${result.text}", result.text.contains(SensitiveDataRedactor.REDACTED_PLACEHOLDER))
        }
    }

    @Test
    fun `nearby context label triggers redaction of numeric node`() {
        val node = UiNodeInfo(
            index = 3,
            text = "482910",
            className = "android.widget.EditText",
            isEditable = true
        )

        val result = SensitiveDataRedactor.redactNode(node, nearbyContext = "Enter OTP")

        assertTrue(result.isSensitive)
        assertEquals(SensitiveDataRedactor.REDACTED_PLACEHOLDER, result.text)
    }

    @Test
    fun `ordinary ui labels pass through untouched`() {
        val safeLabels = listOf(
            "Settings",
            "Search",
            "Send",
            "Wi-Fi",
            "Battery 85%",
            "Today at 10:30 AM",
            "Order #4521",
            "Enter 6-digit OTP code",
            "PIN Code",
            "Total: $129.99",
            "Version 2.4.12",
            "Call +91 98765 43210"
        )

        for (label in safeLabels) {
            val node = UiNodeInfo(index = 0, text = label)
            val result = SensitiveDataRedactor.redactNode(node)
            assertFalse("Unexpectedly redacted: $label -> ${result.text}", result.isSensitive)
            assertEquals(label, result.text)
        }
    }

    @Test
    fun `redactSnapshot redacts sensitive nodes and summary while preserving safe nodes`() {
        val snapshot = ScreenSnapshot(
            packageName = "com.example.bank",
            nodes = listOf(
                UiNodeInfo(index = 0, text = "Confirm Transfer", isClickable = true),
                UiNodeInfo(index = 1, text = "Your OTP is 739104"),
                UiNodeInfo(index = 2, text = "hunter2", isPassword = true)
            ),
            summary = "OTP: 739104"
        )

        val redacted = SensitiveDataRedactor.redactSnapshot(snapshot)

        assertEquals("Confirm Transfer", redacted.nodes[0].text)
        assertFalse(redacted.nodes[0].isSensitive)

        assertTrue(redacted.nodes[1].isSensitive)
        assertFalse(redacted.nodes[1].text.contains("739104"))

        assertTrue(redacted.nodes[2].isSensitive)
        assertEquals(SensitiveDataRedactor.REDACTED_PASSWORD, redacted.nodes[2].text)

        assertFalse(redacted.summary.contains("739104"))
    }
}
