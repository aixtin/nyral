package io.github.aixtin.nyral.browser

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.R

/** 全屏层顶栏高度(dp): WebView/高亮层据此下移, 页面内容不被顶栏盖住 */
internal const val BROWSER_TOOLBAR_DP = 56

/** 接管橙框色(与暗号卡全屏层同色): 只在全屏层接管中出现, 截图前隐藏 */
internal const val BROWSER_TAKEOVER_ORANGE = 0xFFFF7043.toInt()

/**
 * BrowserPage 全屏层根容器(2026-12-27 砍抽屉): 顶栏(后退/地址栏/
 * 刷新/接管/收起/关闭) + 状态行 + 接管橙框。WebView 懒创建后插到
 * 索引 0(顶栏之下、顶栏高度之下)。关闭/胶囊态根容器移到屏外但
 * 保持全屏布局, scan/click 视口不塌。
 */
internal fun BrowserPage.initRootUi() {
    root = FrameLayout(act).apply {
        setBackgroundColor(Ui.BG)
        // 状态栏避让(2026-12-27 atin 真机: 顶栏压着时间电量): 全屏层挂在
        // edge-to-edge 的 root 上, 自己吃 statusBars/navigationBars insets
        // 转成 padding, 顶栏/状态行/WebView 都在 padding 内布局不重叠。
        // 不消费 insets, 主聊天层还要用同一份。
        setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            val bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            v.setPadding(0, top, 0, bottom)
            insets
        }
        // 初始屏外: 全屏布局照常, 展开时移回屏内
        translationX = act.resources.displayMetrics.widthPixels.toFloat()
        // 层级: 盖聊天层, 低于门禁确认面板(7dp)与胶囊(6dp)——
        // 全屏层里门禁照样弹在最上, HTML 批准不了确认
        elevation = act.dp(5).toFloat()
        // 高亮层与 WebView 同偏移, 坐标框才对得上页面元素
        addView(highlight, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { topMargin = act.dp(BROWSER_TOOLBAR_DP) })
        // 接管橙框: 只描边不挡触摸, 接管中才可见
        takeoverFrame = View(act).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(act.dp(3), BROWSER_TAKEOVER_ORANGE)
            }
            isClickable = false
            visibility = View.GONE
        }
        addView(takeoverFrame, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        toolbar = buildBrowserToolbar()
        addView(toolbar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, act.dp(BROWSER_TOOLBAR_DP), Gravity.TOP))
        // 状态行: 顶栏正下方一条 AI 动作播报, 无播报时隐藏不占页面
        statusView = TextView(act).apply {
            textSize = 11f; setTextColor(Ui.SUB); isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(act.dp(14), act.dp(3), act.dp(14), act.dp(3))
            background = GradientDrawable().apply { setColor(Ui.SURFACE) }
            visibility = View.GONE
        }
        addView(statusView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ).apply { topMargin = act.dp(BROWSER_TOOLBAR_DP) })
        // 接管横幅: 底部一条, 左理由右接管/交还钮; show=true 或 AI 交接管时才显,
        // 平时 GONE 不挡页面。理由是她写的 show_reason, 系统替她说, 不靠正文喊
        bannerText = TextView(act).apply {
            textSize = 13f; setTextColor(Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bannerBtn = TextView(act).apply {
            textSize = 13f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Ui.PRIMARY); cornerRadius = act.dp(999).toFloat()
            }
            setPadding(act.dp(18), act.dp(9), act.dp(18), act.dp(9))
            setOnClickListener { toggleTakeover() }
            Ui.press(this)
        }
        bannerView = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Ui.SURFACE); cornerRadius = act.dp(16).toFloat()
                setStroke(act.dp(1), Ui.STROKE)
            }
            setPadding(act.dp(14), act.dp(10), act.dp(10), act.dp(10))
            elevation = act.dp(6).toFloat()
            visibility = View.GONE
            addView(bannerText)
            addView(bannerBtn)
        }
        addView(bannerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ).apply {
            leftMargin = act.dp(12); rightMargin = act.dp(12); bottomMargin = act.dp(12)
        })
        // 关闭/胶囊态恒在屏外: 转屏/分屏后按新宽度重贴, 防露边
        addOnLayoutChangeListener { _, _, _, r, _, _, _, _, _ ->
            val wd = r.toFloat()
            if ((!open || capsuled) && !layerAnimating && translationX != wd) translationX = wd
        }
    }
}

/** 顶栏按钮: 统一小号文字钮, 接管钮单独实色 */
private fun BrowserPage.toolbarBtn(text: String, bold: Boolean = false, onClick: () -> Unit): TextView =
    TextView(act).apply {
        this.text = text; textSize = 13f; gravity = Gravity.CENTER
        setTextColor(Ui.TEXT)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(act.dp(8), act.dp(8), act.dp(8), act.dp(8))
        setOnClickListener { onClick() }
        Ui.press(this)
    }

private fun BrowserPage.buildBrowserToolbar(): LinearLayout = LinearLayout(act).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(act.dp(6), act.dp(6), act.dp(6), act.dp(6))
    setBackgroundColor(Ui.SURFACE)
    // 后退: 网页历史优先, 无历史可退则关页(与系统返回同一语义)
    addView(toolbarBtn("‹") { if (!goBack()) close() })
    // 地址栏: 显示当前页, 可改可输搜索词, 回车直达; 手动导航即接管,
    // 免得 AI 还以为页面在自己手里 scan 到使用者刚跳走的页
    addressBar = EditText(act).apply {
        textSize = 13f; setTextColor(Ui.TEXT); isSingleLine = true
        hint = act.getString(R.string.br_address_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO
        setSelectAllOnFocus(true)
        background = GradientDrawable().apply {
            setColor(Ui.BG); cornerRadius = act.dp(999).toFloat()
            setStroke(act.dp(1), Ui.STROKE)
        }
        setPadding(act.dp(14), act.dp(7), act.dp(14), act.dp(7))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnEditorActionListener { _, actionId, _ ->
            val target = text.toString().trim()
            if (actionId == EditorInfo.IME_ACTION_GO && target.isNotEmpty()) {
                clearFocus()
                if (!taken) toggleTakeover()
                open(target, show = true)
                true
            } else false
        }
    }
    addView(addressBar)
    addView(toolbarBtn("↻") { if (loaded) web.reload() else ensureLoad() })
    takeoverBtn = toolbarBtn(act.getString(R.string.browser_takeover), bold = true) { toggleTakeover() }
    addView(takeoverBtn)
    // 收起成胶囊: 页面活着不丢, 回聊天翻历史; 与 ✕ 关页(清 DOM)分开
    addView(toolbarBtn(act.getString(R.string.br_minimize)) { minimizeToCapsule() })
    addView(toolbarBtn("✕") { close() })
}
