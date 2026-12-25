package com.ansu.ai.files

import java.io.File

/**
 * Pure-Kotlin path validation guard ensuring all workspace file operations stay strictly
 * contained inside the designated root directory.
 */
object FileManagerPathGuard {

    private val WINDOWS_DRIVE_REGEX = Regex("""^[a-zA-Z]:([/\\]|$)""")

    /**
     * Normalizes a user- or AI-provided relative workspace path.
     *
     * Returns `""` for the workspace root (`""`, `"."`, or `"./"`).
     * Throws [SecurityException] for absolute paths, drive prefixes, null bytes, or `..` segments.
     */
    fun sanitizeRelativePath(path: String): String {
        if (path.contains('\u0000')) {
            throw SecurityException("Path contains invalid null byte.")
        }

        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "./" || trimmed == ".\\") {
            return ""
        }

        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || WINDOWS_DRIVE_REGEX.containsMatchIn(trimmed)) {
            throw SecurityException("Absolute paths are not allowed: $path")
        }

        val normalized = trimmed.replace('\\', '/')
        val segments = normalized.split('/')
        val cleanSegments = mutableListOf<String>()

        for (rawSegment in segments) {
            val seg = rawSegment.trim()
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                throw SecurityException("Path traversal ('..') is not allowed: $path")
            }
            cleanSegments.add(seg)
        }

        return cleanSegments.joinToString("/")
    }

    /**
     * Resolves [relativePath] strictly within [rootDir]'s canonical path.
     * Throws [SecurityException] if the path is invalid or escapes [rootDir] (including via symlinks).
     */
    fun resolveSafe(rootDir: File, relativePath: String): File {
        val canonicalRoot = rootDir.canonicalFile
        val clean = sanitizeRelativePath(relativePath)
        if (clean.isEmpty()) {
            return canonicalRoot
        }

        val candidate = File(canonicalRoot, clean).canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        if (candidate.path != canonicalRoot.path && !candidate.path.startsWith(rootPrefix)) {
            throw SecurityException("Resolved path escapes workspace root: $relativePath")
        }
        return candidate
    }
}
