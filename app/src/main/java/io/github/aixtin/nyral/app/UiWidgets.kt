package io.github.aixtin.nyral.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.R

internal fun Ui.rounded(color: Int, radiusDp: Int, a: Activity): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = dp(a, radiusDp).toFloat() }

/**
 * 主题化开关（自绘 View）：胶囊轨道 INPUT_BG→PRIMARY 随进度过渡 + 白色圆点滑块，180ms 减速动画。
 * 不用原生 Switch——MIUI/HyperOS 等皮肤在运行时覆盖其轨道资源，trackTintList/替换 drawable 均无效。
 */
internal fun Ui.switch(a: Activity): SwitchView = SwitchView(a)

/** 圆角描边框：无填充，仅 stroke */
internal fun Ui.roundedBorder(strokeColor: Int, radiusDp: Int, strokeDp: Int, a: Activity): GradientDrawable =
    GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = dp(a, radiusDp).toFloat()
        setStroke(dp(a, strokeDp), strokeColor)
    }


/** 页面根布局：浅灰底竖向 */
internal fun Ui.pageRoot(a: Activity): LinearLayout = LinearLayout(a).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(BG)
    // targetSdk 36 强制 edge-to-edge(09-24): 根布局消费状态栏 inset, 顶栏不再与系统状态栏叠加
    if (Build.VERSION.SDK_INT >= 35) {
        setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            // fix(2026-11-14): 只消费状态栏时, 页面最后一行(如任务体检页保活开关 bounds [844,2353][984,2376])会被导航栏压住,
            // 使用者必须先上滑才能点到。补 navigationBars 底部 inset, 全站页面统一生效。
            val bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            v.setPadding(0, top, 0, bottom)
            insets
        }
    }
}

/** 页面标题栏：左返回 + 标题 + 可选右侧操作（底色随页面，Discord 扁平） */
internal fun Ui.titleBar(a: Activity, title: String, onBack: () -> Unit = { a.finish() },
             right: ((LinearLayout) -> Unit)? = null): LinearLayout =
    LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(a, 4), dp(a, 8), dp(a, 12), dp(a, 8))
        setBackgroundColor(Ui.BG)
        addView(ImageView(a).apply {
            setImageResource(R.drawable.lucide_arrow_left)
            setColorFilter(TEXT)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10))
            layoutParams = LinearLayout.LayoutParams(dp(a, 48), dp(a, 48))
            setOnClickListener { onBack() }
        })
        addView(TextView(a).apply {
            text = title
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TEXT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        right?.invoke(this)
    }

/** 分组标题（灰底上的小灰字） */
internal fun Ui.groupLabel(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 13f
    setTextColor(SUB)
    setPadding(dp(a, 4), dp(a, 14), dp(a, 4), dp(a, 6))
}

/** 1px 细分隔线；indentDp>0 时左缩进（对齐列表项文字起点，iOS 式） */
internal fun Ui.divider(a: Activity, indentDp: Int = 0): View = View(a).apply {
    setBackgroundColor(DIVIDER)
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 1)).apply {
        if (indentDp > 0) setMargins(dp(a, indentDp), 0, 0, 0)
    }
}

/**
 * 选项胶囊统一涂装（设计宪法：实心深色块只留给主 CTA）：
 * 选中 = 主色浅底 + 主色文字 + 1px 主色描边；未选 = 浅灰底 + 正文色文字
 */
internal fun Ui.chip(tv: TextView, selected: Boolean, a: Activity, radiusDp: Int = 14) {
    tv.setSingleLine(true)
    tv.setTextColor(if (selected) PRIMARY else TEXT)
    tv.background = GradientDrawable().apply {
        setColor(if (selected) PRIMARY_LIGHT else INPUT_BG)
        cornerRadius = dp(a, radiusDp).toFloat()
        if (selected) setStroke(dp(a, 1), PRIMARY)
    }
}

/** 白色圆角卡片容器（默认 16dp 圆角，承载一组列表项） */
internal fun Ui.card(a: Activity, radiusDp: Int = 16): LinearLayout = LinearLayout(a).apply {
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(Ui.SURFACE)
    background = rounded(Ui.SURFACE, radiusDp, a)
}

/**
 * 设置系页面专用配色（2026-12-28 atin 定范围）：只用于设置页、外观设置页及其子页面，
 * 学参考图浅灰底 + 白卡。浅色主题固定 #F5F6F8 / #FFFFFF；暗色主题保持主题原 bg/surface，
 * 不动聊天页、图标、文字色与主题名。
 */
internal fun Ui.settingsBgColor(): Int =
    if ((0.2126 * Color.red(BG) + 0.7152 * Color.green(BG) + 0.0722 * Color.blue(BG)) / 255.0 >= 0.5)
        Color.parseColor("#F5F6F8") else BG

