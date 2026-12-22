package io.github.aixtin.nyral

import android.view.View

/** 输入栏与附件发送入口(MainActivity 扩展)。 */

internal fun MainActivity.onSend() {
    maybeRequestNotification()
    doSend(pendingAttachments.toList())
}

/**
 * 通知权限改到干活时再要（2026-12-22 引导权限屏删除）：第一次发消息时弹一次系统授权框，
 * 之后不再打扰；拒绝不影响聊天，只是任务完成与提醒没通知，可去设置→权限管理补开。
 */
@Suppress("ReturnCount") // 版本/已授权/问过 三道守卫早退
private fun MainActivity.maybeRequestNotification() {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED) return
    val prefs = getSharedPreferences("app_prefs", android.content.Context.MODE_PRIVATE)
    if (prefs.getBoolean("notif_perm_asked", false)) return
    prefs.edit().putBoolean("notif_perm_asked", true).apply()
    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001)
}

/** 门禁档位变化后同步侧栏文字与盾图标色点; 底栏入口已收进 + 抽屉。 */
internal fun MainActivity.refreshGateButtons() {
    val mode = SecurityConfig.dangerMode(this)
    val fg = when (mode) {
        "strict" -> Ui.DANGER
        "off" -> Ui.SUB
        else -> Ui.PRIMARY
    }
    gateStatusTv?.text = SecurityConfig.modeText(this, mode)
    // D8: 抽屉盾图标色点随档位换色(与锁图标同色语言)
    gateDot?.let {
        it.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(fg)
        }
    }
}

/** 右侧操作钮: 支持语音且无文字时显示麦克风, 其余输入态显示发送。 */
internal fun MainActivity.applyInputMode() {
    if (session.aiBusy || voiceMode) return
    val hasText = input.text.isNotBlank()
    val voice = currentModelSupportsVoice()
    micBtn.visibility = if (voice && !hasText) View.VISIBLE else View.GONE
    sendBtn.visibility = if (hasText || !voice) View.VISIBLE else View.GONE
}

/** 刷新语音切换按钮及底栏: 仅当当前模型支持语音时展示语音; 不支持时隐藏并强制退回文字输入 */
internal fun MainActivity.refreshVoiceButton() {
    if (!currentModelSupportsVoice()) {
        if (voiceMode) {
            voiceMode = false
            input.visibility = View.VISIBLE
            speakBar.visibility = View.GONE
            micBtn.setImageDrawable(micIconBg(false, density = resources.displayMetrics.density))
        }
    }
    applyInputMode()
}

/** 底栏交互入口: 输入框文字变化时刷新三形态布局 */
internal fun MainActivity.updateInputMode() {
    applyInputMode()
    // 输入态变化顺带对齐状态带(发送/收尾都会走到这里, 上下文数字随之更新)
    refreshStatusStrip()
    // fix(2026-11-16): 记忆召回指示点下线 —— 原来用"输入字数"假信号驱动(≥6 字常亮"已检索到记忆"),
    // 真实检索(MemoryPrefetch)还没接上, 等于给用户一个会说谎的指示器。
    // 接上真实结果后在此处调用 applyMemDot(state) 即可恢复。
    // applyMemDotFromInput()
}
