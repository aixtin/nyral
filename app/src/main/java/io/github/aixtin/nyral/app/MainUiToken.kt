package io.github.aixtin.nyral.app

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
/** Token 统计下拉面板: 标题栏下方, 向下展开 */
internal fun MainActivity.buildTokenPanel(): LinearLayout {
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
        background = GradientDrawable().apply {
        // D5-3: Discord 浅色菜单=白底+细描边, 靠阴影与描边和白底聊天区分层
        // D6-6: 补回圆角(使用者反馈面板圆角不见了)
                setColor(Ui.BG)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Ui.STROKE)
            }
        elevation = dp(4).toFloat()
        minimumWidth = dp(160)
        visibility = View.GONE
    }
    fun row(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 13f
        setTextColor(Ui.SUB)
        gravity = Gravity.CENTER
        setPadding(0, dp(2), 0, dp(2))
    }
    panel.addView(row(getString(R.string.mui_row_ctx_usage)))
    tokenPanelCtx = TextView(this).apply {
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, dp(Ui.SP3))
    }
    panel.addView(tokenPanelCtx)
    panel.addView(row(getString(R.string.mui_row_cur_usage)))
    tokenPanelSess = TextView(this).apply {
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER
    }
    panel.addView(tokenPanelSess)
    tokenPanel = panel
    return panel
}

internal fun MainActivity.toggleTokenPanel() {
    val p = tokenPanel ?: return
    val show = p.visibility != View.VISIBLE
    if (show) {
        refreshTokenPanel()
        tokenMask.visibility = View.VISIBLE
        // 悬浮层定位: 顶边对齐标题栏屏幕底部(titleBar.top 含状态栏偏移, 只加 height 会盖住右上角∑按钮), 右缘对齐屏幕右缘
        val lp = p.layoutParams as FrameLayout.LayoutParams
        // 状态带已下移到输入栏上方, 面板顶边回到紧贴标题栏下方
        lp.topMargin = titleBar.top + titleBar.height
        p.layoutParams = lp
        // 果冻展开: 锚点=面板右上角(∑ 图标处), 向左下角弹性弹出
        p.pivotY = 0f
        p.scaleX = 0.7f
        p.scaleY = 0.7f
        p.alpha = 0f
        p.visibility = View.VISIBLE
        // 首次展开时 GONE 状态 width=0, post 到布局完成后再取宽设 pivot
        p.post {
            p.pivotX = p.width.toFloat()
            p.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(UiMotion.DURATION_JELLY_IN)
                .setInterpolator(UiMotion.jelly())
                .start()
        }
    } else {
        hideTokenPanel()
    }
}

internal fun MainActivity.hideTokenPanel() {
    // 遮罩无条件立即撤：曾绑死在"面板可见+160ms 动画跑完"之后，面板先销毁时遮罩永久残留吞全屏触摸，
    // 而点遮罩/返回键都走本函数又被入口 return 挡回，形成死结（2026-10-06 一路返回后界面卡死实锤）
    tokenMask.visibility = View.GONE
    val p = tokenPanel ?: return
    if (p.visibility != View.VISIBLE) return
    p.animate().cancel()
    p.animate()
        .scaleX(UiMotion.JELLY_HIDE_SCALE).scaleY(UiMotion.JELLY_HIDE_SCALE).alpha(0f)
        .setDuration(UiMotion.DURATION_JELLY_OUT)
        .setInterpolator(UiMotion.easeOut())
        .withEndAction {
            p.visibility = View.GONE
        }
        .start()
}

/** 主页状态带: 左"供应商 · 模型"(可压缩) / 右"上下文 tok"(永不压缩), 圆点随输出状态变色 */
internal fun MainActivity.refreshStatusStrip() {
    if (!statusStripReady) return
    val cfg = ApiConfig.snapshot()
    // 未配 Key(且非本地模型)时不要显示预设的兜底模型名, 否则使用者会误以为已经可用
    if (cfg.apiKey.isBlank() && cfg.localUri.isBlank()) {
        statusModel.text = getString(R.string.status_model_unconfigured)
        statusCtx.visibility = View.GONE
        statusDot.setBackgroundColor(Ui.SUB)
        return
    }
    val model = shortModelLabel(cfg.model.ifBlank { getString(R.string.model_default) }, cfg.providerId)
    statusModel.text = cfg.label.ifBlank { cfg.providerId } + " · " + model
    val ctx = TokenStore.lastPrompt(this)
    statusCtx.text = if (ctx > 0) getString(R.string.status_ctx, formatTokens(ctx)) else ""
    // D21: 状态带仅浏览器打开时可见且只承载面板/接管入口, 模型名/上下文不再展示
    statusCtx.visibility = View.GONE
    statusDot.setBackgroundColor(if (session.aiBusy) Ui.PRIMARY else Ui.SUB)
}

/** 与左侧「供应商」重复的厂商名 */
internal val MODEL_VENDOR_NOISE = setOf(
    "deepseek", "deepseek-ai", "qwen", "qwenlm", "tongyi", "anthropic", "openai",
    "google", "meta", "meta-llama", "mistralai", "moonshot", "moonshotai",
    "zhipu", "zhipuai", "thudm", "baidu", "xai", "nvidia", "minimax",
    "bytedance", "tencent", "stepfun", "01-ai", "01ai", "internlm",
    "baichuan", "microsoft", "cohere", "perplexity", "alibaba", "amazon"
)

