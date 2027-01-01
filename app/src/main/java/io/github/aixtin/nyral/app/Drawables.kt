package io.github.aixtin.nyral.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** 固定背景: 按位图宽高比固定绘制高度, 输入法弹起窗口变矮时只裁切不拉伸不平铺(类微信) */
class FixedBgDrawable(
    private val bmp: android.graphics.Bitmap,
    private val wash: Boolean = true,
    washColor: Int = 0xC8FFFFFF.toInt()
) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    // D5-10 自定义背景整体罩层(2026-11-29 使用者拍板, 参考竞品做法): 画完位图罩一层,
    // 扁平文字(思考行等)直接铺在上面也可读; 只用于 custom 类型, 不影响预设渐变/纯色。
    // 罩层颜色由调用方按主题给: 浅色主题罩白提亮, 暗色主题罩主题底色压暗——
    // 写死白色时暗色主题浅字压浅图完全看不清(2026-12-27 真机 bug)。
    private val washPaint = android.graphics.Paint().apply { color = washColor }
    override fun draw(canvas: android.graphics.Canvas) {
        // centerCrop: 按比例放大至完全覆盖窗口, 多余裁掉, 居中 -> 任意尺寸图片都不留空白(同微信)
        val vw = bounds.width().coerceAtLeast(1)
        val vh = bounds.height().coerceAtLeast(1)
        val bw = bmp.width.coerceAtLeast(1)
        val bh = bmp.height.coerceAtLeast(1)
        val scale = Math.max(vw.toFloat() / bw, vh.toFloat() / bh)
        val dw = (bw * scale).toInt()
        val dh = (bh * scale).toInt()
        val left = (vw - dw) / 2
        val top = (vh - dh) / 2
        canvas.drawBitmap(bmp, null, android.graphics.Rect(left, top, left + dw, top + dh), paint)
        if (wash) canvas.drawRect(bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat(), washPaint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
}

/** 顶栏/输入框栏毛玻璃背景: centerCrop 绘制聊天背景位图 + 圆角裁剪(与 GradientDrawable 圆角同规格) */
class BlurBarDrawable(
    private val bmp: android.graphics.Bitmap,
    private val scrimColor: Int = 0
) : android.graphics.drawable.Drawable() {
    private val scrimPaint = android.graphics.Paint()
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private var radii = FloatArray(8) { 0f }

    fun setCornerRadii(r: FloatArray) {
        if (r.size >= 8) radii = r.copyOf(8)
        invalidateSelf()
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val vw = bounds.width().coerceAtLeast(1)
        val vh = bounds.height().coerceAtLeast(1)
        val bw = bmp.width.coerceAtLeast(1)
        val bh = bmp.height.coerceAtLeast(1)
        val scale = Math.max(vw.toFloat() / bw, vh.toFloat() / bh)
        val dw = (bw * scale).toInt()
        val dh = (bh * scale).toInt()
        val left = (vw - dw) / 2
        val top = (vh - dh) / 2
        // 圆角裁剪
        path.reset()
        path.addRoundRect(android.graphics.RectF(bounds), radii, android.graphics.Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(bmp, null, android.graphics.Rect(left, top, left + dw, top + dh), paint)
        // 与聊天背景同一罩层: 暗色主题下浅图顶栏文字同样看不清, 一起压暗
        if (scrimColor != 0) {
            scrimPaint.color = scrimColor
            canvas.drawRect(bounds, scrimPaint)
        }
        canvas.restore()
    }

    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
