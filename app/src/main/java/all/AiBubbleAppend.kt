package io.github.aixtin.nyral

import android.widget.TextView
internal fun AiBubbleHolder.appendContent(rawText: String) {
    // 最后一道 UI 兜底(2026-11-19): 引擎侧残余出口漏网时, 孤立工具标签行(如 "</tool_call>")
    // 曾被直接 append 进正文段并渲染成裸标签; 此处按"整行只有工具标签"剔除, 误伤面极小
    val text = stripPureToolTagLines(rawText)
    VoiceSpeaker.activeBubble = this   // 本条回复开始朗读时点亮它自己的喇叭
    VoiceSpeaker.feed(text)
    if (text.isEmpty()) return
    clearToolPending()   // 正文开始输出: 参数生成提示让位
    waitStage = ""   // 正文开始输出: 等待计时结束
    removeStatus()
    // 静默分层(阶段4): 正文输出期不停止三点占位——内容静默累积后台排版,
    // 用户视野保持"正在输入"; 占位在收尾原位切换成真实气泡+打字显现
    ensureBodyDots()
    var b = activeContent
    if (b == null || b.done) {
        // 新正文段: 独立气泡(浅色背景), 与思考/工具深色气泡区分
        b = AiBubbleHolder.ContentBlock()
        activeContent = b
        contentBlocks.add(b)
        // 空气泡修复(09-24): 模型在"思考结束->调用工具"之间常先吐一小段空白正文
        // preamble(纯 \n\n 或被表情标记掩码成空), 旧实现建段即建空气泡(纯内边距
        // 无文字), 空白段永远填不上字 -> 空气泡停在思考与工具之间。改为懒建:
        // 首个非空白字符到达才真正创建视图挂气泡(attachContentView), 纯空白段
        // 不产生空气泡。时间线仍在建段时记录(保持事件顺序), 快照时过滤空段。
        // 静默分层: 视图挂载进一步推迟——未封段段收尾才挂, 封段段由 sealContentPlaceholder 挂占位
        timelineEvents.add(b)
    }
    b.text.append(text)
    // 第四批: 段式流式统一所有富文本段(表格边打边成形/产物卡描边均已入新渲染核心),
    // 旧表格拆段/超长分片/块级增量机制整体退役
    val segMode = !ModeConfig.chatPlainText()
    if (!b.done && segMode) {
        // 段式流式(青春版节奏): 容器即建, 打字机追到哪段式重渲到哪, 末段原地更新
        if (b.segApplier == null && b.text.isNotBlank()) {
            ensureSegContainer(b)?.let {
                alignBodyFirstRow(it)         // 原地换装: 三点行是列首行时顶部起点对齐(12dp), 行不坠
                removeBodyDots()              // 首个字符上屏, 三点占位退役
                host.onTypeGrownFrame(false)  // 挂视图即增长, 注册同帧锚底
            }
        }
        b.typeActive = true
        TypewriterCenter.register(this)
    } else if (!b.done && !ModeConfig.chatPlainText()) {
        // 兜底: 富文本段未建段式容器(理论不可达), 挂容器保底
        if (b.segApplier == null && b.text.isNotBlank()) {
            ensureSegContainer(b)?.let { alignBodyFirstRow(it); removeBodyDots() }
        }
        b.typeActive = true
        TypewriterCenter.register(this)
    } else if (!b.done && b.view == null && b.text.isNotBlank()) {
        // 纯文本模式: 活段 raw 文本视图逐字上屏(旧路径)
        attachContentView(b)?.let { tv ->
            tv.text = suppressCards(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
            keepBubbleWidth(b, tv)
            alignBodyFirstRow(tv)         // 原地换装: 同段式容器
        }
        removeBodyDots()              // 真实内容上屏, 三点占位退役
        host.onTypeGrownFrame(false)  // 挂视图即增长, 注册同帧锚底
        startLiveTick()
    }
    // 跟踪模型吐字速率: 用本次 delta 的字符数/间隔 更新 EMA(字符/秒), 供 tickFrame 自适应打字速度
    val nowNs = System.nanoTime()
    if (lastDeltaNs != 0L) {
        val dt = (nowNs - lastDeltaNs) / 1_000_000_000.0
        android.util.Log.d("StreamDbg", "delta len=" + text.length + " gapMs=" + ((nowNs - lastDeltaNs) / 1_000_000L) + " total=" + b.text.length)
        if (dt > 0.001) {
            val inst = text.length / dt
            modelRate = if (modelRate <= 0) inst else modelRate * 0.7 + inst * 0.3
            // 墨水节奏(方案2): 环形窗记录 (字符数, 间隔), 覆盖最旧采样
            instChars[instHead] = text.length.toDouble()
            instDts[instHead] = dt
            instHead = (instHead + 1) % instChars.size
            if (instFill < instChars.size) instFill++
        }
    }
    lastDeltaNs = nowNs
    // 静默分层(阶段4): 不启动打字机(TypewriterCenter)——正文不外显半成品,
    // 收尾排版完成后占位原位切换+打字显现(alpha 淡入), 打字机节奏逻辑整体让位
}
