package com.ansu.ai.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.ansu.ai.core.model.FileManagerController
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.WorkspaceFileInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sandboxed on-device workspace file manager implementing [FileManagerController].
 * Rooted at `context.filesDir/ansu_workspace`, with all paths verified by [FileManagerPathGuard].
 */
class FileManagerEngine(
    private val context: Context
) : FileManagerController {

    private val mutex = Mutex()

    @Volatile
    private var initialized = false

    private val rootDir: File
        get() = File(context.filesDir, WORKSPACE_DIR_NAME)

    private val exportsCacheDir: File
        get() = File(context.cacheDir, EXPORTS_DIR_NAME)

    override suspend fun listFiles(relativePath: String): List<WorkspaceFileInfo> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                val dir = runCatching {
                    FileManagerPathGuard.resolveSafe(rootDir, relativePath)
                }.getOrNull() ?: return@withLock emptyList()

                if (!dir.exists() || !dir.isDirectory) return@withLock emptyList()

                val canonicalRoot = rootDir.canonicalFile
                dir.listFiles()
                    ?.map { file -> toFileInfo(canonicalRoot, file) }
                    ?.sortedWith(compareBy<WorkspaceFileInfo>({ !it.isDirectory }, { it.name.lowercase() }))
                    .orEmpty()
            }
        }

    override suspend fun readFile(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("file_read", "Please specify a file path to read.")
                    }
                    val target = FileManagerPathGuard.resolveSafe(rootDir, clean)
                    if (!target.exists()) {
                        return@withLock fail("file_read", "File not found: $clean")
                    }
                    if (target.isDirectory) {
                        return@withLock fail("file_read", "Cannot read directory as text: $clean")
                    }

                    val content = target.readText(Charsets.UTF_8)
                    val output = if (content.length > MAX_READ_CHARS) {
                        content.take(MAX_READ_CHARS) +
                            "\n\n... [truncated — showing first $MAX_READ_CHARS of ${content.length} chars]"
                    } else {
                        content
                    }

                    ToolExecutionResult(
                        callId = "file_read",
                        toolName = "file_read",
                        success = true,
                        output = output,
                        artifacts = mapOf(
                            "path" to clean,
                            "sizeBytes" to target.length().toString(),
                            "truncated" to (content.length > MAX_READ_CHARS).toString()
                        )
                    )
                } catch (e: SecurityException) {
                    fail("file_read", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("file_read", "Failed to read file: ${e.message ?: "unknown error"}")
                }
            }
        }

    override suspend fun writeFile(relativePath: String, content: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("file_write", "File path cannot be empty or root.")
                    }
                    val target = FileManagerPathGuard.resolveSafe(rootDir, clean)
                    if (target.exists() && target.isDirectory) {
                        return@withLock fail("file_write", "Target path is a directory: $clean")
                    }

                    target.parentFile?.mkdirs()
                    target.writeText(content, Charsets.UTF_8)

                    ToolExecutionResult(
                        callId = "file_write",
                        toolName = "file_write",
                        success = true,
                        output = "Saved '$clean' (${target.length()} bytes).",
                        artifacts = mapOf(
                            "path" to clean,
                            "sizeBytes" to target.length().toString()
                        )
                    )
                } catch (e: SecurityException) {
                    fail("file_write", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("file_write", "Failed to write file: ${e.message ?: "unknown error"}")
                }
            }
        }

    override suspend fun deleteFile(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("file_delete", "Refusing to delete the workspace root directory.")
                    }
                    val canonicalRoot = rootDir.canonicalFile
                    val target = FileManagerPathGuard.resolveSafe(canonicalRoot, clean)
                    if (target.path == canonicalRoot.path) {
                        return@withLock fail("file_delete", "Refusing to delete the workspace root directory.")
                    }
                    if (!target.exists()) {
                        return@withLock fail("file_delete", "Path not found: $clean")
                    }

                    val wasDir = target.isDirectory
                    val deleted = if (wasDir) target.deleteRecursively() else target.delete()
                    if (!deleted) {
                        return@withLock fail("file_delete", "Could not delete '$clean'.")
                    }

                    ToolExecutionResult(
                        callId = "file_delete",
                        toolName = "file_delete",
                        success = true,
                        output = "Deleted ${if (wasDir) "folder" else "file"} '$clean'.",
                        artifacts = mapOf("path" to clean)
                    )
                } catch (e: SecurityException) {
                    fail("file_delete", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("file_delete", "Failed to delete path: ${e.message ?: "unknown error"}")
                }
            }
        }

    override suspend fun createDirectory(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("file_mkdir", "Folder path cannot be empty or root.")
                    }
                    val target = FileManagerPathGuard.resolveSafe(rootDir, clean)
                    if (target.exists() && target.isFile) {
                        return@withLock fail("file_mkdir", "A file already exists at '$clean'.")
                    }
                    if (!target.exists() && !target.mkdirs()) {
                        return@withLock fail("file_mkdir", "Could not create folder '$clean'.")
                    }

                    ToolExecutionResult(
                        callId = "file_mkdir",
                        toolName = "file_mkdir",
                        success = true,
                        output = "Folder ready: '$clean'.",
                        artifacts = mapOf("path" to clean)
                    )
                } catch (e: SecurityException) {
                    fail("file_mkdir", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("file_mkdir", "Failed to create folder: ${e.message ?: "unknown error"}")
                }
            }
        }

    override suspend fun searchFiles(query: String): List<WorkspaceFileInfo> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                val needle = query.trim().lowercase()
                if (needle.isEmpty()) return@withLock emptyList()

                val canonicalRoot = rootDir.canonicalFile
                val matches = mutableListOf<WorkspaceFileInfo>()

                canonicalRoot.walkTopDown()
                    .filter { it.path != canonicalRoot.path }
                    .forEach { file ->
                        if (matches.size >= MAX_SEARCH_RESULTS) return@forEach
                        val nameMatch = file.name.lowercase().contains(needle)
                        val relPath = file.relativeTo(canonicalRoot).path.replace('\\', '/')
                        val pathMatch = relPath.lowercase().contains(needle)
                        val contentMatch = if (!nameMatch && !pathMatch && file.isFile && isSmallTextFile(file)) {
                            runCatching {
                                file.readText(Charsets.UTF_8).lowercase().contains(needle)
                            }.getOrDefault(false)
                        } else {
                            false
                        }
                        if (nameMatch || pathMatch || contentMatch) {
                            matches.add(toFileInfo(canonicalRoot, file))
                        }
                    }

                matches.sortedWith(compareBy<WorkspaceFileInfo>({ !it.isDirectory }, { it.path.lowercase() }))
            }
        }

    override suspend fun searchDownloads(query: String, maxResults: Int): List<String> =
        withContext(Dispatchers.IO) {
            val needle = query.trim().lowercase()
            val limit = maxResults.coerceIn(1, 50)
            val results = mutableListOf<String>()
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val projection = arrayOf(
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.RELATIVE_PATH,
                        MediaStore.Downloads.SIZE
                    )
                    val selection = if (needle.isNotEmpty()) "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?" else null
                    val selectionArgs = if (needle.isNotEmpty()) arrayOf("%$needle%") else null
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        projection,
                        selection,
                        selectionArgs,
                        "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                    )?.use { cursor ->
                        val nameIdx = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                        val relIdx = cursor.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH)
                        val sizeIdx = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
                        while (cursor.moveToNext() && results.size < limit) {
                            val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                            val rel = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                            val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                            if (name.isNotBlank()) {
                                results += "$rel$name (${size} B)"
                            }
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (downloadsDir.exists() && downloadsDir.isDirectory) {
                        downloadsDir.listFiles()
                            ?.filter { needle.isEmpty() || it.name.lowercase().contains(needle) }
                            ?.sortedByDescending { it.lastModified() }
                            ?.take(limit)
                            ?.forEach { results += "Download/${it.name} (${it.length()} B)" }
                    }
                }
            }
            results
        }

    /**
     * Saves a workspace file into the public Downloads/AnsuAI folder using MediaStore on API 29+
     * (no legacy storage permission required).
     */
    suspend fun saveToDownloads(relativePath: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureInitializedLocked()
                try {
                    val clean = FileManagerPathGuard.sanitizeRelativePath(relativePath)
                    if (clean.isEmpty()) {
                        return@withLock fail("file_download", "Please specify a file path.")
                    }
                    val source = FileManagerPathGuard.resolveSafe(rootDir, clean)
                    if (!source.exists() || !source.isFile) {
                        return@withLock fail("file_download", "File not found: $clean")
                    }

                    val mimeType = detectMimeType(source.name)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
                            put(MediaStore.Downloads.MIME_TYPE, mimeType)
                            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AnsuAI")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val resolver = context.contentResolver
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: return@withLock fail("file_download", "Could not create entry in Downloads.")

                        try {
                            resolver.openOutputStream(uri)?.use { out ->
                                source.inputStream().use { input -> input.copyTo(out) }
                            } ?: return@withLock fail("file_download", "Could not open Downloads output stream.")

                            values.clear()
                            values.put(MediaStore.Downloads.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                        } catch (writeErr: Exception) {
                            resolver.delete(uri, null, null)
                            throw writeErr
                        }

                        ToolExecutionResult(
                            callId = "file_download",
                            toolName = "file_download",
                            success = true,
                            output = "Saved '${source.name}' to Downloads/AnsuAI.",
                            artifacts = mapOf(
                                "uri" to uri.toString(),
                                "fileName" to source.name,
                                "mimeType" to mimeType
                            )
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
                            callId = "file_download",
                            toolName = "file_download",
                            success = true,
                            output = "Saved '${source.name}' to ${dest.absolutePath}.",
                            artifacts = mapOf(
                                "path" to dest.absolutePath,
                                "fileName" to source.name,
                                "mimeType" to mimeType
                            )
                        )
                    }
                } catch (e: SecurityException) {
                    fail("file_download", e.message ?: "Access denied.")
                } catch (e: Exception) {
                    fail("file_download", "Download export failed: ${e.message ?: "unknown error"}")
                }
            }
        }

    /**
     * Copies a workspace file into `cacheDir/exports/` (configured in `file_paths.xml`) and
     * builds a share sheet [Intent] backed by [FileProvider].
     */
    suspend fun createShareIntent(relativePath: String): Intent? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitializedLocked()
            val clean = runCatching { FileManagerPathGuard.sanitizeRelativePath(relativePath) }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: return@withLock null
            val source = runCatching { FileManagerPathGuard.resolveSafe(rootDir, clean) }
                .getOrNull() ?: return@withLock null
            if (!source.exists() || !source.isFile) return@withLock null

            if (!exportsCacheDir.exists()) exportsCacheDir.mkdirs()
            val safeName = source.name.replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifBlank { "file.txt" }
            val exportCopy = File(exportsCacheDir, safeName)
            source.copyTo(exportCopy, overwrite = true)

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                exportCopy
            )
            val mimeType = detectMimeType(source.name)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, source.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, "Share ${source.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun ensureInitializedLocked() {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
        if (initialized) return
        initialized = true
        val existing = rootDir.listFiles()
        if (existing.isNullOrEmpty()) {
            val welcome = File(rootDir, WELCOME_FILE_NAME)
            welcome.writeText(WELCOME_CONTENT, Charsets.UTF_8)
        }
    }

    private fun toFileInfo(canonicalRoot: File, file: File): WorkspaceFileInfo {
        val relPath = file.relativeTo(canonicalRoot).path.replace('\\', '/')
        return WorkspaceFileInfo(
            path = relPath,
            name = file.name,
            isDirectory = file.isDirectory,
            sizeBytes = if (file.isFile) file.length() else 0L,
            modifiedMs = file.lastModified()
        )
    }

    private fun isSmallTextFile(file: File): Boolean {
        if (file.length() > MAX_SEARCH_FILE_BYTES) return false
        val ext = file.extension.lowercase()
        if (ext in TEXT_EXTENSIONS) return true
        return runCatching {
            file.inputStream().use { input ->
                val sample = ByteArray(256)
                val read = input.read(sample)
                if (read <= 0) return@use true
                for (i in 0 until read) {
                    if (sample[i].toInt() == 0) return@use false
                }
                true
            }
        }.getOrDefault(false)
    }

    private fun detectMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return when (ext) {
            "txt", "log" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "js" -> "application/javascript"
            "py" -> "text/x-python"
            "kt", "kts" -> "text/plain"
            "csv" -> "text/csv"
            "xml" -> "application/xml"
            "zip" -> "application/zip"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    private fun fail(toolName: String, message: String): ToolExecutionResult = ToolExecutionResult(
        callId = toolName,
        toolName = toolName,
        success = false,
        error = message
    )

    companion object {
        private const val WORKSPACE_DIR_NAME = "ansu_workspace"
        private const val EXPORTS_DIR_NAME = "exports"
        private const val WELCOME_FILE_NAME = "welcome.txt"
        private const val MAX_READ_CHARS = 25_000
        private const val MAX_SEARCH_RESULTS = 50
        private const val MAX_SEARCH_FILE_BYTES = 256 * 1024L

        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "json", "csv", "log", "html", "htm", "css", "js", "ts",
            "py", "kt", "kts", "java", "xml", "yaml", "yml", "toml", "sh", "sql"
        )

        private val WELCOME_CONTENT = """
            Welcome to your Ansu AI Workspace!

            This folder is sandboxed on your device inside Ansu AI.
            You can ask Ansu to:
            - "list files"
            - "create folder notes"
            - "search files for welcome"
            - "read file welcome.txt"

            You can also export files to Downloads/AnsuAI or share them directly.
        """.trimIndent() + "\n"
    }
}
