package io.github.aixtin.nyral

import io.github.aixtin.nyral.render.MarkdownSegment
import io.github.aixtin.nyral.render.SegmentSplitter
import io.github.aixtin.nyral.render.InlineMath
import io.github.aixtin.nyral.render.DocCard
import io.github.aixtin.nyral.render.WebCardSnapshot
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.browser.browserCapsuleLabel

class WebCardSegmentTest {
    private val parser: Parser = Parser.builder()
        .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
        .extensions(listOf(TablesExtension.create())).build()

    @Test fun `作品卡围栏切成Web段`() {
        val segs = SegmentSplitter.split(parser, "看这个:\n```nyral-web works/sky.html l\n```\n好玩吧")
        val web = segs.filterIsInstance<MarkdownSegment.Web>().single()
        assertEquals("works/sky.html", web.path); assertEquals(240, web.heightDp)
        assertTrue(!web.pending)
    }

    @Test fun `流式未闭合先占位`() {
        val segs = SegmentSplitter.split(parser, "```nyral-web cat.html")
        val web = segs.filterIsInstance<MarkdownSegment.Web>().single()
        assertEquals("works/cat.html", web.path); assertTrue(web.pending)
    }

    @Test fun `外链与穿越拒绝`() {
        assertNull(SegmentSplitter.normalizeWebPath("https://example.com/x.html"))
        assertNull(SegmentSplitter.normalizeWebPath("../secret.html"))
        assertNull(SegmentSplitter.normalizeWebPath("/etc/passwd.html"))
    }

    @Test fun `公式切成Math段`() {
        val segs = SegmentSplitter.split(parser, "高斯积分:\n$$\\int_{-\\infty}^{\\infty} e^{-x^2}\\,dx = \\sqrt{\\pi}$$\n就是它")
        val math = segs.filterIsInstance<MarkdownSegment.Math>().single()
        assertTrue(math.latex.contains("\\sqrt"))
    }


    @Test fun `卡片默认小预览高度`() {
        val web = SegmentSplitter.split(parser, "```nyral-web works/sky.html\n```")
            .filterIsInstance<MarkdownSegment.Web>().single()
        assertEquals(180, web.heightDp)
    }

    @Test fun `公式挤在文字同行也切Math段`() {
        val segs = SegmentSplitter.split(parser, "结果是 $$\\sqrt{\\pi}$$ 就是它")
        val math = segs.filterIsInstance<MarkdownSegment.Math>().single()
        assertTrue(math.latex.contains("sqrt"))
    }

    @Test fun `裸LaTeX一行认公式`() {
        val segs = SegmentSplitter.split(parser, "\\int_{-\\infty}^{\\infty} e^{-x^2}\\,dx = \\sqrt{\\pi}")
        assertEquals(1, segs.filterIsInstance<MarkdownSegment.Math>().size)
        assertFalse(SegmentSplitter.isBareLatexLine("\\int 这是中文说明 {x}"))
    }

    @Test fun `外部网页围栏切成外部Web段`() {
        val segs = SegmentSplitter.split(parser, "看这个站:\n```nyral-web https://example.com/a?b=1 s\n```")
        val web = segs.filterIsInstance<MarkdownSegment.Web>().single()
        assertTrue(web.external); assertEquals("https://example.com/a?b=1", web.path)
        assertEquals(120, web.heightDp); assertTrue(!web.pending)
    }

    @Test fun `外部卡只认http完整网址`() {
        assertEquals("https://example.com", SegmentSplitter.normalizeExternalUrl("https://example.com"))
        assertNull(SegmentSplitter.normalizeExternalUrl("javascript:alert(1)"))
        assertNull(SegmentSplitter.normalizeExternalUrl("intent://example.com"))
        assertNull(SegmentSplitter.normalizeExternalUrl("file:///etc/passwd"))
        // 带账号密码的网址会把凭证写进聊天历史, 拒绝
        assertNull(SegmentSplitter.normalizeExternalUrl("https://user:pass@example.com/"))
        assertNull(SegmentSplitter.normalizeExternalUrl("https://localhost:8080/"))
        // 内部拦截域名不许借外部卡读工作目录
        assertNull(SegmentSplitter.normalizeExternalUrl("https://works.local/sky.html"))
        // 本地作品仍走 works 路, 不被外部路吞掉
        assertEquals("works/sky.html" to false, SegmentSplitter.normalizeWebTarget("sky.html"))
    }

