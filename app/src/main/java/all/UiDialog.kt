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

/** 同一 Activity 上叠加的弹窗计数：全部关闭才解除模糊 */
private val blurDepth = java.util.WeakHashMap<Activity, Int>()

/**
 * 弹窗显示时模糊页面内容，让视觉焦点落在弹窗上，避免"看弹窗还是看背景"的犹豫。
 * API 31+ 用 RenderEffect 由 GPU 实时模糊(无截图开销)；更低版本自动降级为原有遮罩。
 * 解除时机挂在弹窗窗口的 attach 状态上，不占用调用方的 setOnDismissListener。
 */
internal fun Ui.blurBehind(a: Activity, d: Dialog) {
    if (Build.VERSION.SDK_INT < 31) return
    val content = a.window?.decorView?.findViewById<View>(android.R.id.content) ?: return
    val r = dp(a, 16).toFloat()
    // 失焦感已由模糊承担，遮罩不必再压太黑
    d.window?.setDimAmount(0.3f)
    d.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            val n = (blurDepth[a] ?: 0) + 1
            blurDepth[a] = n
            if (n > 1) return
            content.setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(
                    r, r, android.graphics.Shader.TileMode.CLAMP))
        }

        override fun onViewDetachedFromWindow(v: View) {
            val n = (blurDepth[a] ?: 1) - 1
            if (n > 0) {
                blurDepth[a] = n
                return
            }
            blurDepth.remove(a)
            content.setRenderEffect(null)
        }
    })
}

// ---- 风格化弹窗（与页面同视觉：透明遮罩 + 白色圆角卡片） ----

/**
 * 创建居中圆角卡片弹窗，返回 (dialog, 内容容器)；容器已含标题与分隔线
 * @param maxHeightRatio 大于 0 时，弹窗整体高度限制为屏幕高度的该比例，内容超长可滚动，
 *                       避免长内容把按钮顶出屏幕（键盘弹出时窗口同步压缩，不会被遮挡）
 */
