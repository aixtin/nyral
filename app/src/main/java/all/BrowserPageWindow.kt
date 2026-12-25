package io.github.aixtin.nyral

import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import android.widget.Toast

internal fun BrowserPage.setWindowRect(top: Int, height: Int) {
    val lp = root.layoutParams as FrameLayout.LayoutParams
    lp.topMargin = top
    lp.height = height
    root.layoutParams = lp
}

/** 悬浮聊天模式(输入框上方控制条接管)时隐藏浏览器页底部按钮, 接管全幅/汉堡时显示 */
internal fun BrowserPage.setBottomTakeoverVisible(v: Boolean) {
    takeover.visibility = if (v) View.VISIBLE else View.GONE
}

internal fun BrowserPage.toggleTakeover() {
    taken = !taken
    onTakeoverChange?.invoke(taken)
    if (taken) {
        takeover.text = act.getString(R.string.br_return_ai)
        highlight.clearTarget()
        paintStatus(act.getString(R.string.br_returned_hint))
        Toast.makeText(act, act.getString(R.string.br_taken_hint), Toast.LENGTH_SHORT).show()
    } else {
        takeover.text = act.getString(R.string.br_takeover)
        paintStatus(act.getString(R.string.br_ai_resume))
        Toast.makeText(act, act.getString(R.string.br_returned_ai), Toast.LENGTH_SHORT).show()
    }
}

internal fun BrowserPage.paintStatus(s: String) {
    act.runOnUiThread {
        if (drawerStatusInitialized) drawerStatus.text = s
        // 2026-12-05: 同步到状态带左侧动作短句(浏览器模式可见)
        act.setBrowserAction(s)
    }
}

/** 首次呼出自动加载默认页(手势路径不经过 open(url) 时兜底) */
internal fun BrowserPage.ensureLoad() {
    if (!loaded) {
        loaded = true
        // 与 onPageFinished 的最终态同文案: 本地欢迎页秒加载完成, 写"已就绪"会被立刻覆盖成"欢迎页"(闪变)
        paintStatus(act.getString(R.string.br_welcome_page))
        loadDoneLatch = CountDownLatch(1)
        // 懒创建: 先回主线程, 再 post 一帧, 让滑入动画起跑后才付 WebView 构造代价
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

/** 打开/关闭 整页平移动画 */
internal fun BrowserPage.slideIn() {
    open = true
    slideAnimating = true
    // 动画开始前先让宿主收缩窗口(标题栏下~输入框上), 滑入的即中间尺寸, 避免先全屏再跳变
    onPreOpen?.invoke()
    root.post {
        root.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        // 终点跟抽屉进度走(2026-12-25): 从终端打开时抽屉还开着, 写死 0 会钉在原地不跟主界面共进退
        val endX = act.DRAWER_WIDTH * act.drawerP.coerceIn(0f, 1f)
        root.animate().translationX(endX).alpha(1f).setDuration(280).setInterpolator(DecelerateInterpolator(1.2f))
            .withEndAction {
                root.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
                slideAnimating = false
                act.renderDrawer()
                onOpenChange?.invoke(true)
            }.start()
    }
}
/** 关闭浏览器时复位接管态: 手势/动画/工具关闭统一入口, 防止重开后按钮文字/聊天区与 taken 不一致 */
internal fun BrowserPage.resetTakeoverState() {
    if (taken) {
        taken = false
        takeover.text = act.getString(R.string.br_takeover)
        onTakeoverChange?.invoke(false)
    }
}

internal fun BrowserPage.slideOut(onDone: (() -> Unit)? = null) {
    open = false
    slideAnimating = true
    resetTakeoverState()
    if (hamburgerOpen) collapseHamburger()
    highlight.clearTarget()
    // 2026-12-09: 滑出起跑前通知宿主淡入消息列表——浏览器打开期间 chatRec 隐藏,
    // 若等动画结束才恢复, 内容在最后一帧整块出现, 视觉上是闪烁; 与滑出做交叉淡入
    onPreClose?.invoke()
    root.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
    root.animate().translationX(act.resources.displayMetrics.widthPixels.toFloat())
        .setDuration(280).setInterpolator(DecelerateInterpolator(1.2f))
        .withEndAction {
            root.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
            slideAnimating = false
            // 2026-12-09: 回调移到动画结束——原先在动画起跑时就恢复聊天层, 聊天层立刻盖住
            // 正在滑出的浏览器, 关闭看起来无动画; 与 slideIn 的 onOpenChange(true) 同样收尾
            onOpenChange?.invoke(false)
            onDone?.invoke()
        }.start()
}
