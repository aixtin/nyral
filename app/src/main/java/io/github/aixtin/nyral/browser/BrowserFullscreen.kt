package io.github.aixtin.nyral.browser

import android.view.View
import android.view.animation.DecelerateInterpolator
import java.util.concurrent.CountDownLatch
import android.widget.Toast
import io.github.aixtin.nyral.R

/**
 * 浏览器全屏层展开/收起/接管(2026-12-27 砍抽屉): 取代旧
 * BrowserPageWindow 的滑入窗格。根容器恒为全屏尺寸(胶囊/关闭态
 * 移到屏外但保持布局, scan/click 坐标与视口尺寸不塌), 展开只是
 * 把它移回屏内——没有第二套窗口尺寸, 也没有抽屉手势。
 */

/** 横幅理由清洗(纯函数, 单测钉死): 压空白、截长, 她写多长横幅都不成墙 */
internal fun browserBannerReason(raw: String): String =
    raw.trim().replace(Regex("\\s+"), " ").take(60)

/** 横幅显隐/文案跟状态走: 有理由才显, 接管中按钮变交还, 交还后理由清空横幅退场 */
internal fun BrowserPage.refreshTakeoverBanner() {
    act.runOnUiThread {
        if (!bannerViewInitialized) return@runOnUiThread
        val reason = bannerReason
        if (reason.isBlank()) {
            bannerView.visibility = View.GONE
        } else {
            bannerView.visibility = View.VISIBLE
            bannerText.text = act.getString(
                if (taken) R.string.br_banner_taken else R.string.br_banner_need, reason)
            bannerBtn.text = act.getString(
                if (taken) R.string.browser_giveback else R.string.browser_takeover)
        }
    }
}

/** AI 交接管(takeover 动作)时挂横幅: 没现成理由就用默认话, 不让使用者猜 */
internal fun BrowserPage.showTakeoverBanner(reason: String = "") {
    if (reason.isNotBlank()) bannerReason = browserBannerReason(reason)
    else if (bannerReason.isBlank()) bannerReason = act.getString(R.string.br_banner_default_reason)
    refreshTakeoverBanner()
}

internal fun BrowserPage.toggleTakeover() {
    taken = !taken
    // 交还即收横幅: 事情办完了, 别留一条「需要你接管」继续喊; 再需要时
    // show=true/takeover 动作会重新挂。顶栏接管钮常驻, 手动再接管不受影响
    if (!taken) bannerReason = ""
    refreshTakeoverBanner()
    takeoverBtn.text = act.getString(if (taken) R.string.browser_giveback else R.string.browser_takeover)
    // 接管橙框: 只在全屏层、只在接管中出现; 截图前由 shot 路径隐藏
    takeoverFrame.visibility = if (taken) View.VISIBLE else View.GONE
    onTakeoverChange?.invoke(taken)
    if (taken) {
        highlight.clearTarget()
        paintStatus(act.getString(R.string.br_returned_hint))
        Toast.makeText(act, act.getString(R.string.br_taken_hint), Toast.LENGTH_SHORT).show()
    } else {
        paintStatus(act.getString(R.string.br_ai_resume))
        Toast.makeText(act, act.getString(R.string.br_returned_ai), Toast.LENGTH_SHORT).show()
    }
}

/** AI 动作播报: 只写全屏层状态行, 不再往聊天状态带塞短句 */
internal fun BrowserPage.paintStatus(s: String) {
    act.runOnUiThread {
        if (statusViewInitialized) {
            statusView.text = s
            statusView.visibility = if (s.isBlank()) View.GONE else View.VISIBLE
        }
    }
}

/** 地址栏回显当前页(编辑中不抢使用者输入); 胶囊标签同步域名 */
internal fun BrowserPage.refreshAddressBar(url: String?) {
    val s = url ?: return
    act.runOnUiThread {
        if (addressBarInitialized && !addressBar.isFocused) addressBar.setText(s)
        act.updateBrowserCapsuleLabel()
    }
}

/** 首次呼出自动加载默认页(无 url 的 open 兜底) */
internal fun BrowserPage.ensureLoad() {
    if (!loaded) {
        loaded = true
        paintStatus(act.getString(R.string.br_welcome_page))
        loadDoneLatch = CountDownLatch(1)
        // 懒创建: 先回主线程, 再 post 一帧, 让展开动画起跑后才付 WebView 构造代价
        act.runOnUiThread {
            root.post {
                val html = act.assets.open("home.html").bufferedReader().use { it.readText() }
                web.loadDataWithBaseURL(
                    "file:///android_asset/home.html",
                    html.replace("AI 浏览器驾驶舱", act.getString(R.string.br_home_sub)),
                    "text/html", "utf-8", null
                )
            }
        }
    }
}

/** 展开全屏层(show=true/点胶囊/接管): 胶囊消失, 聊天层让位 */
internal fun BrowserPage.showFullscreen() {
    // 展开前重请 insets: 顶栏状态栏避让 padding 以最新派发为准
    root.requestApplyInsets()
    if (capsuled) { capsuled = false; onCapsuleChange?.invoke(false) }
    open = true
    layerAnimating = true
    onPreOpen?.invoke()
    root.post {
        root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        root.animate().translationX(0f).alpha(1f).setDuration(240)
            .setInterpolator(DecelerateInterpolator(1.2f))
            .withEndAction {
                root.setLayerType(View.LAYER_TYPE_NONE, null)
                layerAnimating = false
                onOpenChange?.invoke(true)
            }.start()
    }
}

/** 关闭时复位接管态: 工具/✕/返回统一入口, 防重开后按钮文字与 taken 不一致 */
internal fun BrowserPage.resetTakeoverState() {
    if (taken) {
        taken = false
        takeoverBtn.text = act.getString(R.string.browser_takeover)
        takeoverFrame.visibility = View.GONE
        onTakeoverChange?.invoke(false)
    }
    bannerReason = ""
    refreshTakeoverBanner()
}

/** 关闭全屏层并关页: 移到屏外, 动画结束回调清 DOM(见 close) */
internal fun BrowserPage.hideFullscreen(onDone: (() -> Unit)? = null) {
    if (capsuled) { capsuled = false; onCapsuleChange?.invoke(false) }
    open = false
    layerAnimating = true
    resetTakeoverState()
    highlight.clearTarget()
    onPreClose?.invoke()
    root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    root.animate().translationX(act.resources.displayMetrics.widthPixels.toFloat())
        .setDuration(240).setInterpolator(DecelerateInterpolator(1.2f))
        .withEndAction {
            root.setLayerType(View.LAYER_TYPE_NONE, null)
            layerAnimating = false
            onOpenChange?.invoke(false)
            onDone?.invoke()
        }.start()
}
