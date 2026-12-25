package com.ansu.ai.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FileManagerTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeRelativePathNormalizesValidPaths() {
        assertEquals("", FileManagerPathGuard.sanitizeRelativePath(""))
        assertEquals("", FileManagerPathGuard.sanitizeRelativePath("   "))
        assertEquals("", FileManagerPathGuard.sanitizeRelativePath("."))
        assertEquals("", FileManagerPathGuard.sanitizeRelativePath("./"))
        assertEquals("notes/todo.txt", FileManagerPathGuard.sanitizeRelativePath("./notes//todo.txt"))
        assertEquals("docs/nested/a.md", FileManagerPathGuard.sanitizeRelativePath("""docs\nested\a.md"""))
        assertEquals("folder/file.txt", FileManagerPathGuard.sanitizeRelativePath("folder/./file.txt"))
    }

    @Test
    fun sanitizeRelativePathRejectsTraversalAbsoluteAndNullBytes() {
        val badInputs = listOf(
            "..",
            "../secret.txt",
            "notes/../../secret.txt",
            """..\secret.txt""",
            "/etc/passwd",
            """\Windows\System32""",
            "C:\\Windows\\System32",
            "notes/bad\u0000.txt"
        )

        for (bad in badInputs) {
            val result = runCatching { FileManagerPathGuard.sanitizeRelativePath(bad) }
            assertTrue(
                "Expected SecurityException for path: '$bad'",
                result.exceptionOrNull() is SecurityException
            )
        }
    }

    @Test
    fun resolveSafeAllowsRootAndNestedPaths() {
        val root = tempFolder.newFolder("ansu_workspace").canonicalFile

        val resolvedRoot = FileManagerPathGuard.resolveSafe(root, "")
        assertEquals(root.path, resolvedRoot.path)

        val resolvedNested = FileManagerPathGuard.resolveSafe(root, "notes/daily/today.txt")
        assertEquals(File(root, "notes/daily/today.txt").canonicalPath, resolvedNested.path)
        assertTrue(resolvedNested.path.startsWith(root.path + File.separator))
    }

    @Test
    fun resolveSafeBlocksTraversalAndAbsolutePaths() {
        val root = tempFolder.newFolder("workspace").canonicalFile
        tempFolder.newFolder("workspace_other")

        val attacks = listOf(
            "../workspace_other/secret.txt",
            "../outside.txt",
            "a/b/../../../outside.txt",
            "/etc/hosts",
            "valid.txt\u0000.png"
        )

        for (attack in attacks) {
            val result = runCatching { FileManagerPathGuard.resolveSafe(root, attack) }
            assertTrue(
                "Expected SecurityException for attack path: '$attack'",
                result.exceptionOrNull() is SecurityException
            )
        }
    }

    @Test
    fun resolveSafeBlocksSymlinkEscapeWhenSupported() {
        val root = tempFolder.newFolder("ws_root").canonicalFile
        val outside = tempFolder.newFile("secret_outside.txt")
        outside.writeText("top secret")

        val link = File(root, "evil_link.txt")
        val linkCreated = runCatching {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        }.isSuccess

        if (!linkCreated) return

        val result = runCatching { FileManagerPathGuard.resolveSafe(root, "evil_link.txt") }
        assertTrue(
            "Expected SecurityException for symlink escaping rootDir",
            result.exceptionOrNull() is SecurityException
        )
    }
}
