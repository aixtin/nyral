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

/**
 * 通用按压回弹：按下 scale 缩小约 0.9，松开 Overshoot 回弹 1.0。
 * 挂到任意可点击 View 上即可获得一致的按压缩放反馈（全局动画规范 A/B 范围）。
 */
internal fun Ui.press(v: View) {
    v.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(120).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate().scaleX(1f).scaleY(1f).setDuration(200)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
            }
        }
        false
    }
}

/** 弹窗果冻展开：锚点按屏幕上下半区自适应，pivot 指向锚点边缘，Overshoot 弹性放大 */
internal fun Ui.jellyShow(v: View, overshoot: Float = 2.2f, startScale: Float = 0.15f, duration: Long = 360) {
    v.post {
        val screenH = v.resources.displayMetrics.heightPixels
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val centerY = loc[1] + v.height / 2f
        v.pivotX = v.width / 2f
        v.pivotY = if (centerY < screenH / 2f) 0f else v.height.toFloat()
        v.scaleX = startScale
        v.scaleY = startScale
        v.alpha = 0f
        v.animate()
            .scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(duration)
            .setInterpolator(OvershootInterpolator(overshoot))
            .start()
    }
}

/**
 * 弹窗淡入+微缩放（全局弹窗出现动画）：0.92 倍轻放大 + 透明度渐入，
 * Material 风格，克制不出错；替代水墨晕开与 jelly 回弹。
 */
internal fun Ui.fadeScaleShow(v: View, startScale: Float = 0.92f, duration: Long = 250) {
    v.post {
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 2f
        v.scaleX = startScale
        v.scaleY = startScale
        v.alpha = 0f
        v.animate()
            .scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }
}


/** 状态栏：底色随主题 SURFACE，图标明暗随底亮度自适应（与主页一致） */
internal fun Ui.statusBar(a: Activity) {
    a.window.statusBarColor = Ui.SURFACE
    a.window.navigationBarColor = Ui.SURFACE
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val dark = (Color.red(Ui.SURFACE) + Color.green(Ui.SURFACE) + Color.blue(Ui.SURFACE)) / 3 < 128
        var vis = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 26 && !dark) vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        a.window.decorView.systemUiVisibility = vis
    }
}
