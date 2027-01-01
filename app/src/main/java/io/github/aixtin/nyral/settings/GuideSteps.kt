package io.github.aixtin.nyral.settings

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.add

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
    }
}

// ===================== 顶部进度指示器：三段胶囊进度条 =====================
// 2026-12-01 引导页二次改版：弃用"四 Tab + 下划线"的浏览器页签式指示，
// 换成现代 onboarding 的分段胶囊进度——已到步骤=主色胶囊，未到=浅灰胶囊。
internal fun GuideActivity.buildTabBar(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER
    setBackgroundColor(Color.TRANSPARENT)
    val segWidth = dp(30)
    val segHeight = dp(4)
    repeat(3) { i ->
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
        v.background = Ui.rounded(if (i <= n) GuidePalette.primary() else Ui.INPUT_BG, 2, this@updateTabs)
    }
}
