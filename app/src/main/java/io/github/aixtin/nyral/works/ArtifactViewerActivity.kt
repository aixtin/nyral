package io.github.aixtin.nyral.works

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.WindowInsets
import android.graphics.pdf.PdfRenderer
import android.widget.ImageView
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.File
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.chat.decodeSampled
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.update.markdown
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.render.MarkdownContentRenderer
import io.github.aixtin.nyral.totalPages

/**
 * 产物查看页(2026-11-02 产物通道): AI 登记的产物全屏查看。
 * - text/html 与 SVG: 沙箱 WebView 渲染(JS 开启支持交互; 无 baseURL; 拦截全部子请求断网,
 *   页面只能自娱, 不能外联/读本地文件)
 * - 其余文本类(代码/Markdown/JSON): 等宽文本查看
 * - 底部操作: 保存(图片进相册 Pictures/Nyral, 其余进 Download/Nyral) / 分享 / 复制
 */
/** 单次喂给 TextView 的最大字符数: 再大静态布局会吃掉几百 MB 直接 OOM, 超出部分截断, 完整内容走分享 */
private const val MAX_VIEW_CHARS = 200_000

/** 渲染页位图常驻内存的单像素字节数(ARGB_8888) */
private const val PDF_BYTES_PER_PX = 4L