internal fun Ui.settingsCardColor(): Int =
    if ((0.2126 * Color.red(BG) + 0.7152 * Color.green(BG) + 0.0722 * Color.blue(BG)) / 255.0 >= 0.5)
        Color.parseColor("#FFFFFF") else SURFACE

internal fun Ui.settingsPageRoot(a: Activity): LinearLayout =
    pageRoot(a).apply { setBackgroundColor(settingsBgColor()) }

internal fun Ui.settingsTitleBar(a: Activity, title: String, onBack: () -> Unit = { a.finish() },
             right: ((LinearLayout) -> Unit)? = null): LinearLayout =
    titleBar(a, title, onBack, right).apply { setBackgroundColor(settingsBgColor()) }

internal fun Ui.settingsCard(a: Activity, radiusDp: Int = 16): LinearLayout =
    card(a, radiusDp).apply { background = rounded(settingsCardColor(), radiusDp, a) }

/** 列表项左侧图标：纯字母（无底） */
internal fun Ui.iconBadge(a: Activity, ch: String): TextView =
    TextView(a).apply {
        text = if (ch.isEmpty()) "" else String(Character.toChars(ch.codePointAt(0)))
        textSize = 16f
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(a, 24), dp(a, 24))
    }


/** 列表项左侧图标：纯线条 22dp（无底） */
internal fun Ui.iconBadgeRes(a: Activity, iconRes: Int): ImageView =
    ImageView(a).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setColorFilter(Ui.TEXT)
        layoutParams = LinearLayout.LayoutParams(dp(a, 26), dp(a, 26))
    }
/** 列表项标题文字 */
internal fun Ui.itemTitle(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 16f
    setTextColor(TEXT)
}

/** 列表项副标题文字 */
internal fun Ui.itemSub(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 13f
    typeface = bodyTypeface(typeface)
    setTextColor(SUB)
    setPadding(0, dp(a, 4), 0, 0)
    maxLines = 1
    ellipsize = android.text.TextUtils.TruncateAt.END
}

/** 右侧箭头 › */
internal fun Ui.arrow(a: Activity): TextView = TextView(a).apply {
    text = "›"
    textSize = 26f
    setTextColor(Ui.SUB)
    setPadding(dp(a, 10), 0, 0, 0)
}

/** 圆角浅灰底输入框（与主页输入框一致） */
internal fun Ui.input(a: Activity, hint: String): EditText = EditText(a).apply {
    this.hint = hint
    textSize = 15f
    setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10))
    background = rounded(INPUT_BG, 12, a)
    setTextColor(TEXT)
    setHintTextColor(Ui.SUB)
}

/** 圆角主色按钮（白字） */
internal fun Ui.primaryBtn(a: Activity, text: String, onClick: () -> Unit): TextView =
    TextView(a).apply {
        this.text = text
        textSize = 15f
        isClickable = true
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = rounded(PRIMARY, 14, a)
        setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        press(this)
        setOnClickListener { onClick() }
    }

/** 圆角小按钮（浅蓝底蓝字，用于"拉取/+"等行内操作） */
internal fun Ui.lightBtn(a: Activity, text: String, onClick: () -> Unit): TextView =
    TextView(a).apply {
        this.text = text
        textSize = 13f
        isClickable = true
        setTextColor(PRIMARY)
        gravity = Gravity.CENTER
        background = rounded(PRIMARY_LIGHT, 12, a)
        setPadding(dp(a, 10), dp(a, 8), dp(a, 10), dp(a, 8))
        press(this)
        setOnClickListener { onClick() }
    }

/** 圆角浅红按钮（用于删除） */
internal fun Ui.dangerBtn(a: Activity, text: String, onClick: () -> Unit): TextView =
    TextView(a).apply {
        this.text = text
        textSize = 15f
        isClickable = true
        setTextColor(DANGER)
        gravity = Gravity.CENTER
        background = rounded(DANGER_LIGHT, 14, a)
        setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        press(this)
        setOnClickListener { onClick() }
    }

/** 表单小标签 */
internal fun Ui.fieldLabel(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 13f
    setTextColor(Ui.SUB)
    setPadding(dp(a, 2), dp(a, 10), 0, dp(a, 4))
}

/** 辅助说明文字 */
internal fun Ui.hint(a: Activity, text: String): TextView = TextView(a).apply {
    this.text = text
    textSize = 11f
    setTextColor(Ui.SUB)
    setPadding(dp(a, 2), dp(a, 3), 0, 0)
}

// ---- 弹窗聚焦：背景模糊 ----

/** 同一 Activity 上叠加的弹窗计数：全部关闭才解除模糊 */