internal fun Ui.dialog(a: Activity, title: String, maxHeightRatio: Double = 0.0, jellyOvershoot: Float = 2.2f, animate: Boolean = false): Pair<Dialog, LinearLayout> {
    val d = Dialog(a)
    d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    d.setCanceledOnTouchOutside(true)
    val w = (a.resources.displayMetrics.widthPixels * 0.86).toInt()
    val box = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(a, 20), dp(a, 18), dp(a, 20), dp(a, 16))
        background = rounded(Ui.SURFACE, 18, a)
    }
    // animTarget: 弹窗缩放动画目标。maxHeightRatio>0 时圆角白卡归属滚动视口 sv, 动画需作用于 sv
    var animTarget: View = box
    box.addView(TextView(a).apply {
        text = title
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(TEXT)
        gravity = Gravity.CENTER_HORIZONTAL
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    box.addView(divider(a).apply {
        (layoutParams as LinearLayout.LayoutParams).topMargin = dp(a, 12)
    })

    // 键盘弹出时压缩窗口，避免输入框被遮挡
    d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

    if (maxHeightRatio > 0.0) {
        val maxH = (a.resources.displayMetrics.heightPixels * maxHeightRatio).toInt()
        // 窗口高度不再固定为 maxH: 内容少时收缩到内容高度(避免下方大片空白),
        // 内容超长时由 ScrollView 封顶 maxH 内部滚动
        // 圆角白卡背景固定在滚动视口 sv 上(高度=min(内容,maxH)), box 改透明内容容器:
        // 避免内容超长滚动时 box 顶部/底部圆角被滚出视口截成直角(ask_user 多选项弹窗 bug)
        val sv = Ui.MaxHeightScrollView(a, maxH).apply {
            background = rounded(Ui.SURFACE, 18, a)
            clipToOutline = true
        }
        box.background = null
        animTarget = sv
        sv.addView(box, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        d.setContentView(sv)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        d.window?.setGravity(android.view.Gravity.CENTER)
    } else {
        d.setContentView(box)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        d.window?.setGravity(android.view.Gravity.CENTER)
    }
    d.setOnShowListener {
        fadeScaleShow(animTarget)
    }
    blurBehind(a, d)
    return d to box
}

/**
 * 三明治结构弹窗：标题固定顶部、内容区（weight=1 可滚动）居中、底部按钮区固定。
 * 键盘弹出时窗口压缩只吃掉内容区，标题与按钮不会跟着动。
 * 内容区内的 EditText 获得焦点时自动滚动到底部，避免输入框被键盘遮挡。
 * @return (dialog, 内容容器, 底部按钮容器)
 */
internal fun Ui.dialogFixed(a: Activity, title: String, maxHeightRatio: Double, jellyOvershoot: Float = 2.2f, animate: Boolean = false): Triple<Dialog, LinearLayout, LinearLayout> {
    val d = Dialog(a)
    d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    d.setCanceledOnTouchOutside(true)
    val w = (a.resources.displayMetrics.widthPixels * 0.86).toInt()
    val maxH = (a.resources.displayMetrics.heightPixels * maxHeightRatio).toInt()

    val root = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(a, 20), dp(a, 18), dp(a, 20), dp(a, 16))
        background = rounded(Ui.SURFACE, 18, a)
    }
    root.addView(TextView(a).apply {
        text = title
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(TEXT)
        gravity = Gravity.CENTER_HORIZONTAL
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    root.addView(divider(a).apply {
        (layoutParams as LinearLayout.LayoutParams).topMargin = dp(a, 12)
    })

    // 中间内容区：占满剩余空间，可滚动
    val contentBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    val sv = ScrollView(a).apply {
        isFillViewport = true
        setBackgroundColor(Color.TRANSPARENT)
    }
    sv.addView(contentBox, android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    root.addView(sv, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    // 底部按钮区：固定不动
    val bottomBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    root.addView(bottomBox)

    // 键盘弹出时窗口压缩，只吃掉内容区高度
    d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

    // 内容区内的 EditText 获得焦点时滚动使其可见
    // 注意不能用 fullScroll(FOCUS_DOWN): 它会把焦点移交给最后一个可聚焦控件,
    // 多输入框表单(如 SSH 连接编辑)里表现为"点上面的框光标跳到最下面的框"
    root.post {
        fun reg(v: View) {
            if (v is EditText) {
                v.setOnFocusChangeListener { view, hasFocus ->
                    if (hasFocus) sv.post {
                        // requestRectangleOnScreen: 沿祖先链最小幅度滚动使该控件可见, 不碰焦点
                        view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height), true)
                    }
                }
            } else if (v is ViewGroup) {
                for (i in 0 until v.childCount) reg(v.getChildAt(i))
            }
        }
        reg(contentBox)
    }

    d.setContentView(root)
    d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    d.window?.setLayout(w, maxH)
    d.window?.setGravity(android.view.Gravity.CENTER)
    d.setOnShowListener {
        fadeScaleShow(root)
    }
    blurBehind(a, d)
    return Triple(d, contentBox, bottomBox)
}

/** 弹窗正文文本（水平居中） */
internal fun Ui.dialogText(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 14f
    setTextColor(SUB)
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(0, dp(a, 14), 0, dp(a, 18))
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** 弹窗浅灰底取消按钮 */
internal fun Ui.dialogCancelBtn(a: Activity, text: String, onClick: () -> Unit): TextView =
    TextView(a).apply {
        this.text = text
        textSize = 15f
        isClickable = true
        setTextColor(TEXT)
        gravity = Gravity.CENTER
        background = rounded(INPUT_BG, 14, a)
        setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        press(this)
        setOnClickListener { onClick() }
    }

/** 弹窗弱化文字按钮: 无底色无边框, 字号小且灰, 只做兜底操作入口(不抢视觉焦点) */
internal fun Ui.ghostBtn(a: Activity, text: String, onClick: () -> Unit): TextView =
    TextView(a).apply {
        this.text = text
        textSize = 12f
        isClickable = true
        setTextColor(SUB)
        gravity = Gravity.CENTER
        setPadding(dp(a, 10), dp(a, 4), dp(a, 10), dp(a, 4))
        setOnClickListener { onClick() }
    }

/** 自绘勾选圆点：选中=绿底白●，未选中=浅灰圆底 */
internal fun Ui.check(a: Activity, checked: Boolean): TextView = TextView(a).apply {
    gravity = Gravity.CENTER
    textSize = 9f
    includeFontPadding = false
    text = "●"
    setTextColor(if (checked) GREEN else SUB)
    layoutParams = LinearLayout.LayoutParams(dp(a, 12), dp(a, 12))
}

/** 刷新勾选圆点样式（选中=绿色小实心点，未选中=浅灰小点，视觉同呼吸灯 6dp） */
internal fun Ui.applyCheck(v: TextView, checked: Boolean, a: Activity) {
    v.text = "●"
    v.setTextColor(if (checked) GREEN else SUB)
}
