package io.github.aixtin.nyral

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.net.Uri
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

/** 思考摘要折叠容器（默认隐藏） */
internal fun BrowserPage.thinkCollapsed(): LinearLayout {
    thinkWrap = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.VISIBLE
        setPadding(act.dp(16), act.dp(12), act.dp(16), act.dp(16))
        // D24: 当前步骤(纯文本, 无盒子); 空态=单行居中灰字
        thinkBody = TextView(act).apply {
            text = act.getString(R.string.br_no_think)
            textSize = 13f
            setTextColor(Ui.SUB)
        }
        addView(thinkBody)
        // D24: 全部步骤(纯文本灰字, 有内容才出现)
        thinkAll = TextView(act).apply {
            textSize = 12f
            setTextColor(Ui.SUB)
            visibility = View.GONE
        }
        addView(thinkAll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = act.dp(20)
        })
    }
    return thinkWrap
}

/** D24 页签背景: 胶囊选中态——选中=蓝 14% 填充, 未选中=透明 */
internal fun BrowserPage.tabOutline(active: Boolean): GradientDrawable = GradientDrawable().apply {
    setColor(if (active) (blue and 0x00FFFFFF) or 0x24000000 else Color.TRANSPARENT)
    cornerRadius = act.dp(16).toFloat()
}

/** 默认页: 只显示思考摘要, 隐藏引擎/登录数据, 同步页签高亮 */
internal fun BrowserPage.showThinkTab() {
    thinkScrollBox.visibility = View.VISIBLE
    engineScroll.visibility = View.GONE
    dataScroll.visibility = View.GONE
    tabSpacer.visibility = View.GONE
    addTab.visibility = View.GONE
    tabEngine.setTextColor(gray); tabEngine.background = tabOutline(false)
    tabData.setTextColor(gray); tabData.background = tabOutline(false)
    thinkTab.setTextColor(blue); thinkTab.background = tabOutline(true)
}

internal fun BrowserPage.toggleThink() {
    if (thinkScrollBox.visibility == View.VISIBLE) {
        thinkScrollBox.visibility = View.GONE
        engineScroll.visibility = View.VISIBLE
        tabSpacer.visibility = View.GONE
        addTab.visibility = View.VISIBLE
        tabEngine.setTextColor(blue); tabEngine.background = tabOutline(true)
        tabData.setTextColor(gray); tabData.background = tabOutline(false)
        thinkTab.setTextColor(gray); thinkTab.background = tabOutline(false)
    } else {
        thinkScrollBox.visibility = View.VISIBLE
        engineScroll.visibility = View.GONE
        dataScroll.visibility = View.GONE
        tabSpacer.visibility = View.GONE
        addTab.visibility = View.GONE
        tabEngine.setTextColor(gray); tabEngine.background = tabOutline(false)
        tabData.setTextColor(gray); tabData.background = tabOutline(false)
        thinkTab.setTextColor(blue); thinkTab.background = tabOutline(true)
    }
}
