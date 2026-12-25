package com.ansu.ai.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeStudioTest {

    @Test
    fun bundlerInlinesLocalCssAndJsWithDifferentAttributeOrders() {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <title>Test</title>
              <link rel="stylesheet" href="styles.css">
              <link href="./css/theme.css?v=3" rel="stylesheet" />
            </head>
            <body>
              <h1>Hello</h1>
              <script src="js/app.js#main"></script>
            </body>
            </html>
        """.trimIndent()

        val files = mapOf(
            "styles.css" to "body { color: cyan; }",
            "css/theme.css" to ".dark { background: #000; }",
            "js/app.js" to "console.log('ready'); const tag = '</script>';"
        )

        val bundled = HtmlPreviewBundler.bundle(html, files, injectConsoleBridge = true)

        assertTrue("Expected styles.css content to be inlined", bundled.contains("body { color: cyan; }"))
        assertTrue("Expected css/theme.css content to be inlined", bundled.contains(".dark { background: #000; }"))
        assertTrue("Expected js/app.js content to be inlined", bundled.contains("console.log('ready');"))
        assertTrue("Expected closing script tag in JS to be escaped", bundled.contains("<\\/script>"))
        assertFalse("Expected local link tags to be replaced", bundled.contains("href=\"styles.css\""))
        assertFalse("Expected local script src to be replaced", bundled.contains("src=\"js/app.js#main\""))
        assertTrue("Expected console bridge to be injected", bundled.contains(HtmlPreviewBundler.CONSOLE_BRIDGE_MARKER))
    }

    @Test
    fun bundlerLeavesExternalAndMissingRefsSafe() {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <link rel="stylesheet" href="https://example.com/cdn.css">
              <link rel="stylesheet" href="missing.css">
            </head>
            <body>
              <script src="https://example.com/lib.js"></script>
              <script src="missing.js"></script>
            </body>
            </html>
        """.trimIndent()

        val bundled = HtmlPreviewBundler.bundle(html, emptyMap(), injectConsoleBridge = false)

        assertTrue(bundled.contains("href=\"https://example.com/cdn.css\""))
        assertTrue(bundled.contains("href=\"missing.css\""))
        assertTrue(bundled.contains("src=\"https://example.com/lib.js\""))
        assertTrue(bundled.contains("src=\"missing.js\""))
        assertFalse(bundled.contains(HtmlPreviewBundler.CONSOLE_BRIDGE_MARKER))
    }

    @Test
    fun bundlerCanInjectConsoleBridgeWithoutHeadTag() {
        val bareHtml = "<div>Bare fragment</div>"
        val bundled = HtmlPreviewBundler.bundle(bareHtml, emptyMap(), injectConsoleBridge = true)

        assertTrue(bundled.contains(HtmlPreviewBundler.CONSOLE_BRIDGE_MARKER))
        assertTrue(bundled.contains("<div>Bare fragment</div>"))
    }

    @Test
    fun sanitizePathRejectsTraversal() {
        assertEquals("css/app.css", HtmlPreviewBundler.sanitizePath("./css/app.css"))
        assertEquals("main.py", HtmlPreviewBundler.sanitizePath("/main.py"))

        val threw = runCatching { HtmlPreviewBundler.sanitizePath("../../etc/passwd") }.isFailure
        assertTrue("Expected traversal path to be rejected", threw)
    }

    @Test
    fun detectLanguageCoversCommonExtensions() {
        assertEquals("html", HtmlPreviewBundler.detectLanguage("index.html"))
        assertEquals("css", HtmlPreviewBundler.detectLanguage("styles.css"))
        assertEquals("javascript", HtmlPreviewBundler.detectLanguage("game.js"))
        assertEquals("python", HtmlPreviewBundler.detectLanguage("cli/commands.py"))
        assertEquals("kotlin", HtmlPreviewBundler.detectLanguage("MainScreen.kt"))
        assertEquals("markdown", HtmlPreviewBundler.detectLanguage("README.md"))
        assertEquals("json", HtmlPreviewBundler.detectLanguage("project.json"))
    }

    @Test
    fun allTemplatesGenerateValidNonEmptyEntryFilesAndSafePaths() {
        assertTrue("Expected at least 6 templates", CodeTemplates.templates.size >= 6)
        val requiredIds = setOf("web_app", "todo_app", "calculator", "canvas_game", "python_cli", "android_compose")
        assertTrue(CodeTemplates.templates.map { it.id }.containsAll(requiredIds))

        for (spec in CodeTemplates.templates) {
            val files = CodeTemplates.generate(spec.id, "Demo <App>")
            assertTrue("Template ${spec.id} should generate files", files.isNotEmpty())

            val fileMap = files.toMap()
            assertTrue(
                "Template ${spec.id} missing entry file ${spec.entryFile}",
                fileMap.containsKey(spec.entryFile)
            )
            assertTrue(
                "Template ${spec.id} entry file should not be blank",
                fileMap[spec.entryFile].orEmpty().isNotBlank()
            )

            for ((path, content) in files) {
                assertEquals("Path should already be sanitized: $path", path, HtmlPreviewBundler.sanitizePath(path))
                assertTrue("File $path in ${spec.id} should be non-empty", content.isNotBlank())
            }

            if (spec.entryFile.endsWith(".html")) {
                val bundled = HtmlPreviewBundler.bundle(
                    entryHtml = fileMap.getValue(spec.entryFile),
                    filesByPath = fileMap,
                    injectConsoleBridge = true
                )
                assertTrue(bundled.contains(HtmlPreviewBundler.CONSOLE_BRIDGE_MARKER))
                assertTrue("Title should be HTML-escaped in ${spec.id}", bundled.contains("Demo &lt;App&gt;"))
                assertFalse("All local CSS should be inlined in ${spec.id}", bundled.contains("href=\"styles.css\""))
                assertFalse("All local JS app.js should be inlined in ${spec.id}", bundled.contains("src=\"app.js\""))
                assertFalse("All local JS game.js should be inlined in ${spec.id}", bundled.contains("src=\"game.js\""))
            }
        }
    }

    @Test
    fun templateAliasesResolveCorrectly() {
        assertEquals("todo_app", CodeTemplates.findTemplate("todo").id)
        assertEquals("calculator", CodeTemplates.findTemplate("calc").id)
        assertEquals("canvas_game", CodeTemplates.findTemplate("game").id)
        assertEquals("python_cli", CodeTemplates.findTemplate("python").id)
        assertEquals("android_compose", CodeTemplates.findTemplate("compose").id)
        assertEquals("web_app", CodeTemplates.findTemplate("unknown_xyz").id)
    }

    @Test
    fun codeOverviewHtmlRendersNonHtmlProjectSafely() {
        val pyFiles = CodeTemplates.generate("python_cli", "Rocket CLI").toMap()
        val html = HtmlPreviewBundler.buildCodeOverviewHtml(
            projectName = "Rocket CLI",
            description = "CLI tool",
            entryFile = "main.py",
            filesByPath = pyFiles,
            injectConsoleBridge = true
        )

        assertTrue(html.contains("Rocket CLI"))
        assertTrue(html.contains("main.py"))
        assertTrue(html.contains("ENTRY"))
        assertTrue(html.contains(HtmlPreviewBundler.CONSOLE_BRIDGE_MARKER))
        assertFalse("Raw python triple-quote escape bug must not exist", html.contains("\\\"\\\"\\\""))
    }
}