/** 家族/系列名: 左侧供应商已能覆盖这层语义 */
internal val MODEL_FAMILY_NOISE = setOf(
    "claude", "llama", "mistral", "mixtral", "kimi", "glm", "chatglm",
    "ernie", "grok", "gemini", "gemma", "phi", "nemotron", "hunyuan",
    "doubao", "sonar", "yi", "command"
)

/** 泛后缀: 单看没分辨力, 只在必要时跟随 */
internal val MODEL_SUFFIX_NOISE = setOf(
    "instruct", "chat", "preview", "thinking", "reasoning", "fast", "turbo",
    "exp", "experimental", "alpha", "beta", "vl", "vision", "omni",
    "coder", "expert", "it", "base", "hf"
)

/** 档位词: 有信息量 */
internal val MODEL_TIER_WORDS = setOf(
    "pro", "max", "mini", "ultra", "flash", "lite", "plus",
    "large", "small", "nano", "air"
)

/** 2=版本/参数(最高信息量) 1=档位词 0=泛后缀 -1=普通词(遇到即剪断) */
internal fun modelTokenScore(t: String): Int {
    val l = t.lowercase()
    if (t.any { it.isDigit() }) return 2
    if (l in MODEL_TIER_WORDS) return 1
    if (l in MODEL_SUFFIX_NOISE) return 0
    return -1
}

/**
 * 模型名瘦身(v4, 2026-11-10): 左侧已单独显示供应商, 模型名只留辨识用的部分。
 * 不靠穷举已知模型, 走通用规则: 剥 vendor/ -> 剥重复厂商/家族首段 -> 超长时从尾部
 * 收集含数字/档位的关键 token(最多 3 段), 低价值泛后缀在有多段时优先丢弃。
 * deepseek-ai/DeepSeek-V4-Pro -> V4-Pro
 * nvidia/nemotron-3.5-super-vl-120b-a12b -> 120b-a12b
 * 陌生模型 MyCoolModel-Ultra-Long-70B-Instruct-v2 -> 70B-Instruct-v2
 */
internal fun shortModelLabel(model: String, pid: String = "", max: Int = 16): String {
    var s = model.trim()
    // 1) 去 vendor/ 前缀
    val slash = s.lastIndexOf('/')
    if (slash in 1 until s.length - 1) s = s.substring(slash + 1)
    // 2) 去无信息量的日期/构建号后缀(20250929 之类)
    s = s.replace(Regex("[-_.]?(?:20\\d{6}|\\d{8})$"), "").ifBlank { s }
    val all = s.split(Regex("[-_\\s]+")).filter { it.isNotBlank() }
    if (all.isEmpty()) return model.trim()
    // 3) 连续剥掉与供应商/家族重复的首段(同时用当前 providerId 动态匹配, 覆盖陌生厂商)
    val pidNorm = pid.lowercase().replace(Regex("[^a-z0-9]"), "")
    var k = 0
    while (k < all.size - 1) {
        val t = all[k].lowercase()
        val tn = t.replace(Regex("[^a-z0-9]"), "")
        val hit = t in MODEL_VENDOR_NOISE || t in MODEL_FAMILY_NOISE ||
            (pidNorm.isNotEmpty() && tn.isNotEmpty() && (tn == pidNorm || pidNorm in tn))
        if (!hit) break
        k++
    }
    var parts = all.drop(k)
    var out = parts.joinToString("-")
    // 剥狠了(如 glm-4.6 只剩 4.6)就退回不剥, 保住系列名
    if (out.length < 4) {
        parts = all
        out = parts.joinToString("-")
    }
    if (out.length <= max) return out
    // 4) 仍超长: 从尾部收集关键 token(遇到普通词剪断), 最多 3 段
    val tail = ArrayList<String>()
    for (i in parts.indices.reversed()) {
        if (modelTokenScore(parts[i]) < 0) break
        tail.add(0, parts[i])
        if (tail.size >= 3) break
    }
    if (tail.isEmpty()) {
        tail.clear()
        tail.addAll(parts.takeLast(2))
    } else if (tail.size >= 3 && modelTokenScore(tail[0]) == 0 &&
        tail.drop(1).joinToString("-").length >= 8
    ) {
        // 3 段且首段只是泛后缀时丢掉它, 优先保住参数/版本
        tail.removeAt(0)
    }
    out = tail.joinToString("-")
    while (out.length > max && tail.size > 1) {
        tail.removeAt(0)
        out = tail.joinToString("-")
    }
    if (out.length > max) out = out.takeLast(max)
    if (out.length < 4) {
        val o = parts.joinToString("-")
        out = if (o.length > max) o.takeLast(max) else o
    }
    return out
}

internal fun MainActivity.refreshTokenPanel() {
    tokenPanelCtx.text = formatTokens(TokenStore.lastPrompt(this)) + " tokens"
    val (sp, sc) = TokenStore.sessionStats(this, currentSessionId)
    tokenPanelSess.text = formatTokens(sp + sc) + " tokens"
}

internal fun MainActivity.closeDrawer() {
    if (!drawerOpen) return
    // 关闭汉堡页时搜索框一并收回: 否则下次打开仍停在展开态, 挤压标题并保留上次的搜索词
    if (searchExpanded) collapseSearchBox()
    drawerOpen = false
    animateDrawerTo(false)
}
