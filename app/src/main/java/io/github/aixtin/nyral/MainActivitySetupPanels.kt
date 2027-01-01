package io.github.aixtin.nyral

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.buildDrawer
import io.github.aixtin.nyral.app.buildTokenPanel
import io.github.aixtin.nyral.app.closeDrawer
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.drawerRadiusPx
import io.github.aixtin.nyral.app.hideTokenPanel
import io.github.aixtin.nyral.app.outline
import io.github.aixtin.nyral.app.refreshGateButtons
import io.github.aixtin.nyral.browser.BrowserPage
import io.github.aixtin.nyral.browser.mountBrowserCapsule
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi

private const val DRAWER_MASK_ELEVATION_DP = 12

internal fun MainActivity.setupAttachPanelAndSideDrawer() {
    dockContent.addView(inputBar)
    refreshGateButtons()
    // 门禁档位全局唯一: 任一处(设置页/首屏卡片/底栏弹窗)改档后统一刷新所有入口显示
    val modeListener: (String) -> Unit = {
        runOnUiThread {
            refreshGateButtons()
        }
    }
    gateModeListener = modeListener
    SecurityConfig.addModeListener(modeListener)
    // 一体式(定稿): dockContent 只挂输入条整体(状态带/附件预览/输入栏), 由键盘 insets 顶起。
    // 附件选择改为 PopupWindow 弹窗, 不再有底部抽屉占位高度。
    // 三件独立浮在聊天背景上, 外层不再带阴影或左右卡边
    dockContent.elevation = 0f
    dockContent.clipChildren = false
    dockContent.clipToPadding = false
    overlayHost.addView(dockContent, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
        bottomMargin = dp(Ui.SP4)
    })
    // 列表底部留出输入栏高度: 最后一条气泡能完整停在栏上方, 滚动过程则可穿到栏下(渐隐吃掉)
    // 底部让位(padding)由布局回调兜底校正(输入栏高度变化/多行输入时跟随)。
    dockContent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        padShrinkAllowed = true
        pendingBottomPad = -1
        applyBottomOcclusion(0)
        padShrinkAllowed = false
    }
    main.addView(bodyWrap, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    // 左侧抽屉: 遮罩 + 面板
    drawerMask = View(this).apply {
        // 与卡片同轮廓、同变换的压暗层; 透明度由 DrawerMotion 按 drawerP 统一驱动
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        visibility = View.GONE
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, drawerRadiusPx())
            }
        }
        elevation = dp(DRAWER_MASK_ELEVATION_DP).toFloat()
        setOnClickListener { closeDrawer() }
    }
    root.addView(drawerMask, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    buildDrawer()
    // 全局已 adjustNothing(见 onCreate 开头): 键盘始终纯悬浮, 主界面与抽屉底部都不被顶起, 无需按焦点切换
    // 抽屉背景铺满全屏, 让卡片上下留白与抽屉同色; 内容 wrapper 仍保持 DRAWER_WIDTH
    root.addView(drawerPanel, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    // 抽屉层级压到壁纸层之下(使用者拍板): 壁纸与主界面同层滑走, 抽屉从最底下露出
    if (root.indexOfChild(drawerPanel) != 0) {
        root.removeView(drawerPanel)
        root.addView(drawerPanel, 0)
    }
}
internal fun MainActivity.setupBrowserLayerAndCallbacks() {
    // 浏览器全屏层(2026-12-27 砍抽屉): 挂在 main 之上盖住聊天,
    // 自带 elevation 5dp 低于胶囊(6dp)与门禁确认面板(7dp)——
    // 全屏里门禁照样弹最上, HTML/全屏层都批准不了确认
    root.addView(browserPage.root, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
    root.addView(main)
    // 门禁底部确认面板: 遮罩+面板挂 root 最上层(main 之后)
    ensureSecuritySheetHost()
    // 门禁改版: 界面重建后补一次队列同步, 待确认申请重新弹出面板(chatRec 此处已就绪)
    chatRec.post { syncSecurityRows(SecurityUi.snapshot()) }
    // 前台浏览器胶囊: 收起后挂在 root 上的应用内悬浮层
    mountBrowserCapsule()
    browserPage.onPreOpen = {
        // 全屏展开即移除首屏欢迎卡(整屏被浏览器占住, 空态卡失去意义)
        removeWelcomeIntro()
    }
    browserPage.onPreClose = {
        chatRec.visibility = View.VISIBLE
        if (messages.isEmpty()) appendWelcomeIntro()
    }
    browserPage.onOpenChange = { open ->
        if (open) {
            removeWelcomeIntro()
            // 全屏层盖住聊天: 消息列表藏起免得在层下白白布局/被读屏扫到
            chatRec.visibility = View.INVISIBLE
        } else {
            main.visibility = View.VISIBLE
            chatRec.visibility = View.VISIBLE
            if (messages.isEmpty()) appendWelcomeIntro()
        }
    }
    browserPage.onTakeoverChange = { _ ->
        // 接管/交还只切网页触摸与橙框(在 BrowserPage 内), 聊天层不动
        chatRec.visibility = if (browserPage.open && !browserPage.capsuled) View.INVISIBLE else View.VISIBLE
    }
}
internal fun MainActivity.setupTokenPanel() {
    // Token 面板外点遮罩: 全屏透明, 面板展开时可见, 点击即收起; 置于面板之下、聊天内容之上
    tokenMask = View(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        visibility = View.GONE
        setOnClickListener { hideTokenPanel() }
    }
    root.addView(tokenMask, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // Token 统计面板改为 root 悬浮层: 锚定标题栏右侧下方, 不参与 main 布局流, 展开时不会推挤聊天记录
    // 宽度随内容自适应(2026-12-08 使用者反馈半屏宽太占地方), 由面板自身 minWidth 兜底
    root.addView(buildTokenPanel(), FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.END))
}
