package io.github.aixtin.nyral.files

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/**
 * PDFBox-Android 按页抽字(2026-12-29 atin 批准接入, Apache 2.0)。
 * 自研 PdfTextExtractor 从头扫描解压, 706 页书读第 600 页约 80 秒;
 * PDFBox 读 xref 索引直接跳到目标页。失败/空结果由调用方回落自研提取。
 */
object PdfBoxText {
    @Volatile private var inited = false

    /** 提取第 page 页(1-based)文本; 失败或无文本返回 null */
    fun extractPage(context: Context, file: File, page: Int): String? {
        return try {
            if (!inited) {
                synchronized(this) {
                    if (!inited) {
                        PDFBoxResourceLoader.init(context.applicationContext)
                        inited = true
                    }
                }
            }
            PDDocument.load(file).use { doc ->
                if (page < 1 || page > doc.numberOfPages) return null
                val stripper = PDFTextStripper()
                stripper.startPage = page
                stripper.endPage = page
                stripper.getText(doc)?.trim()?.takeIf { it.isNotBlank() }
            }
        } catch (e: Throwable) {
            null
        }
    }
}
