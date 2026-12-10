package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView

private const val DRAWER_MASK_ELEVATION_DP = 12

internal fun MainActivity.setupBrowserBar() {
    // 2026-10-30 改版: 取消输入框上方的 ⌃ 折叠手柄与悬浮控制条(展开面板/遮罩那套全废),
    // 只留"面板""接管"两个入口, 挂在状态带右侧; 常态 GONE, 浏览器打开时才显示
    // 2026-11-10: 两个入口合并为一枚分段胶囊(左"面板"/右"接管"), 圆角由外层 clipToOutline 统一裁出,
    // 两段紧密贴合无间隙; 接管态文案固定两字"交还"(不再带 AI), 宽度不跳动
    browserBarSeg = LinearLayout(this).apply {
        // 2026-11-10: 高度撑满状态带底色(22dp), 圆角取底色半径 11dp, 与状态带轮廓完全重合
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // 外层底色提供完整胶囊轮廓: 主色 20% 叠在状态带上呈淡蓝, 左段透出它, 右段实色压上,
        // 两段色差即分界线, 无需额外间隙(圆角取半高, 子段不带圆角, 由 clipToOutline 统一裁出)
        background = GradientDrawable().apply {
            setColor((Ui.PRIMARY and 0x00FFFFFF) or (0x33 shl 24))
            cornerRadius = dp(11).toFloat()
        }
        clipToOutline = true
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    // 左段: 面板(浅底主色字)
    browserBarPanel = TextView(this).apply {
        text = getString(R.string.browser_panel)
        textSize = 11f
        setTextColor(Ui.PRIMARY)
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), 0)
        minWidth = dp(40)
        setOnClickListener { toggleBrowserPanel() }
        Ui.press(this)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    // 右段: 接管/交还(主色底白字), 两态均两字且 minWidth 一致, 切换不畸变
    browserBarTakeover = TextView(this).apply {
        text = getString(R.string.browser_takeover)
        textSize = 11f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        background = GradientDrawable().apply { setColor(Ui.PRIMARY) }
        setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), 0)
        minWidth = dp(40)
        setOnClickListener { browserPage.toggleTakeover() }
        Ui.press(this)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    browserBarSeg.addView(browserBarPanel)
    browserBarSeg.addView(browserBarTakeover)
    // 2026-11-10: 右侧对齐——弹性占位吃掉模型名与胶囊之间的空隙, 胶囊始终贴状态带右端
    val sp = View(this)
    sp.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    statusSpacer = sp
    statusWrap.addView(sp)
    statusWrap.addView(browserBarSeg)
}

