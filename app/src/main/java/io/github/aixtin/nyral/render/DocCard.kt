package io.github.aixtin.nyral.render
import io.github.aixtin.nyral.files.DocTextExtractor
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.update.markdown

/**
 * 文档/音频暗号卡(2026-12-27 atin: 文档不能正常, PDF/TXT/MD/音频/
 * Word 都要): 与作品/图片/视频同一暗号通道, 气泡静止截图预览、
 * 双击全屏。做法是把文件包成一层极简本地页喂给卡片 WebView——
 * 不引第三方库: PDF 用系统 PdfRenderer 逐页出图(见 WebCardSnapshot
 * 的 __pdfpage__ 拦截), docx/xlsx/pptx 用现成 DocTextExtractor
 * 抽文本(零依赖自研解析, 许可证无忧), TXT/MD 本地解码渲染,
 * 音频用 WebView 自带 <audio> 播放器。旧版 .doc/.xls/.ppt 是二进制
 * 格式抽不出文本, 明说不支持不装死。
 * 安全: 文件内容一律转义后进页面, MD 里的链接只留文字不给跳转,
 * 页面无 JS 桥, 批准不了门禁(同其他卡片铁律)。
 */
internal object DocCard {

    val TEXT_EXTS = setOf("txt", "md", "markdown", "log", "csv", "json", "xml",
        "yaml", "yml", "ini", "toml", "properties", "kt", "java", "py", "js", "ts",
        "css", "sh", "sql", "gradle", "rb", "php", "c", "cpp", "h", "go", "rs")
    val OFFICE_EXTS = setOf("docx", "xlsx", "xlsm", "pptx")
    val OLD_OFFICE_EXTS = setOf("doc", "xls", "ppt")
    val AUDIO_EXTS = setOf("mp3", "wav", "m4a", "ogg", "oga", "flac", "aac", "opus")
    /** 压缩包/APK 只做清单预览, 绝不解包执行/安装 */
    val ARCHIVE_EXTS = setOf("zip", "apk", "jar", "7z", "rar", "tar", "tgz", "gz")
    val ALL_EXTS = TEXT_EXTS + OFFICE_EXTS + OLD_OFFICE_EXTS + AUDIO_EXTS + ARCHIVE_EXTS + "pdf"

    fun extOf(path: String): String = path.substringAfterLast('.', "").lowercase()
    fun isDocCard(path: String): Boolean = extOf(path) in ALL_EXTS

    internal fun escapeHtml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** 路径段百分号编码(中文文件名进 URL 不乱码), 保留斜杠分段 */
    internal fun encodePath(rel: String): String = rel.split('/').joinToString("/") { seg ->
        seg.toByteArray(Charsets.UTF_8).joinToString("") { b ->
            val c = b.toInt() and 0xFF
            if (c in 0x41..0x5A || c in 0x61..0x7A || c in 0x30..0x39 ||
                c == 0x2D || c == 0x5F || c == 0x2E || c == 0x7E) c.toChar().toString()
            else "%%%02X".format(c)
        }
    }

    private val HEAD = "<meta charset=utf-8>" +
        "<meta name=viewport content='width=device-width,initial-scale=1'>" +
        "<style>*{box-sizing:border-box}html,body{margin:0;padding:0;background:#faf9fc;color:#26232e;" +
        "max-width:100vw;overflow-x:hidden;" +
        "font-family:sans-serif;-webkit-text-size-adjust:100%}" +
        ".bar{position:sticky;top:0;background:rgba(250,249,252,.94);padding:10px 14px;" +
        "border-bottom:1px solid #e6e2f2;font-size:13px;color:#6b6580;" +
        "white-space:nowrap;overflow:hidden;text-overflow:ellipsis}" +
        ".bar b{color:#4c3fa3}.badge{display:inline-block;background:#e9e4fb;color:#4c3fa3;" +
        "border-radius:999px;padding:1px 8px;margin-right:8px;font-size:11px;font-weight:700}" +
        "article{padding:16px 20px 40px;font-size:16px;line-height:1.75;word-break:break-word;" +
        "overflow-wrap:anywhere}article p,article li{overflow-wrap:anywhere}" +
        "article img{max-width:100%;height:auto}" +
        "article h1{font-size:24px;line-height:1.35}article h2{font-size:20px}" +
        "article h3{font-size:17px}article pre{background:#f0edf9;border-radius:10px;" +
        "padding:12px;overflow-x:hidden;white-space:pre-wrap;overflow-wrap:anywhere;" +
        "font-size:13px;line-height:1.55}" +
        "article code{background:#f0edf9;border-radius:5px;padding:1px 5px;font-size:14px}" +
        "article pre code{background:none;padding:0}" +
        "article blockquote{margin:12px 0;padding:4px 14px;border-left:3px solid #b7a8ef;color:#5c5670}" +
        "article hr{border:none;border-top:1px solid #e6e2f2;margin:22px 0}" +
        ".foot{padding:0 18px 34px;font-size:12px;color:#9892ad}</style>"

