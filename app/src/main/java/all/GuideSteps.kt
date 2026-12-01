package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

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
