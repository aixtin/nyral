package io.github.aixtin.nyral

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.files.DocParseException
import io.github.aixtin.nyral.files.DocTextExtractor
import io.github.aixtin.nyral.files.MAX_EXPANDED_BYTES
import io.github.aixtin.nyral.files.extractPptx
import io.github.aixtin.nyral.files.gunzip
import io.github.aixtin.nyral.files.readBounded
import io.github.aixtin.nyral.files.readZipEntry
import io.github.aixtin.nyral.memory.update

class DocTextExtractBoundsTest {

    @Test
    fun boundedReadAcceptsExactLimitAndStopsOneByteBeyondIt() {
        val content = ByteArray(32) { it.toByte() }
        assertArrayEquals(content, readBounded(ByteArrayInputStream(content), 32, "test"))

        val input = EndlessInputStream()
        val error = assertThrows(DocParseException::class.java) {
            readBounded(input, 32, "test")
        }
        assertTrue(error.message!!.contains("超过"))
        assertEquals(33, input.produced)
    }

    @Test
    fun gzipAcceptsBoundaryAndRejectsActualOverflow() {
        val content = ByteArray(128) { 'a'.code.toByte() }
        val compressed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(content) }
        }.toByteArray()

        assertArrayEquals(content, gunzip(compressed, content.size.toLong()))
        assertThrows(DocParseException::class.java) {
            gunzip(compressed, content.size.toLong() - 1)
        }
    }

    @Test
    fun zipEntryChecksDeclaredAndActualSizes() {
        val target = "word/document.xml"
        val content = "<w:t>ok</w:t>".toByteArray()
        val zip = makeZip(listOf(target to content), stored = true)

        assertArrayEquals(content, readZipEntry(zip, target, content.size.toLong()))
        assertThrows(DocParseException::class.java) {
            readZipEntry(zip, target, content.size.toLong() - 1)
        }

        val forged = zip.copyOf()
        patchStoredEntryDeclaration(forged, MAX_EXPANDED_BYTES + 1)
        assertThrows(DocParseException::class.java) { readZipEntry(forged, target) }
        assertNull("现有 extract 应捕获 DocParseException", DocTextExtractor.extract("bomb.docx", forged))
    }

    @Test
    fun pptxSlidesShareOneExpansionBudget() {
        val slides = listOf(
            "ppt/slides/slide1.xml" to "<a:t>one</a:t>".toByteArray(),
            "ppt/slides/slide2.xml" to "<a:t>two</a:t>".toByteArray()
        )
        val zip = makeZip(slides)
        val total = slides.sumOf { it.second.size }.toLong()

        assertEquals("one\ntwo", extractPptx(zip, total))
        assertThrows(DocParseException::class.java) { extractPptx(zip, total - 1) }
    }

    private class EndlessInputStream : InputStream() {
        var produced = 0L

        override fun read(): Int {
            produced++
            return 0
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            b.fill(0, off, off + len)
            produced += len
            return len
        }
    }

    private fun makeZip(entries: List<Pair<String, ByteArray>>, stored: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                val entry = ZipEntry(name)
                if (stored) {
                    val checksum = CRC32().apply { update(content) }
                    entry.method = ZipEntry.STORED
                    entry.size = content.size.toLong()
                    entry.compressedSize = content.size.toLong()
                    entry.crc = checksum.value
                }
                zip.putNextEntry(entry)
                zip.write(content)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 小 STORED entry 的本地头同时伪造 compressed/uncompressed size，读取正文前即可识别。 */
    private fun patchStoredEntryDeclaration(zip: ByteArray, declaredSize: Long) {
        check(zip.take(4) == listOf(0x50.toByte(), 0x4b.toByte(), 0x03.toByte(), 0x04.toByte()))
        writeLittleEndian(zip, 18, declaredSize)
        writeLittleEndian(zip, 22, declaredSize)
    }

    private fun writeLittleEndian(target: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 4) target[offset + i] = (value ushr (i * 8)).toByte()
    }
}
