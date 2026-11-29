package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.os.Build
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
/** API29 及以下: ADJUST_RESIZE 只压缩窗口、不派发 IME inset, 应用侧拿不到键盘高度信号。
 * 这里用 decorView 高度差(fullH - curH)反推键盘高, 补上 API30+ 的 imeH 语义(否则表情抽屉的
 * 键盘/抽屉互斥公式、键盘态判断全部失效: 抽屉收不回、与输入法上下重叠)。
 * 1) 键盘弹起 -> 记录 imeHeightField, 并无条件收起表情区(等价 API30 的 startPanelDropSync)
 * 2) 键盘收起且抽屉待展开 -> 撑起表情区(等价 API30 的 startPanelPopSync)
 * 3) 视口变化后末条贴底(窗口被压缩后消息需跟随上移) */
internal fun MainActivity.setupLegacyImeBridge() {
    if (Build.VERSION.SDK_INT >= 30) return
    // 键盘信号源: bodyWrap 高度。
    // 实测(AEmulator API29): ADJUST_RESIZE 下 decorView.height 恒为 960 不跟随 resize,
    // 真正被压缩的是 bodyWrap(权重吃满窗口剩余高), 因此只能用子视图高度反推键盘高。
    // bodyWrap 变矮 -> 键盘顶起; 复原 -> 键盘收回。
    var bodyFullH = 0
    var lastBodyH = -1
    bodyWrap.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
        val bh = bottom - top
        if (bh <= 0) return@addOnLayoutChangeListener
        if (bh > bodyFullH) bodyFullH = bh
        if (bh == lastBodyH) return@addOnLayoutChangeListener
        lastBodyH = bh
        val kb = (bodyFullH - bh).coerceAtLeast(0)
        // fix(11-20 冷启动假键盘): 首帧到稳态的布局差(实测 26px)会被反推成"键盘高", preDraw 的
        // 键盘让位分支随即把刚展开的面板压回 0 -> 冷启动首点面板"弹出即收回"(panelOpen 残留 true),
        // 二次点击才走切键盘分支。只接受"无键盘(<=4dp)"与"真实键盘量级(>80dp)"两种信号,
        // 中间灰区视为布局抖动, 并把全高基准重基到当前值(否则偏大值永久污染后续反推)。
        if (kb > dp(4) && kb <= dp(80)) {
            if (legacyImeH <= dp(4)) bodyFullH = bh
            return@addOnLayoutChangeListener
        }
        if (Math.abs(kb - legacyImeH) > dp(4)) {
            val prev = legacyImeH
            legacyImeH = kb
            onLegacyImeChanged(prev, kb)
        }
    }
}

/**
 * fix(11-21 输入框悬空/抽屉顶过头): imeHeightField 是"键盘满高基准", 面板目标高(tgt)与
 * bodyWrap 压缩、面板互斥公式全部由它派生。一旦被异常派发(动画中途值、键盘被交叉点击打断
 * 的中间 insets、键盘态 systemBars 膨胀)写成偏大值(实测 1078 vs 真实 738), 之后每次点抽屉/
 * 点输入框都按脏基准撑高, 输入框会整体悬空约 (脏值-真值), 且不会自行恢复。
 * 收口写入: 超出屏幕 55% 直接丢弃; 与已知基准差异 >60dp 时需连续两次一致才采纳。
 */
internal fun MainActivity.setImeHeightVal(v: Int) {
    if (v <= dp(80)) return
    if (v > (root.height * 0.55f).toInt()) return
    if (imeHeightField > dp(80) && kotlin.math.abs(v - imeHeightField) > dp(60)) {
        if (kotlin.math.abs(v - imeHeightPending) <= dp(8)) {
            imeHeightField = v
            imeHeightPending = v
        } else {
            imeHeightPending = v
        }
        return
    }
    imeHeightField = v
    imeHeightPending = v
}

internal fun MainActivity.onLegacyImeChanged(prev: Int, kb: Int) {
    val nowUp = kb > dp(80)
    imeTargetShown = nowUp   // fix(11-21): API29 无 insets 动画, 反推值即目标态
    if (nowUp) {
        setImeHeightVal(kb)
        // 纯键盘路径贴底: ADJUST_RESIZE 下窗口被压缩 (kb-prev), RecyclerView 保持旧滚动锚点,
        // 末条会被裁在键盘下方(现场即"直接点输入框, 消息不上移"; 只有抽屉路径因改 padding 才带动)。
        // 按压缩量直接补偿滚动, 与 API30 的 onProgress 逐帧压缩驱动同语义。
        compensateViewportChange(kb - prev)
    }
    chatRec.post { alignChatToViewport() }
    chatRec.postDelayed({ alignChatToViewport() }, 80)
}

/** 视口变矮 delta px 后按同量上移内容(末条仍在可视区才跟随, 用户翻历史时不打扰)。
 * 用"压缩量直接补偿"而不是回读 lv.bottom 算 gap: 布局尚未完成时 lv.bottom 仍是旧值,
 * gap 会算成 0 从而漏滚 —— 这正是"直接点输入框弹键盘, 消息不上移"的现场。 */
internal fun MainActivity.compensateViewportChange(delta: Int) {
    val lastPos = (chatRec.adapter?.itemCount ?: 0) - 1
    if (lastPos < 0) return
    if (scrollUserScrolled) return
    // 关键: 内容比视口短时 RV 没有滚动余量, 按 dlta 推算的 scrollBy 会等于空操作
    // (末条被键盘裁掉 = "消息不跟着推上去")。统一改用 scrollToBottom 的 preDraw 精确对齐:
    // 布局完成后以末条子 View 底边与视口底(paddingBottom 之上)的真实像素差一次拉齐。
    if (delta != 0) scrollToBottom(auto = false, force = true)
    chatRec.post { if (!scrollUserScrolled) scrollToBottom(auto = false, force = true) }
    chatRec.postDelayed({ if (!scrollUserScrolled) scrollToBottom(auto = false, force = true) }, 60)
}
