package io.github.aixtin.nyral.browser

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.appendWelcomeIntro
import io.github.aixtin.nyral.setupBrowserLayerAndCallbacks

/**
 * 前台浏览器胶囊(2026-12-27 本次新做): 应用内悬浮层自造的灵动岛式
 * 胶囊, 不是系统悬浮窗——不用悬浮窗权限, 就是 root 上挂一枚小胶囊。
 * 为什么要它: AI 需要前台浏览器时页面占着整屏, 使用者想把消息划到
 * 历史里看, 以前只能关浏览器(关页清 DOM, 页面就丢了)。现在点全屏层
 * 顶栏「收起」把浏览器缩成胶囊挂在界面上: 页面活着不丢、AI 工具照常
 * scan/click(接管橙框随全屏层一起在屏外, 只在全屏层出现),
 * 使用者自由翻历史, 点胶囊展开回全屏, 点胶囊上的 ✕ 才是真关页。
 * 胶囊层级压在门禁面板之下(elevation 6 < 门禁 7): HTML/胶囊都
 * 批准不了门禁, 确认永远走原生面板。
 */

/** 胶囊文案(纯函数, 单测钉死): 域名优先, 没页面就写浏览器 */
internal fun browserCapsuleLabel(url: String): String {
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
    return if (host != null) "浏览器 · $host" else "浏览器"
}

/** 收起成胶囊: 全屏层移到屏外但不关页不清 DOM, 聊天层恢复 */
internal fun BrowserPage.minimizeToCapsule() {
    if (!open || capsuled) return
    capsuled = true
    layerAnimating = true
    // 先通知宿主恢复聊天+挂胶囊, 与移出交叉, 不等动画结束才整块出现
    onCapsuleChange?.invoke(true)
    root.animate().translationX(act.resources.displayMetrics.widthPixels.toFloat())
        .setDuration(240).setInterpolator(DecelerateInterpolator(1.2f))
        .withEndAction { layerAnimating = false }.start()
}

/**
 * AI open 默认入口: 不展开全屏, 直接进胶囊态。全屏层贴屏外(与
 * minimize 同位), open=true 页面活着 scan/click 照常, 聊天层不动,
 * 只挂胶囊。全屏正展开着也收成胶囊——默认不盖聊天是硬规矩。
 */
internal fun BrowserPage.openCapsuled() {
    root.animate().cancel()
    open = true
    capsuled = true
    layerAnimating = false
    root.translationX = act.resources.displayMetrics.widthPixels.toFloat()
    root.alpha = 1f
    onCapsuleChange?.invoke(true)
}

/** 点胶囊展开全屏层 */
internal fun BrowserPage.expandFromCapsule() {
    if (!capsuled) return
    showFullscreen()
}

/** 胶囊标签跟当前页域名走(open/跳转后刷新, 胶囊没挂时无事) */
internal fun MainActivity.updateBrowserCapsuleLabel() {
    browserCapsuleLabel?.text = browserCapsuleLabel(browserPage.currentUrl)
}

/** 胶囊本体挂载 + 状态接线: setupBrowserLayerAndCallbacks 里调用一次 */
internal fun MainActivity.mountBrowserCapsule() {
    val label = TextView(this).apply {
        text = "浏览器"; textSize = 12f; gravity = Gravity.CENTER
        setTextColor(Ui.TEXT); isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(12), dp(7), dp(4), dp(7))
        setOnClickListener { browserPage.expandFromCapsule() }
    }
    val close = TextView(this).apply {
        text = "✕"; textSize = 12f; gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(dp(6), dp(7), dp(12), dp(7))
        // ✕ 才是真关页(清 DOM); 点胶囊主体只是展开, 两件事分开防误关丢页
        setOnClickListener { browserPage.close() }
    }
    val dot = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            // 橙点=浏览器还活着挂着, 与接管橙框同色系, 一眼知道没关
            setColor(0xFFFF7043.toInt())
        }
        layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            leftMargin = dp(12); gravity = Gravity.CENTER_VERTICAL
        }
    }
    val capsule = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(Ui.SURFACE)
            setStroke(dp(1), Ui.STROKE)
        }
        elevation = dp(6).toFloat() // 门禁面板 7dp 在上, 胶囊压不过确认
        visibility = View.GONE
        addView(dot); addView(label); addView(close)
    }
    browserCapsule = capsule
    browserCapsuleLabel = label
    root.addView(capsule, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
        topMargin = dp(58) // 标题栏下方悬着, 灵动岛式不占消息流
    })
    browserPage.onCapsuleChange = { capsuled ->
        if (capsuled) {
            // 聊天层恢复: 消息可自由划到历史, 浏览器在胶囊里活着不丢
            chatRec.visibility = View.VISIBLE
            if (messages.isEmpty()) appendWelcomeIntro()
            updateBrowserCapsuleLabel()
            capsule.visibility = View.VISIBLE
            capsule.alpha = 0f
            capsule.animate().alpha(1f).setDuration(200).start()
        } else {
            capsule.visibility = View.GONE
        }
    }
}