    @Test fun `截图缓存键区分目标高度与种类`() {
        val a = MarkdownSegment.Web("works/sky.html", 180)
        val b = MarkdownSegment.Web("works/sky.html", 240)
        val c = MarkdownSegment.Web("https://example.com", 180, external = true)
        assertTrue(WebCardSnapshot.snapshotKey(a) != WebCardSnapshot.snapshotKey(b))
        assertTrue(WebCardSnapshot.snapshotKey(a) != WebCardSnapshot.snapshotKey(c))
        assertEquals(WebCardSnapshot.snapshotKey(a),
            WebCardSnapshot.snapshotKey(MarkdownSegment.Web("works/sky.html", 180, pending = true)))
    }

    @Test fun `胶囊文案带域名`() {
        assertEquals("浏览器 · example.com", browserCapsuleLabel("https://example.com/a"))
        assertEquals("浏览器", browserCapsuleLabel(""))
        assertEquals("浏览器", browserCapsuleLabel("about:blank"))
    }

    @Test fun `行内公式认公式不认钱`() {
        val hits = InlineMath.find("结果是 \$\\sqrt{\\pi}\$, 还有 \$e^{i\\pi} + 1 = 0\$ 和 \$x\$")
        assertEquals(3, hits.size)
        assertTrue(InlineMath.find("花了 \$5 and \$10 块").isEmpty())
        assertTrue(InlineMath.find("价格 \$100").isEmpty())
        assertTrue(InlineMath.find("转义 \\\$x\\\$ 不算").isEmpty())
    }

    @Test fun `文档音频暗号卡认扩展名`() {
        for (f in listOf("a.pdf", "a.txt", "a.md", "a.docx", "a.xlsx", "a.pptx",
            "a.mp3", "a.wav", "a.m4a", "a.doc", "a.zip", "a.apk", "a.csv", "a.json", "a.7z")) {
            assertEquals("works/$f", SegmentSplitter.normalizeWebPath(f))
        }
        assertNull(SegmentSplitter.normalizeWebPath("a.exe"))
        val web = SegmentSplitter.split(parser, "看文档:\n```nyral-web works/报告.pdf\n```")
            .filterIsInstance<MarkdownSegment.Web>().single()
        assertEquals("works/报告.pdf", web.path)
    }

    @Test fun `MD预览转义且渲染标题粗体`() {
        val html = DocCard.mdToHtml("# 标题\n\n正文 **粗** 与 <script>alert(1)</script>\n\n- 一\n- 二")
        assertTrue(html.contains("<h1>标题</h1>"))
        assertTrue(html.contains("<b>粗</b>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("<li>一</li>"))
    }

    @Test fun `文档页文件名转义与音频页`() {
        val html = DocCard.textHtml("<b>x</b>.txt", "txt", "a<b", truncated = false)
        assertTrue(html.contains("&lt;b&gt;x&lt;/b&gt;.txt"))
        assertTrue(html.contains("a&lt;b"))
        val audio = DocCard.audioHtml("歌.mp3", "歌.mp3")
        assertTrue(audio.contains("<audio controls"))
        assertTrue(audio.contains("%E6%AD%8C.mp3"))
        val pdf = DocCard.pdfHtml("a.pdf", "a".repeat(64), 3)
        assertTrue(pdf.contains("__pdfpage__/" + "a".repeat(64) + ".pdf?page=0"))
        assertTrue(pdf.contains("1 / 3"))
    }

    @Test fun `Zip清单页转义与大小`() {
        val html = DocCard.listingHtml("x.zip", "zip",
            listOf("<b>a</b>.txt" to 2048L, "dir/b.bin" to -1L), 500, "共 500 个文件")
        assertTrue(html.contains("&lt;b&gt;a&lt;/b&gt;.txt"))
        assertTrue(html.contains("2.0 KB"))
        assertTrue(html.contains("只列前 2 个"))
        assertEquals("1.0 MB", DocCard.formatSize(1024 * 1024))
    }
}
