package io.github.aixtin.nyral.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import io.github.aixtin.nyral.settings.CropImageView

/** CropImageView 几何/绘制/裁剪组: 变换初始化、遮罩与九宫格、手柄命中、裁剪框调整与输出(扩展函数)。 */

/** 防空区间 coerceIn（浮点边界误差导致 max<min 时返回 min，避免 IllegalArgumentException 崩溃） */
private fun Float.safeCoerce(min: Float, max: Float): Float =
    if (max < min) min else this.coerceIn(min, max)

internal fun CropImageView.initTransform() {
    val bmp = src ?: return
    val w = width.toFloat()
    val h = height.toFloat()
    // fitCenter：图片完整显示并留 8% 边距
    val availW = w * 0.92f
    val availH = h * 0.92f
    val scale = minOf(availW / bmp.width, availH / bmp.height)
    val dx = (w - bmp.width * scale) / 2f
    val dy = (h - bmp.height * scale) / 2f
    matrix.reset()
    matrix.postScale(scale, scale)
    matrix.postTranslate(dx, dy)

    // 裁剪框初始：图片可视区内居中的正方形（取图片短边显示尺寸的 85%）
    val side = minOf(bmp.width, bmp.height).toFloat() * scale * 0.85f
    val cx = w / 2f
    val cy = h / 2f
    cropRect.set(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
    clampCropRectToImage()
    invalidate()
}

/** 用四个矩形把裁剪框外区域涂暗 */
internal fun CropImageView.drawOutsideMask(canvas: Canvas, w: Float, h: Float) {
    val c = cropRect
    // 上
    if (c.top > 0) canvas.drawRect(0f, 0f, w, c.top, maskPaint)
    // 下
    if (c.bottom < h) canvas.drawRect(0f, c.bottom, w, h, maskPaint)
    // 左
    if (c.left > 0) canvas.drawRect(0f, c.top, c.left, c.bottom, maskPaint)
    // 右
    if (c.right < w) canvas.drawRect(c.right, c.top, w, c.bottom, maskPaint)
}

internal fun CropImageView.drawGrid(canvas: Canvas, r: RectF) {
    val w = r.width()
    val h = r.height()
    canvas.drawLine(r.left + w / 3f, r.top, r.left + w / 3f, r.bottom, gridPaint)
    canvas.drawLine(r.left + w * 2 / 3f, r.top, r.left + w * 2 / 3f, r.bottom, gridPaint)
    canvas.drawLine(r.left, r.top + h / 3f, r.right, r.top + h / 3f, gridPaint)
    canvas.drawLine(r.left, r.top + h * 2 / 3f, r.right, r.top + h * 2 / 3f, gridPaint)
}

/** 命中裁剪框手柄 */
internal fun CropImageView.hitHandle(x: Float, y: Float): Int {
    val t = dpf(28f)
    val r = cropRect
    val pts = arrayOf(
        intArrayOf(CropImageView.HANDLE_LT, if (x >= r.left - t && x <= r.left + t && y >= r.top - t && y <= r.top + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_RT, if (x >= r.right - t && x <= r.right + t && y >= r.top - t && y <= r.top + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_RB, if (x >= r.right - t && x <= r.right + t && y >= r.bottom - t && y <= r.bottom + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_LB, if (x >= r.left - t && x <= r.left + t && y >= r.bottom - t && y <= r.bottom + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_T, if (x >= r.left && x <= r.right && y >= r.top - t && y <= r.top + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_R, if (x >= r.right - t && x <= r.right + t && y >= r.top && y <= r.bottom) 1 else 0),
        intArrayOf(CropImageView.HANDLE_B, if (x >= r.left && x <= r.right && y >= r.bottom - t && y <= r.bottom + t) 1 else 0),
        intArrayOf(CropImageView.HANDLE_L, if (x >= r.left - t && x <= r.left + t && y >= r.top && y <= r.bottom) 1 else 0)
    )
    for ((id, hit) in pts) {
        if (hit == 1) return id
    }
    return CropImageView.HANDLE_NONE
}

/** 调整裁剪框大小（保持 1:1） */
internal fun CropImageView.resizeCrop(x: Float, y: Float) {
    val r = cropRect
    val imgRect = imageViewRect()
    val minSide = dpf(80f)
    var left = r.left
    var top = r.top
    var right = r.right
    var bottom = r.bottom

    when (activeHandle) {
        CropImageView.HANDLE_LT -> { left = x; top = y }
        CropImageView.HANDLE_RT -> { right = x; top = y }
        CropImageView.HANDLE_RB -> { right = x; bottom = y }
        CropImageView.HANDLE_LB -> { left = x; bottom = y }
        CropImageView.HANDLE_T -> top = y
        CropImageView.HANDLE_R -> right = x
        CropImageView.HANDLE_B -> bottom = y
        CropImageView.HANDLE_L -> left = x
    }

    // 由拖动的"对角线方向"决定边长锚点，保持正方形
    var side = 0f
    when (activeHandle) {
        CropImageView.HANDLE_LT -> {
            val cx = r.right; val cy = r.bottom
            val d = maxOf(abs(x - cx), abs(y - cy))
            side = d.safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            left = cx - side; top = cy - side; right = cx; bottom = cy
        }
        CropImageView.HANDLE_RT -> {
            val cx = r.left; val cy = r.bottom
            val d = maxOf(abs(x - cx), abs(y - cy))
            side = d.safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            right = cx + side; top = cy - side; left = cx; bottom = cy
        }
        CropImageView.HANDLE_RB -> {
            val cx = r.left; val cy = r.top
            val d = maxOf(abs(x - cx), abs(y - cy))
            side = d.safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            right = cx + side; bottom = cy + side; left = cx; top = cy
        }
        CropImageView.HANDLE_LB -> {
            val cx = r.right; val cy = r.top
            val d = maxOf(abs(x - cx), abs(y - cy))
            side = d.safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            left = cx - side; bottom = cy + side; right = cx; top = cy
        }
        CropImageView.HANDLE_T -> {
            side = (r.bottom - y).safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            top = r.bottom - side; bottom = r.bottom
        }
        CropImageView.HANDLE_B -> {
            side = (y - r.top).safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            bottom = r.top + side; top = r.top
        }
        CropImageView.HANDLE_L -> {
            side = (r.right - x).safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            left = r.right - side
        }
        CropImageView.HANDLE_R -> {
            side = (x - r.left).safeCoerce(minSide, minOf(imgRect.width(), imgRect.height()))
            left = r.left
        }
    }

    // 边界约束：裁剪框必须在图片可视区域内
    val maxSide = minOf(imgRect.width(), imgRect.height())
    if (side > maxSide) side = maxSide
    cropRect.set(left, top, left + side, top + side)
    clampCropRectToImage()
    invalidate()
}

/** 图片可视区域（view 坐标） */
private fun CropImageView.imageViewRect(): RectF {
    val bmp = src ?: return RectF()
    val f = FloatArray(9)
    matrix.getValues(f)
    val sx = f[Matrix.MSCALE_X]
    val sy = f[Matrix.MSCALE_Y]
    val dx = f[Matrix.MTRANS_X]
    val dy = f[Matrix.MTRANS_Y]
    return RectF(dx, dy, dx + bmp.width * sx, dy + bmp.height * sy)
}

/** 裁剪框整体不越出图片可视区域（用于拖动时），并保证仍完整可见 */
internal fun CropImageView.clampCropRectToImage() {
    val imgRect = imageViewRect()
    var side = cropRect.width()
    if (side <= 0f) return
    // 图片显示区域比裁剪框小时，先把框收缩到能容纳的尺寸，杜绝越界
    val maxSide = minOf(imgRect.width(), imgRect.height())
    if (side > maxSide) {
        side = maxSide
        cropRect.set(cropRect.left, cropRect.top, cropRect.left + side, cropRect.top + side)
    }
    // 合法活动范围 = 图片区域 ∩ 视图区域
    val minX = maxOf(0f, imgRect.left)
    val maxX = minOf(width.toFloat() - side, imgRect.right - side)
    val minY = maxOf(0f, imgRect.top)
    val maxY = minOf(height.toFloat() - side, imgRect.bottom - side)
    // 浮点误差容差：框边==图片边时 maxX/minX 可能差 1ULP，只有图片确实完全移出可视区才放弃钳制
    if (maxX < minX - 0.5f || maxY < minY - 0.5f) return
    val l = cropRect.left.coerceIn(minX, maxOf(minX, maxX))
    val t = cropRect.top.coerceIn(minY, maxOf(minY, maxY))
    cropRect.set(l, t, l + side, t + side)
}

/** 缩放：以焦点为中心，基于 down 状态矩阵重算 */
internal fun CropImageView.applyZoom(fx: Float, fy: Float, scale: Float, base: Matrix, baseRect: RectF) {
    matrix.set(base)
    // 焦点对应的图片坐标（基于 base 矩阵）
    val f = FloatArray(9)
    base.getValues(f)
    val sx = f[Matrix.MSCALE_X]
    val sy = f[Matrix.MSCALE_Y]
    val dx = f[Matrix.MTRANS_X]
    val dy = f[Matrix.MTRANS_Y]
    val imgX = (fx - dx) / sx
    val imgY = (fy - dy) / sy

    matrix.reset()
    matrix.postScale(scale, scale)
    matrix.postTranslate(fx - imgX * scale, fy - imgY * scale)

    // 确保图片覆盖裁剪框区域：缩放后若图片小于裁剪框则回退
    val after = imageViewRect()
    val needW = baseRect.width()
    val needH = baseRect.height()
    if (after.width() < needW || after.height() < needH) {
        // 最小缩放 = 让图片至少覆盖裁剪框
        val sw = (src?.width ?: 1).toFloat()
        val sh = (src?.height ?: 1).toFloat()
        val minScale = maxOf(needW / sw, needH / sh)
        matrix.reset()
        matrix.postScale(minScale, minScale)
        matrix.postTranslate(fx - imgX * minScale, fy - imgY * minScale)
    }
    // 平移边界：图片区域必须盖住裁剪框
    clampImageCover()
}

/** 平移/缩放后保证图片覆盖裁剪框（图片边缘不越过裁剪框中心区域） */
internal fun CropImageView.clampImageCover() {
    // 先保证裁剪框不越出图片（框过大时收缩到图片短边），杜绝悬空状态
    clampCropRectToImage()
    val imgRect = imageViewRect()
    val r = cropRect
    // 图片仍比裁剪框小（极端情况）则放弃平移，保持现状
    if (imgRect.width() < r.width() || imgRect.height() < r.height()) return
    // 图片不能比裁剪框小（应已保证），只约束平移使裁剪框在图片内
    val maxDX = imgRect.right - r.right
    val minDX = imgRect.left - r.left
    val maxDY = imgRect.bottom - r.bottom
    val minDY = imgRect.top - r.top
    // 裁剪框必须完全落在图片内：imgRect 需包裹 cropRect
    val f = FloatArray(9)
    matrix.getValues(f)
    var dx = f[Matrix.MTRANS_X]
    var dy = f[Matrix.MTRANS_Y]
    if (minDX > 0 || maxDX < 0) {
        // 需要整体平移使图片包裹裁剪框
        dx -= when {
            minDX > 0 -> minDX
            else -> maxDX
        }
    }
    if (minDY > 0 || maxDY < 0) {
        dy -= when {
            minDY > 0 -> minDY
            else -> maxDY
        }
    }
    f[Matrix.MTRANS_X] = dx
    f[Matrix.MTRANS_Y] = dy
    matrix.setValues(f)
}

/** 输出裁剪结果：裁剪框区域 -> 1:1 正方形 Bitmap */
internal fun CropImageView.cropBitmap(): Bitmap? {
    val bmp = src ?: return null
    val f = FloatArray(9)
    matrix.getValues(f)
    val sx = f[Matrix.MSCALE_X]
    val sy = f[Matrix.MSCALE_Y]
    val dx = f[Matrix.MTRANS_X]
    val dy = f[Matrix.MTRANS_Y]

    // 裁剪框的图片坐标
    val imgLeft = (cropRect.left - dx) / sx
    val imgTop = (cropRect.top - dy) / sy
    val imgSide = cropRect.width() / sx

    // 越界保护 + 整数化（向下取整，防止 createBitmap 越界）
    val bmpW = bmp.width
    val bmpH = bmp.height
    var cLeft = (imgLeft.coerceIn(0f, bmpW.toFloat() - 1f)).toInt()
    var cTop = (imgTop.coerceIn(0f, bmpH.toFloat() - 1f)).toInt()
    var side = (imgSide.coerceIn(1f, bmpW.toFloat())).toInt()
    side = side.coerceAtMost(bmpW - cLeft)
    side = side.coerceAtMost(bmpH - cTop)
    if (side <= 0) return null

    return Bitmap.createBitmap(bmp, cLeft, cTop, side, side)
}
