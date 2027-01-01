package io.github.aixtin.nyral

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import io.github.aixtin.nyral.files.writeAttachmentAtomically

/** 附件实体 + meta 的同目录暂存、失败清理与同名覆盖回滚 */
class AttachmentAtomicWriteTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("nyral_attachment_test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun failedNewWriteLeavesNoFinalOrTemporaryFiles() {
        val target = File(dir, "new.bin")
        val meta = File(dir, "new.bin.meta.json")
        assertThrows(IOException::class.java) {
            writeAttachmentAtomically(target, meta, "new-meta") { out ->
                out.write("partial".toByteArray())
                throw IOException("模拟流中断")
            }
        }
        assertFalse(target.exists())
        assertFalse(meta.exists())
        assertTrue(dir.list().isNullOrEmpty())
    }

    @Test
    fun failedOverwriteKeepsPreviousEntityAndMeta() {
        val target = File(dir, "artifact.txt").apply { writeText("old-entity") }
        val meta = File(dir, "artifact.txt.meta.json").apply { writeText("old-meta") }
        assertThrows(IOException::class.java) {
            writeAttachmentAtomically(target, meta, "new-meta") { out ->
                out.write("new-partial".toByteArray())
                throw IOException("模拟流中断")
            }
        }
        assertEquals("old-entity", target.readText())
        assertEquals("old-meta", meta.readText())
        assertEquals(setOf(target.name, meta.name), dir.list().orEmpty().toSet())
    }

    @Test
    fun successfulOverwriteCommitsEntityAndMetaWithoutLeftovers() {
        val target = File(dir, "artifact.txt").apply { writeText("old-entity") }
        val meta = File(dir, "artifact.txt.meta.json").apply { writeText("old-meta") }
        writeAttachmentAtomically(target, meta, "new-meta") { out ->
            out.write("new-".toByteArray())
            out.write("entity".toByteArray())
        }
        assertEquals("new-entity", target.readText())
        assertEquals("new-meta", meta.readText())
        assertEquals(setOf(target.name, meta.name), dir.list().orEmpty().toSet())
    }
}
