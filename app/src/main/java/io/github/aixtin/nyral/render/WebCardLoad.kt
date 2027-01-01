package io.github.aixtin.nyral.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.aixtin.nyral.files.DocTextExtractor
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.files.decodeText
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.update.markdown

/** 卡片目标加载与拦截(从 WebCardSnapshot 拆出, 文件不超 400 行):
 *  作品/媒体/文档/音频/压缩包包极简页, PDF 逐页图拦截, works.local 围栏。 */

/** 卡片 WebView 通用配置: 不给 JS 桥、不开文件访问是铁律——
 *  气泡/全屏卡只是展示层, 门禁批准、工具调用一概不从 HTML 进来 */
@SuppressLint("SetJavaScriptEnabled")
internal fun configureCardWeb(web: WebView, external: Boolean) {
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        // 没手势不许出声: 截图生成/预览不该突然响, 全屏点了播放才响
        mediaPlaybackRequiresUserGesture = true
        if (external) {
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
    }
    web.isVerticalScrollBarEnabled = false
}

/** 卡片目标文件读取(2027-01-01): seg.path 是工作目录相对路径
 *  (works/x.png、下载/x.png、根目录 x.png 都认)。先按暗号写的目录找,
 *  找不到再按文件名去常用子目录兜底——她借本机接口生图、用终端落盘时
 *  存的位置和暗号写法经常对不上, 同名文件在工作目录里就该能看,
 *  而不是一条空白白条。兜底只在原位置没有时发生, 不串同名新版。 */
internal fun readCardFile(context: Context, path: String): ByteArray? {
    val name = path.substringAfterLast('/')
    val parent = if ('/' in path) path.substringBeforeLast('/') else ""
    WorkDir.read(context, name, parent)?.let { return it }
    for (sub in listOf("works", "", "下载", "文件", "截图")) {
        if (sub == parent) continue
        WorkDir.read(context, name, sub)?.let { return it }
    }
    return null
}

internal fun cardFileExists(context: Context, path: String): Boolean {
    val name = path.substringAfterLast('/')
    val parent = if ('/' in path) path.substringBeforeLast('/') else ""
    if (WorkDir.entries(context, parent).any { it.name == name }) return true
    return listOf("works", "", "下载", "文件", "截图").any { sub ->
        sub != parent && WorkDir.entries(context, sub).any { it.name == name }
    }
}

internal fun loadCardTarget(context: Context, web: WebView, seg: MarkdownSegment.Web) {
    if (seg.external) { web.loadUrl(seg.path); return }
    val rel = seg.path
    val ext = rel.substringAfterLast('.', "").lowercase()
    val name = rel.substringAfterLast('/')
    fun page(html: String) = web.loadDataWithBaseURL(
        "https://works.local/", html, "text/html", "utf-8", null)
    // 图片/视频统一暗号卡(2026-12-27): 包一层极简页嵌媒体, 气泡截图占位
    // 与全屏同一条路; 视频全屏带 controls 使用者点播, 预览静止首帧。
    if (ext in setOf("png", "jpg", "jpeg", "webp", "gif", "mp4", "webm", "mov")) {
        if (!cardFileExists(context, rel)) { page(DocCard.missingHtml(name, rel)); return }
        val media = if (ext in setOf("mp4", "webm", "mov"))
            "<video src=\"${DocCard.encodePath(rel)}\" controls playsinline preload=\"metadata\"></video>"
        else "<img src=\"${DocCard.encodePath(rel)}\" onerror=\"document.body.innerHTML=" +
            "'<p style=color:#eee;font-family:sans-serif;padding:24px>这张图读不出来, 文件可能坏了或不在工作目录里。</p>'\">"
        page("<meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<style>html,body{margin:0;height:100%;background:#111;display:flex;align-items:center;justify-content:center}" +
            "img,video{max-width:100%;max-height:100%;object-fit:contain}</style>" + media)
        return
    }
    // 文档/音频暗号卡(2026-12-27): 包极简本地页, 见 DocCard。读文件只在
    // 生成截图/全屏打开时发生一次, 气泡滚动只读缓存图不碰文件。
    if (ext in DocCard.AUDIO_EXTS) {
        if (!cardFileExists(context, rel)) page(DocCard.missingHtml(name, rel))
        else page(DocCard.audioHtml(name, rel))
        return
    }
    if (ext in DocCard.OLD_OFFICE_EXTS) { page(DocCard.unsupportedHtml(name, ext)); return }
    if (ext == "pdf") {
        val prepared = preparePdf(context, rel)
        if (prepared == null) page(DocCard.unsupportedHtml(name, "pdf"))
        else page(DocCard.pdfHtml(name, prepared.first, prepared.second))
        return
    }
    if (ext in DocCard.ARCHIVE_EXTS) {
        val bytes = readCardFile(context, rel)
        if (bytes == null) { page(DocCard.missingHtml(name, rel)); return }
        if (ext in setOf("zip", "apk", "jar")) {
            val entries = ArrayList<Pair<String, Long>>()
            var total = 0; var dex = 0; var libs = 0; var hasManifest = false
            runCatching {
                java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        if (!e.isDirectory) {
                            total++
                            if (e.name == "AndroidManifest.xml") hasManifest = true
                            if (e.name.endsWith(".dex")) dex++
                            if (e.name.startsWith("lib/") && e.name.endsWith(".so")) libs++
                            if (entries.size < 300) entries.add(e.name to e.size)
                        }
                        e = zip.nextEntry
                    }
                }
            }
            if (total == 0) page(DocCard.unsupportedHtml(name, ext))
            else page(DocCard.listingHtml(name, ext, entries, total,
                if (ext == "apk") "共 $total 个文件" +
                    (if (hasManifest) " · 有 AndroidManifest" else "") +
                    (if (dex > 0) " · $dex 个 dex" else "") +
                    (if (libs > 0) " · $libs 个 native 库" else "") +
                    " · ${DocCard.formatSize(bytes.size.toLong())}"
                else "共 $total 个文件 · ${DocCard.formatSize(bytes.size.toLong())}"))
        } else {
            val text = DocTextExtractor.extract(name, bytes)
            if (text.isNullOrBlank()) page(DocCard.unsupportedHtml(name, ext))
            else page(DocCard.textHtml(name, ext, text, truncated = false))
        }
        return
    }
    if (ext in DocCard.TEXT_EXTS || ext in DocCard.OFFICE_EXTS) {
        val bytes = readCardFile(context, rel)
        if (bytes == null) { page(DocCard.missingHtml(name, rel)); return }
        if (bytes.size > 12 * 1024 * 1024) { page(DocCard.tooLargeHtml(name)); return }
        val cap = if (ext in DocCard.TEXT_EXTS) 30_000 else DocTextExtractor.MAX_TEXT
        val text = if (ext in DocCard.TEXT_EXTS) decodeText(bytes, cap)
            else DocTextExtractor.extract(name, bytes)
        if (text.isNullOrBlank()) page(DocCard.unsupportedHtml(name, ext))
        else page(DocCard.textHtml(name, ext, text, truncated = text.length >= cap))
        return
    }
    if (!cardFileExists(context, rel)) { page(DocCard.missingHtml(name, rel)); return }
    web.loadUrl("https://works.local/" + DocCard.encodePath(rel))
}

