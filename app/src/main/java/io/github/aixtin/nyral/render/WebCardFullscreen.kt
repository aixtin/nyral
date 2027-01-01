package io.github.aixtin.nyral.render

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.gate.GateGlobal
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.browser.bitmapLooksBlank
import io.github.aixtin.nyral.browser.drawWebViewSoftware
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.goBack
import io.github.aixtin.nyral.chat.stopLoading
import io.github.aixtin.nyral.R

/**
 * 暗号卡全屏层(2026-12-27 补齐): 与浏览器全屏层同一套顶栏——
 * 后退/地址栏/刷新/关闭; 外部卡带接管橙框(气泡/截图里没有),
 * 返回先退网页历史再关层。Cookie 与浏览器共用同一本账(WebView
 * 默认 profile), 不清缓存不清 Cookie, 登录态保留。门禁: 本层是
 * Dialog 独立窗口, 开着时 GateGlobal 把确认弹窗压到它上面,
 * HTML 内批准不了。关层截当前画面刷新气泡占位(橙框先藏再截),
 * 销毁活实例, 气泡恢复静止。
 */
internal fun WebCardHolder.expandCardFullscreen() {
    if (fullscreen || seg.pending) return
    fullscreen = true
    val web = WebView(context).apply {
        configureCardWeb(this, seg.external)
        webViewClient = cardWebClient(context, seg.external)
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { topMargin = dp(56) }
    }
    loadCardTarget(context, web, seg)
    // 不能用 *_Fullscreen 主题: 它自带 windowFullscreen, 系统状态栏
    // 整个消失(2026-12-27 atin 真机: 顶栏不压了但时间电量没了)。
    // 用普通无标题主题, 状态栏保留, 内容由系统放在状态栏下方。
    val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar)
    val root = FrameLayout(context).apply {
        setBackgroundColor(Ui.BG)
        // 状态栏避让(与浏览器全屏层同规矩): 顶栏不压时间电量
        setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            val bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            v.setPadding(0, top, 0, bottom)
            insets
        }
    }
    root.addView(web)
    var orangeFrame: View? = null
    if (seg.external) {
        // 橙框只描边不挡触摸; 截图只截 WebView 且关层前先藏, 不入镜
        orangeFrame = View(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), WebCardView.TAKEOVER_ORANGE)
            }
            isClickable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        root.addView(orangeFrame)
    }
    root.addView(cardToolbar(web) { dialog.dismiss() }, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.TOP))
    dialog.setContentView(root)
    // 不走 edge-to-edge: 系统把内容放在状态栏下方, 状态栏底色由
    // statusBarColor 画。走 edge-to-edge 时小米上状态栏露黑条,
    // 深色图标(时间电量)全糊没(2026-12-27 真机截图实锤)。
    // root 的 insets padding 在 fits 模式下拿到的是 0, 不会双倍避让。
    dialog.window?.let { w ->
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, true)
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        // 双保险: 清全屏标志 + 显式 show 状态栏, 图标明暗按底色亮度
        // (与 UiAnim 同公式), 时间电量在浅底上不糊
        w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        // 状态栏底色跟根容器一致, 不然主题黑底配深色图标时间电量糊没
        w.statusBarColor = Ui.BG
        w.navigationBarColor = Ui.BG
        // 窗口背景也刷底色, 免得边缘露主题黑
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Ui.BG))
        w.decorView.setBackgroundColor(Ui.BG)
        val light = (Color.red(Ui.BG) + Color.green(Ui.BG) + Color.blue(Ui.BG)) / 3 >= 128
        androidx.core.view.WindowInsetsControllerCompat(w, w.decorView).apply {
            show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
    root.requestApplyInsets()
    dialog.window?.setLayout(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    // 返回: 先退网页历史, 无历史才关层(与浏览器全屏层同一语义)
    dialog.setOnKeyListener { _, keyCode, event ->
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (web.canGoBack()) web.goBack() else dialog.dismiss()
            true
        } else false
    }
    dialog.setOnDismissListener {
        fullscreen = false
        GateGlobal.cardFullscreenOpen = false
        orangeFrame?.visibility = View.INVISIBLE
        // 返回刷新占位: 软件层 draw 截活页面, 近乎纯色多半是没截到
        // (硬件合成内容), 那就留旧占位, 绝不拿白图覆盖好图
        // 本地媒体/文档卡不刷新占位(2027-01-01 atin 真机): 全屏里媒体
        // 垂直居中, 按卡片比例裁顶部只截到黑边加一条图, 返回后预览
        // 就位移了(方图左右黑边变上黑下条, 长视频同理)。这类卡内容
        // 静止, 离屏生成的那张就是对的, 返回不覆盖。网页卡照旧刷新。
        val ext = seg.path.substringAfterLast(".", "").lowercase()
        val staticCard = !seg.external && ext in
            setOf("png", "jpg", "jpeg", "webp", "gif", "mp4", "webm", "mov") + DocCard.ALL_EXTS
        val raw = if (staticCard) null
            else runCatching { drawWebViewSoftware(web) }.getOrNull()
        // 全屏图是整屏比例, 按卡片比例(宽约 320dp)裁顶部再存
        val bmp = raw?.let {
            val wantH = (it.width * seg.heightDp / 320).coerceIn(1, it.height)
            if (wantH < it.height) android.graphics.Bitmap.createBitmap(it, 0, 0, it.width, wantH)
            else it
        }
        if (bmp != null && !bitmapLooksBlank(bmp)) {
            WebCardSnapshot.save(context, seg, bmp)
            if (card.isAttachedToWindow) showImage(bmp)
        }
        runCatching { web.stopLoading(); web.destroy() }
    }
    GateGlobal.cardFullscreenOpen = true
    dialog.show()
    // 开层前已有待确认门禁: 立刻压到本层之上, 不等下一条队列变化
    GateGlobal.onQueueChanged()
}

/** 全屏顶栏: 后退/地址栏(外部卡可改址, 本地卡只显路径)/刷新/关闭 */
private fun WebCardHolder.cardToolbar(web: WebView, onClose: () -> Unit): LinearLayout =
    LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setBackgroundColor(Ui.SURFACE)
        fun btn(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Ui.TEXT)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { onClick() }
        }
        addView(btn("‹") { if (web.canGoBack()) web.goBack() else onClose() })
        addView(EditText(context).apply {
            textSize = 13f; setTextColor(Ui.TEXT); isSingleLine = true
            setText(seg.path)
            // 本地作品/文档卡地址不可改(改了就不是这张卡了), 只展示
            isEnabled = seg.external
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            background = GradientDrawable().apply {
                setColor(Ui.BG); cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Ui.STROKE)
            }
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                val target = text.toString().trim()
                if (actionId == EditorInfo.IME_ACTION_GO && target.isNotEmpty()) {
                    clearFocus()
                    web.loadUrl(
                        if (target.startsWith("http://") || target.startsWith("https://")) target
                        else "https://$target")
                    true
                } else false
            }
        })
        addView(btn("↻") { web.reload() })
        addView(btn("✕") { onClose() })
    }
