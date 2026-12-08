package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * BrowserPage 根容器构建域(第一刀拆分, BP7):
 * - root 圆角卡片容器 + takeover 接管按钮 + 汉堡面板/遮罩
 * - 主类 init 第二步调用(依赖 initWebViews 先初始化 web/highlight)
 */
internal fun BrowserPage.initRootUi() {
    root = FrameLayout(act).apply {
        // 2026-09-20 浏览器页倒角: 白色圆角卡片 + clipToOutline 裁剪(与顶底栏/控制条 16dp 圆角体系一致)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = act.dp(16).toFloat()
        }
        clipToOutline = true
        // 初始位于屏幕右外, 右缘左滑整页推入
        translationX = act.resources.displayMetrics.widthPixels.toFloat()
        // 浏览器作为底层内容层(悬浮聊天模式): 不再置顶, 层级由 MainActivity addView 顺序决定(main 在其上)
        elevation = 0f
        // web 懒创建: 不在此处 addView, 由 createWeb() 首次构造时插到索引 0
        addView(highlight, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 底部中央"接管"按钮: 交还用户直接点验证码
        takeover = TextView(act).apply {
            text = act.getString(R.string.br_takeover)
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Ui.PRIMARY)
                cornerRadius = act.dp(20).toFloat()
            }
            elevation = act.dp(4).toFloat()
            setPadding(act.dp(16), act.dp(9), act.dp(16), act.dp(9))
            setOnClickListener { toggleTakeover() }
            Ui.press(this)
        }
        // 悬浮模式始终隐藏: 接管已迁移到输入框上方控制条, 构建即 GONE 防重启后首次打开闪现
        takeover.visibility = View.GONE
        addView(takeover, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = act.dp(66) })

        // 右侧汉堡面板: 收起=隐藏(初始右外), 右缘左滑展开= 设置页(引擎管理/登录数据/URL/关页)
        hamburgerMask = View(act).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            visibility = View.GONE
            setOnClickListener { collapseHamburger() }
        }
        addView(hamburgerMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        hamburgerPanel = buildHamburger()
        addView(hamburgerPanel, FrameLayout.LayoutParams(
            act.dp(300), (act.resources.displayMetrics.heightPixels * 78 / 100),
            Gravity.CENTER))
        // 初始右外(不可见): 显式设置 View 属性, 不依赖 LayoutParams.translationX(容器可能不应用)
        hamburgerPanel.translationX = burgerHideX

        // 关闭态恒在屏外(2026-12-07 抄底): 隐藏位移按当时屏宽算, 转屏/分屏后必过期——
        // 12-05 的旋转适配只重算了汉堡面板, 根卡片同样按旧屏宽平移, 横屏下露出
        // 一大块白卡(竖屏 1080 平移 vs 横屏 2376 屏宽)。改为布局尺寸一变就重贴:
        // 关闭态永远贴在当前宽度右侧外, 不依赖 onConfigurationChanged 记得叫谁。
        addOnLayoutChangeListener { _, _, _, r, _, _, _, _, _ ->
            val w = r.toFloat()
            if (!open && translationX != w) translationX = w
            if (!hamburgerOpen && hamburgerPanel.translationX != burgerHideX) {
                hamburgerPanel.translationX = burgerHideX
            }
        }
    }
}
