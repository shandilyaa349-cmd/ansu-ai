package com.ansu.ai.docs

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.ansu.ai.core.model.CreatedDocumentInfo
import com.ansu.ai.core.model.DocumentController
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.files.FileManagerPathGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * On-device Office & PDF Document Studio implementing [DocumentController].
 * Generates real `.docx`, `.xlsx`, `.pptx`, `.pdf`, `.csv`, `.html`, `.md`, and `.txt` files
 * inside `context.filesDir/ansu_workspace/documents` using zero external APIs or paid libraries.
 */
class DocumentStudioEngine(
    private val context: Context
) : DocumentController {

    private val mutex = Mutex()

    private val docsDir: File
        get() = File(context.filesDir, DOCS_RELATIVE_DIR)

    private val exportsCacheDir: File
        get() = File(context.cacheDir, EXPORTS_DIR_NAME)

    override suspend fun listDocuments(): List<CreatedDocumentInfo> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureDirLocked()
            docsDir.listFiles()
                ?.filter { it.isFile }
                ?.map { file ->
                    val format = file.extension.lowercase().ifBlank { "file" }
                    CreatedDocumentInfo(
                        path = file.name,
                        name = file.name,
                        format = format,
                        sizeBytes = file.length(),
                        modifiedMs = file.lastModified()
                    )
                }
                ?.sortedByDescending { it.modifiedMs }
                .orEmpty()
        }
    }

    override suspend fun createDocument(
        title: String,
        content: String,
        format: String
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureDirLocked()
            try {
                val cleanTitle = title.trim().ifEmpty { "Untitled Document" }
                val ext = when (format.trim().lowercase().removePrefix(".")) {
                    "doc", "docx", "word" -> "docx"
                    "pdf" -> "pdf"
                    "md", "markdown" -> "md"
                    "html", "htm" -> "html"
                    "txt", "text" -> "txt"
                    else -> "docx"
                }

                val bytes = when (ext) {
                    "docx" -> OoxmlBuilder.buildDocx(cleanTitle, content)
                    "pdf" -> buildPdfBytes(cleanTitle, content)
                    "md" -> OoxmlBuilder.buildMarkdown(cleanTitle, content)
                    "html" -> OoxmlBuilder.buildHtmlDocument(cleanTitle, content)
                    else -> "$cleanTitle\n\n$content\n".toByteArray(StandardCharsets.UTF_8)
                }

                val fileName = "${OoxmlBuilder.sanitizeFileBase(cleanTitle, "document")}.$ext"
                val file = FileManagerPathGuard.resolveSafe(docsDir, fileName)
                file.writeBytes(bytes)

                ToolExecutionResult(
                    callId = "doc_create",
                    toolName = "doc_create",
                    success = true,
                    output = "Created $ext document '${file.name}' (${file.length()} bytes).",
                    artifacts = mapOf(
                        "path" to file.name,
                        "workspacePath" to "$DOCS_SUBFOLDER/${file.name}",
                        "format" to ext,
                        "sizeBytes" to file.length().toString(),
                        "title" to cleanTitle
                    )
                )
            } catch (e: Exception) {
                fail("doc_create", "Failed to create document: ${e.message ?: "unknown error"}")
            }
        }
    }

    override suspend fun createSpreadsheet(
        title: String,
        headers: List<String>,
        rows: List<List<String>>,
        format: String
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureDirLocked()
            try {
                val cleanTitle = title.trim().ifEmpty { "Spreadsheet" }
                val ext = when (format.trim().lowercase().removePrefix(".")) {
                    "csv" -> "csv"
                    else -> "xlsx"
                }
                val bytes = if (ext == "csv") {
                    OoxmlBuilder.buildCsv(headers, rows)
                } else {
                    OoxmlBuilder.buildXlsx(cleanTitle, headers, rows)
                }

                val fileName = "${OoxmlBuilder.sanitizeFileBase(cleanTitle, "spreadsheet")}.$ext"
                val file = FileManagerPathGuard.resolveSafe(docsDir, fileName)
                file.writeBytes(bytes)

                ToolExecutionResult(
                    callId = "doc_spreadsheet",
                    toolName = "doc_spreadsheet",
                    success = true,
                    output = "Created $ext spreadsheet '${file.name}' (${rows.size} rows, ${file.length()} bytes).",
                    artifacts = mapOf(
                        "path" to file.name,
                        "workspacePath" to "$DOCS_SUBFOLDER/${file.name}",
                        "format" to ext,
                        "sizeBytes" to file.length().toString(),
                        "title" to cleanTitle
                    )
                )
            } catch (e: Exception) {
                fail("doc_spreadsheet", "Failed to create spreadsheet: ${e.message ?: "unknown error"}")
            }
        }
    }

    override suspend fun createPresentation(
        title: String,
        slides: List<Pair<String, List<String>>>
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureDirLocked()
            try {
                val cleanTitle = title.trim().ifEmpty { "Presentation" }
                val bytes = OoxmlBuilder.buildPptx(cleanTitle, slides)
                val fileName = "${OoxmlBuilder.sanitizeFileBase(cleanTitle, "presentation")}.pptx"
                val file = FileManagerPathGuard.resolveSafe(docsDir, fileName)
                file.writeBytes(bytes)

                ToolExecutionResult(
                    callId = "doc_presentation",
                    toolName = "doc_presentation",
                    success = true,
                    output = "Created PowerPoint deck '${file.name}' (${slides.size.coerceAtLeast(1)} slides, ${file.length()} bytes).",
                    artifacts = mapOf(
                        "path" to file.name,
                        "workspacePath" to "$DOCS_SUBFOLDER/${file.name}",
                        "format" to "pptx",
                        "sizeBytes" to file.length().toString(),
                        "title" to cleanTitle
                    )
                )
            } catch (e: Exception) {
                fail("doc_presentation", "Failed to create presentation: ${e.message ?: "unknown error"}")
            }
        }
    }

    override suspend fun deleteDocument(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureDirLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("doc_delete", "Please specify a document filename to delete.")
                    }
                    val target = FileManagerPathGuard.resolveSafe(docsDir, clean)
                    if (!target.exists() || !target.isFile) {
                        return@withLock fail("doc_delete", "Document not found: $clean")
                    }
                    if (!target.delete()) {
                        return@withLock fail("doc_delete", "Could not delete '$clean'.")
                    }
                    ToolExecutionResult(
                        callId = "doc_delete",
                        toolName = "doc_delete",
                        success = true,
                        output = "Deleted document '$clean'.",
                        artifacts = mapOf("path" to clean)
                    )
                } catch (e: SecurityException) {
                    fail("doc_delete", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("doc_delete", "Failed to delete document: ${e.message ?: "unknown error"}")
                }
            }
        }

    /**
     * Exports a generated document into `Downloads/AnsuAI` using MediaStore on API 29+.
     */
    override suspend fun saveToDownloads(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureDirLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("doc_download", "Please specify a document path.")
                    }
                    val source = FileManagerPathGuard.resolveSafe(docsDir, clean)
                    if (!source.exists() || !source.isFile) {
                        return@withLock fail("doc_download", "Document not found: $clean")
                    }

                    val mimeType = mimeTypeFor(source.name)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
                            put(MediaStore.Downloads.MIME_TYPE, mimeType)
                            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AnsuAI")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val resolver = context.contentResolver
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: return@withLock fail("doc_download", "Could not create entry in Downloads.")
                        try {
                            resolver.openOutputStream(uri)?.use { out ->
                                source.inputStream().use { input -> input.copyTo(out) }
                            } ?: return@withLock fail("doc_download", "Could not open Downloads stream.")
                            values.clear()
                            values.put(MediaStore.Downloads.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                        } catch (writeErr: Exception) {
                            resolver.delete(uri, null, null)
                            throw writeErr
                        }
                        ToolExecutionResult(
                            callId = "doc_download",
                            toolName = "doc_download",
                            success = true,
                            output = "Saved '${source.name}' to Downloads/AnsuAI.",
                            artifacts = mapOf("uri" to uri.toString(), "fileName" to source.name)
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        val downloadsDir = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "AnsuAI"
                        )
                        if (!downloadsDir.exists()) downloadsDir.mkdirs()
                        val dest = File(downloadsDir, source.name)
                        source.copyTo(dest, overwrite = true)
                        ToolExecutionResult(
                            callId = "doc_download",
                            toolName = "doc_download",
                            success = true,
                            output = "Saved '${source.name}' to ${dest.absolutePath}.",
                            artifacts = mapOf("path" to dest.absolutePath, "fileName" to source.name)
                        )
                    }
                } catch (e: SecurityException) {
                    fail("doc_download", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("doc_download", "Export failed: ${e.message ?: "unknown error"}")
                }
            }
        }

    /**
     * Copies a document into `cacheDir/exports/` (configured in `file_paths.xml`) and returns
     * a share sheet [Intent] backed by [FileProvider].
     */
    suspend fun createShareIntent(relativePath: String): Intent? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureDirLocked()
            val clean = runCatching { FileManagerPathGuard.sanitizeRelativePath(relativePath) }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: return@withLock null
            val source = runCatching { FileManagerPathGuard.resolveSafe(docsDir, clean) }
                .getOrNull() ?: return@withLock null
            if (!source.exists() || !source.isFile) return@withLock null

            if (!exportsCacheDir.exists()) exportsCacheDir.mkdirs()
            val exportCopy = File(exportsCacheDir, source.name)
            source.copyTo(exportCopy, overwrite = true)

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                exportCopy
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mimeTypeFor(source.name)
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, source.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, "Share ${source.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Generates a clean multi-page A4 PDF (595×842 pt) using native Android [PdfDocument].
     */
    private fun buildPdfBytes(title: String, content: String): ByteArray {
        val pdf = PdfDocument()
        try {
            val pageW = 595
            val pageH = 842
            val marginX = 48f
            val contentWidth = pageW - (marginX * 2)
            val bottomLimit = pageH - 58f

            val headerBarPaint = Paint().apply { color = Color.rgb(15, 23, 42) }
            val accentPaint = Paint().apply { color = Color.rgb(0, 229, 255) }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(2, 132, 199)
                textSize = 14f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                textSize = 11.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(100, 116, 139)
                textSize = 9f
            }

            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
            var canvas = page.canvas

            fun drawHeader(isFirst: Boolean) {
                if (isFirst) {
                    canvas.drawRect(0f, 0f, pageW.toFloat(), 84f, headerBarPaint)
                    canvas.drawRect(0f, 84f, pageW.toFloat(), 88f, accentPaint)
                    val wrappedTitle = wrapText(title, titlePaint, contentWidth)
                    canvas.drawText(wrappedTitle.firstOrNull().orEmpty(), marginX, 52f, titlePaint)
                } else {
                    canvas.drawRect(0f, 0f, pageW.toFloat(), 6f, accentPaint)
                }
            }

            fun finishPage() {
                canvas.drawText(
                    "Ansu AI Document Studio  •  Page $pageNum",
                    marginX,
                    pageH - 28f,
                    footerPaint
                )
                pdf.finishPage(page)
            }

            drawHeader(isFirst = true)
            var y = 118f

            fun newPageIfNeeded(lineHeight: Float) {
                if (y + lineHeight > bottomLimit) {
                    finishPage()
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    drawHeader(isFirst = false)
                    y = 44f
                }
            }

            val rawLines = content.replace("\r\n", "\n").replace('\r', '\n').lines()
            for (rawLine in rawLines) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) {
                    y += 10f
                    continue
                }
                val isHeading = trimmed.startsWith("# ") || trimmed.startsWith("## ") || trimmed.startsWith("### ")
                val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")
                val paint = if (isHeading) headingPaint else bodyPaint
                val text = when {
                    trimmed.startsWith("### ") -> trimmed.removePrefix("### ").trim()
                    trimmed.startsWith("## ") -> trimmed.removePrefix("## ").trim()
                    trimmed.startsWith("# ") -> trimmed.removePrefix("# ").trim()
                    isBullet -> "•  " + trimmed.drop(2).trim()
                    else -> rawLine
                }
                val leftOffset = if (isBullet) marginX + 12f else marginX
                val maxLineW = if (isBullet) contentWidth - 12f else contentWidth
                val lineHeight = if (isHeading) 22f else 17f

                if (isHeading && y > 125f) y += 6f
                for (wrapped in wrapText(text, paint, maxLineW)) {
                    newPageIfNeeded(lineHeight)
                    canvas.drawText(wrapped, leftOffset, y, paint)
                    y += lineHeight
                }
            }

            finishPage()
            val out = ByteArrayOutputStream()
            pdf.writeTo(out)
            return out.toByteArray()
        } finally {
            pdf.close()
        }
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isBlank()) return listOf("")
        val words = text.split(Regex("\\s+"))
        val lines = mutableListOf<String>()
        var current = StringBuilder()

        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    current = StringBuilder()
                }
                if (paint.measureText(word) <= maxWidth) {
                    current.append(word)
                } else {
                    // Hard-wrap very long tokens/URLs
                    var chunk = StringBuilder()
                    for (ch in word) {
                        val next = chunk.toString() + ch
                        if (paint.measureText(next) > maxWidth && chunk.isNotEmpty()) {
                            lines.add(chunk.toString())
                            chunk = StringBuilder().append(ch)
                        } else {
                            chunk.append(ch)
                        }
                    }
                    if (chunk.isNotEmpty()) current.append(chunk)
                }
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    private fun mimeTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "pdf" -> "application/pdf"
        "csv" -> "text/csv"
        "html", "htm" -> "text/html"
        "md" -> "text/markdown"
        else -> "text/plain"
    }

    private fun ensureDirLocked() {
        if (!docsDir.exists()) docsDir.mkdirs()
    }

    private fun fail(toolName: String, message: String): ToolExecutionResult = ToolExecutionResult(
        callId = toolName,
        toolName = toolName,
        success = false,
        error = message
    )

    companion object {
        private const val DOCS_SUBFOLDER = "documents"
        private const val DOCS_RELATIVE_DIR = "ansu_workspace/documents"
        private const val EXPORTS_DIR_NAME = "exports"
    }
}
