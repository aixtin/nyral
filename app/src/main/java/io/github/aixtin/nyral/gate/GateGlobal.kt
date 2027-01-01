package io.github.aixtin.nyral.gate

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.MainActivity

/**
 * 门禁应用内全局弹出(2026-12-26): 使用者在哪页(设置/作品架/终端)都弹原生确认,
 * 修人终端敲门禁工具抽屉不露面、120 秒超时拒绝的老 bug。
 * 主界面仍走消息流气泡; 非主界面走本全局弹窗。批准只在原生层, HTML 内不能批准。
 */
object GateGlobal {
    @Volatile private var foreground: Activity? = null
    @Volatile private var shownId: String? = null
    /** 暗号卡全屏 Dialog 开着: 它是独立窗口盖住主界面门禁面板,
     *  此时门禁改走本全局弹窗压在卡片之上, HTML 仍批准不了 */
    @Volatile var cardFullscreenOpen = false
    private val main = Handler(Looper.getMainLooper())

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { foreground = a; maybeShow() }
            override fun onActivityPaused(a: Activity) { if (foreground === a) foreground = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { if (foreground === a) foreground = null }
        })
    }

    fun onQueueChanged() { main.post { maybeShow() } }

    private fun maybeShow() {
        val act = foreground ?: return
        if (act is MainActivity && !cardFullscreenOpen) return // 主界面有气泡行/底部面板
        val req = SecurityUi.snapshot().firstOrNull { it.status == "PENDING" } ?: return
        if (shownId == req.requestId) return
        shownId = req.requestId
        val (dlg, box) = Ui.dialog(act, req.title ?: "安全确认")
        dlg.setCancelable(false); dlg.setCanceledOnTouchOutside(false)
        box.addView(Ui.dialogText(act, req.body ?: "${req.tool}\n${(req.display ?: req.arg).take(500)}"))
        box.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, Ui.dp(act, 14), 0, 0)
            addView(Ui.dialogCancelBtn(act, req.rejectLabel.ifBlank { "拒绝" }) {
                shownId = null; dlg.dismiss(); SecurityUi.decide(act, req.requestId, false)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(act).apply {
                text = req.allowLabel.ifBlank { "允许" }; textSize = 15f; gravity = Gravity.CENTER
                isClickable = true; setTextColor(Color.WHITE); background = Ui.rounded(Ui.PRIMARY, 14, act)
                setPadding(Ui.dp(act, 16), Ui.dp(act, 12), Ui.dp(act, 16), Ui.dp(act, 12)); Ui.press(this)
                setOnClickListener { shownId = null; dlg.dismiss(); SecurityUi.decide(act, req.requestId, true) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(act, 10) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        runCatching { dlg.show() }.onFailure { shownId = null }
    }
}
