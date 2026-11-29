package io.github.aixtin.nyral

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import java.io.File
import java.io.FileInputStream

/**
 * 通用文档文本提取器(零依赖, 本地解析, 不接第三方服务):
 * 按扩展名分发, 从常见办公/文档/压缩包中提取纯文本, 供模型读取。
 * 支持: 纯文本(txt/md/代码/json/csv 等)、PDF、Word(docx)、Excel(xlsx)、
 *       PPT(pptx)、压缩包(zip / tar / tar.gz / gz / 7z / rar)。
 * 提取失败或内容为空返回 null, 由调用方降级为普通附件。
 */
object DocTextExtractor {

    internal const val MAX_TEXT = 8000

    internal val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "log", "json", "csv", "xml", "html", "htm",
        "yaml", "yml", "ini", "conf", "cfg", "properties", "toml", "rst",
        "java", "kt", "kts", "py", "js", "ts", "tsx", "jsx", "vue", "c", "h",
        "cpp", "hpp", "go", "rs", "sh", "bat", "ps1", "sql", "gradle", "rb", "php"
    )

    fun extract(name: String, data: ByteArray): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return try {
            when (ext) {
                "pdf" -> PdfTextExtractor.extract(data, MAX_TEXT).ifBlank { null }
                "docx" -> extractDocx(data)
                "xlsx", "xlsm" -> extractXlsx(data)
                "pptx" -> extractPptx(data)
                "zip" -> extractZip(data)
                "tar" -> parseTarText(data)
                "tgz" -> parseTarText(gunzip(data) ?: return null)
                "gz" -> decodeText(gunzip(data) ?: return null)
                "7z" -> extract7z(data)
                "rar" -> extractRar(data)
                else -> if (ext in TEXT_EXTS) decodeText(data) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun extractFromFile(name: String, f: File): String? = archiveExtractFromFile(name, f)
}
