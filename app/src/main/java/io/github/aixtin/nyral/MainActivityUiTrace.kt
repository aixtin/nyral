package io.github.aixtin.nyral

import android.view.View
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.gate.SecurityConfig
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
/** 开启/关闭帧级探针(仅调试口): 开启即清空旧轨迹并开始逐帧采样 */
internal fun MainActivity.uiTraceSet(on: Boolean) {
    uiTraceOn = on
    if (!on) return
    uiTraceFrames.clear()
    uiTraceStartAt = android.os.SystemClock.uptimeMillis()
    if (!uiTracePosted) {
        uiTracePosted = true
        android.view.Choreographer.getInstance().postFrameCallback(uiTraceTick)
    }
}

/** 取轨迹(必须主线程): 返回 CSV 行, 表头见 DebugServer /v1/trace */
internal fun MainActivity.uiTraceDump(): List<String> = ArrayList(uiTraceFrames)

/**
 * 主界面布局快照(供 DebugServer /v1/ui 读取, 必须主线程调用):
 * 只读可见性/尺寸/窗口坐标, 供回归脚本断言"输入栏不被压扁/气泡区不重叠/dock 不被顶穿"等不变量。
 */
internal fun MainActivity.uiLayoutSnapshot(): org.json.JSONObject {
    fun snap(v: android.view.View?): org.json.JSONObject {
        val o = org.json.JSONObject()
        if (v == null) { o.put("null", true); return o }
        o.put("vis", v.visibility)
        o.put("w", v.width)
        o.put("h", v.height)
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        o.put("x", loc[0])
        o.put("y", loc[1])
        o.put("padT", v.paddingTop)
        o.put("padB", v.paddingBottom)
        return o
    }
    val o = org.json.JSONObject()
    o.put("root", snap(root))
    o.put("chatArea", snap(chatArea))
    o.put("chatRec", snap(chatRec))
    o.put("dockContent", snap(dockContent))
    o.put("inputBar", snap(inputBar))
    o.put("input", snap(input))
    o.put("sendBtn", snap(sendBtn))
    o.put("stopBtn", snap(stopBtn))
    o.put("micBtn", snap(micBtn))
    o.put("plusBtn", snap(plusBtn))
    o.put("actionWrap", snap(actionWrap))
    o.put("attachPreviewWrap", snap(attachPreviewWrap))
    o.put("drawerPanel", snap(drawerPanel))
    o.put("speakBar", snap(speakBar))
    o.put("memDot", snap(memDot))
    o.put("attachCount", attachPreviewRow.childCount)
    o.put("gateMode", SecurityConfig.dangerMode(this))
    o.put("gatePopupShowing", gatePopup?.isShowing == true)
    // 键盘全高基准诊断: fullClean 应恒等于 bodyWrap 满高; 若偏小即"隐形抽屉"残留
    o.put("bodyWrapFullClean", bodyWrapFullClean)
    o.put("bodyWrapFullH", bodyWrapFullH)
    o.put("bodyWrapH", bodyWrap.height)
    o.put("imeShown", imeShown)
    o.put("inputTextLen", input.text?.length ?: 0)
    o.put("minInputBarH", dp(52))
    o.put("density", resources.displayMetrics.density)
    return o
}
