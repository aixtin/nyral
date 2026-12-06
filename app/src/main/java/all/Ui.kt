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
 * 全局 UI 规范（主页与设置系页面共用，消除割裂感）
 * 视觉基调与 MainActivity 对齐：
 * - 背景 #F7F7F8（浅灰）
 * - 卡片/标题栏白色、主色 #0B93F6、正文 #1A1A1A、次要 #999999
 * - 输入框圆角浅灰底 #EFEFF1、主按钮圆角蓝底白字
 */
object Ui {
    // 语义色随当前主题动态刷新（启动/切换主题时由 Ui.applyTheme 统一赋值）
    @Volatile var BG: Int = DefaultTheme.bg
    @Volatile var PRIMARY: Int = DefaultTheme.primary
    @Volatile var PRIMARY_LIGHT: Int = DefaultTheme.primaryLight
    @Volatile var TEXT: Int = DefaultTheme.text
    @Volatile var SUB: Int = DefaultTheme.sub
    @Volatile var DIVIDER: Int = DefaultTheme.divider
    @Volatile var INPUT_BG: Int = DefaultTheme.inputBg
    @Volatile var STROKE: Int = DefaultTheme.stroke
    @Volatile var DANGER: Int = DefaultTheme.danger
    @Volatile var DANGER_LIGHT: Int = DefaultTheme.dangerLight
    @Volatile var SURFACE: Int = DefaultTheme.surface
    /** 选中圆点绿（勾选标记统一用绿色点，LED 荧光绿） */
    val GREEN = 0xFF00E676.toInt()
    /** 成功状态绿（状态徽标/已授权文案，深浅底都可读，iOS 系绿） */
    val OK = 0xFF34C759.toInt()

    // ===== 间距令牌（2026-10-29 4pt 网格宪法） =====
    // 仅用于 padding/margin；圆角/描边/图标尺寸不在此列。新代码一律用令牌, 禁止裸数字。
    const val SP1 = 4    // 紧凑关联(图标与文字间)
    const val SP2 = 8    // 组件内元素间距
    const val SP3 = 12   // 气泡/卡片横向 padding、行间
    const val SP4 = 16   // 卡片内边距
    const val SP5 = 20   // 区块分隔
    const val SP6 = 24   // 大区块/屏级留白

    // ===== 字号令牌（2026-12-06 四档制，聊天页与正文统一口径） =====
    // 只允许这四档。11=辅助/计数, 13=次级(思考行/工具行/摘要), 15=正文, 17=标题
    const val FS_CAP = 11f
    const val FS_SM = 13f
    const val FS_BASE = 15f
    const val FS_LG = 17f

    // ===== 圆角令牌（两档：卡片/气泡） =====
    const val R_SM = 8
    const val R_MD = 12
    const val R_LG = 16
/** 用户长消息折叠行数: 超过即收起, 点开全文(2026-12-06) */
internal const val USER_FOLD_LINES = 6


    /** 应用主题：刷新全局语义色（MainActivity 启动/切换主题时调用一次） */
    fun applyTheme(t: AppTheme) {
        BG = t.bg
        PRIMARY = t.primary
        PRIMARY_LIGHT = t.primaryLight
        TEXT = t.text
        SUB = t.sub
        DIVIDER = t.divider
        INPUT_BG = t.inputBg
        STROKE = t.stroke
        DANGER = t.danger
        DANGER_LIGHT = t.dangerLight
        SURFACE = t.surface
        // Markdown 流内语义色随主题：标题=正文色（加粗+字号强调），链接/引用竖线=主色
        // （原硬编码深蓝在 KiwiDark/Oled 暗色气泡上几乎不可读）
        MdSpannable.headingColor = t.text
        MdSpannable.linkColor = t.primary
        // 引用竖线: 次级灰半透明(D3 Discord 质感——引用条用灰, blurple 竖条太抢眼)
        val q = t.sub
        MdSpannable.quoteBarColor = Color.argb(0x59, Color.red(q), Color.green(q), Color.blue(q))
    }