/**
 * PDF 预备: 读一次字节落 cacheDir/pdfcard/<内容哈希>.pdf, 返回 (哈希, 页数)。
 * 为什么落临时文件: PdfRenderer 要可寻址文件描述符, MediaStore 字节喂不进;
 * 按内容哈希命名, 她换了同名新版哈希就变, 不会翻到旧版页面。
 */
private fun preparePdf(context: Context, rel: String): Pair<String, Int>? = runCatching {
    val bytes = readCardFile(context, rel) ?: return null
    if (bytes.size > 64 * 1024 * 1024) return null
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    val dir = File(context.cacheDir, "pdfcard").apply { mkdirs() }
    val f = File(dir, "$hash.pdf")
    if (!f.exists() || f.length() != bytes.size.toLong()) f.writeBytes(bytes)
    val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    val count = try {
        android.graphics.pdf.PdfRenderer(pfd).use { it.pageCount }
    } finally { pfd.close() }
    if (count <= 0) null else hash to count
}.getOrNull()

/** PDF 指定页出 JPEG(卡片翻页拦截用): 页号钳制, 长边封顶防大图撑爆 WebView */
private fun renderPdfCardPage(context: Context, token: String, pageIndex: Int): ByteArray? =
    runCatching {
        val f = File(File(context.cacheDir, "pdfcard"), "$token.pdf")
        if (!f.exists()) return null
        val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                val idx = pageIndex.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(idx).use { page ->
                    val scale = minOf(1f, 1600f / maxOf(page.width, page.height))
                    val bmp = Bitmap.createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null,
                        android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val out = java.io.ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    bmp.recycle()
                    out.toByteArray()
                }
            }
        } finally { pfd.close() }
    }.getOrNull()

/**
 * 卡片 WebViewClient: 本地作品只认 works.local(外链空响应, 作品的库
 * 按规矩下载到同目录); 外部网页正常联网, 但 works.local/workdir.local
 * 一律空响应——外部页面不许借卡片读使用者工作目录。
 */
internal fun cardWebClient(
    context: Context, external: Boolean, onFinished: (() -> Unit)? = null,
): WebViewClient = object : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
        val u = req.url.toString()
        return if (external) !(u.startsWith("http://") || u.startsWith("https://"))
        else !u.startsWith("https://works.local/")
    }

    override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
        val u = req.url
        if (u.host != "works.local") {
            return if (!external || u.host == "workdir.local")
                WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            else null
        }
        if (external) return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        val name = (u.path ?: "/index.html").trim('/').ifBlank { "index.html" }
        if (name.contains("..")) return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        // PDF 翻页图: __pdfpage__/<内容哈希>.pdf?page=N, 哈希只认 64 位十六进制,
        // 借这个口子读不到 works/ 里任何别的文件
        if (name.startsWith("__pdfpage__/")) {
            val token = name.removePrefix("__pdfpage__/").removeSuffix(".pdf")
            if (!token.matches(Regex("[0-9a-f]{64}")))
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            val page = u.getQueryParameter("page")?.toIntOrNull() ?: 0
            val jpeg = renderPdfCardPage(context, token, page)
                ?: return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            return WebResourceResponse("image/jpeg", null, ByteArrayInputStream(jpeg))
        }
        val file = name.substringAfterLast('/')
        val bytes = readCardFile(context, name)
            ?: return WebResourceResponse("text/html", "utf-8",
                ByteArrayInputStream(DocCard.missingHtml(file, name).toByteArray()))
        val mime = when (file.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "svg" -> "image/svg+xml"
            "gif" -> "image/gif"; "webp" -> "image/webp"; "json" -> "application/json"
            "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "m4a" -> "audio/mp4"
            "ogg", "oga", "opus" -> "audio/ogg"; "flac" -> "audio/flac"; "aac" -> "audio/aac"
            "pdf" -> "application/pdf"; "txt", "log" -> "text/plain"; "md", "markdown" -> "text/markdown"
            "woff2" -> "font/woff2"; "woff" -> "font/woff"
            else -> "application/octet-stream"
        }
        return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(bytes))
    }

    override fun onPageFinished(view: WebView, url: String) { onFinished?.invoke() }
}
