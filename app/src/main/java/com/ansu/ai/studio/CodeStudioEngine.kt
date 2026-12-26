package com.ansu.ai.studio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import com.ansu.ai.core.model.CodeFile
import com.ansu.ai.core.model.CodeProject
import com.ansu.ai.core.model.CodeStudioController
import com.ansu.ai.core.model.ToolExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * On-device persistent project manager and live HTML preview bundler implementing
 * [CodeStudioController]. Stores projects in `context.filesDir/ansu_studio/<projectId>/`
 * with a `project.json` manifest and exports runnable ZIP archives via [FileProvider].
 */
class CodeStudioEngine(
    private val context: Context
) : CodeStudioController {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mutex = Mutex()

    @Volatile
    private var seeded = false

    private val rootDir: File
        get() = File(context.filesDir, STUDIO_DIR_NAME)

    private val exportsDir: File
        get() = File(context.cacheDir, EXPORTS_DIR_NAME)

    private val _projects = MutableStateFlow<List<CodeProject>>(emptyList())
    override val projects: StateFlow<List<CodeProject>> = _projects.asStateFlow()

    private val _activeProject = MutableStateFlow<CodeProject?>(null)
    override val activeProject: StateFlow<CodeProject?> = _activeProject.asStateFlow()

    private val _activeFiles = MutableStateFlow<List<CodeFile>>(emptyList())
    override val activeFiles: StateFlow<List<CodeFile>> = _activeFiles.asStateFlow()

    private val _consoleLogs = MutableStateFlow<List<String>>(emptyList())
    val consoleLogs: StateFlow<List<String>> = _consoleLogs.asStateFlow()

    /**
     * Concrete WebView JavascriptInterface bridge matching `window.AnsuConsoleBridge`
     * expected by [HtmlPreviewBundler.CONSOLE_BRIDGE_SCRIPT].
     */
    inner class ConsoleJsBridge {
        @JavascriptInterface
        fun postMessage(level: String, message: String) {
            appendConsoleLog("[${level.uppercase()}] $message")
        }
    }

    val consoleJsBridge: ConsoleJsBridge = ConsoleJsBridge()

    fun appendConsoleLog(entry: String) {
        _consoleLogs.update { current ->
            (current + entry).takeLast(MAX_CONSOLE_LOGS)
        }
    }

    fun clearConsoleLogs() {
        _consoleLogs.value = emptyList()
    }

    override suspend fun refreshProjects() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureRootAndSeedLocked()
                val loaded = loadAllProjectsLocked()
                _projects.value = loaded

                val currentActive = _activeProject.value
                val nextActive = currentActive
                    ?.let { active -> loaded.firstOrNull { it.id == active.id } }
                    ?: loaded.firstOrNull()

                _activeProject.value = nextActive
                _activeFiles.value = nextActive?.let { loadFilesLocked(it.id) }.orEmpty()
            }
        }
    }

    suspend fun listProjects(): List<CodeProject> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            loadAllProjectsLocked().also { _projects.value = it }
        }
    }

    suspend fun listFiles(projectId: String): List<CodeFile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            loadFilesLocked(projectId)
        }
    }

    override suspend fun createProject(
        name: String,
        templateType: String,
        description: String
    ): CodeProject = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            val project = createProjectLocked(name, templateType, description)
            val all = loadAllProjectsLocked()
            _projects.value = all
            _activeProject.value = project
            _activeFiles.value = loadFilesLocked(project.id)
            project
        }
    }

    override suspend fun openProject(projectId: String): CodeProject? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            val project = readProjectManifestLocked(projectId) ?: return@withLock null
            _activeProject.value = project
            _activeFiles.value = loadFilesLocked(projectId)
            project
        }
    }

    override suspend fun deleteProject(projectId: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureRootAndSeedLocked()
                val dir = resolveProjectDir(projectId)
                if (dir != null && dir.exists()) {
                    dir.deleteRecursively()
                }
                val loaded = loadAllProjectsLocked()
                _projects.value = loaded
                if (_activeProject.value?.id == projectId) {
                    val next = loaded.firstOrNull()
                    _activeProject.value = next
                    _activeFiles.value = next?.let { loadFilesLocked(it.id) }.orEmpty()
                }
            }
        }
    }

    override suspend fun readFile(projectId: String, path: String): CodeFile? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val safePath = runCatching { HtmlPreviewBundler.sanitizePath(path) }.getOrNull()
                    ?: return@withLock null
                val projectDir = resolveProjectDir(projectId) ?: return@withLock null
                val target = resolveSafeChild(projectDir, safePath) ?: return@withLock null
                if (!target.exists() || !target.isFile) return@withLock null
                CodeFile(
                    projectId = projectId,
                    path = safePath,
                    content = target.readText(Charsets.UTF_8),
                    language = HtmlPreviewBundler.detectLanguage(safePath),
                    updatedAtMs = target.lastModified()
                )
            }
        }

    override suspend fun writeFile(
        projectId: String,
        path: String,
        content: String,
        language: String?
    ): CodeFile = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            val safePath = HtmlPreviewBundler.sanitizePath(path)
            val projectDir = resolveProjectDir(projectId)
                ?: throw IllegalArgumentException("Invalid project id: $projectId")
            if (!projectDir.exists()) {
                throw IllegalArgumentException("Project not found: $projectId")
            }

            val target = resolveSafeChild(projectDir, safePath)
                ?: throw IllegalArgumentException("Unsafe file path: $path")
            target.parentFile?.mkdirs()
            target.writeText(content, Charsets.UTF_8)

            val now = System.currentTimeMillis()
            readProjectManifestLocked(projectId)?.let { manifest ->
                val updatedManifest = manifest.copy(updatedAtMs = now)
                writeProjectManifestLocked(updatedManifest)
                if (_activeProject.value?.id == projectId) {
                    _activeProject.value = updatedManifest
                }
            }

            val codeFile = CodeFile(
                projectId = projectId,
                path = safePath,
                content = content,
                language = language?.takeIf { it.isNotBlank() }
                    ?: HtmlPreviewBundler.detectLanguage(safePath),
                updatedAtMs = now
            )

            _projects.value = loadAllProjectsLocked()
            if (_activeProject.value?.id == projectId) {
                _activeFiles.value = loadFilesLocked(projectId)
            }
            codeFile
        }
    }

    override suspend fun deleteFile(projectId: String, path: String): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val safePath = runCatching { HtmlPreviewBundler.sanitizePath(path) }.getOrNull()
                    ?: return@withLock false
                val projectDir = resolveProjectDir(projectId) ?: return@withLock false
                val target = resolveSafeChild(projectDir, safePath) ?: return@withLock false
                if (!target.exists() || !target.isFile) return@withLock false
                val deleted = target.delete()
                if (deleted) {
                    cleanEmptyParents(target.parentFile, projectDir)
                    readProjectManifestLocked(projectId)?.let { manifest ->
                        val updated = manifest.copy(updatedAtMs = System.currentTimeMillis())
                        writeProjectManifestLocked(updated)
                        if (_activeProject.value?.id == projectId) {
                            _activeProject.value = updated
                        }
                    }
                    _projects.value = loadAllProjectsLocked()
                    if (_activeProject.value?.id == projectId) {
                        _activeFiles.value = loadFilesLocked(projectId)
                    }
                }
                deleted
            }
        }

    override suspend fun buildPreviewHtml(projectId: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootAndSeedLocked()
            val manifest = readProjectManifestLocked(projectId)
                ?: return@withLock HtmlPreviewBundler.buildCodeOverviewHtml(
                    projectName = "Project not found",
                    description = "Could not load project '$projectId'.",
                    entryFile = "",
                    filesByPath = emptyMap(),
                    injectConsoleBridge = true
                )
            val files = loadFilesLocked(projectId)
            val filesByPath = files.associate { it.path to it.content }

            val entryPath = when {
                filesByPath.containsKey(manifest.entryFile) -> manifest.entryFile
                filesByPath.containsKey("index.html") -> "index.html"
                else -> files.firstOrNull { it.path.endsWith(".html", ignoreCase = true) }?.path
                    ?: manifest.entryFile
            }

            if (entryPath.endsWith(".html", ignoreCase = true) ||
                entryPath.endsWith(".htm", ignoreCase = true)
            ) {
                val entryHtml = filesByPath[entryPath].orEmpty()
                HtmlPreviewBundler.bundle(
                    entryHtml = entryHtml,
                    filesByPath = filesByPath,
                    injectConsoleBridge = true
                )
            } else {
                HtmlPreviewBundler.buildCodeOverviewHtml(
                    projectName = manifest.name,
                    description = manifest.description,
                    entryFile = entryPath,
                    filesByPath = filesByPath,
                    injectConsoleBridge = true
                )
            }
        }
    }

    override suspend fun exportProjectZip(projectId: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureRootAndSeedLocked()
                val manifest = readProjectManifestLocked(projectId)
                    ?: return@withLock ToolExecutionResult(
                        callId = "studio_export_zip",
                        toolName = "studio_export_zip",
                        success = false,
                        error = "Project not found: $projectId"
                    )
                val projectDir = resolveProjectDir(projectId)
                    ?: return@withLock ToolExecutionResult(
                        callId = "studio_export_zip",
                        toolName = "studio_export_zip",
                        success = false,
                        error = "Invalid project directory for: $projectId"
                    )

                try {
                    if (!exportsDir.exists()) exportsDir.mkdirs()
                    val safeName = HtmlPreviewBundler.sanitizeFileName(manifest.name, projectId)
                    val zipFile = File(exportsDir, "$safeName.zip")
                    if (zipFile.exists()) zipFile.delete()

                    val files = collectProjectFiles(projectDir, includeManifest = true)
                    ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                        for (file in files) {
                            val relPath = file.relativeTo(projectDir).path.replace('\\', '/')
                            zos.putNextEntry(ZipEntry(relPath))
                            file.inputStream().use { input -> input.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }

                    val uri: Uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        zipFile
                    )

                    ToolExecutionResult(
                        callId = "studio_export_zip",
                        toolName = "studio_export_zip",
                        success = true,
                        output = "Exported ${files.size} files to ${zipFile.name} (${zipFile.length()} bytes).",
                        artifacts = mapOf(
                            "uri" to uri.toString(),
                            "path" to zipFile.absolutePath,
                            "fileName" to zipFile.name,
                            "sizeBytes" to zipFile.length().toString(),
                            "projectName" to manifest.name
                        )
                    )
                } catch (e: Exception) {
                    ToolExecutionResult(
                        callId = "studio_export_zip",
                        toolName = "studio_export_zip",
                        success = false,
                        error = "ZIP export failed: ${e.message ?: "unknown error"}"
                    )
                }
            }
        }

    override suspend fun generateStarterFiles(
        templateType: String,
        projectName: String
    ): List<Pair<String, String>> = CodeTemplates.generate(templateType, projectName)

    /**
     * Builds an Android share sheet [Intent] for the exported ZIP archive of [projectId].
     */
    suspend fun createShareIntent(projectId: String): Intent? {
        val result = exportProjectZip(projectId)
        if (!result.success) return null
        val uriString = result.artifacts["uri"] ?: return null
        val projectName = result.artifacts["projectName"] ?: "Ansu Studio Project"
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
            putExtra(Intent.EXTRA_SUBJECT, projectName)
            putExtra(Intent.EXTRA_TEXT, "Project '$projectName' built with Ansu AI Studio.")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(share, "Share $projectName ZIP").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Builds a Termux RUN_COMMAND intent to run the project (e.g., Python CLI or static HTTP server).
     * Requires the user to have Termux installed with external apps enabled.
     */
    suspend fun createTermuxRunIntent(projectId: String): Intent {
        val command = buildTermuxCommand(projectId)
        return Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
        }
    }

    suspend fun buildTermuxCommand(projectId: String): String = withContext(Dispatchers.IO) {
        val manifest = mutex.withLock { readProjectManifestLocked(projectId) }
        val safeName = HtmlPreviewBundler.sanitizeFileName(manifest?.name ?: projectId)
        when {
            manifest?.entryFile?.endsWith(".py", ignoreCase = true) == true ->
                "echo 'Unzip $safeName.zip and run: python3 ${manifest.entryFile}'"
            manifest?.entryFile?.endsWith(".kt", ignoreCase = true) == true ->
                "echo 'Export $safeName.zip into Android Studio to build Compose app.'"
            else ->
                "echo 'Unzip $safeName.zip and run: python3 -m http.server 8080'"
        }
    }

    private fun ensureRootAndSeedLocked() {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
        if (seeded) return
        seeded = true
        if (loadAllProjectsLocked().isEmpty()) {
            createProjectLocked(
                name = STARTER_PROJECT_NAME,
                templateType = "canvas_game",
                description = "Playable 60fps HTML5 Canvas arcade game built right inside Ansu AI Studio."
            )
        }
    }

    private fun createProjectLocked(
        name: String,
        templateType: String,
        description: String
    ): CodeProject {
        val spec = CodeTemplates.findTemplate(templateType)
        val cleanName = name.trim().ifEmpty { spec.displayName }
        val slug = HtmlPreviewBundler.sanitizeFileName(cleanName, spec.id)
        val shortId = UUID.randomUUID().toString().take(6)
        val projectId = "$slug-$shortId"
        val now = System.currentTimeMillis()

        val project = CodeProject(
            id = projectId,
            name = cleanName,
            templateType = spec.id,
            description = description.ifBlank { spec.description },
            entryFile = spec.entryFile,
            updatedAtMs = now
        )

        val dir = File(rootDir, projectId)
        dir.mkdirs()
        writeProjectManifestLocked(project)

        val starterFiles = CodeTemplates.generate(spec.id, cleanName)
        for ((path, content) in starterFiles) {
            val safePath = HtmlPreviewBundler.sanitizePath(path)
            val file = resolveSafeChild(dir, safePath) ?: continue
            file.parentFile?.mkdirs()
            file.writeText(content, Charsets.UTF_8)
        }
        return project
    }

    private fun loadAllProjectsLocked(): List<CodeProject> {
        if (!rootDir.exists()) return emptyList()
        return rootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { readProjectManifestLocked(it.name) }
            ?.sortedByDescending { it.updatedAtMs }
            .orEmpty()
    }

    private fun loadFilesLocked(projectId: String): List<CodeFile> {
        val dir = resolveProjectDir(projectId) ?: return emptyList()
        if (!dir.exists()) return emptyList()
        return collectProjectFiles(dir, includeManifest = false)
            .map { file ->
                val relPath = file.relativeTo(dir).path.replace('\\', '/')
                CodeFile(
                    projectId = projectId,
                    path = relPath,
                    content = file.readText(Charsets.UTF_8),
                    language = HtmlPreviewBundler.detectLanguage(relPath),
                    updatedAtMs = file.lastModified()
                )
            }
            .sortedBy { it.path.lowercase() }
    }

    private fun collectProjectFiles(projectDir: File, includeManifest: Boolean): List<File> {
        if (!projectDir.exists()) return emptyList()
        return projectDir.walkTopDown()
            .filter { it.isFile }
            .filter { includeManifest || it.name != MANIFEST_FILE_NAME }
            .filter { !it.name.startsWith(".") }
            .toList()
    }

    private fun readProjectManifestLocked(projectId: String): CodeProject? {
        val dir = resolveProjectDir(projectId) ?: return null
        val manifestFile = File(dir, MANIFEST_FILE_NAME)
        if (!manifestFile.exists() || !manifestFile.isFile) return null
        return runCatching {
            json.decodeFromString<CodeProject>(manifestFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeProjectManifestLocked(project: CodeProject) {
        val dir = resolveProjectDir(project.id) ?: return
        if (!dir.exists()) dir.mkdirs()
        File(dir, MANIFEST_FILE_NAME).writeText(json.encodeToString(project), Charsets.UTF_8)
    }

    private fun resolveProjectDir(projectId: String): File? {
        val trimmed = projectId.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            return null
        }
        val candidate = File(rootDir, trimmed)
        return if (candidate.canonicalPath.startsWith(rootDir.canonicalPath + File.separator)) {
            candidate
        } else {
            null
        }
    }

    private fun resolveSafeChild(projectDir: File, safeRelativePath: String): File? {
        val candidate = File(projectDir, safeRelativePath)
        val rootPrefix = projectDir.canonicalPath + File.separator
        return if (candidate.canonicalPath.startsWith(rootPrefix)) candidate else null
    }

    private fun cleanEmptyParents(start: File?, stopAt: File) {
        var current = start
        val stopCanonical = stopAt.canonicalPath
        while (current != null &&
            current.canonicalPath != stopCanonical &&
            current.canonicalPath.startsWith(stopCanonical + File.separator)
        ) {
            if (current.isDirectory && current.list().isNullOrEmpty()) {
                current.delete()
                current = current.parentFile
            } else {
                break
            }
        }
    }

    companion object {
        private const val STUDIO_DIR_NAME = "ansu_studio"
        private const val EXPORTS_DIR_NAME = "exports"
        private const val MANIFEST_FILE_NAME = "project.json"
        private const val MAX_CONSOLE_LOGS = 150
        private const val STARTER_PROJECT_NAME = "Neon Dodge Arcade"
    }
}
