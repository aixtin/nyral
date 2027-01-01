package io.github.aixtin.nyral.files

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import java.io.File
import java.io.FileInputStream
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.memory.count

/** DocTextExtractor 文本抽取组: docx/xlsx/pptx/zip/7z/rar/tar/gz 解包与正文提取。 */

/** 与附件 32 MiB 整读上限一致；gzip 总输出及单次 ZIP 文本抽取的合计展开量均受此限。 */
internal const val MAX_EXPANDED_BYTES = 32L * 1024 * 1024

internal class DocParseException(message: String) : Exception(message)

/** 最多保留 maxBytes 字节，再读 1 字节确认是否超限；绝不先无界读完再检查。 */
internal fun readBounded(input: InputStream, maxBytes: Long, label: String): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), maxBytes - total + 1).toInt())
        if (n < 0) break
        total += n
        if (total > maxBytes) throw DocParseException("$label 展开后超过 $maxBytes 字节上限")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun readZipEntryBounded(zip: ZipInputStream, entry: java.util.zip.ZipEntry, maxBytes: Long): ByteArray {
    if (entry.size > maxBytes) throw DocParseException("ZIP 条目 ${entry.name} 声明大小超过 $maxBytes 字节上限")
    return readBounded(zip, maxBytes, "ZIP 条目 ${entry.name}")
}

/** 纯文本解码: 去 BOM, 优先 UTF-8, 出现大量替换符则试 GBK, 截断到 limit */
internal fun decodeText(bytes: ByteArray, limit: Int = DocTextExtractor.MAX_TEXT): String? {
    var b = bytes
    if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) {
        b = b.copyOfRange(3, b.size)
    }
    var s = String(b, Charsets.UTF_8)
    if (s.count { it == '\uFFFD' } > s.length / 20) {
        try { s = String(b, java.nio.charset.Charset.forName("GBK")) } catch (e: Exception) { /* 保持原样 */ }
    }
    return s.trim().take(limit)
}