internal fun MainActivity.setupAttachPanelAndSideDrawer() {
    dockContent.addView(inputBar)
    // 常驻附件行: 输入框下方, 拍照/相册/文件三个小按钮, 点击直接调系统入口
    attachRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), dp(Ui.SP2))
        background = GradientDrawable().apply {
            // D5-2: 附件行融入白底, 不再压灰条
            setColor(Ui.BG)
            val r = dp(16).toFloat()
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
        }.also { attachRowBg = it }
    }
    fun entry(icon: Int, onClick: () -> Unit): LinearLayout {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(0, dp(Ui.SP1), 0, dp(Ui.SP1))
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            Ui.press(this)
            setOnClickListener { onClick() }
        }
        item.addView(ImageView(this).apply {
            setImageResource(icon)
            // D5-2: 去玻璃圆底, 只留次级灰图标(Discord 弱化附件入口)
            // D6-5: 用户否决文字标签, 保持纯图标
            setColorFilter(Ui.SUB)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        })
        return item
    }
    // 拍照只产出图片: 模型不支持识图时与相册同样置灰, 点击再判一次防切换模型后状态过期
    val camera = entry(R.drawable.ic_upload_camera) {
        val caps = ApiConfig.modelCapabilities(ApiConfig.providerId(), ApiConfig.model())
        if (ApiConfig.CAP_IMAGE in caps) {
            launchCamera()
        } else {
            Toast.makeText(this, getString(R.string.mui_toast_cap_unsupported), Toast.LENGTH_SHORT).show()
        }
    }
    // D5-5: 模型切换按钮移到附件行最左, 展开显示模型名
    attachRow.addView(modelBtn)
    attachCameraEntry = camera
    attachRow.addView(camera)
    val album = entry(R.drawable.ic_upload_image) {
        val caps = ApiConfig.modelCapabilities(ApiConfig.providerId(), ApiConfig.model())
        if (ApiConfig.CAP_IMAGE in caps || ApiConfig.CAP_VIDEO in caps) {
            pickMedia()
        } else {
            Toast.makeText(this, getString(R.string.mui_toast_cap_unsupported), Toast.LENGTH_SHORT).show()
        }
    }
    attachAlbumEntry = album
    attachRow.addView(album)
    attachRow.addView(entry(R.drawable.ic_upload_file) { pickFile() })
    dockContent.addView(attachRow)
    refreshAttachRowCapability()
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
    // 输入栏浮层: 挂在 overlayHost 底部浮在消息区上, elevation 保证气泡滚过时压在其上
    dockContent.elevation = dp(6).toFloat()
    overlayHost.addView(dockContent, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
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
    // 抽屉层级压到壁纸层之下(用户拍板): 壁纸与主界面同层滑走, 抽屉从最底下露出
    if (root.indexOfChild(drawerPanel) != 0) {
        root.removeView(drawerPanel)
        root.addView(drawerPanel, 0)
    }
}
internal fun MainActivity.setupBrowserLayerAndCallbacks() {
    // 浏览器作底层内容层: 先于 main 挂载(同父容器后 addView 在上), 聊天层悬浮其上
    root.addView(browserPage.root, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
    root.addView(main)
    // 门禁底部确认面板(2026-12-06): 遮罩+面板挂 root 最上层(main 之后, 抽屉之前)
    ensureSecuritySheetHost()
    // 门禁改版: 界面重建后补一次队列同步, 待确认申请重新弹出面板(chatRec 此处已就绪)
    chatRec.post { syncSecurityRows(SecurityUi.snapshot()) }
    // 浏览器字幕条(2026-12-05): 浏览器打开时在窗口底缘与状态带之间独立显示 AI 输出
    mountBrowserCaptionLayers()
    // 悬浮聊天模式: 浏览器打开时 main 底部让出接管按钮区并半透明化; 接管时聊天层沉底(GONE)
    fun setChatFloatMode(float: Boolean) {
        // 接管按钮/欢迎文字已上移到输入框上方控制条, main 不再让出底部空间(输入框贴底)
        val lp = main.layoutParams as FrameLayout.LayoutParams
        lp.bottomMargin = 0
        main.layoutParams = lp
        // 2026-12-09: 关闭滑出时这两块做了淡出, 开关切换前先停掉动画并恢复不透明, 防重开残留半透明
        statusWrap.animate().cancel()
        browserCaption?.animate()?.cancel()
        statusWrap.alpha = 1f
        browserCaption?.alpha = 1f
        // 2026-12-05: 浏览器打开即隐藏消息列表(AI 输出改走字幕条), 不再让半透明气泡压在网页上
        chatRec.visibility = if (float) View.INVISIBLE else View.VISIBLE
        // 面板/接管入口只在浏览器打开时出现在状态带右侧, 浏览器关闭即隐藏
        val v = if (float) View.VISIBLE else View.GONE
        browserBarSeg.visibility = v
        statusWrap.visibility = v
        // D21: 状态带只为承载面板/接管入口, 模型名/上下文不随浏览器复现(正常视图已删)
        statusModel.visibility = if (float) View.GONE else View.VISIBLE
        statusCtx.visibility = if (float) View.GONE else View.VISIBLE
        // 2026-12-05: 浏览器模式左侧让给"现在在干什么"动作短句, 弹性占位让位
        applyBrowserBarMode(float)
    }
    // 动画开始前先收缩浏览器窗口到中间区域(标题栏下~输入框上), 消除"先全屏再跳变"闪一下
    browserPage.onPreOpen = {
        setChatFloatMode(true)
        browserPage.setBottomTakeoverVisible(false)
        adjustBrowserWindow()
    }
    // 2026-12-09: 关闭滑出起跑即恢复消息列表——原先等滑出结束才整块出现, 结尾一帧突跳(闪烁感);
    // 交叉淡入会半透明气泡叠在滑出窗口上(双影残影), 改为立即全实显示, 残影交给窗口自身溶解
    browserPage.onPreClose = {
        chatRec.animate().cancel()
        // 状态带(面板/接管)与浏览器一起退场: 它挂在输入栏内, 若等滑出结束才 GONE,
        // 输入栏高度回缩会让消息列表在动画结束时整体下坠一格; 起跑前先收掉,
        // 消息列表恢复时就是最终位置, 全程不动
        statusWrap.visibility = View.GONE
        chatRec.visibility = View.VISIBLE
        // 空会话的欢迎卡也提前补回(幂等, 不会叠加)
        if (messages.isEmpty()) appendWelcomeIntro()
        // 字幕条随滑出同步淡出, 消除动画结束瞬间消失的跳变
        browserCaption?.animate()?.alpha(0f)?.setDuration(280)
            ?.setInterpolator(android.view.animation.DecelerateInterpolator(1.2f))
            ?.start()
    }
    browserPage.onOpenChange = { open ->
        if (open) {
            // D23: 浏览器打开即移除首屏欢迎卡(空会话也被窗口占住大半屏, 空态卡失去意义)
            removeWelcomeIntro()
            setChatFloatMode(true)
            browserPage.setBottomTakeoverVisible(false)  // 悬浮模式: 底部按钮让位于控制条
            // 兜底: 任何路径重开浏览器都按 taken 现状同步接管按钮文字, 防残留"交还"
            browserBarTakeover.text = if (browserPage.taken) getString(R.string.browser_giveback) else getString(R.string.browser_takeover)
            browserBarSeg.visibility = View.VISIBLE
            statusWrap.visibility = View.VISIBLE
            adjustBrowserWindow()
            // 抽屉展开中打开浏览器: 窗口按当前 sink 缩放/下沉, 与 main 保持一致, 防整屏错位
            if (mainSinkP > 0f) {
                val s = 1f - 0.12f * mainSinkP
                browserPage.root.scaleX = s
                browserPage.root.scaleY = s
                browserPage.root.translationY = dp(24) * mainSinkP
            }
        } else {
            setChatFloatMode(false)
            main.visibility = View.VISIBLE
            chatRec.visibility = View.VISIBLE
            browserPage.setBottomTakeoverVisible(false)
            // D23: 关闭浏览器时会话仍是空的(没发过消息)则恢复欢迎卡; 发过消息就不回来
            if (messages.isEmpty()) appendWelcomeIntro()
            // 窗口尺寸常驻: 不还原全屏, 下次打开/手势拖动直接是中间尺寸, 消除"先全屏再跳变"
        }
    }
    browserPage.onTakeoverChange = { taken ->
        // 窗口化交互: 接管仅隐藏消息区, 标题栏/输入框/控制条保留, 浏览器窗口尺寸不变
        // 浏览器开着就保持隐藏(接管只是额外隐藏), 关闭时由 setChatFloatMode(false) 恢复
        chatRec.visibility = if (taken || browserPage.open) View.INVISIBLE else View.VISIBLE
        browserBarTakeover.text = if (taken) getString(R.string.browser_giveback) else getString(R.string.browser_takeover)
        browserPage.setBottomTakeoverVisible(false)
    }
    browserPage.onHamburgerChange = { open ->
        // 汉堡面板已提升到 root 最顶层, 直接覆盖聊天层; 接管时消息区已隐藏, 无需再 GONE main
        browserPage.setBottomTakeoverVisible(false)
    }
    // D21: 状态带显隐/键盘都会改变 inputBar 高度, 布局回调后再校准浏览器窗口, 防窗口底缘压到输入行
    inputBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (browserPage.open) adjustBrowserWindow()
    }
}
internal fun MainActivity.setupTokenAndHamburgerPanels() {
    // Token 面板外点遮罩: 全屏透明, 面板展开时可见, 点击即收起; 置于面板之下、聊天内容之上
    tokenMask = View(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
        visibility = View.GONE
        setOnClickListener { hideTokenPanel() }
    }
    root.addView(tokenMask, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // Token 统计面板改为 root 悬浮层: 锚定标题栏右侧下方, 不参与 main 布局流, 展开时不会推挤聊天记录
    // 宽度随内容自适应(2026-12-08 用户反馈半屏宽太占地方), 由面板自身 minWidth 兜底
    root.addView(buildTokenPanel(), FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.END))
    // 汉堡面板提升到 root 最顶层(覆盖聊天层): 从 browserPage.root 移除并挂到 root 最上, 展开时聊天层不再 GONE(消除闪白)
    browserPage.root.removeView(browserPage.hamburgerMask)
    browserPage.root.removeView(browserPage.hamburgerPanel)
    root.addView(browserPage.hamburgerMask, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    root.addView(browserPage.hamburgerPanel, FrameLayout.LayoutParams(
        dp(300), (resources.displayMetrics.heightPixels * 78 / 100), Gravity.CENTER))
    browserPage.hamburgerPanel.translationX = (resources.displayMetrics.widthPixels + dp(300)) / 2f
    // 右缘也注册系统手势排除区: 避免手势导航把"右缘左滑"误判为系统返回, 与左缘抽屉同策略
    browserPage.root.addOnLayoutChangeListener { _, l, _, r, b, _, _, _, _ ->
        if (browserPage.root.isAttachedToWindow && r - l > 0 && b > 0) {
            try {
                browserPage.root.setSystemGestureExclusionRects(listOf(
                    android.graphics.Rect(r - l - dp(72), 0, r - l, b)))
            } catch (_: Exception) {}
        }
    }
}

/** 字幕条 + 展开浮层挂载(2026-12-05): 抽成独立函数, 免把 setupBrowserLayerAndCallbacks 顶过复杂度阈值 */
private fun MainActivity.mountBrowserCaptionLayers() {
    buildBrowserCaptionUi()
    browserCaption?.let { cap ->
        root.addView(cap, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(CAPTION_H_DP)))
    }
    buildCaptionPanelUi()
    captionMask?.let { m ->
        root.addView(m, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    captionPanel?.let { p ->
        root.addView(p, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
