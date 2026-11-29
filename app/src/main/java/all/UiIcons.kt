package io.github.aixtin.nyral

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.TextPaint
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.app.Activity
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 模型按钮背景: 主题蓝描边圆角框 + 居中双向箭头(⇄), 图标随 background 绘制天然居中 */
fun modelIconBg(density: Float): Drawable = object : Drawable() {
    private fun dp(v: Int) = (v * density).toInt()
    private val bg = glass(dp(16), dp(1))
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = density * 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        bg.setBounds(bounds)
        bg.draw(canvas)
        // 图标 18dp, 相对按钮 bounds 居中
        val d = density
        val ic = dp(18).toFloat()
        val left = (bounds.width() - ic) / 2f
        val top = (bounds.height() - ic) / 2f
        canvas.save()
        canvas.translate(left, top)
        // 上: 右向箭头
        val y1 = ic * 0.30f
        canvas.drawLine(d * 2f, y1, ic - d * 5f, y1, p)
        canvas.drawPath(Path().apply {
            moveTo(ic - d * 2f, y1 - d * 3f)
            lineTo(ic - d * 5f, y1)
            lineTo(ic - d * 2f, y1 + d * 3f)
        }, p)
        // 下: 左向箭头
        val y2 = ic * 0.70f
        canvas.drawLine(d * 5f, y2, ic - d * 2f, y2, p)
        canvas.drawPath(Path().apply {
            moveTo(d * 2f, y2 - d * 3f)
            lineTo(d * 5f, y2)
            lineTo(d * 2f, y2 + d * 3f)
        }, p)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** 附件按钮背景: 浅蓝圆角底 + 居中加号, 与模型按钮同风格 */
/** 附件(+)图标底: 圆角底固定, 只有"+"两笔按 iconAngle 旋转 —— 0°=加号, 45°=叉(抽屉开合反馈) */
class AttachIconDrawable(private val density: Float) : Drawable() {
    /** 笔画旋转角(度)。只转图标笔画不转背景圆角, 按钮轮廓不会跟着歪 */
    var iconAngle: Float = 0f
        set(v) {
            if (field != v) {
                field = v
                invalidateSelf()
            }
        }

    private fun dp(v: Int) = (v * density).toInt()
    private val bg = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(Ui.PRIMARY_LIGHT)
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.PRIMARY
        style = Paint.Style.STROKE
        strokeWidth = density * 1.8f
        strokeCap = Paint.Cap.ROUND
    }

    override fun draw(canvas: Canvas) {
        bg.setBounds(bounds)
        bg.draw(canvas)
        val ic = dp(16).toFloat()
        val left = (bounds.width() - ic) / 2f
        val top = (bounds.height() - ic) / 2f
        canvas.save()
        canvas.translate(left, top)
        val cx = ic / 2f
        val half = ic * 0.36f
        canvas.rotate(iconAngle, cx, cx)
        canvas.drawLine(cx - half, cx, cx + half, cx, p)
        canvas.drawLine(cx, cx - half, cx, cx + half, p)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

fun attachIconBg(density: Float): Drawable = AttachIconDrawable(density)


/** 极简放大镜图标: 细线圆环 + 手柄斜线, 无背景, 仅描边灰色, 用于搜索框折叠态 */
fun searchIconBg(density: Float): Drawable = object : Drawable() {
    private fun dp(v: Int) = (v * density).toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.SUB
        style = Paint.Style.STROKE
        strokeWidth = density * 1.8f
        strokeCap = Paint.Cap.ROUND
    }
    override fun draw(canvas: Canvas) {
        val ic = dp(17).toFloat()
        val left = (bounds.width() - ic) / 2f
        val top = (bounds.height() - ic) / 2f
        canvas.save()
        canvas.translate(left, top)
        val cx = ic * 0.40f
        val cy = ic * 0.40f
        val r = ic * 0.30f
        // 圆环
        canvas.drawCircle(cx, cy, r, p)
        // 手柄: 圆环右下角向外延伸
        canvas.drawLine(
            cx + r * 0.72f, cy + r * 0.72f,
            ic * 0.90f, ic * 0.90f, p
        )
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** 底栏图标按钮背景: 描边圆角框 + 居中图标; recording=true 红色描边/图标; voiceMode=true 画键盘(语音模式) */
fun micIconBg(recording: Boolean, voiceMode: Boolean = false, density: Float): Drawable = object : Drawable() {
    private fun dp(v: Int) = (v * density).toInt()
    private val accent = if (recording) Color.parseColor("#F0523D") else Ui.PRIMARY
    private val bg = glass(dp(16), dp(1), if (recording) accent else Ui.STROKE)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = density * 1.7f
        strokeCap = Paint.Cap.ROUND
    }
    override fun draw(canvas: Canvas) {
        bg.setBounds(bounds)
        bg.draw(canvas)
        val d = density
        val ic = dp(17).toFloat()
        val left = (bounds.width() - ic) / 2f
        val top = (bounds.height() - ic) / 2f
        canvas.save()
        canvas.translate(left, top)
        val cx = ic / 2f
        if (voiceMode) {
            // 键盘图标: 圆角外框 + 双排按键横线 + 底部空格
            val kp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = p.color
                style = Paint.Style.STROKE
                strokeWidth = d * 1.6f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawRoundRect(RectF(ic * 0.10f, ic * 0.16f, ic * 0.90f, ic * 0.82f),
                ic * 0.10f, ic * 0.10f, kp)
            canvas.drawLine(ic * 0.20f, ic * 0.36f, ic * 0.80f, ic * 0.36f, kp)
            canvas.drawLine(ic * 0.20f, ic * 0.54f, ic * 0.80f, ic * 0.54f, kp)
            canvas.drawLine(ic * 0.20f, ic * 0.70f, ic * 0.38f, ic * 0.70f, kp)
            canvas.drawLine(ic * 0.52f, ic * 0.70f, ic * 0.72f, ic * 0.70f, kp)
            canvas.restore()
            return
        }
        val bodyW = ic * 0.36f
        val bodyTop = ic * 0.18f
        val bodyBottom = ic * 0.62f
        val bodyR = bodyW / 2f
        // 话筒圆角矩形体
        canvas.drawRoundRect(
            RectF(cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyBottom),
            bodyR, bodyR, p)
        // 话筒支架(竖线)
        canvas.drawLine(cx, bodyBottom, cx, ic * 0.78f, p)
        // 底部弧线
        val arcL = cx - ic * 0.26f
        val arcR = cx + ic * 0.26f
        val arcTop = ic * 0.62f
        val arcBot = ic * 0.82f
        canvas.drawArc(RectF(arcL, arcTop, arcR, arcBot), 180f, 180f, false, p)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