/** docx: 解 zip 取 word/document.xml, 按段落提取 <w:t> 文本 */
internal fun extractDocx(data: ByteArray): String? {
    val doc = readZipEntry(data, "word/document.xml") ?: return null
    val xml = String(doc, Charsets.UTF_8)
    val textRe = Regex("<w:t[^>]*>(.*?)</w:t>", RegexOption.DOT_MATCHES_ALL)
    val sb = StringBuilder()
    xml.split("</w:p>").forEach { para ->
        val t = textRe.findAll(para).joinToString(" ") { it.groupValues[1].trim() }
        if (t.isNotBlank()) sb.append(t).append('\n')
    }
    return sb.toString().trim().take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** xlsx: 解 zip 取 xl/sharedStrings.xml, 提取 <t> 文本 */
internal fun extractXlsx(data: ByteArray): String? {
    val ss = readZipEntry(data, "xl/sharedStrings.xml") ?: return null
    val xml = String(ss, Charsets.UTF_8)
    val textRe = Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
    val out = textRe.findAll(xml).joinToString(" ") { it.groupValues[1].trim() }
    return out.take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** pptx: 遍历 ppt/slides/slideN.xml 提取 <a:t> 文本 */
internal fun extractPptx(data: ByteArray, maxTotalExpandedBytes: Long = MAX_EXPANDED_BYTES): String? {
    val zip = ZipInputStream(ByteArrayInputStream(data))
    val sb = StringBuilder()
    val textRe = Regex("<a:t[^>]*>(.*?)</a:t>", RegexOption.DOT_MATCHES_ALL)
    var expandedTotal = 0L
    try {
        var e = zip.nextEntry
        while (e != null) {
            if (e.name.startsWith("ppt/slides/slide") && e.name.endsWith(".xml")) {
                val xmlBytes = readZipEntryBounded(zip, e, maxTotalExpandedBytes - expandedTotal)
                expandedTotal += xmlBytes.size
                val xml = String(xmlBytes, Charsets.UTF_8)
                val t = textRe.findAll(xml).joinToString(" ") { it.groupValues[1].trim() }
                if (t.isNotBlank()) sb.append(t).append('\n')
            }
            e = zip.nextEntry
        }
    } finally {
        zip.close()
    }
    return sb.toString().trim().take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** 7z: 遍历条目, 提取小文本文件内容(前 5 个), 其余计数 */
internal fun extract7z(data: ByteArray): String? {
    val sb = StringBuilder()
    var textCount = 0
    var otherCount = 0
    val tmp = File.createTempFile("cc7z", ".7z")
    try {
        tmp.writeBytes(data)
        val sevenZ = SevenZFile(tmp)
        try {
            var e: SevenZArchiveEntry? = sevenZ.nextEntry
            while (e != null) {
                if (!e.isDirectory) {
                    val inner = e.name
                    val iext = inner.substringAfterLast('.', "").lowercase()
                    if (iext in DocTextExtractor.TEXT_EXTS && e.size in 1..200_000) {
                        val buf = ByteArray(e.size.toInt())
                        var off = 0
                        while (off < buf.size) {
                            val n = sevenZ.read(buf, off, buf.size - off)
                            if (n < 0) break
                            off += n
                        }
                        val txt = decodeText(buf, 1500)
                        if (txt != null && txt.isNotBlank()) {
                            sb.append("── $inner\n$txt\n")
                            textCount++
                            if (textCount >= 5) break
                        }
                    } else {
                        otherCount++
                    }
                }
                e = sevenZ.nextEntry
            }
        } finally {
            sevenZ.close()
        }
    } catch (e: Exception) {
        return null
    } finally {
        tmp.delete()
    }
    val head = "【压缩包文件列表】含文本内容文件 $textCount 个, 其他文件/目录 $otherCount 个\n"
    return (head + sb.toString()).take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** rar: 遍历条目, 提取小文本文件内容(前 5 个), 其余计数 */
internal fun extractRar(data: ByteArray): String? {
    val sb = StringBuilder()
    var textCount = 0
    var otherCount = 0
    val tmp = File.createTempFile("ccrar", ".rar")
    try {
        tmp.writeBytes(data)
        val rar = Archive(FileInputStream(tmp))
        try {
            var e: FileHeader? = rar.nextFileHeader()
            while (e != null) {
                if (!e.isDirectory()) {
                    val inner = e.fileName.trim()
                    val iext = inner.substringAfterLast('.', "").lowercase()
                    if (iext in DocTextExtractor.TEXT_EXTS && e.fullUnpackSize in 1..200_000) {
                        val content = rar.getInputStream(e).readBytes()
                        val txt = decodeText(content, 1500)
                        if (txt != null && txt.isNotBlank()) {
                            sb.append("── $inner\n$txt\n")
                            textCount++
                            if (textCount >= 5) break
                        }
                    } else {
                        otherCount++
                    }
                }
                e = rar.nextFileHeader()
            }
        } finally {
            rar.close()
        }
    } catch (e: Exception) {
        return null
    } finally {
        tmp.delete()
    }
    val head = "【压缩包文件列表】含文本内容文件 $textCount 个, 其他文件/目录 $otherCount 个\n"
    return (head + sb.toString()).take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** zip: 列出清单 + 提取其中小文本文件内容(前 5 个), 其余计数 */
internal fun extractZip(data: ByteArray): String? {
    val zip = ZipInputStream(ByteArrayInputStream(data))
    val sb = StringBuilder()
    var textCount = 0
    var otherCount = 0
    var expandedTotal = 0L
    try {
        var e = zip.nextEntry
        while (e != null) {
            if (!e.isDirectory) {
                val inner = e.name
                val iext = inner.substringAfterLast('.', "").lowercase()
                if (iext in DocTextExtractor.TEXT_EXTS && e.size in 1..200_000) {
                    val content = readZipEntryBounded(zip, e, minOf(200_000L, MAX_EXPANDED_BYTES - expandedTotal))
                    expandedTotal += content.size
                    val txt = decodeText(content, 1500)
                    if (txt != null && txt.isNotBlank()) {
                        sb.append("── $inner\n$txt\n")
                        textCount++
                        if (textCount >= 5) break
                    }
                } else {
                    otherCount++
                }
            }
            e = zip.nextEntry
        }
    } finally {
        zip.close()
    }
    val head = "【压缩包文件列表】含文本内容文件 $textCount 个, 其他文件/目录 $otherCount 个\n"
    return (head + sb.toString()).take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

/** tar / tar.gz: 解析 tar 条目, 提取小文本文件内容(前 5 个), 其余计数 */
internal fun parseTarText(bytes: ByteArray): String? {
    val entries = mutableListOf<Pair<String, ByteArray>>()
    var off = 0
    while (off + 512 <= bytes.size) {
        val header = bytes.copyOfRange(off, off + 512)
        if (header.all { it == 0.toByte() }) break
        val name = String(header.copyOfRange(0, 100), Charsets.UTF_8).trimEnd('\u0000', ' ')
        val sizeStr = String(header.copyOfRange(124, 136), Charsets.US_ASCII).trimEnd('\u0000', ' ')
        val size = sizeStr.toLongOrNull(8) ?: 0
        val typeFlag = if (header.size > 156) header[156].toInt() else 0
        val dataStart = off + 512
        if (typeFlag != 5 && name.isNotBlank()) {
            val content = if (size > 0 && dataStart + size <= bytes.size)
                bytes.copyOfRange(dataStart, dataStart + size.toInt()) else ByteArray(0)
            entries.add(name to content)
        }
        val padded = size.toInt() + ((512 - (size % 512).toInt()) % 512)
        off = dataStart + padded
    }
    val sb = StringBuilder()
    var textCount = 0
    var otherCount = 0
    entries.forEach { (inner, content) ->
        val iext = inner.substringAfterLast('.', "").lowercase()
        if (iext in DocTextExtractor.TEXT_EXTS && content.size in 1..200_000) {
            val txt = decodeText(content, 1500)
            if (txt != null && txt.isNotBlank()) {
                sb.append("── $inner\n$txt\n")
                textCount++
            }
        } else {
            otherCount++
        }
    }
    val head = "【压缩包文件列表】含文本内容文件 $textCount 个, 其他文件/目录 $otherCount 个\n"
    return (head + sb.toString()).take(DocTextExtractor.MAX_TEXT).ifBlank { null }
}

internal fun gunzip(data: ByteArray, maxExpandedBytes: Long = MAX_EXPANDED_BYTES): ByteArray? {
    return try {
        GZIPInputStream(ByteArrayInputStream(data)).use { gz ->
            readBounded(gz, maxExpandedBytes, "gzip")
        }
    } catch (e: DocParseException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/** 解 zip 中指定条目为字节数组; 不存在返回 null */
internal fun readZipEntry(data: ByteArray, target: String, maxExpandedBytes: Long = MAX_EXPANDED_BYTES): ByteArray? {
    val zip = ZipInputStream(ByteArrayInputStream(data))
    try {
        var e = zip.nextEntry
        while (e != null) {
            if (e.name == target) {
                return readZipEntryBounded(zip, e, maxExpandedBytes)
            }
            e = zip.nextEntry
        }
    } finally {
        zip.close()
    }
    return null
}
