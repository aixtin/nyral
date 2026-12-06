package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.os.SystemClock
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/**
 * 播放中的四柱波形：直接画，不用换图。
 * 换图是每 160ms 一张，看着就是 6fps 的“抽帧”；这里按 sin 连续算高度，
 * 跟着屏幕刷新率走（60/90/120 都能跟上），也不会因为切帧闪一下。
 */
class WaveformDrawable : Drawable() {

    private companion object {
        const val PERIOD_MS = 1100L
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF000000.toInt()
    }

    /** 24 栅格里的四根柱子：横向位置与各自基准长度 / 摆动幅度 */
    private val xs = floatArrayOf(4.2f, 9.6f, 14.8f, 20.0f)
    private val base = floatArrayOf(5.4f, 6.9f, 5.2f, 6.3f)
    private val amp = floatArrayOf(2.4f, 2.0f, 2.6f, 2.2f)
    private val lag = floatArrayOf(0f, 1.9f, 3.9f, 1.1f)

    /** 相位跟系统时钟走，所有波形天然同相；animator 只负责按帧抖动重绘 */
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = PERIOD_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener { invalidateSelf() }
    }


    private var wanted = false

    fun start() {
        wanted = true
        if (isVisible && !animator.isStarted) animator.start()
    }

    fun stop() {
        wanted = false
        if (animator.isStarted) animator.cancel()
        invalidateSelf()
    }

    /** 视图离屏/回收时 View 会把 drawable 设为不可见：这里顺手停掉动画，否则列表滚走的图标还在后台空转 */
    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (visible) {
            if (wanted && !animator.isStarted) animator.start()
        } else if (animator.isStarted) {
            animator.cancel()
        }
        return super.setVisible(visible, restart)
    }

    var color: Int
        get() = paint.color
        set(v) {
            paint.color = v
            invalidateSelf()
        }

    // 没有固有尺寸的话，wrap_content 的 ImageView 会缩成只剩 padding（顶栏那颗就是这么消失的）
    override fun getIntrinsicWidth(): Int = (24 * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

    override fun getIntrinsicHeight(): Int = getIntrinsicWidth()

    override fun onBoundsChange(bounds: Rect) {
        // 1.8dp 线宽 / 24dp 图标，按实际尺寸等比缩放
        paint.strokeWidth = bounds.width() / 24f * 1.8f
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val u = b.width() / 24f
        val cy = b.exactCenterY()
        // 相位跟系统时钟走，所有波形天然同相
        val ph = (SystemClock.uptimeMillis() % PERIOD_MS).toFloat() / PERIOD_MS * (Math.PI * 2).toFloat()
        for (i in xs.indices) {
            val half = (base[i] + amp[i] * Math.sin((ph + lag[i]).toDouble()).toFloat()) * u
            canvas.drawLine(b.left + xs[i] * u, cy - half, b.left + xs[i] * u, cy + half, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(cf: ColorFilter?) {
        paint.colorFilter = cf
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