    private fun bar(name: String, badge: String): String =
        "<div class=bar><span class=badge>${escapeHtml(badge)}</span><b>${escapeHtml(name)}</b></div>"

    /** TXT/MD/docx 等文本预览页: MD 走轻量渲染, 其余保留换行原样排 */
    fun textHtml(name: String, ext: String, text: String, truncated: Boolean): String {
        val badge = when (ext) {
            "md", "markdown" -> "MD"; "docx" -> "Word"; "xlsx", "xlsm" -> "Excel"
            "pptx" -> "PPT"; "csv" -> "表格"; "json" -> "JSON"; else -> "文本"
        }
        val body = if (ext == "md" || ext == "markdown") mdToHtml(text)
            else "<article style='white-space:pre-wrap'>${escapeHtml(text)}</article>"
        val foot = if (truncated)
            "<div class=foot>预览只显示开头一部分, 全文在 works/ 里的原文件。</div>" else ""
        return HEAD + bar(name, badge) + body + foot
    }

    fun unsupportedHtml(name: String, ext: String): String = HEAD + bar(name, ext.uppercase()) +
        "<article><p>这是旧版 Office 二进制格式（.${escapeHtml(ext)}），" +
        "暂时预览不了。</p><p>转成 .docx / .xlsx / .pptx 再丢进来就能看，" +
        "原文件在 works/ 里没丢。</p></article>"

    fun tooLargeHtml(name: String): String = HEAD + bar(name, "文件") +
        "<article><p>这个文件太大了，卡片预览不硬扛。</p>" +
        "<p>原文件在 works/ 里，可以用其他应用打开。</p></article>"

    /** 目标文件不在工作目录里(2027-01-01): 明说找不到, 不许静默白条——
     *  她借本机接口生图后落盘位置与暗号写法对不上时, 使用者至少看得见
     *  是哪一份丢了, 她也能照着路径把文件挪进 works/ 重发。 */
    fun missingHtml(name: String, path: String): String = HEAD + bar(name, "找不到") +
        "<article><p>这一份不在工作目录里，卡片打不开。</p>" +
        "<p>暗号写的是 ${escapeHtml(path)}。文件要是还在手机上，" +
        "把它挪进 works/ 再发一次暗号就能看。</p></article>"

    /** 音频卡: 气泡截图是播放器样子, 全屏点播放才出声(手势门禁在 WebView 配置) */
    fun audioHtml(name: String, rel: String): String = HEAD +
        "<style>body{background:linear-gradient(150deg,#efeafd,#e3f0ff)}" +
        ".wrap{height:100vh;display:flex;flex-direction:column;align-items:center;" +
        "justify-content:center;gap:14px;padding:20px;box-sizing:border-box;text-align:center}" +
        ".disc{width:84px;height:84px;border-radius:50%;background:#4c3fa3;color:#fff;" +
        "font-size:38px;line-height:84px;box-shadow:0 10px 26px rgba(76,63,163,.35)}" +
        ".name{font-size:16px;font-weight:700;word-break:break-all}" +
        "audio{width:min(92vw,480px)}</style>" +
        "<div class=wrap><div class=disc>♪</div><div class=name>${escapeHtml(name)}</div>" +
        "<audio controls preload=metadata src=\"${encodePath(rel)}\"></audio>" +
        "<div style='font-size:12px;color:#6b6580'>双击全屏后点播放</div></div>"

    /**
     * PDF 卡: 首页图就是气泡截图, 全屏底部按钮翻页(左右滑也行)。
     * 页图走 works.local/__pdfpage__/<内容哈希>.pdf?page=N 拦截,
     * PdfRenderer 现渲染, 不把整本塞进页面。
     */
    fun pdfHtml(name: String, token: String, pageCount: Int): String = HEAD +
        "<style>body{background:#eceaf2}.page{display:block;width:100%;height:auto;" +
        "background:#fff;box-shadow:0 2px 14px rgba(30,25,60,.18)}" +
        ".nav{position:fixed;left:0;right:0;bottom:0;display:flex;align-items:center;" +
        "justify-content:center;gap:18px;padding:12px;background:rgba(250,249,252,.95);" +
        "border-top:1px solid #ddd7ee;font-size:14px}" +
        ".nav button{border:1px solid #cfc6ee;background:#fff;color:#4c3fa3;" +
        "border-radius:999px;padding:8px 22px;font-size:15px}" +
        ".nav button:disabled{opacity:.35}</style>" +
        bar(name, "PDF") +
        "<img class=page id=pg src=\"__pdfpage__/$token.pdf?page=0\">" +
        "<div style='height:74px'></div>" +
        "<div class=nav><button id=prev onclick='go(-1)'>上一页</button>" +
        "<span id=lab>1 / $pageCount</span>" +
        "<button id=next onclick='go(1)'>下一页</button></div>" +
        "<script>var p=0,total=$pageCount,base='__pdfpage__/$token.pdf?page=';" +
        "function go(d){p=Math.min(total-1,Math.max(0,p+d));" +
        "document.getElementById('pg').src=base+p;" +
        "document.getElementById('lab').textContent=(p+1)+' / '+total;" +
        "document.getElementById('prev').disabled=p<=0;" +
        "document.getElementById('next').disabled=p>=total-1;window.scrollTo(0,0);}" +
        "go(0);var tx=null;document.addEventListener('touchstart',function(e){" +
        "tx=e.touches[0].clientX;},{passive:true});" +
        "document.addEventListener('touchend',function(e){if(tx===null)return;" +
        "var dx=e.changedTouches[0].clientX-tx;tx=null;" +
        "if(dx<-60)go(1);else if(dx>60)go(-1);},{passive:true});</script>"


