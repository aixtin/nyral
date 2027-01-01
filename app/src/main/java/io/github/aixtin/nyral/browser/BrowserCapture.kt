package io.github.aixtin.nyral.browser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.PixelCopy
import android.view.View
import android.webkit.WebView
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import io.github.aixtin.nyral.memory.add

/**
 * WebView 截图(2026-12-27): shot 滚动后空白的根因与修法。
 *
 * 根因: 真浏览器 WebView 是硬件加速的, 页面内容由 Chromium 在 GPU 合成器里
 * 分块栅格化; browser(action=scroll) 又是 JS 滚动(document/容器 scrollTop),
 * 滚到的新内容只存在于合成帧里。旧实现拿软件 Canvas 直接 web.draw():
 * 软件画布拿不到 GPU 合成的内容, 滚动前偶尔还能画出已栅格化的首屏,
 * 滚动后新露出的区域没进软件绘制路径, 截出来就是白底空白。
 *
 * 修法: 可见 WebView 用 PixelCopy 复制窗口的合成帧(所见即所得, 滚动位置
 * 天然正确); PixelCopy 失败才退回软件层 draw。离屏 WebView 没上屏、
 * 没有合成帧, 走软件层 + measure/layout 后 draw(见 BrowserOffscreen)。
 */

/** Bitmap -> FRAME 通道标记(JPEG), 供 shot/offscreen 共用 */
internal fun bitmapFrameMark(bmp: Bitmap): String {
    val baos = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
    return "FRAME:data:image/jpeg;base64," +
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
}

/**
 * 采样判断是否近乎纯色空白: 网格采样颜色种类太少即空白。
 * 只作诊断/重试信号, 不单独否决截图(真白页面也可能纯色)。
 */
internal fun bitmapLooksBlank(bmp: Bitmap): Boolean {
    if (bmp.width <= 0 || bmp.height <= 0) return true
    val colors = HashSet<Int>()
    val stepX = maxOf(1, bmp.width / 24)
    val stepY = maxOf(1, bmp.height / 24)
    var y = stepY / 2
    while (y < bmp.height) {
        var x = stepX / 2
        while (x < bmp.width) {
            // 量化到 5bit/通道, 抗 JPEG 式噪点与渐变误判
            val p = bmp.getPixel(x, y)
            colors.add(((Color.red(p) shr 3) shl 10) or
                ((Color.green(p) shr 3) shl 5) or (Color.blue(p) shr 3))
            if (colors.size > 4) return false
            x += stepX
        }
        y += stepY
    }
    return colors.size <= 4
}

/**
 * 截可见 WebView 当前画面(工具线程调用, 内部切主线程取坐标):
 * PixelCopy 复制窗口合成帧中 WebView 所在的矩形, 滚动后的内容也在帧里。
 * 失败返回 null, 调用方退回软件 draw。
 */
internal fun captureVisibleWebView(act: Activity, web: WebView): Bitmap? {
    val rectRef = AtomicReference<Rect?>(null)
    val latch = CountDownLatch(1)
    act.runOnUiThread {
        runCatching {
            if (web.width > 0 && web.height > 0 && web.isShown) {
                val loc = IntArray(2)
                web.getLocationInWindow(loc)
                val decor = act.window.decorView
                val r = Rect(loc[0], loc[1], loc[0] + web.width, loc[1] + web.height)
                // 裁到窗口内: 浏览器页滑入/滑出动画中途坐标可能探出窗口, PixelCopy 越界直接失败
                if (r.intersect(0, 0, decor.width, decor.height) && r.width() > 0 && r.height() > 0) {
                    rectRef.set(r)
                }
            }
        }
        latch.countDown()
    }
    if (!latch.await(3, TimeUnit.SECONDS)) return null
    val rect = rectRef.get() ?: return null
    val bmp = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
    val result = AtomicInteger(-1)
    val copyLatch = CountDownLatch(1)
    return try {
        PixelCopy.request(act.window, rect, bmp, { code ->
            result.set(code)
            copyLatch.countDown()
        }, Handler(Looper.getMainLooper()))
        if (copyLatch.await(5, TimeUnit.SECONDS) && result.get() == PixelCopy.SUCCESS) bmp
        else { bmp.recycle(); null }
    } catch (e: Exception) {
        bmp.recycle(); null
    }
}

/**
 * 软件层 draw 截图(主线程调用): 离屏 WebView 的正路, 可见页的兜底。
 * 临时切 LAYER_TYPE_SOFTWARE 让 Chromium 把内容画进软件画布——
 * 硬件加速下直接 draw 正是滚动后空白的根因, 不能省这一步。
 * 调用前须已 measure/layout(离屏)或已上屏布局(可见页)。
 */
internal fun drawWebViewSoftware(web: WebView): Bitmap? {
    if (web.width <= 0 || web.height <= 0) return null
    val oldLayer = web.layerType
    return try {
        if (oldLayer != View.LAYER_TYPE_SOFTWARE) web.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        val bmp = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        web.draw(Canvas(bmp))
        bmp
    } catch (e: Exception) {
        null
    } finally {
        if (oldLayer != View.LAYER_TYPE_SOFTWARE) {
            runCatching { web.setLayerType(oldLayer, null); web.invalidate() }
        }
    }
}
