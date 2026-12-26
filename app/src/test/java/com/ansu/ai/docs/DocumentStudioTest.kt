package com.ansu.ai.docs

import com.ansu.ai.browser.AgentBrowserEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

class DocumentStudioTest {

    private fun readZipEntries(bytes: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries[entry.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    @Test
    fun buildDocxProducesValidOoxmlArchiveWithEscapedUtf8AndHindi() {
        val hindiTitle = "प्रोजेक्ट रिपोर्ट <Q4> & प्लान"
        val content = """
            # मुख्य बिंदु
            - पहला आइटम: <सुरक्षित> & "तेज़"
            * दूसरा आइटम: Revenue 100%
            यह हिंदी और English दोनों में काम करता है।
        """.trimIndent()

        val bytes = OoxmlBuilder.buildDocx(hindiTitle, content)
        assertTrue("DOCX bytes must be non-empty", bytes.isNotEmpty())

        val entries = readZipEntries(bytes)
        assertTrue(entries.containsKey("[Content_Types].xml"))
        assertTrue(entries.containsKey("_rels/.rels"))
        assertTrue(entries.containsKey("word/document.xml"))
        assertTrue(entries.containsKey("word/_rels/document.xml.rels"))
        assertTrue(entries.containsKey("word/styles.xml"))

        val docXml = entries.getValue("word/document.xml")
        assertTrue("Expected Devanagari heading", docXml.contains("मुख्य बिंदु"))
        assertTrue("Expected Hindi body text", docXml.contains("यह हिंदी और English दोनों में काम करता है।"))
        assertTrue("Expected escaped angle brackets", docXml.contains("&lt;Q4&gt; &amp; प्लान"))
        assertTrue("Expected escaped quotes", docXml.contains("&quot;तेज़&quot;"))
        assertTrue("Expected bullet symbol", docXml.contains("• पहला आइटम"))
        assertFalse("Raw unescaped <सुरक्षित> must not appear", docXml.contains("<सुरक्षित>"))
    }

    @Test
    fun buildXlsxProducesValidOoxmlArchiveWithNumbersAndInlineStrings() {
        val headers = listOf("Item", "Price <INR>", "Notes")
        val rows = listOf(
            listOf("चाय (Tea)", "45.50", "Morning & Evening"),
            listOf("ZeroCode", "00123", "Keep leading zero as string"),
            listOf("Loss", "-12", "\"Adjusted\"")
        )

        val bytes = OoxmlBuilder.buildXlsx("खर्च / Budget: 2026?", headers, rows)
        val entries = readZipEntries(bytes)

        assertTrue(entries.containsKey("[Content_Types].xml"))
        assertTrue(entries.containsKey("_rels/.rels"))
        assertTrue(entries.containsKey("xl/workbook.xml"))
        assertTrue(entries.containsKey("xl/_rels/workbook.xml.rels"))
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"))
        assertTrue(entries.containsKey("xl/styles.xml"))

        val workbook = entries.getValue("xl/workbook.xml")
        assertFalse("Invalid sheet chars must be removed", workbook.contains("/ Budget:"))

        val sheet = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue("Header should escape XML", sheet.contains("Price &lt;INR&gt;"))
        assertTrue("Hindi text should use inlineStr", sheet.contains("चाय (Tea)"))
        assertTrue("Decimal number should use <v>", sheet.contains("<v>45.50</v>"))
        assertTrue("Negative number should use <v>", sheet.contains("<v>-12</v>"))
        assertTrue("Leading zero code should stay inlineStr", sheet.contains("""t="inlineStr"><is><t xml:space="preserve">00123</t></is>"""))
        assertTrue("Ampersand must be escaped", sheet.contains("Morning &amp; Evening"))
    }

    @Test
    fun buildPptxProducesValidOoxmlDeckWithAllSlidesAndUtf8() {
        val slides = listOf(
            "परिचय & Vision" to listOf("Zero-key AI assistant", "हिन्दी + English + Hinglish"),
            "Next Steps <2027>" to listOf("Ship \"v2\"", "Expand offline docs")
        )

        val bytes = OoxmlBuilder.buildPptx("Ansu Pitch", slides)
        val entries = readZipEntries(bytes)

        assertTrue(entries.containsKey("[Content_Types].xml"))
        assertTrue(entries.containsKey("_rels/.rels"))
        assertTrue(entries.containsKey("ppt/presentation.xml"))
        assertTrue(entries.containsKey("ppt/_rels/presentation.xml.rels"))
        assertTrue(entries.containsKey("ppt/slideMasters/slideMaster1.xml"))
        assertTrue(entries.containsKey("ppt/slideMasters/_rels/slideMaster1.xml.rels"))
        assertTrue(entries.containsKey("ppt/slideLayouts/slideLayout1.xml"))
        assertTrue(entries.containsKey("ppt/slideLayouts/_rels/slideLayout1.xml.rels"))
        assertTrue(entries.containsKey("ppt/theme/theme1.xml"))
        assertTrue(entries.containsKey("ppt/slides/slide1.xml"))
        assertTrue(entries.containsKey("ppt/slides/_rels/slide1.xml.rels"))
        assertTrue(entries.containsKey("ppt/slides/slide2.xml"))
        assertTrue(entries.containsKey("ppt/slides/_rels/slide2.xml.rels"))

        val slide1 = entries.getValue("ppt/slides/slide1.xml")
        assertTrue(slide1.contains("परिचय &amp; Vision"))
        assertTrue(slide1.contains("हिन्दी + English + Hinglish"))
        assertTrue(slide1.contains("1 / 2"))

        val slide2 = entries.getValue("ppt/slides/slide2.xml")
        assertTrue(slide2.contains("Next Steps &lt;2027&gt;"))
        assertTrue(slide2.contains("Ship &quot;v2&quot;"))
        assertTrue(slide2.contains("2 / 2"))
    }

    @Test
    fun buildPptxWithEmptySlidesCreatesCoverSlide() {
        val entries = readZipEntries(OoxmlBuilder.buildPptx("Cover Deck", emptyList()))
        assertTrue(entries.containsKey("ppt/slides/slide1.xml"))
        assertTrue(entries.getValue("ppt/slides/slide1.xml").contains("Cover Deck"))
    }

    @Test
    fun buildCsvEscapesRfc4180Fields() {
        val csv = OoxmlBuilder.buildCsv(
            headers = listOf("Name", "Note"),
            rows = listOf(listOf("Alice, Bob", "Said \"नमस्ते\""))
        ).toString(StandardCharsets.UTF_8)

        assertTrue(csv.contains("Name,Note\r\n"))
        assertTrue(csv.contains("\"Alice, Bob\",\"Said \"\"नमस्ते\"\"\""))
    }

    @Test
    fun buildHtmlAndMarkdownEscapeContentCleanly() {
        val html = OoxmlBuilder.buildHtmlDocument(
            title = "Report <1> & नमस्ते",
            content = "# Intro\n- Point <A>\nPlain & simple"
        ).toString(StandardCharsets.UTF_8)

        assertTrue(html.contains("Report &lt;1&gt; &amp; नमस्ते"))
        assertTrue(html.contains("<h1>Intro</h1>"))
        assertTrue(html.contains("<li>Point &lt;A&gt;</li>"))
        assertTrue(html.contains("<p>Plain &amp; simple</p>"))

        val md = OoxmlBuilder.buildMarkdown("Title", "Body line").toString(StandardCharsets.UTF_8)
        assertEquals("# Title\n\nBody line\n", md)
    }

    @Test
    fun escapeXmlStripsIllegalControlCharsAndSanitizesNames() {
        assertEquals("a&amp;b&lt;c&gt;&quot;d&quot;&apos;e&apos;ok", OoxmlBuilder.escapeXml("a&b<c>\"d\"'e'\u0000ok"))
        assertEquals("my_report_2026", OoxmlBuilder.sanitizeFileBase("my report: 2026/"))
        assertEquals("document", OoxmlBuilder.sanitizeFileBase("!!!"))
    }

    @Test
    fun parseDuckDuckGoResultsExtractsDecodedUrlsAndSnippets() {
        val sampleHtml = """
            <div class="result">
              <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fai&amp;rut=abc">AI &amp; Kotlin Guide</a>
              <a class="result__snippet" href="#">Learn <b>Kotlin</b> for Android AI agents.</a>
            </div>
            <div class="result">
              <a href="https://kotlinlang.org/docs/home.html" class="result__a">Kotlin Docs</a>
              <div class="result__snippet">Official documentation &amp; tutorials.</div>
            </div>
        """.trimIndent()

        val results = AgentBrowserEngine.parseDuckDuckGoResults(sampleHtml, maxResults = 5)
        assertEquals(2, results.size)
        assertEquals("AI & Kotlin Guide", results[0].title)
        assertEquals("https://example.com/ai", results[0].url)
        assertEquals("Learn Kotlin for Android AI agents.", results[0].snippet)
        assertEquals("Kotlin Docs", results[1].title)
        assertEquals("https://kotlinlang.org/docs/home.html", results[1].url)
        assertEquals("Official documentation & tutorials.", results[1].snippet)
    }
}
