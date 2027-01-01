package io.github.aixtin.nyral.tools

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import io.github.aixtin.nyral.debug.inputText
import io.github.aixtin.nyral.memory.add

/**
 * 终端画布(2026-12-24 摘果子): 学 Termux terminal-view, 自绘字符行,
 * 滚动只移偏移, 不用 TextView 摞, 不闪不挡。
 */
class TerminalView(ctx: Context) : View(ctx) {
    private val paint = Paint().apply {
        typeface = Typeface.MONOSPACE
        textSize = 39f
        isAntiAlias = true
    }
    private val lines = mutableListOf<String>()
    var inputText: String = ""
        set(v) { field = v; scrollToBottom(); invalidate() }
    private var scrollY = 0f
    private var lastTouchY = 0f
    private var downY = 0f
    var textColor: Int = 0xFF222222.toInt()
        set(v) { field = v; paint.color = v; invalidate() }
    private val lineH get() = paint.textSize * 1.35f

    private val pending = ArrayDeque<String>()
    private var draining = false
    fun append(text: String) {
        // 逐行放(2026-12-24 atin: 输出一下蹦出来看着闪, 真终端逐行滚)
        // 长行按屏宽折行, 右边不截断(2026-12-24)
        text.split("\n").forEach { raw ->
            var rest = raw
            val maxW = (if (width > 200) width - 48 else resources.displayMetrics.widthPixels - 48).coerceAtLeast(100)
            while (paint.measureText(rest) > maxW && rest.length > 1) {
                var n = paint.breakText(rest, true, maxW.toFloat(), null)
                if (n <= 0) n = 1
                pending.add(rest.substring(0, n)); rest = rest.substring(n)
            }
            pending.add(rest)
        }
        if (!draining) { draining = true; postDelayed({ drain() }, 16) }
    }
    private fun drain() {
        if (pending.isEmpty()) { draining = false; return }
        lines.add(pending.removeFirst())
        if (lines.size > 500) repeat(lines.size - 500) { lines.removeAt(0) }
        scrollToBottom(); invalidate()
        postDelayed({ drain() }, 24)
    }

    fun clear() { lines.clear(); scrollY = 0f; invalidate() }

    private fun maxScroll(): Float =
        maxOf(0f, (lines.size + 1) * lineH + lineH - height)

    fun scrollToBottom() { scrollY = maxScroll() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        scrollToBottom()
    }

    var onTap: (() -> Unit)? = null
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) downY = e.y
        if (e.action == MotionEvent.ACTION_UP && kotlin.math.abs(e.y - downY) < 24f) onTap?.invoke()
        when (e.action) {
            MotionEvent.ACTION_DOWN -> lastTouchY = e.y
            MotionEvent.ACTION_MOVE -> {
                scrollY = (scrollY + (lastTouchY - e.y)).coerceIn(0f, maxScroll())
                lastTouchY = e.y
                invalidate()
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF101014.toInt())
        paint.color = textColor
        val first = (scrollY / lineH).toInt()
        var y = lineH - (scrollY - first * lineH)
        var i = first
        while (i < lines.size && y < height + lineH) {
            canvas.drawText(lines[i], 24f, y, paint)
            y += lineH; i++
        }
        if (i >= lines.size) canvas.drawText("$ " + inputText + "▌", 24f, y, paint)
    }
}
