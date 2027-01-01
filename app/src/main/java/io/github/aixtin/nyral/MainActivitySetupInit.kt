package io.github.aixtin.nyral

import android.graphics.Color
import android.view.View
import io.github.aixtin.nyral.app.ExoGate
import io.github.aixtin.nyral.app.SlowBall
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.chat.TypewriterCenter
import io.github.aixtin.nyral.chat.applyBubbleTheme
import io.github.aixtin.nyral.chat.showGateWaiting
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.DebugService
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.files.UploadConfig
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.MemoryTools
import io.github.aixtin.nyral.memory.listSessions
import io.github.aixtin.nyral.memory.loadSessionMessages
import io.github.aixtin.nyral.memory.loadSummary
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.settings.AvatarConfig
import io.github.aixtin.nyral.settings.GuideActivity
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.settings.PersonaConfig
import io.github.aixtin.nyral.settings.ThemeManager
import io.github.aixtin.nyral.settings.TitleConfig
import io.github.aixtin.nyral.update.UpdateChecker
import io.github.aixtin.nyral.app.openSession
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
internal fun MainActivity.initThemeAndWindow() {
    // 应用当前主题（默认=现有视觉零变化）：全局语义色 + 气泡色
    val theme = ThemeManager.current(this)
    appliedThemeId = theme.id
    Ui.applyTheme(theme)
    applyBubbleTheme(theme)
    BUBBLE_USER = theme.bubbleUser
    BUBBLE_USER_TEXT = theme.bubbleUserText
    MainActivity.instance = this
    // 视频气泡并发配额: 按设备内存动态定级; 名额让出广播挂"对账补建", 弹窗关闭/被踢行不滚动也自愈
    ExoGate.initByDevice(this)
    ExoGate.sOnGateReleased = { chatRec?.post { reconcileVideoBubbles(chatRec) } }
    // 2026-09-14 废弃启动强制权限引导: 权限全权交给 GuideActivity 逐项授权页
    // (去授权/已完成 + 进入APP) + 功能按需请求, 不再在启动时把全部权限轰炸一遍。
    // window.decorView.post { runFirstRunPermissionGuide() }
    // 悬浮终端已移除(2026-11-29): 相关文件 AITerminal.kt/TerminalGate.kt/AITerminalService.kt 已删除
    SecurityUi.register(this)
    // 安全确认队列回调(2026-10-04): 气泡行同步 + 聊天区背景微暗
    SecurityUi.onQueueChanged = { list ->
        chatRec?.post {
            syncSecurityRows(list)
            // 门禁等确认时工具行/顶栏明说「等你确认」(2026-12-28):
            // 此前一直显示运行中/调用工具中, 人不在界面前以为卡死。
            // 只认 tool_exec 门禁; 决策完队列空了恢复调用工具中, 其余阶段不动。
            val gateWaiting = list.any { it.template == "tool_exec" && it.status == "PENDING" }
            activeAiHolder?.showGateWaiting(gateWaiting)
            if (gateWaiting) {
                setAiTitleStage(getString(R.string.ai_stage_waiting_confirm))
            } else if (aiTitleStageNow == getString(R.string.ai_stage_waiting_confirm)) {
                setAiTitleStage(getString(R.string.ai_stage_tool))
            }
        }
    }

    // 自动检查更新：启动首次立即查，之后 6 小时节流；命中新版本走 Toast 轻提示
    UpdateChecker.checkIfDue(this)
    // 键盘模式: 全局 adjustNothing, 窗口不被系统压缩;
    // 通过 WindowInsets.ime() 精确取键盘高度, 手动压缩 bodyWrap(见 setupKeyboardInsets),
    // 标题栏与背景(挂 root.background)不动。adjustResize 会吸收 ime insets, 无法沿用该方案。
    window.setSoftInputMode(
        android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    )
    window.statusBarColor = Ui.SURFACE
    window.navigationBarColor = Ui.SURFACE
    // 状态栏/导航栏图标明暗随主题底亮度自适应: 浅底深图标, 深底浅图标

        val dark = (Color.red(Ui.SURFACE) + Color.green(Ui.SURFACE) + Color.blue(Ui.SURFACE)) / 3 < 128
        var vis = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (!dark) vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = vis

}
internal fun MainActivity.initConfigs() {
    ApiConfig.init(this)
    MemoryApiConfig.init(this)   // 辅助模型配置: 冷启动必须先初始化, 否则归档读不到独立配置, 回退主对话
    TitleConfig.init(this)
    UploadConfig.init(this)
    PersonaConfig.init(this)
    ModeConfig.init(this)
    AvatarConfig.init(this)
    lastAvatarStamp = AvatarConfig.avatarStamp()
    LogStore.init(this)
    MemoryKeeper.init(this)
    db = MemoryDb(this)
    summary = db.loadSummary()
    lastSkinChat = ModeConfig.chatMode()
    lastChatWidth = chatMaxW()
    // 记忆落库时快照当前会话标题, 长期记忆卡片按会话名分组展示
    MemoryTools.sessionTitleProvider = { currentSessionTitle }
    // 会话内历史兜底召回: memory_search 取回掉出上下文窗口但尚未归档的消息
    MemoryTools.currentSessionIdProvider = { currentSessionId }
    // 窗口外 seq 上界: 只有 seq < 本值的消息才算"移出窗口", 避免把仍在上下文里的消息误标
    MemoryTools.outsideSeqLimitProvider = { outsideSeqLimit }

}
internal fun MainActivity.finishCreate() {
    TypewriterCenter.initFromSystem(this)   // 气泡打字机慢放倍数跟随系统动画缩放(09-24)
    // ANR 修复(2026-12-11): 旧代码这里同步 isEnabled(), 首次读 SharedPreferences
    // 在主线程等磁盘加载, 12-10 上报 ANR 卡了 5078ms。改走后台读开关+主线程显示, 球晚出现可接受。
    SlowBall.restoreAsync(this)   // 重启后恢复悬浮慢放球(09-24)
    summary?.let { appendSys(getString(R.string.ma_sys_loaded_summary)) }
    appendWelcomeIntro()
    // 恢复最近一次会话，避免杀后台后聊天记录与列表丢失
    val recent = db.listSessions(1)
    val canOpen = recent.isNotEmpty() && db.loadSessionMessages(recent[0].id).isNotEmpty()
    if (canOpen) {
        openSession(recent[0].id)
    }
    // 开发者调试服务: 默认关闭; 设置开启且为 debug 构建时在 onCreate 末尾拉起
    DebugServer.init(this)
    // 保活: 前台服务防止退后台后进程被冻结, DebugServer accept 线程停摆
    DebugService.start(this)
    // 工作目录 MediaStore 索引自愈: adb push 等非 MediaStore 落盘的文件默认不在索引,
    // 启动时后台触发系统媒体扫描, 让 workdir_list/read 立即可见(修复 site_auth 读取失效)
    Thread { WorkDir.rescan(this) }.start()
    // 深浅切换重建恢复草稿/光标/滚动(2026-12-27)
    MainActivity.pendingDraft?.let { d ->
        if (d.isNotEmpty()) {
            input.setText(d)
            input.setSelection(MainActivity.pendingDraftSel.coerceIn(0, d.length))
        }
        MainActivity.pendingDraft = null
    }
    MainActivity.pendingScroll?.let { st ->
        chatRec.post {
            chatRec.layoutManager?.onRestoreInstanceState(st)
        }
        MainActivity.pendingScroll = null
    }
}
