@file:Suppress("MagicNumber", "InvalidPackageDeclaration")

package io.github.aixtin.nyral

import android.graphics.Color
import android.view.Choreographer
import android.view.View
import kotlin.math.abs

/**
 * 左抽屉动效 —— 全应用唯一实现(2026-12-09 重写, 取代 DrawerPushMotion)。
 *
 * 三条契约, 破一条就会重新长回补丁:
 *  1. [MainActivity.drawerP] ∈ [0,1] 是唯一状态量: 手指只改它, 动画也只改它;
 *  2. 所有视觉属性都是 drawerP 的纯函数, 只在 [renderDrawer] 里算; 别处不准直接写
 *     main / bgLayer / browserPage.root 的 translation 与 scale, 也不准自己算圆角;
 *  3. 吸附用临界阻尼弹簧(ω=18rad/s ≈ 220ms), 不用固定时长插值, 中途可被手指再抓。
 *
 * 分层感由四层叠加而来, 缺一层就显平:
 *  - 整页右移 W·p, 同时缩到 0.96 —— 页面变成"卡片";
 *  - 卡片边缘 22dp 圆角, 背景、内容与压暗层共用同一轮廓;
 *  - 抽屉内容滞后 0.14W 浮出, 与主界面不同速;
 *  - 卡片侧压暗 28%, 压暗层与卡片同变换并带柔和投影。
 */

/** 弹簧角频率(rad/s): 18 ≈ 220ms 落位且不过冲; 12 更"肉", 26 更生硬 */
private const val OMEGA = 18f
/** 抽屉内容滞后比例 */
private const val PARALLAX = 0.14f
/** 主界面最终缩小量 */
private const val SHRINK = 0.04f
private const val SHRINK_Y = 0.04f
/** 展开态额外顶部留白(dp): 避开状态栏图标, 底部位置不变 */
private const val TOP_DP = 16
/** 卡片圆角(dp) */
private const val RADIUS_DP = 22
/** 展开态卡片压暗深度 */
private const val DIM_ALPHA = 0.28f
private const val SETTLE_P = 0.002f
private const val SETTLE_V = 0.05f
private const val MAX_DT = 0.032f
private const val SUBSTEPS = 4
/** 初速度上限(progress/s), 防甩过头 */
private const val MAX_V = 12f

private var drawerFrame: Choreographer.FrameCallback? = null

/** 圆角(px): outline 回调唯一入口 */
internal fun MainActivity.drawerRadiusPx(): Float = dp(RADIUS_DP) * drawerP.coerceIn(0f, 1f)

/** 开合前前置: 面板与点击层就位(p 仍为 0, 不会闪) */
internal fun MainActivity.prepareDrawerOpen() {
    drawerPanel.visibility = View.VISIBLE
    drawerMask.visibility = View.VISIBLE
    // 立即按当前进度复位, 避免重开时把上一次展开的透明度和位移多画一帧
    renderDrawer()
}

