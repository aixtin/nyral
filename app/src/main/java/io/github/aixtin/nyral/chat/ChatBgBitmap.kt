package io.github.aixtin.nyral.chat

import android.graphics.Bitmap
import android.net.Uri
import io.github.aixtin.nyral.files.BitmapLoader

/** 聊天背景图片解码与 StackBlur(扩展) —— 自 ChatBackgroundActivity.kt 拆出 */
// 图片解码 + StackBlur(自 ChatBackgroundActivity 拆出)

internal fun ChatBackgroundActivity.decodeSampledUri(uri: Uri, target: Int): Bitmap? =
    BitmapLoader.decodeSampledUri(this, uri, target)

internal fun ChatBackgroundActivity.decodeSampled(path: String, target: Int): Bitmap? =
    BitmapLoader.decodeSampledFile(java.io.File(path), target)

/** 预模糊: 缩到中尺寸 -> 3次滑动窗口 BoxBlur(近似高斯, 平滑磨砂) -> 放大回原尺寸
 *  不依赖已废弃 RenderScript, 兼容所有版本 */
internal fun ChatBackgroundActivity.stackBlur(src: Bitmap, radius: Int): Bitmap {
    val w = src.width
    val h = src.height
    if (radius <= 1) return src.copy(Bitmap.Config.ARGB_8888, false)
    // 1) 缩小到中尺寸(约360宽), 减少计算量且让模糊更平滑
    val scale = 360f / Math.max(w, h)
    val sw = Math.max(1, (w * scale).toInt())
    val sh = Math.max(1, (h * scale).toInt())
    var cur = Bitmap.createScaledBitmap(src, sw, sh, true)
    // 2) BoxBlur 3 次 (半径按中尺寸折算)
    val r = Math.max(2, radius / 3)
    repeat(3) { cur = boxBlurPass(cur, r) }
    // 3) 放大回原尺寸
    val out = Bitmap.createScaledBitmap(cur, w, h, true)
    if (cur !== src && cur !== out) cur.recycle()
    return out
}

/** 一次 BoxBlur(水平+垂直滑动窗口, O(n)) */
internal fun ChatBackgroundActivity.boxBlurPass(src: Bitmap, radius: Int): Bitmap {
    val w = src.width
    val h = src.height
    val pix = IntArray(w * h)
    src.getPixels(pix, 0, w, 0, 0, w, h)
    val div = radius * 2 + 1
    val out = IntArray(w * h)

    // 水平
    for (y in 0 until h) {
        val off = y * w
        var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
        for (dx in -radius..radius) {
            val p = pix[off + dx.coerceIn(0, w - 1)]
            aSum += (p ushr 24) and 0xFF
            rSum += (p ushr 16) and 0xFF
            gSum += (p ushr 8) and 0xFF
            bSum += p and 0xFF
        }
        for (x in 0 until w) {
            out[off + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val pOut = pix[off + (x - radius).coerceIn(0, w - 1)]
            val pIn = pix[off + (x + radius + 1).coerceIn(0, w - 1)]
            aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
            rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
            gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
            bSum += (pIn and 0xFF) - (pOut and 0xFF)
        }
    }
    // 垂直
    for (x in 0 until w) {
        var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
        for (dy in -radius..radius) {
            val p = out[dy.coerceIn(0, h - 1) * w + x]
            aSum += (p ushr 24) and 0xFF
            rSum += (p ushr 16) and 0xFF
            gSum += (p ushr 8) and 0xFF
            bSum += p and 0xFF
        }
        for (y in 0 until h) {
            pix[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
            val pOut = out[(y - radius).coerceIn(0, h - 1) * w + x]
            val pIn = out[(y + radius + 1).coerceIn(0, h - 1) * w + x]
            aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
            rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
            gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
            bSum += (pIn and 0xFF) - (pOut and 0xFF)
        }
    }
    return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
}
