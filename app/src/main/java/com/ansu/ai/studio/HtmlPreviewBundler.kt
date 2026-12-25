package com.ansu.ai.studio

/**
 * Pure-Kotlin HTML preview bundler that inlines local CSS/JS assets into a single
 * self-contained HTML document and optionally injects a console/error bridge so
 * projects can run completely offline inside an Android WebView.
 */
object HtmlPreviewBundler {

    const val CONSOLE_BRIDGE_MARKER = "window.__ansuConsoleBridge"

    private val LINK_TAG_REGEX = Regex(
        pattern = """<link\b[^>]*>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val SCRIPT_TAG_REGEX = Regex(
        pattern = """<script\b([^>]*)>(.*?)</script\s*>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val HREF_ATTR_REGEX = Regex(
        pattern = """\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""",
        option = RegexOption.IGNORE_CASE
    )

    private val REL_ATTR_REGEX = Regex(
        pattern = """\brel\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""",
        option = RegexOption.IGNORE_CASE
    )

    private val SRC_ATTR_REGEX = Regex(
        pattern = """\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""",
        option = RegexOption.IGNORE_CASE
    )

    private val TYPE_ATTR_REGEX = Regex(
        pattern = """\btype\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+))""",
        option = RegexOption.IGNORE_CASE
    )

    private val HEAD_OPEN_REGEX = Regex(
        pattern = """<head\b[^>]*>""",
        option = RegexOption.IGNORE_CASE
    )

    private val HTML_OPEN_REGEX = Regex(
        pattern = """<html\b[^>]*>""",
        option = RegexOption.IGNORE_CASE
    )

    val CONSOLE_BRIDGE_SCRIPT: String = """
        <script data-ansu-bridge="true">
        (function() {
          if (window.__ansuConsoleBridge) return;
          var maxLogs = 120;
          var buffer = [];
          function formatArg(arg) {
            if (arg === null) return "null";
            if (arg === undefined) return "undefined";
            if (typeof arg === "string") return arg;
            if (arg instanceof Error) return (arg.name || "Error") + ": " + (arg.message || "");
            try {
              return JSON.stringify(arg);
            } catch (e) {
              return String(arg);
            }
          }
          function emit(level, message) {
            var line = "[" + String(level).toUpperCase() + "] " + String(message);
            buffer.push(line);
            if (buffer.length > maxLogs) buffer.shift();
            try {
              if (window.AnsuConsoleBridge && typeof window.AnsuConsoleBridge.postMessage === "function") {
                window.AnsuConsoleBridge.postMessage(String(level), String(message));
              }
            } catch (_) {}
          }
          window.__ansuConsoleBridge = {
            getLogs: function() { return buffer.slice(); },
            clear: function() { buffer.length = 0; },
            emit: emit
          };
          ["log", "info", "warn", "error", "debug"].forEach(function(level) {
            var orig = console[level];
            console[level] = function() {
              try {
                var parts = Array.prototype.slice.call(arguments).map(formatArg);
                emit(level, parts.join(" "));
              } catch (_) {}
              if (typeof orig === "function") {
                return orig.apply(console, arguments);
              }
            };
          });
          window.addEventListener("error", function(ev) {
            var loc = ev && ev.filename ? (" (" + ev.filename + ":" + (ev.lineno || 0) + ")") : "";
            emit("error", (ev && ev.message ? ev.message : "Script error") + loc);
          });
          window.addEventListener("unhandledrejection", function(ev) {
            var reason = ev ? ev.reason : "Unknown rejection";
            emit("error", "Unhandled Promise Rejection: " + formatArg(reason));
          });
        })();
        </script>
    """.trimIndent()

    /**
     * Inlines local `<link rel="stylesheet" href="...">` and `<script src="..."></script>`
     * references using [filesByPath], leaving external URLs and missing files safely untouched.
     */
    fun bundle(
        entryHtml: String,
        filesByPath: Map<String, String>,
        injectConsoleBridge: Boolean = true
    ): String {
        val normalizedMap = buildMap {
            for ((rawPath, content) in filesByPath) {
                val norm = normalizeLookupPath(rawPath)
                if (norm.isNotEmpty()) {
                    put(norm, content)
                }
            }
        }

        val withCss = LINK_TAG_REGEX.replace(entryHtml) { match ->
            val tag = match.value
            val rel = extractAttr(REL_ATTR_REGEX, tag)?.lowercase().orEmpty()
            val href = extractAttr(HREF_ATTR_REGEX, tag) ?: return@replace tag

            if (!rel.split(Regex("\\s+")).contains("stylesheet") || isExternalRef(href)) {
                return@replace tag
            }

            val css = lookupFile(normalizedMap, href) ?: return@replace tag
            val safeCss = css.replace("</style", "<\\/style", ignoreCase = true)
            val label = escapeHtmlAttr(normalizeLookupPath(href))
            "<style data-inlined-from=\"$label\">\n$safeCss\n</style>"
        }

        val withJs = SCRIPT_TAG_REGEX.replace(withCss) { match ->
            val attrs = match.groupValues[1]
            val src = extractAttr(SRC_ATTR_REGEX, attrs) ?: return@replace match.value
            if (isExternalRef(src)) return@replace match.value

            val js = lookupFile(normalizedMap, src) ?: return@replace match.value
            val safeJs = js.replace("</script", "<\\/script", ignoreCase = true)
            val typeAttr = extractAttr(TYPE_ATTR_REGEX, attrs)
                ?.takeIf { it.isNotBlank() }
                ?.let { " type=\"${escapeHtmlAttr(it)}\"" }
                .orEmpty()
            val label = escapeHtmlAttr(normalizeLookupPath(src))
            "<script$typeAttr data-inlined-from=\"$label\">\n$safeJs\n</script>"
        }

        return if (injectConsoleBridge && !withJs.contains(CONSOLE_BRIDGE_MARKER)) {
            injectIntoHead(withJs, CONSOLE_BRIDGE_SCRIPT)
        } else {
            withJs
        }
    }

    /**
     * Generates a clean offline HTML document to preview non-HTML projects
     * (such as Python CLI or Kotlin Jetpack Compose scaffolds).
     */
    fun buildCodeOverviewHtml(
        projectName: String,
        description: String,
        entryFile: String,
        filesByPath: Map<String, String>,
        injectConsoleBridge: Boolean = true
    ): String {
        val sections = filesByPath.entries
            .sortedWith(compareBy({ it.key != entryFile }, { it.key.lowercase() }))
            .joinToString("\n") { (path, content) ->
                val lang = detectLanguage(path)
                val badge = if (path == entryFile) """<span class="badge">ENTRY</span>""" else ""
                """
                <section class="card">
                  <div class="card-header">
                    <span class="path">${escapeHtml(path)}</span>
                    <div class="meta">$badge<span class="lang">${escapeHtml(lang)}</span></div>
                  </div>
                  <pre><code>${escapeHtml(content)}</code></pre>
                </section>
                """.trimIndent()
            }

        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>${escapeHtml(projectName)}</title>
              <style>
                :root { color-scheme: dark; }
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 16px;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0b1020;
                  color: #e2e8f0;
                }
                header {
                  padding: 16px;
                  margin-bottom: 16px;
                  border-radius: 16px;
                  background: linear-gradient(135deg, #16203a 0%, #0f172a 100%);
                  border: 1px solid rgba(56, 189, 248, 0.25);
                }
                h1 { margin: 0 0 6px; font-size: 20px; color: #38bdf8; }
                p { margin: 0; color: #94a3b8; font-size: 13px; line-height: 1.5; }
                .card {
                  background: #111827;
                  border: 1px solid #1f2937;
                  border-radius: 12px;
                  margin-bottom: 12px;
                  overflow: hidden;
                }
                .card-header {
                  display: flex;
                  justify-content: space-between;
                  align-items: center;
                  padding: 10px 14px;
                  background: #1e293b;
                  font-size: 12px;
                  gap: 8px;
                }
                .path { font-weight: 600; color: #f8fafc; word-break: break-all; }
                .meta { display: flex; gap: 6px; align-items: center; flex-shrink: 0; }
                .badge {
                  background: rgba(34, 211, 238, 0.2);
                  color: #22d3ee;
                  padding: 2px 6px;
                  border-radius: 999px;
                  font-size: 10px;
                  font-weight: 700;
                }
                .lang { color: #94a3b8; text-transform: uppercase; font-size: 10px; }
                pre {
                  margin: 0;
                  padding: 12px;
                  overflow-x: auto;
                  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
                  font-size: 12px;
                  line-height: 1.5;
                  color: #cbd5e1;
                }
              </style>
            </head>
            <body>
              <header>
                <h1>${escapeHtml(projectName)}</h1>
                <p>${escapeHtml(description.ifBlank { "Source scaffold preview (export ZIP or open in Termux/Android Studio to execute)." })}</p>
              </header>
              $sections
            </body>
            </html>
        """.trimIndent()

        return if (injectConsoleBridge) injectIntoHead(html, CONSOLE_BRIDGE_SCRIPT) else html
    }

    /**
     * Normalizes a user- or AI-supplied relative project path and rejects traversal segments.
     */
    fun sanitizePath(rawPath: String): String {
        val cleaned = rawPath.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .trimStart('/')
        val parts = cleaned.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." }
        require(parts.isNotEmpty()) { "File path cannot be empty." }
        require(parts.none { it == ".." }) { "File path cannot contain '..' traversal segments: $rawPath" }
        require(parts.none { it.contains('\u0000') }) { "File path contains invalid null character." }
        return parts.joinToString("/")
    }

    /**
     * Produces a filesystem-safe slug for project directories and exported ZIP names.
     */
    fun sanitizeFileName(rawName: String, fallback: String = "ansu-project"): String {
        val slug = rawName.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-', '.', '_')
        return slug.ifEmpty { fallback }.take(64)
    }

    fun detectLanguage(path: String): String {
        val ext = path.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return when (ext) {
            "html", "htm" -> "html"
            "css", "scss" -> "css"
            "js", "mjs", "cjs" -> "javascript"
            "ts", "tsx" -> "typescript"
            "jsx" -> "jsx"
            "json" -> "json"
            "py" -> "python"
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "xml" -> "xml"
            "md", "markdown" -> "markdown"
            "toml", "yaml", "yml" -> "yaml"
            "sh", "bash" -> "bash"
            "sql" -> "sql"
            "txt" -> "plaintext"
            else -> "plaintext"
        }
    }

    fun escapeHtml(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun escapeHtmlAttr(text: String): String = escapeHtml(text)

    private fun injectIntoHead(html: String, snippet: String): String {
        val headMatch = HEAD_OPEN_REGEX.find(html)
        if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            return html.substring(0, insertAt) + "\n" + snippet + "\n" + html.substring(insertAt)
        }
        val htmlMatch = HTML_OPEN_REGEX.find(html)
        if (htmlMatch != null) {
            val insertAt = htmlMatch.range.last + 1
            return html.substring(0, insertAt) + "\n<head>\n$snippet\n</head>\n" + html.substring(insertAt)
        }
        return "$snippet\n$html"
    }

    private fun extractAttr(regex: Regex, input: String): String? {
        val match = regex.find(input) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    private fun isExternalRef(ref: String): Boolean {
        val trimmed = ref.trim().lowercase()
        return trimmed.isEmpty() ||
            trimmed.startsWith("http://") ||
            trimmed.startsWith("https://") ||
            trimmed.startsWith("//") ||
            trimmed.startsWith("data:") ||
            trimmed.startsWith("blob:") ||
            trimmed.startsWith("javascript:") ||
            trimmed.startsWith("mailto:") ||
            trimmed.startsWith("#")
    }

    private fun normalizeLookupPath(ref: String): String {
        val withoutQuery = ref.substringBefore('?').substringBefore('#').trim()
            .replace('\\', '/')
        val parts = mutableListOf<String>()
        for (segment in withoutQuery.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        return parts.joinToString("/")
    }

    private fun lookupFile(normalizedMap: Map<String, String>, ref: String): String? {
        val normalized = normalizeLookupPath(ref)
        normalizedMap[normalized]?.let { return it }
        // Case-insensitive fallback for resilience on mobile web templates
        return normalizedMap.entries.firstOrNull { it.key.equals(normalized, ignoreCase = true) }?.value
    }
}
