package io.github.aixtin.nyral.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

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

/** 底栏语音/键盘图标: 仅画图标, 圆形灰底由按钮自身承载。 */
fun micIconBg(recording: Boolean, voiceMode: Boolean = false, density: Float): Drawable = object : Drawable() {
    private fun dp(v: Int) = (v * density).toInt()
    private val accent = if (recording) Color.parseColor("#F0523D") else 0xFF3A3D47.toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = density * 1.7f
        strokeCap = Paint.Cap.ROUND
    }
    override fun draw(canvas: Canvas) {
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
        // 12-15 重绘: 实心胶囊话筒 + 支架弧 + 竖杆 + 底座(经典麦克风造型, 比细线款更饱满)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        val bodyW = ic * 0.38f
        val bodyTop = ic * 0.08f
        val bodyBottom = ic * 0.52f
        val bodyR = bodyW / 2f
        canvas.drawRoundRect(
            RectF(cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyBottom),
            bodyR, bodyR, fill)
        // 支架弧: 环抱话筒下缘的下半圆
        val arcL = cx - ic * 0.28f
        val arcR = cx + ic * 0.28f
        canvas.drawArc(RectF(arcL, ic * 0.24f, arcR, ic * 0.80f), 0f, 180f, false, p)
        // 竖杆: 弧底连到底座
        canvas.drawLine(cx, ic * 0.80f, cx, ic * 0.90f, p)
        // 底座横线
        canvas.drawLine(ic * 0.30f, ic * 0.90f, ic * 0.70f, ic * 0.90f, p)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
