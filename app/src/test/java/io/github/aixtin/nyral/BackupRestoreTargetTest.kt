package io.github.aixtin.nyral

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import io.github.aixtin.nyral.files.BackupManager

/** 备份恢复路径预检: 所有检查均基于 canonicalPath, 不依赖原始字符串前缀 */
class BackupRestoreTargetTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("nyral_restore_test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun nestedTargetStaysInsideCanonicalRoot() {
        val root = File(dir, "files")
        val target = BackupManager.resolveRestoreTarget(root, "nested/note.txt")
        assertEquals(File(root.canonicalFile, "nested/note.txt").path, target.path)
    }

    @Test
    fun parentAbsoluteAndRootTargetsAreRejected() {
        val root = File(dir, "databases").apply { mkdirs() }
        val attacks = listOf(
            "../outside.db",
            "nested/../../outside.db",
            "nested/../memory.db",
            ".",
            "nested/..",
            File(dir, "absolute.db").absolutePath
        )
        for (attack in attacks) {
            assertThrows("应拒绝越界路径: $attack", SecurityException::class.java) {
                BackupManager.resolveRestoreTarget(root, attack)
            }
        }
    }

    @Test
    fun siblingWithSameNamePrefixIsNotAccepted() {
        val root = File(dir, "shared_prefs").apply { mkdirs() }
        File(dir, "shared_prefs_evil").mkdirs()
        assertThrows(SecurityException::class.java) {
            BackupManager.resolveRestoreTarget(root, "../shared_prefs_evil/config.xml")
        }
    }

    @Test
    fun symlinkEscapeIsRejected() {
        val root = File(dir, "files").apply { mkdirs() }
        val outside = File(dir, "outside").apply { mkdirs() }
        Files.createSymbolicLink(File(root, "linked").toPath(), outside.toPath())
        assertThrows(SecurityException::class.java) {
            BackupManager.resolveRestoreTarget(root, "linked/payload.txt")
        }
    }
}
