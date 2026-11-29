package io.github.aixtin.nyral

import android.app.Activity
import android.app.Dialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal fun Activity.showPdfPreviewDialog(fileName: String) {
    val act: Activity = this
    val f = AttachmentStore.fileOf(act, fileName) ?: return
    val d = Dialog(act)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val screenW = resources.displayMetrics.widthPixels
    val contentW = screenW - dp(24)
    // 外层留边距露出圆角: 整卡浅底圆角, 标题栏白底仅顶部圆角
    val outer = FrameLayout(act).apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    val root = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(dp(20), Ui.BG)
    }
    val topBarBg = GradientDrawable().apply {
        setColor(Color.WHITE)
        cornerRadii = floatArrayOf(
            dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(),
            0f, 0f, 0f, 0f)
    }
    root.addView(LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = topBarBg
        setPadding(dp(16), dp(10), dp(8), dp(10))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(TextView(act).apply {
            text = "📄 ${f.name}"
            textSize = 15f
            setTextColor(Ui.TEXT)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(ImageView(act).apply {
            setImageDrawable(Ui.lucideX(act, Ui.TEXT, 20))
            setPadding(dp(14), dp(2), dp(12), dp(2))
            setOnClickListener { d.dismiss() }
        })
    })
    // 中间: 单页展示区(权重1), 页码悬浮底中
    val pageFrame = FrameLayout(act).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    val pageIv = ImageView(act).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    pageFrame.addView(pageIv)
    val pageNo = TextView(act).apply {
        textSize = 13f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#66000000"))
        }
        setPadding(dp(10), dp(3), dp(10), dp(3))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) }
    }
    pageFrame.addView(pageNo)
    root.addView(pageFrame)
    // 底部导航: 上一页 / 页码 / 下一页
    val nav = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(6), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val prevBtn = TextView(act).apply {
        text = getString(R.string.mp_prev)
        textSize = 14f
        setTextColor(Ui.TEXT)
        setBackgroundColor(Color.parseColor("#00000000"))
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val nextBtn = TextView(act).apply {
        text = getString(R.string.mp_next)
        textSize = 14f
        setTextColor(Ui.TEXT)
        setBackgroundColor(Color.parseColor("#00000000"))
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    nav.addView(prevBtn)
    nav.addView(TextView(act).apply {
        text = "· · ·"
        textSize = 14f
        setTextColor(Ui.SUB)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8); marginEnd = dp(8) }
    })
    nav.addView(nextBtn)
    root.addView(nav)
    outer.addView(root)
    d.setContentView(outer)
    d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    // 分页渲染状态
    var renderer: PdfRenderer? = null
    var cur = 0
    var total = 0
    var lastPage: PdfRenderer.Page? = null
    var renderSeq = 0   // 渲染序号: 翻页递增, 过期渲染结果直接丢弃, 避免快速翻页时旧页覆盖新页
    fun renderPage(i: Int) {
        val r = renderer ?: return
        val seq = ++renderSeq
        // 渲染移到后台线程, 大 PDF 单页渲染不再阻塞主线程
        previewIo.execute {
            try {
                lastPage?.let { try { it.close() } catch (e: Exception) { } }
                lastPage = null
                val pg = try { r.openPage(i) } catch (e: Exception) { null } ?: return@execute
                lastPage = pg
                val targetH = (pg.height.toFloat() / pg.width * contentW).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(contentW, targetH, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.WHITE)
                pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                mediaUi.launch {
                    if (seq != renderSeq) { bmp.recycle(); return@launch }
                    pageIv.setImageBitmap(bmp)
                    pageNo.text = "${i + 1} / $total"
                    prevBtn.isEnabled = i > 0
                    nextBtn.isEnabled = i < total - 1
                    prevBtn.setTextColor(if (i > 0) Ui.TEXT else Ui.SUB)
                    nextBtn.setTextColor(if (i < total - 1) Ui.TEXT else Ui.SUB)
                }
            } catch (e: Exception) {
                // 渲染失败静默, 保持上一页画面
            }
        }
    }
    var pfd: ParcelFileDescriptor? = null
    try {
        pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = PdfRenderer(pfd)
        total = renderer!!.pageCount
        renderPage(0)
    } catch (e: Exception) {
        Toast.makeText(act, getString(R.string.mp_pdf_fail, e.message), Toast.LENGTH_SHORT).show()
        d.dismiss()
    }
    prevBtn.setOnClickListener { if (cur > 0) { cur--; renderPage(cur) } }
    nextBtn.setOnClickListener { if (cur < total - 1) { cur++; renderPage(cur) } }
    // 左右滑动翻页(保留上下页按钮), 左滑下一页 / 右滑上一页
    val pdfSwipe = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val dx = e2.x - (e1?.x ?: e2.x)
            val dy = e2.y - (e1?.y ?: e2.y)
            if (abs(dx) > abs(dy) * 1.4f && abs(dx) > dp(60)) {
                if (dx < 0 && cur < total - 1) { cur++; renderPage(cur) }
                else if (dx > 0 && cur > 0) { cur--; renderPage(cur) }
                return true
            }
            return false
        }
    })
    pageFrame.setOnTouchListener { _, ev -> pdfSwipe.onTouchEvent(ev); true }
    d.setOnDismissListener {
        lastPage?.let { try { it.close() } catch (e: Exception) { } }
        try { renderer?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
    }
    d.setOnKeyListener { _, keyCode, _ ->
        if (keyCode == KeyEvent.KEYCODE_BACK) { d.dismiss(); true } else false
    }
    d.show()
}

/** 全屏文本预览 */
