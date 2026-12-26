package com.ansu.ai.accessibility

import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.UiNodeInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    fun `luhn valid credit card numbers of 13 to 19 digits are redacted`() {
        val samples = listOf(
            "Card 4111 1111 1111 1111",
            "Number: 5500-0000-0000-0004",
            "Amex 378282246310005",
            "13-digit 4222222222222",
            "19-digit 4000 0000 0000 0000 006"
        )

        for (sample in samples) {
            val result = SensitiveDataRedactor.redactText(sample)
            assertTrue("Expected redaction for: $sample", result.wasRedacted)
            assertTrue("Expected placeholder in: ${result.text}", result.text.contains(SensitiveDataRedactor.REDACTED_CARD))
        }
    }

    @Test
    fun `luhn invalid tracking and order numbers are not flagged as cards`() {
        val nonCards = listOf(
            "Tracking #1234-5678-9012-3456",
            "Order ID 4111111111111112",
            "AWB 9000000000000002",
            "Parcel 0000 0000 0000 0000",
            "Ref 4111111111111"
        )

        for (sample in nonCards) {
            val result = SensitiveDataRedactor.redactText(sample)
            assertFalse("Unexpectedly redacted non-Luhn number: $sample -> ${result.text}", result.wasRedacted)
            assertEquals(sample, result.text)
        }
    }

    @Test
    fun `isValidLuhn checks checksum strictly`() {
        assertTrue(SensitiveDataRedactor.isValidLuhn("4111111111111111"))
        assertTrue(SensitiveDataRedactor.isValidLuhn("378282246310005"))
        assertTrue(SensitiveDataRedactor.isValidLuhn("4222222222222"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("1234567890123456"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("4111111111111112"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("0000000000000000"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("123456789012")) // too short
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
    fun `devanagari hindi secrets are redacted`() {
        val samples = listOf(
            "ओटीपी: 482910" to "482910",
            "आपका ओटीपी 654321 है" to "654321",
            "482910 आपका ओटीपी है" to "482910",
            "यूपीआई पिन 7890" to "7890",
            "पिन: 2580" to "2580",
            "सीवीवी: 842" to "842",
            "पासवर्ड: मेरागुप्त123" to "मेरागुप्त123",
            "खाता संख्या 123456789012" to "123456789012",
            "कार्ड नंबर 445566778899" to "445566778899"
        )

        for ((input, leakedValue) in samples) {
            val result = SensitiveDataRedactor.redactText(input)
            assertTrue("Expected Devanagari redaction for: $input", result.wasRedacted)
            assertFalse("Secret '$leakedValue' leaked in: ${result.text}", result.text.contains(leakedValue))
            assertTrue("Expected redacted placeholder in: ${result.text}", result.text.contains(SensitiveDataRedactor.REDACTED_PLACEHOLDER))
        }

        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("कृपया ओटीपी दर्ज करें"))
        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("पासवर्ड बदलें"))
        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("खाता विवरण"))
        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("कार्ड विवरण"))
        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("यूपीआई पिन"))
        assertTrue(SensitiveDataRedactor.containsSensitiveKeyword("सीवीवी"))
    }

    @Test
    fun `redactForLog strips secrets from tool audit argument strings`() {
        val rawArgs = """{"text":"password: MySecret!9","note":"OTP: 739104","card":"4111 1111 1111 1111"}"""
        val sanitized = SensitiveDataRedactor.redactForLog(rawArgs)

        assertFalse(sanitized.contains("MySecret!9"))
        assertFalse(sanitized.contains("739104"))
        assertFalse(sanitized.contains("4111 1111 1111 1111"))
        assertTrue(sanitized.contains(SensitiveDataRedactor.REDACTED_PLACEHOLDER))
        assertTrue(sanitized.contains(SensitiveDataRedactor.REDACTED_CARD))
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
    fun `devanagari nearby context triggers redaction of numeric node`() {
        val node = UiNodeInfo(index = 4, text = "901234", isEditable = true)
        val result = SensitiveDataRedactor.redactNode(node, nearbyContext = "ओटीपी दर्ज करें")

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

    @Test
    fun `flat and nested json secrets are redacted while keeping valid json`() {
        val flatCases = listOf(
            """{"password":"MySecret!9"}""" to "MySecret!9",
            """{"otp":"482910"}""" to "482910",
            """{"otp":482910}""" to "482910",
            """{"pin": "1234"}""" to "1234",
            """{"pin": 1234}""" to "1234",
            """{"cvv":"842"}""" to "842",
            """{"secret":"SuperTopSecret"}""" to "SuperTopSecret",
            """{"api_key":"customKeyValue1234"}""" to "customKeyValue1234",
            """{"apiKey":"customApiKey5678"}""" to "customApiKey5678",
            """{"access_token":"tok_secret_value"}""" to "tok_secret_value",
            """{"पासवर्ड":"मेरागुप्त123"}""" to "मेरागुप्त123",
            """{"ओटीपी":"482910"}""" to "482910"
        )
        for ((raw, secret) in flatCases) {
            val out = SensitiveDataRedactor.redactForLog(raw)
            assertFalse("Secret '$secret' leaked in: $out", out.contains(secret))
            val parsed = Json.parseToJsonElement(out).jsonObject
            assertTrue("Expected valid redacted JSON for $raw -> $out", parsed.values.any { it.jsonPrimitive.content == SensitiveDataRedactor.REDACTED_PLACEHOLDER })
        }

        val nestedCases = listOf(
            """{"text":"{\"password\":\"NestedSecret!\"}"}""" to "NestedSecret!",
            """{"args":"{\"otp\":\"998877\"}"}""" to "998877"
        )
        for ((raw, secret) in nestedCases) {
            val out = SensitiveDataRedactor.redactForLog(raw)
            assertFalse("Nested secret '$secret' leaked in: $out", out.contains(secret))
            val outer = Json.parseToJsonElement(out).jsonObject
            val innerText = outer.values.first().jsonPrimitive.content
            val inner = Json.parseToJsonElement(innerText).jsonObject
            assertEquals(SensitiveDataRedactor.REDACTED_PLACEHOLDER, inner.values.first().jsonPrimitive.content)
        }

        val jsonEmbeddedPlain = listOf(
            """{"text":"password: MySecret!9"}""" to "MySecret!9",
            """{"text":"password: MySecret!9","note":"OTP: 739104","card":"4111 1111 1111 1111"}""" to "MySecret!9",
            """{"text":"password: \"EscapedPass\""}""" to "EscapedPass",
            """{"text":"password: \"correct horse battery\""}""" to "correct horse battery"
        )
        for ((raw, secret) in jsonEmbeddedPlain) {
            val out = SensitiveDataRedactor.redactForLog(raw)
            assertFalse("Embedded secret '$secret' leaked in: $out", out.contains(secret))
            // Must remain syntactically valid JSON.
            Json.parseToJsonElement(out).jsonObject
        }
    }

    @Test
    fun `unquoted secret assignments redact full values without eating delimiters`() {
        val cases = listOf(
            "password=abc.def" to "abc.def",
            "पासवर्ड: गुप्त.123" to "गुप्त.123",
            "password: my.secret.pass" to "my.secret.pass",
            "password: pass,word123" to "pass,word123",
            "password: abcd;efgh" to "abcd;efgh",
            "password: my secret phrase" to "my secret phrase",
            "password: MySecret!9" to "MySecret!9"
        )
        for ((raw, secret) in cases) {
            val res = SensitiveDataRedactor.redactText(raw)
            assertTrue("Expected redaction for: $raw", res.wasRedacted)
            assertFalse("Partial leak of '$secret' in: ${res.text}", res.text.contains(secret))
            assertFalse("Suffix leak in: ${res.text}", res.text.contains(".def") || res.text.contains(".123") || res.text.contains(".pass") || res.text.contains("phrase"))
        }

        // Comma followed by space separates prose and must be preserved.
        val prose = SensitiveDataRedactor.redactForLog("पासवर्ड: गुप्त123, आगे")
        assertEquals("पासवर्ड: [REDACTED], आगे", prose)
    }

    @Test
    fun `api keys bearer tokens and jwts are redacted`() {
        val secrets = listOf(
            "AIza" + "SyD1234567890abcdefghijklmnopqrstuvw",
            "gsk_" + "1234567890abcdefghijklmnopqrstuvwxyz123456",
            "sk-" + "or-v1-" + "1234567890abcdef".repeat(4),
            "sk-" + "proj-" + "1234567890abcdefghijklmnopqrstuvwxyz",
            "ghp_" + "1234567890abcdefghijklmnopqrstuvwxyz",
            "eyJhbGciOiJIUzI1NiJ9" + "." + "eyJzdWIiOiIxMjM0NTY3ODkwIn0" + "." + "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        )
        for (secret in secrets) {
            val out = SensitiveDataRedactor.redactForLog("Authorization: Bearer $secret")
            assertFalse("Credential leaked: $out", out.contains(secret))
            assertTrue("Expected placeholder: $out", out.contains(SensitiveDataRedactor.REDACTED_PLACEHOLDER))
        }
        val jsonKey = SensitiveDataRedactor.redactForLog("""{"apiKey":"AIzaSyD1234567890abcdefghijklmnopqrstuvw"}""")
        assertEquals("""{"apiKey":"[REDACTED]"}""", jsonKey)
        Json.parseToJsonElement(jsonKey).jsonObject
    }

    @Test
    fun `isValidLuhn normalizes unicode digits and rejects zeros and invalid checksums`() {
        assertFalse(SensitiveDataRedactor.isValidLuhn("००००००००००००००००"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("१२३४५६७८९०१२३४५६"))
        assertFalse(SensitiveDataRedactor.isValidLuhn("0000000000000000"))
        assertTrue(SensitiveDataRedactor.isValidLuhn("४१११११११११११११११"))
        assertTrue(SensitiveDataRedactor.isValidLuhn("٤١١١١١١١١١١١١١١١"))
        assertTrue(SensitiveDataRedactor.isValidLuhn("36000000000008"))
    }

    @Test
    fun `card regex rejects 20-digit spaced sequences and accepts varied separators`() {
        val twentyDigit = listOf(
            "4111 1111 1111 1111 0001",
            "4000 0000 0000 0000 006 1",
            "41111111111111110001"
        )
        for (sample in twentyDigit) {
            val res = SensitiveDataRedactor.redactText(sample)
            assertFalse("20-digit ID must not be partially redacted: $sample -> ${res.text}", res.wasRedacted)
            assertEquals(sample, res.text)
        }

        val validCards = listOf(
            "4111\u00A01111\u00A01111\u00A01111",
            "4111.1111.1111.1111",
            "4111  1111  1111  1111",
            "4111–1111—1111-1111",
            "४१११ ११११ ११११ ११११"
        )
        for (card in validCards) {
            val res = SensitiveDataRedactor.redactText(card)
            assertTrue("Expected card redaction for: $card", res.wasRedacted)
            assertEquals(SensitiveDataRedactor.REDACTED_CARD, res.text)
        }
    }

    @Test
    fun `devanagari zero-width hinglish and spaced numeric secrets are redacted`() {
        val cases = listOf(
            "OTP for your login is 482910" to "482910",
            "mera otp hai 482910" to "482910",
            "482910 is my OTP" to "482910",
            "482910 aapka OTP hai" to "482910",
            "aapka ओटीपी hai 654321" to "654321",
            "bhai mera cvv hai 842" to "842",
            "UPI PIN hai 7890" to "7890",
            "ओटीपी: ४८२९१०" to "४८२९१०",
            "खाता संख्या 1234 5678 9012" to "5678 9012",
            "खाता संख्या: 1234-5678-9012" to "5678-9012",
            "खाते का नंबर 987654321012" to "987654321012",
            "कार्ड नंबर 1234 5678 9012 3456" to "5678 9012 3456",
            "khata number 123456789012" to "123456789012",
            "OTP: 48 29 10" to "48 29 10",
            "यूपीआई पिन: 12 34" to "12 34",
            "पिन—2580" to "2580",
            "पिन–2580" to "2580",
            "पास\u200Dवर्ड: Secret123" to "Secret123",
            "ओ\u200Cटीपी: 482910" to "482910",
            "ओटीपी\u200D: 482910" to "482910",
            "ओटीपी\u200B482910" to "482910",
            "ओटीपी:\u00A0482910" to "482910"
        )
        for ((input, secret) in cases) {
            val res = SensitiveDataRedactor.redactText(input)
            assertTrue("Expected redaction for: $input", res.wasRedacted)
            assertFalse("Secret '$secret' leaked in: ${res.text}", res.text.contains(secret))
        }
    }

    @Test
    fun `context redaction runs even after card match and password description is masked`() {
        val mixed = SensitiveDataRedactor.redactNode(
            UiNodeInfo(index = 0, text = "4111111111111111 482910"),
            nearbyContext = "Card and OTP"
        )
        assertTrue(mixed.isSensitive)
        assertFalse("OTP leaked after card redaction: ${mixed.text}", mixed.text.contains("482910"))
        assertTrue(mixed.text.contains(SensitiveDataRedactor.REDACTED_CARD))
        assertTrue(mixed.text.contains(SensitiveDataRedactor.REDACTED_PLACEHOLDER))

        val pwNode = SensitiveDataRedactor.redactNode(
            UiNodeInfo(index = 1, text = "hunter2", contentDescription = "Entered hunter2", isPassword = true)
        )
        assertTrue(pwNode.isSensitive)
        assertEquals(SensitiveDataRedactor.REDACTED_PASSWORD, pwNode.text)
        assertEquals(SensitiveDataRedactor.REDACTED_PASSWORD, pwNode.contentDescription)
    }

    @Test
    fun `word boundaries prevent false positives on devanagari matras and english substrings`() {
        val falseKeywords = listOf("पिनो", "पासवर्ड्", "पिनों", "खातेदार", "Shopping Cart", "Barcode", "Jupiter", "opinion", "decode", "secretary")
        for (word in falseKeywords) {
            assertFalse("False positive keyword match for: $word", SensitiveDataRedactor.containsSensitiveKeyword(word))
        }
        val safeNode = SensitiveDataRedactor.redactNode(UiNodeInfo(index = 0, text = "2026"), nearbyContext = "Share your opinion")
        assertFalse(safeNode.isSensitive)
        assertEquals("2026", safeNode.text)

        val barcodeNode = SensitiveDataRedactor.redactNode(UiNodeInfo(index = 1, text = "987654"), nearbyContext = "Barcode scanner")
        assertFalse(barcodeNode.isSensitive)
        assertEquals("987654", barcodeNode.text)
    }

    @Test
    fun `large inputs never throw StackOverflowError`() {
        val longJson = """{"password":"${"a".repeat(25000)}"}"""
        val outJson = SensitiveDataRedactor.redactForLog(longJson)
        assertEquals("""{"password":"[REDACTED]"}""", outJson)

        val longAssign = """password="${"b".repeat(25000)}""""
        val outAssign = SensitiveDataRedactor.redactForLog(longAssign)
        assertEquals("""password="[REDACTED]"""", outAssign)

        val longSpacedDigits = "1 ".repeat(5000)
        val outDigits = SensitiveDataRedactor.redactForLog(longSpacedDigits)
        assertEquals(longSpacedDigits, outDigits)

        val longDotted = "password: " + "a.b.".repeat(15000)
        val outDotted = SensitiveDataRedactor.redactForLog(longDotted)
        assertTrue(outDotted.startsWith("password: [REDACTED]"))
    }

    @Test
    fun `escaped nested json and unquoted secret assignments preserve valid json and redact bypasses`() {
        val nested = """{"text":"{\"note\":\"password: Secret123\"}"}"""
        val outNested = SensitiveDataRedactor.redactForLog(nested)
        assertFalse("Secret leaked: $outNested", outNested.contains("Secret123"))
        Json.parseToJsonElement(outNested).jsonObject

        val embeddedQuote = """{"text":"password: foo\"bar"}"""
        val outEmbedded = SensitiveDataRedactor.redactForLog(embeddedQuote)
        assertFalse("Secret leaked: $outEmbedded", outEmbedded.contains("foo"))
        Json.parseToJsonElement(outEmbedded).jsonObject

        val extraAssignments = listOf(
            "api_key=myCustomSecretKey123" to "myCustomSecretKey123",
            "apiKey: myCustomSecretKey456" to "myCustomSecretKey456",
            "token=mySecretToken789" to "mySecretToken789",
            "access_token=tok_live_secret123" to "tok_live_secret123",
            "auth_token=abc123def456" to "abc123def456",
            "password: 'SingleQuotedPass123'" to "SingleQuotedPass123"
        )
        for ((raw, secret) in extraAssignments) {
            val out = SensitiveDataRedactor.redactForLog(raw)
            assertFalse("Secret '$secret' leaked in: $out", out.contains(secret))
        }

        // Zero-width card and CVV context bypasses.
        assertEquals(
            SensitiveDataRedactor.REDACTED_CARD,
            SensitiveDataRedactor.redactForLog("4111\u200B1111\u200B1111\u200B1111")
        )
        val cvvZw = SensitiveDataRedactor.redactNode(
            UiNodeInfo(index = 0, text = "842"),
            nearbyContext = "सी\u200Dवीवी दर्ज करें"
        )
        assertTrue(cvvZw.isSensitive)
        assertEquals(SensitiveDataRedactor.REDACTED_PLACEHOLDER, cvvZw.text)

        // OTP-before-card, multi-card, and spaced OTP formats.
        val otpBeforeCard = SensitiveDataRedactor.redactForLog("482910 4111111111111111")
        assertFalse(otpBeforeCard.contains("4111111111111111"))
        val twoCards = SensitiveDataRedactor.redactForLog("4111111111111111 4111111111111111")
        assertFalse(twoCards.contains("4111111111111111"))
        val otp42 = SensitiveDataRedactor.redactForLog("OTP: 4829 10")
        assertFalse(otp42.contains("4829") || otp42.contains("10"))
        val otp1x6 = SensitiveDataRedactor.redactForLog("OTP: 1 2 3 4 5 6")
        assertFalse(otp1x6.contains("1 2 3 4 5 6"))
    }
}
