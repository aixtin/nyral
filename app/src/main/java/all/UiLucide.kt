package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Lucide x 图标（矢量描边 → 指定颜色/尺寸 BitmapDrawable，全局替换 ×/✕） */
internal fun Ui.lucideX(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_x, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide square 图标（描边圆角方块，停止生成语义；用于停止按钮） */
internal fun Ui.lucideSquare(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_square, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide trash-2 图标（垃圾桶，删除语义；用于移除模型/删除附件等） */
internal fun Ui.lucideTrash(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_trash, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide eye 图标（查看语义） */
internal fun Ui.lucideEye(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_eye, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide download 图标（导出语义） */
internal fun Ui.lucideDownload(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_download, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide refresh-cw 图标（刷新语义） */
internal fun Ui.lucideRefresh(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_refresh_cw, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide badge-check 图标（完成勾，替换 ✓ 文字；行动轨道工具完成态） */
internal fun Ui.lucideBadgeCheck(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_badge_check, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide wrench 图标（工具珠子，替换 🔧；行动轨道工具块） */
internal fun Ui.lucideWrench(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_wrench, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide brain 图标（思考珠子，替换 💭；行动轨道思考块） */
internal fun Ui.lucideBrain(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_brain, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}

/** Lucide route 图标（流程终点：两端圆点+折线路径；行动轨道末尾结尾标记） */
internal fun Ui.lucideRoute(a: Activity, color: Int, sizeDp: Int): android.graphics.drawable.BitmapDrawable {
    val px = dp(a, sizeDp)
    val src = a.resources.getDrawable(R.drawable.lucide_route, a.theme).mutate()
    src.setTint(color)
    val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    src.setBounds(0, 0, px, px)
    src.draw(c)
    return android.graphics.drawable.BitmapDrawable(a.resources, bmp)
}