    fun dp(a: Activity, v: Int): Int = (v * a.resources.displayMetrics.density).toInt()


    /** 行内点缀圆点 span：LED 灯效果 = 亮绿核心 + 半透明光晕，以文字行中线垂直居中（替代 AbsoluteSizeSpan 的基线偏移导致的点不居中） */
    class CenterDotSpan(private val color: Int, private val sizePx: Int, private val gapPx: Int) : android.text.style.ReplacementSpan() {
        private val coreR = sizePx / 2f
        private val glowR = coreR * 1.5f
        private val glowColor = android.graphics.Color.argb(110,
            android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color))
        override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int = (glowR * 2f).toInt() + gapPx
        override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
            val cy = (top + bottom) / 2f
            val cx = x + glowR
            val oldColor = paint.color
            paint.isAntiAlias = true
            // 光晕（先画）
            paint.color = glowColor
            canvas.drawCircle(cx, cy, glowR, paint)
            // 核心（后画盖在光晕上）
            paint.color = color
            canvas.drawCircle(cx, cy, coreR, paint)
            paint.color = oldColor
        }
    }

    /** 行内垂直居中的实心圆点 span 工厂（sizeDp 为圆点直径 dp） */
    fun centerDot(a: Activity, color: Int, sizeDp: Int): CenterDotSpan = CenterDotSpan(color, dp(a, sizeDp), dp(a, 1))


    /**
     * 限制最大高度的 ScrollView：内容不超过 maxHeight 时收缩到内容高度(不产生空白)，
     * 内容超过 maxHeight 时封顶该高度并内部滚动。
     */
    class MaxHeightScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val capped = when {
                mode == View.MeasureSpec.UNSPECIFIED ->
                    View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST)
                size > maxHeight ->
                    View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST)
                else -> heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, capped)
        }
    }
}

/**
 * 主题化开关（自绘）：胶囊轨道 INPUT_BG→PRIMARY 随进度过渡 + 白色圆点滑块 + 180ms 减速动画。
 * 语义对齐平台 Switch：setChecked 静默置位不触发回调，点击翻转才回调。
 * 不用原生 Switch——MIUI/HyperOS 等皮肤在运行时覆盖其轨道资源，tint 与替换 drawable 均无效。
 */
class SwitchView(context: Context) : View(context) {
    init { isClickable = true }
    var isChecked: Boolean = false
        set(on) {
            field = on
            anim?.cancel(); anim = null
            progress = if (on) 1f else 0f
            invalidate()
        }
    private var checkListener: ((Boolean) -> Unit)? = null
    private var progress = 0f
    private var anim: ValueAnimator? = null
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x22000000
    }

    fun setOnCheckedChangeListener(l: ((Boolean) -> Unit)?) { checkListener = l }

    override fun performClick(): Boolean {
        val to = !isChecked
        isChecked = to
        progress = if (to) 0f else 1f   // 从另一端起步做过渡动画
        animateTo(to)
        checkListener?.invoke(to)
        return true
    }

    private fun animateTo(target: Boolean) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(progress, if (target) 1f else 0f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(dp(44), dp(26))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // 轨道：禁用置灰，否则 INPUT_BG→PRIMARY 随开合进度过渡
        trackPaint.color = if (!isEnabled) Ui.STROKE else lerp(Ui.INPUT_BG, Ui.PRIMARY, progress)
        canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, trackPaint)
        // 滑块：白色圆点 + 极淡描边增强浅底可见性
        val pad = h * 0.12f
        val r = (h - pad * 2f) / 2f
        val cx = pad + progress * (w - pad * 2f - r * 2f) + r
        thumbPaint.alpha = if (!isEnabled) 178 else 255
        canvas.drawCircle(cx, h / 2f, r, thumbPaint)
        canvas.drawCircle(cx, h / 2f, r - ringPaint.strokeWidth / 2f, ringPaint)
    }

    private fun lerp(a: Int, b: Int, t: Float): Int = Color.argb(
        255,
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()
}