    internal fun formatSize(n: Long): String = when {
        n < 0 -> "—"
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
        else -> "%.1f MB".format(n / 1024.0 / 1024.0)
    }

    /** Zip/APK/Jar 清单页: 条目名+大小, APK 额外点名关键件。只看不装不解 */
    fun listingHtml(name: String, ext: String, entries: List<Pair<String, Long>>,
                    totalCount: Int, summary: String?): String {
        val badge = if (ext == "apk") "APK" else "压缩包"
        val rows = entries.joinToString("") { (n, sz) ->
            "<div class=row><span class=fn>${escapeHtml(n)}</span>" +
                "<span class=sz>${formatSize(sz)}</span></div>"
        }
        val more = if (totalCount > entries.size)
            "<div class=foot>共 $totalCount 个条目, 只列前 ${entries.size} 个。</div>" else ""
        val sum = if (summary.isNullOrBlank()) "" else
            "<div class=sum>${escapeHtml(summary)}</div>"
        return HEAD + bar(name, badge) +
            "<style>.row{display:flex;justify-content:space-between;gap:14px;" +
            "padding:7px 18px;border-bottom:1px solid #efeaf8;font-size:13px}" +
            ".fn{word-break:break-all}.sz{color:#9892ad;white-space:nowrap}" +
            ".sum{margin:14px 18px 6px;background:#efeafd;border-radius:12px;" +
            "padding:12px 14px;font-size:14px;line-height:1.7}</style>" +
            sum + rows + more +
            "<div class=foot>清单预览, 不解包不安装。原文件在 works/ 里。</div>"
    }

    /** 轻量 Markdown→HTML: 只做预览够用的(标题/粗斜/代码/列表/引用/分隔线),
     *  先转义再套标记, 原文里的 HTML 永远是文字不是代码 */
    internal fun mdToHtml(md: String): String {
        val out = StringBuilder("<article>")
        var inCode = false
        var inList = false
        fun closeList() { if (inList) { out.append("</ul>"); inList = false } }
        for (raw in md.lines()) {
            val line = raw.trimEnd()
            when {
                line.trimStart().startsWith("```") -> {
                    closeList()
                    out.append(if (inCode) "</code></pre>" else "<pre><code>")
                    inCode = !inCode
                }
                inCode -> out.append(escapeHtml(line)).append('\n')
                line.isBlank() -> { closeList() }
                else -> {
                    val t = line.trim()
                    val head = Regex("^(#{1,6})\\s+(.*)$").matchEntire(t)
                    val item = Regex("^[-*+]\\s+(.*)$").matchEntire(t)
                    val num = Regex("^\\d+[.、)]\\s+(.*)$").matchEntire(t)
                    when {
                        head != null -> {
                            closeList()
                            val lv = head.groupValues[1].length
                            out.append("<h$lv>").append(inline(head.groupValues[2])).append("</h$lv>")
                        }
                        t == "---" || t == "***" -> { closeList(); out.append("<hr>") }
                        t.startsWith(">") -> {
                            closeList()
                            out.append("<blockquote>").append(inline(t.removePrefix(">").trim()))
                                .append("</blockquote>")
                        }
                        item != null || num != null -> {
                            if (!inList) { out.append("<ul>"); inList = true }
                            out.append("<li>").append(inline((item ?: num)!!.groupValues[1])).append("</li>")
                        }
                        else -> { closeList(); out.append("<p>").append(inline(t)).append("</p>") }
                    }
                }
            }
        }
        if (inCode) out.append("</code></pre>")
        closeList()
        return out.append("</article>").toString()
    }

    private fun inline(s: String): String {
        var h = escapeHtml(s)
        // 链接只留文字: 预览页不给外跳, 防 MD 里塞钓鱼链接借卡片打开
        h = h.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
        h = h.replace(Regex("`([^`]+)`"), "<code>$1</code>")
        h = h.replace(Regex("\\*\\*([^*]+)\\*\\*"), "<b>$1</b>")
        h = h.replace(Regex("\\*([^*]+)\\*"), "<i>$1</i>")
        return h
    }
}