/** 唯一渲染点: drawerP → 所有位移 / 缩放 / 圆角 / 压暗 / 投影 */
internal fun MainActivity.renderDrawer() {
    val p = drawerP.coerceIn(0f, 1f)
    val w = DRAWER_WIDTH.toFloat()
    val dx = w * p
    val extraTop = dp(TOP_DP) * p
    val s = 1f - SHRINK * p
    // 额外高度只从顶部扣除: 顶边下移 extraTop, 底边和底部圆角留在原位
    val sy = 1f - SHRINK_Y * p - extraTop / main.height
    val dy = main.height * SHRINK_Y * p / 2f + extraTop

    // 卡片要连同状态栏/导航栏区域一起下沉; 不透明的系统栏底色会把顶部圆角和压暗整块盖掉
    val systemBarColor = if (p > 0f) Color.TRANSPARENT else Ui.SURFACE
    if (window.statusBarColor != systemBarColor) window.statusBarColor = systemBarColor
    if (window.navigationBarColor != systemBarColor) window.navigationBarColor = systemBarColor
    // 透明导航栏默认会叠加系统灰色对比层, 展开时关闭它才能与抽屉底色完全一致
    window.isNavigationBarContrastEnforced = p == 0f

    // 所有层共用左缘/顶边锚点; 顶部留白由 dy 给出, 纵向缩放不再把底边推走
    main.pivotX = 0f
    main.pivotY = 0f
    bgLayer.pivotX = 0f
    bgLayer.pivotY = 0f
    drawerMask.pivotX = 0f
    drawerMask.pivotY = 0f

    main.translationX = dx
    main.translationY = dy
    main.scaleX = s
    main.scaleY = sy
    main.invalidateOutline()

    // 壁纸层与内容层同层同速, 且它才是可见的"卡片表面", 圆角靠它裁
    bgLayer.translationX = dx
    bgLayer.translationY = dy
    bgLayer.scaleX = s
    bgLayer.scaleY = sy
    bgLayer.invalidateOutline()

    // 浏览器窗口挂在 root 层, 跟着主界面走; 它自己的滑入滑出期间不抢变换
    if (browserPageIsInit() && browserPage.open && !browserPage.slideAnimating) {
        browserPage.root.pivotX = 0f
        browserPage.root.pivotY = 0f
        browserPage.root.translationX = dx
        browserPage.root.translationY = dy
        browserPage.root.scaleX = s
        browserPage.root.scaleY = sy
    }

    // 字幕条挂在 root 层(2026-12-25): 跟浏览器同变换, 不然侧栏滑动时它钉在原地压住抽屉
    browserCaption?.apply {
        pivotX = 0f; pivotY = 0f
        translationX = dx; translationY = dy; scaleX = s; scaleY = sy
    }

    // 抽屉内容: 滞后 + 轻微缩小 + 淡入, 才像"沉在下层"而不是贴在同层面板上
    drawerBody?.apply {
        translationX = -w * PARALLAX * (1f - p)
        alpha = 0.45f + 0.55f * p
        val inner = 1f - 0.035f * (1f - p)
        scaleX = inner
        scaleY = inner
    }

    // 压暗与点击层必须和卡片同变换: 否则圆角、上下留白会被一块全屏灰膜重新盖住
    drawerMask.translationX = dx
    drawerMask.translationY = dy
    drawerMask.scaleX = s
    drawerMask.scaleY = sy
    drawerMask.alpha = DIM_ALPHA * p
    drawerMask.invalidateOutline()
}

/**
 * 开关抽屉。v0Px 为抬手瞬间速度(px/s), 由手势层接力; 程序化开合传 0。
 * 全程只改 drawerP。
 */
internal fun MainActivity.animateDrawerTo(open: Boolean, v0Px: Float = 0f) {
    cancelDrawerAnim()
    drawerOpen = open
    prepareDrawerOpen()
    val target = if (open) 1f else 0f
    var x = drawerP
    var v = (v0Px / DRAWER_WIDTH).coerceIn(-MAX_V, MAX_V)
    var lastNanos = 0L

    val cb = object : Choreographer.FrameCallback {
        override fun doFrame(frameNanos: Long) {
            if (lastNanos == 0L) lastNanos = frameNanos
            val dt = ((frameNanos - lastNanos) / 1e9f).coerceIn(0f, MAX_DT)
            lastNanos = frameNanos
            // 半隐式欧拉, 分步积分: 低帧率下也不会发散
            val h = dt / SUBSTEPS
            repeat(SUBSTEPS) {
                val a = -OMEGA * OMEGA * (x - target) - 2f * OMEGA * v
                v += a * h
                x += v * h
            }
            drawerP = x
            renderDrawer()
            if (abs(x - target) < SETTLE_P && abs(v) < SETTLE_V) {
                drawerP = target
                renderDrawer()
                drawerFrame = null
                settleDrawer(open)
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    drawerFrame = cb
    Choreographer.getInstance().postFrameCallback(cb)
}

private fun MainActivity.settleDrawer(open: Boolean) {
    if (open) {
        // 只展开震动, 收起不震(尊重系统触觉开关)
        root.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    } else {
        drawerPanel.visibility = View.GONE
        drawerMask.visibility = View.GONE
    }
}

internal fun MainActivity.cancelDrawerAnim() {
    drawerFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
    drawerFrame = null
}
