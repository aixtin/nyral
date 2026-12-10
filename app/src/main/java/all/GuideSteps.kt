package io.github.aixtin.nyral

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

internal fun GuideActivity.showStep(n: Int) {
    step = n
    updateTabs(n)
    val c = rootContent ?: return
    val bb = bottomBar ?: return
    c.removeAllViews()
    bb.removeAllViews()
    when (n) {
        0 -> buildStep0(c, bb)
        1 -> buildStep1(c, bb)
        2 -> buildStep2(c, bb)
        3 -> buildStep3(c, bb)
    }
}

// ===================== 顶部进度指示器：四段胶囊进度条 =====================
// 2026-12-01 引导页二次改版：弃用"四 Tab + 下划线"的浏览器页签式指示，
// 换成现代 onboarding 的分段胶囊进度——已到步骤=主色胶囊，未到=浅灰胶囊。
internal fun GuideActivity.buildTabBar(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER
    setBackgroundColor(Color.TRANSPARENT)
    val segWidth = dp(30)
    val segHeight = dp(4)
    repeat(4) { i ->
        addView(View(this@buildTabBar).apply {
            background = Ui.rounded(Ui.INPUT_BG, 2, this@buildTabBar)
            layoutParams = LinearLayout.LayoutParams(segWidth, segHeight).apply {
                if (i > 0) leftMargin = dp(6)
            }
        }.also { tabBars.add(it) })
    }
}

internal fun GuideActivity.updateTabs(n: Int) {
    tabBars.forEachIndexed { i, v ->
        v.background = Ui.rounded(if (i <= n) Ui.PRIMARY else Ui.INPUT_BG, 2, this@updateTabs)
    }
}