class ArtifactViewerActivity : Activity() {

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 按屏宽采样解码图片: 原 decodeFile 整幅进内存, 大图/长图直接 OOM, 这里 inSampleSize 降到屏宽 2 倍内 */
    private fun decodeSampled(f: File): Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
        val maxW = (resources.displayMetrics.widthPixels.coerceAtLeast(1) * 2)
        val maxH = (resources.displayMetrics.heightPixels.coerceAtLeast(1) * 8)
        var sample = 1
        while (bounds.outWidth / sample > maxW || bounds.outHeight / sample > maxH) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
    }

    internal lateinit var fileName: String
    internal var fileText: String = ""

    /**
     * 2026-11-19: standard 启动模式下, 查看器已在栈顶时再次拉起(am start 带 NEW_TASK,
     * 或应用内连续点开另一产物), 系统会把 intent 投递给栈顶实例并回调本方法而不是新建实例。
     * 原先未重写此方法, 界面就停在旧产物上(不刷新)。这里比对 file_name, 不同则换掉 intent
     * 并重建界面; 相同则忽略, 避免无意义重建。
     */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val fn = intent?.getStringExtra("file_name")
        if (fn.isNullOrBlank()) return
        if (this::fileName.isInitialized && fn == fileName) return
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        Ui.statusBar(this)

        val fn = intent.getStringExtra("file_name")
        if (fn.isNullOrBlank()) { finish(); return }
        fileName = fn
        val f = AttachmentStore.fileOf(this, fileName)
        if (f == null) {
            Toast.makeText(this, getString(R.string.av_not_found), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val meta = ArtifactStore.metaOf(this, fileName)
        if (meta == null) {
            Toast.makeText(this, getString(R.string.av_not_artifact), Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val artName = meta.optString("artifact_name", "").ifBlank { null } ?: File(fileName).name
        val version = meta?.optInt("artifact_version", 1) ?: 1
        val mime = meta?.optString("mime", "")?.ifBlank { null } ?: AttachmentStore.mimeOf(this, fileName)
        // 2026-11-19: 媒体类产物不再整文件读成文本(视频/音频/PDF/位图由各自分支处理),
        // 避免 1MB 视频先被解码成乱码字符串、10MB 视频直接顶到"文件过大"提示
        val needsText = !(mime.startsWith("video/") || mime.startsWith("audio/") ||
            mime == "application/pdf" || (mime.startsWith("image/") && mime != "image/svg+xml"))
        fileText = if (!needsText) "" else if (f.length() > 8 * 1024 * 1024) {
            Toast.makeText(this, getString(R.string.av_too_large_mb, f.length() / 1024 / 1024), Toast.LENGTH_LONG).show()
            ""
        } else try {
            f.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        } catch (e: OutOfMemoryError) {
            // 8MB 纯文本解码也要几百 MB 峰值: 读不进来就当空内容, 交给分享按钮, 绝不带崩 Activity
            LogStore.w("ArtifactViewer", "读取文本 OOM, 降级为分享查看: ${e.message}")
            ""
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            // targetSdk 36 强制 edge-to-edge: 根布局消费状态栏/导航栏 inset, 顶栏不再压到系统状态栏上
            if (Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val top = insets.getInsets(WindowInsets.Type.statusBars()).top
                    val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                    v.setPadding(0, top, 0, bottom)
                    insets
                }
            }
        }
        root.addView(Ui.titleBar(this, getString(R.string.av_title)))

        // 标题行: 产物名 + 版本
        root.addView(TextView(this).apply {
            text = getString(R.string.av_version, artName, version)
            textSize = 13f
            setTextColor(Ui.SUB)
            setPadding(dp(20), dp(10), dp(20), dp(10))
        })

        val card = FrameLayout(this).apply {
            setBackgroundColor(Ui.SURFACE)
            background = Ui.rounded(Ui.SURFACE, 16, this@ArtifactViewerActivity)
            clipToOutline = true
        }
        val contentWrap = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(dp(12), 0, dp(12), dp(8)) }

        if (mime == "text/html" || mime == "image/svg+xml") {
            val wv = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                // 断网沙箱: 拦截主文档以外的全部子请求(网络/相对路径均返回空), 页面无法外联
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }

                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        if (request == null || !request.isForMainFrame) return true
                        val currentDocument = view?.url?.substringBefore('#') ?: return true
                        val target = request.url.toString()
                        val isInternalAnchor = target.length > currentDocument.length &&
                            target.startsWith(currentDocument) && target[currentDocument.length] == '#'
                        // 初次 loadDataWithBaseURL 不经此回调；除同文档锚点外，顶层导航一律离线阻止。
                        return !isInternalAnchor
                    }
                }
                loadDataWithBaseURL(null, fileText, if (mime == "image/svg+xml") "image/svg+xml" else "text/html", "utf-8", null)
            }
            card.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else if (mime.startsWith("image/")) {
            // 图片产物: 直接解码位图显示, 不再显示乱码文本
            val sv = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
            val bmp = try {
                decodeSampled(f)
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                LogStore.w("ArtifactViewer", "图片解码 OOM, 降级为分享查看: ${e.message}")
                null
            }
            if (bmp == null) {
                sv.addView(TextView(this).apply {
                    text = getString(R.string.av_img_fail, f.length())
                    textSize = 13f
                    setTextColor(Color.parseColor("#222222"))
                    setPadding(dp(14), dp(12), dp(14), dp(16))
                })
            } else {
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(8), dp(8), dp(8), dp(4)) })
                col.addView(TextView(this).apply {
                    text = getString(R.string.av_bytes, f.length())
                    textSize = 11f
                    setTextColor(Color.parseColor("#999999"))
                    setPadding(dp(14), dp(4), dp(14), dp(12))
                })
                sv.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            card.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
} else if (mime.contains("pdf") || fileName.endsWith(".pdf", true)) {
            // PDF: 用系统 PdfRenderer 逐页渲染成位图, 不再显示源码文本
            val sv = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#808080")) }
            val pages = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            try {
                val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                var pi = 0
                val targetW = resources.displayMetrics.widthPixels - dp(24)
                val totalPages = renderer.pageCount
                // 页位图全部驻留内存(ARGB_8888 = 4B/px): 按可用堆 1/4 做预算, 超预算只预览前若干页,
                // 避免整本渲染把堆打爆(2.8.30 小米 22081212C 268MB 单次分配 OOM 即此类)
                val budget = Runtime.getRuntime().maxMemory() / 4
                var used = 0L
                while (pi < totalPages) {
                    val page = renderer.openPage(pi)
                    try {
                        val bw = page.width.coerceAtLeast(1)
                        val bh = page.height.coerceAtLeast(1)
                        val scale = targetW.toFloat() / bw
                        val pageH = (bh * scale).toInt().coerceAtLeast(1)
                        val pageBytes = targetW.toLong() * pageH.toLong() * PDF_BYTES_PER_PX
                        if (used + pageBytes > budget) break
                        used += pageBytes
                        val bmp = Bitmap.createBitmap(targetW, pageH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pages.addView(ImageView(this).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                        }, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, dp(6), 0, dp(6)) })
                    } finally {
                        page.close()
                    }
                    pi++
                }
                renderer.close()
                if (pi < totalPages) {
                    pages.addView(TextView(this).apply {
                        text = getString(R.string.av_pdf_partial, pi, totalPages)
                        textSize = 13f
                        setTextColor(Color.parseColor("#666666"))
                        setPadding(dp(14), dp(8), dp(14), dp(12))
                    })
                }
            } catch (e: OutOfMemoryError) {
                LogStore.w("ArtifactViewer", "PDF 渲染 OOM: ${e.message}")
                pages.addView(TextView(this).apply {
                    text = getString(R.string.av_pdf_oom, f.length())
                    textSize = 13f
                    setTextColor(Color.parseColor("#222222"))
                    setPadding(dp(14), dp(12), dp(14), dp(16))
                })
            } catch (e: Exception) {
                pages.addView(TextView(this).apply {
                    text = getString(R.string.av_pdf_error, e.message, f.length())
                    textSize = 13f
                    setTextColor(Color.parseColor("#222222"))
                    setPadding(dp(14), dp(12), dp(14), dp(16))
                })
            }
            sv.addView(pages, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else if (mime.startsWith("video/") || mime.startsWith("audio/")) {
            // 视频/音频产物: 内嵌播放器直接播放(2026-11-19 新增, 之前落入文本分支只能看到乱码)
            val wrap = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
            val vv = android.widget.VideoView(this).apply {
                setVideoPath(f.absolutePath)
                setOnPreparedListener { runCatching { start() } }
                setOnErrorListener { _, what, extra ->
                    LogStore.w("ArtifactViewer", "媒体播放失败 what=$what extra=$extra file=$fileName")
                    false
                }
            }
            vv.setMediaController(android.widget.MediaController(this).apply { setAnchorView(vv) })
            // 等比缩放 + 居中: 横屏视频上下留黑垂直居中, 竖屏视频左右留黑水平居中
            wrap.addView(vv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
            val hint = TextView(this).apply {
                text = getString(R.string.av_media_hint, f.length() / 1024)
                textSize = 11f
                setTextColor(Color.parseColor("#CCCCCC"))
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            wrap.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL))
            card.addView(wrap, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else if (fileText.isNotBlank() && (mime.contains("markdown", true) ||
                fileName.lowercase().endsWith(".md") || fileName.lowercase().endsWith(".markdown"))) {
            // 2026-11-19: MD 产物走富文本渲染(标题/列表/表格/代码块/图片), 不再当纯文本等宽显示
            val mdText = if (fileText.length > MAX_VIEW_CHARS) fileText.substring(0, MAX_VIEW_CHARS) else fileText
            // 第四批: MD 产物走新渲染核心(与聊天同视觉: 表格横滑/代码块/产物卡描边)
            val sv = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
            val availW = (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(120))
            val fallbackTv = {
                TextView(this).apply {
                    text = mdText
                    textSize = 15f
                    setTextColor(Color.parseColor("#222222"))
                    setLineSpacing(dp(3).toFloat(), 1.05f)
                    setPadding(dp(16), dp(14), dp(16), dp(24))
                    setTextIsSelectable(true)
                }
            }
            val body: View = try {
                val mw = RenderHost.markwon ?: throw IllegalStateException("markwon not ready")
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(14), dp(16), dp(24))
                }
                val renderer = io.github.aixtin.nyral.render.MarkdownContentRenderer(mw, RenderHost.renderLock) { availW }
                for (seg in renderer.segments(mdText)) {
                    col.addView(renderer.renderSegment(this, seg, mdText, false))
                }
                col
            } catch (e: OutOfMemoryError) {
                LogStore.w("ArtifactViewer", "MD 渲染 OOM, 降级纯文本")
                fallbackTv()
            } catch (e: Exception) {
                LogStore.w("ArtifactViewer", "MD 渲染失败, 降级纯文本: " + (e.message ?: ""))
                fallbackTv()
            }
            sv.addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val sv = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
            sv.addView(TextView(this).apply {
                text = if (fileText.length > MAX_VIEW_CHARS) {
                    fileText.substring(0, MAX_VIEW_CHARS) +
                        getString(R.string.av_truncated, fileText.length)
                } else fileText.ifBlank { getString(R.string.av_binary) }
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor("#222222"))
                setPadding(dp(14), dp(12), dp(14), dp(16))
                setTextIsSelectable(true)
            })
            card.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(card, contentWrap)

        buildBottomBar(root)

        setContentView(root)
    }
}
