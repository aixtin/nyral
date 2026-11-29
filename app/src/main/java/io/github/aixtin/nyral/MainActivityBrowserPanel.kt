package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
/** 当前模型是否支持语音输入: 预设=内置能力表, 手动=用户配置勾选(与附件弹窗能力判断同一来源) */
internal fun MainActivity.currentModelSupportsVoice(): Boolean =
    ApiConfig.modelHasCap(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.CAP_AUDIO)

/** 面板入口按钮: 展开右侧汉堡面板(引擎管理/登录数据/URL); 浏览器未开先开再展开, 已开直接展开, 已展开则收起 */
internal fun MainActivity.toggleBrowserPanel() {
    if (browserPage.hamburgerOpen) {
        browserPage.collapseHamburger()
        return
    }
    if (!browserPage.open) {
        browserPage.open()
        statusWrap.postDelayed({ browserPage.expandHamburger() }, 320L)
    } else {
        browserPage.expandHamburger()
    }
}

/** 浏览器窗口固定为中间区域(标题栏下 ~ 输入框顶); 手柄/控制条悬浮覆盖其上, 展开收起不顶起浏览器 */
internal fun MainActivity.adjustBrowserWindow() {
    if (!browserPage.root.isAttachedToWindow) return
    val tLoc = IntArray(2)
    titleBar.getLocationInWindow(tLoc)
    val gap = dp(10)
    // 上下各留 gap 间距: 顶部下移 gap, 高度再扣 gap, 使窗口离标题栏/输入栏都远一点(底部同步上移)
    val top = tLoc[1] + titleBar.height + gap
    // 固定按"键盘未弹出"的完整高度计算: 键盘/输入框/抽屉浮在浏览器之上自然盖住窗口底部,
    // 不跟随 inputBar 当前位置, 否则键盘弹起瞬间窗口被顶起变矮、收回时又残留半屏
    // fix(2026-11-08): 原实现 try/catch(Exception) 拦不住 API<30 的 NoSuchMethodError(Error),
    // vivo V2002A / Android 10 在首帧布局(本函数由 onGlobalLayout 触发)即闪退。
    // 统一走 InsetsX(内部按 SDK 分支, API<30 用 systemWindowInsets)。
    // D21: 窗口底缘以输入栏(含状态带)顶缘为界——输入栏下方还有常驻附件行,
    // 原实现只减 inputBar 高度, 附件行被漏掉, 窗口底缘压到输入行
    val ibLoc = IntArray(2)
    inputBar.getLocationInWindow(ibLoc)
    val h = (ibLoc[1] - top - gap).coerceAtLeast(dp(120))
    browserPage.setWindowRect(top, h)
}

internal fun MainActivity.setBrowserBarVisible(v: Boolean) {
    // 2026-10-30: 控制条与手柄已废弃, 只切状态带右侧"面板/接管"两个入口
    val vis = if (v) View.VISIBLE else View.GONE
    if (browserBarSegIsInit()) browserBarSeg.visibility = vis
}
