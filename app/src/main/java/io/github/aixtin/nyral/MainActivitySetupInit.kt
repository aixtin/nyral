package io.github.aixtin.nyral

import android.graphics.Color
import android.media.MediaPlayer
import android.provider.MediaStore
import android.util.Log
import android.os.Build
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import android.widget.Toast
internal fun MainActivity.initThemeAndWindow() {
    // 应用当前主题（默认=现有视觉零变化）：全局语义色 + 气泡色
    val theme = ThemeManager.current(this)
    Ui.applyTheme(theme)
    applyBubbleTheme(theme)
    BUBBLE_USER = theme.bubbleUser
    BUBBLE_USER_TEXT = theme.bubbleUserText
    MainActivity.instance = this
    // 视频气泡并发配额: 按设备内存动态定级; 名额让出广播挂"对账补建", 弹窗关闭/被踢行不滚动也自愈
    ExoGate.initByDevice(this)
    ExoGate.sOnGateReleased = { chatRec?.post { reconcileVideoBubbles(chatRec) } }
    // 2026-09-14 废弃启动强制权限引导: 权限全权交给 FirstRunSetupActivity 逐项授权页
    // (去授权/已完成 + 进入APP) + 功能按需请求, 不再在启动时把全部权限轰炸一遍。
    // window.decorView.post { runFirstRunPermissionGuide() }
    // 悬浮终端已移除(2026-11-29): 相关文件 AITerminal.kt/TerminalGate.kt/AITerminalService.kt 已删除
    SecurityUi.register(this)
    // 安全确认队列回调(2026-10-04): 气泡行同步 + 聊天区背景微暗
    SecurityUi.onQueueChanged = { list ->
        chatRec?.post { syncSecurityRows(list) }
    }
    // 自动检查更新：启动首次立即查，之后 6 小时节流；命中新版本走 Toast 轻提示
    UpdateChecker.checkIfDue(this)
    // 键盘模式: 全局 adjustNothing, 窗口永不被键盘压缩;
    // 通过 WindowInsets.ime()(API30+) 精确取键盘高度, 手动驱动 bodyWrap 平移上移(同微信),
    // 标题栏与背景(挂 root.background)不动。adjustResize 下窗口被系统压缩, ime insets 会被吸收为0无法检测
    // 键盘模式分版本: API30+ 有 WindowInsets.Type.ime(), 窗口保持 adjustNothing(不被压缩),
    // 由我们自己按 insets 精确压缩 bodyWrap(见 setupKeyboardInsets);
    // Android 10 及以下拿不到 ime insets(实测 ADJUST_NOTHING 下 getWindowVisibleDisplayFrame 也不变),
    // 只能把让位交回系统: adjustResize 让窗口被键盘缩短, bodyWrap 权重自适应变矮, 输入栏自然贴键盘顶。
    // 背景挂独立 bgLayer 并已锁定全屏高度, 窗口压缩时壁纸不会跟着抬起。
    window.setSoftInputMode(
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
    )
    window.statusBarColor = Ui.SURFACE
    window.navigationBarColor = Ui.SURFACE
    // 状态栏/导航栏图标明暗随主题底亮度自适应: 浅底深图标, 深底浅图标
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val dark = (Color.red(Ui.SURFACE) + Color.green(Ui.SURFACE) + Color.blue(Ui.SURFACE)) / 3 < 128
        var vis = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 26 && !dark) vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = vis
    }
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
    Log.d("AVFIX", "init lastAvatarStamp=" + lastAvatarStamp)
    LogStore.init(this)
    MemoryKeeper.init(this)
    db = MemoryDb(this)
    summary = db.loadSummary()
    lastModeValue = ModeConfig.modeValue()
    // 记忆落库时快照当前会话标题, 长期记忆卡片按会话名分组展示
    MemoryTools.sessionTitleProvider = { currentSessionTitle }

}
internal fun MainActivity.finishCreate() {
    TypewriterCenter.initFromSystem(this)   // 气泡打字机慢放倍数跟随系统动画缩放(09-24)
    if (SlowBall.isEnabled(this)) SlowBall.show(this)   // 重启后恢复悬浮慢放球(09-24)
    summary?.let { appendSys(getString(R.string.ma_sys_loaded_summary)) }
    appendWelcomeIntro()
    // 恢复最近一次会话，避免杀后台后聊天记录与列表丢失
    val recent = db.listSessions(1, ModeConfig.modeValue())
    val canOpen = recent.isNotEmpty() && db.loadSessionMessages(recent[0].id).isNotEmpty()
    Log.d("SCROLLDBG", "finishCreate recent=" + recent.size + " canOpen=" + canOpen + " attached=" + chatRec.isAttachedToWindow + " h=" + chatRec.height + " itemCount=" + chatAdapter.itemCount)
    if (canOpen) {
        openSession(recent[0].id)
    }
    // 设备面板「问 AI」唤入已移除(DeviceAssist.kt 已删除, 相关 intent 不再分发)
    // 开发者调试服务: 默认关闭; 设置开启且为 debug 构建时在 onCreate 末尾拉起
    DebugServer.init(this)
    // 保活: 前台服务防止退后台后进程被冻结, DebugServer accept 线程停摆
    DebugService.start(this)
    // 工作目录 MediaStore 索引自愈: adb push 等非 MediaStore 落盘的文件默认不在索引,
    // 启动时后台触发系统媒体扫描, 让 workdir_list/read 立即可见(修复 site_auth 读取失效)
    Thread { WorkDir.rescan(this) }.start()
}
