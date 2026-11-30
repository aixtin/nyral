package io.github.aixtin.nyral

import android.widget.TextView
internal fun AiBubbleHolder.appendContent(rawText: String) {
    // 最后一道 UI 兜底(2026-11-19): 引擎侧残余出口漏网时, 孤立工具标签行(如 "</tool_call>")
    // 曾被直接 append 进正文段并渲染成裸标签; 此处按"整行只有工具标签"剔除, 误伤面极小
    val text = stripPureToolTagLines(rawText)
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
    // ===== 表格独立气泡(2026-10-18 方案C) =====
    // 表格块识别为独立消息段, 不再与其他内容混在一个气泡, 从根本上消灭"表格被分片切断"。
    // 判定: 段末尾处于表格行内 => 该段应为表格段; 否则应为普通段。
    // 1) 普通段中出现表格行 -> 截出末尾表格块, 封普通段, 另起表格段
    // 2) 表格段中出现非表格内容 -> 表格已结束, 封表格段, 另起普通段
    // 3) 普通段累计超阈值封段(表格段不按阈值, 保证表格完整)
    val tailInTable = inTableTail(b.text)
    // D31 段式流式: 表格不拆独立段——表格行先当普通文本逐行打出, 表头分隔行一到
    // commonmark 整体解析成 Table segment 原地换装(与青春版同观感, 边打边成形);
    // 旧表格拆段逻辑只服务产物卡/纯文本回退路径
    val segMode = !ModeConfig.chatPlainText() && !b.isTable &&
        !ModeConfig.stripChatProtocolPrefix(b.text.toString()).contains("\uD83D\uDCE6 产物")
    if (segMode) {
        // 段式流式: 表格留在段内, 无需拆段
    } else if (tailInTable && !b.isTable) {
        val range = findLastTableBlock(b.text.toString())
        if (range != null) {
            val tablePart = b.text.substring(range.first, range.last)
            b.text.setLength(range.first)
            if (b.text.trim().isEmpty()) {
                // 表格从段开头开始: 不封段, 直接把当前段标记为表格段
                b.isTable = true
                b.text.append(tablePart)
            } else {
                // 封掉前面的普通文本, 表格块单独成段
                sealBlock(b)
                b = newContentBlock()
                b.isTable = true
                b.text.append(tablePart)
            }
        }
    } else if (!tailInTable && b.isTable) {
        // 表格段内出现了非表格内容(表格已结束)
        val end = findLastTableLineEnd(b.text.toString())
        if (end > 0) {
            val normalPart = b.text.substring(end)
            b.text.setLength(end)
            sealBlock(b)
            b = newContentBlock()
            b.text.append(normalPart)
        } else if (end < 0) {
            // 误标记(段内其实无表格行): 改回普通段
            b.isTable = false
        }
    }
    // 阶段2 超长分片: 普通段累计超过阈值立即封段另起气泡(渲染压力分散——静默期排版暂存,
    // 收尾直接上屏), 避免单段超大 TextView 收尾一次性全量 markdown 解析卡顿。
    // 表格段不按阈值封段——表格已独立成段, 允许超长, 完整性优先
    if (!b.isTable && !tailInTable && b.text.length >= SPLIT_CONTENT_LEN) {
        sealBlock(b)
    }
    // 块级增量上屏(2026-10-31): 每满 CHUNK_MAX 字即切块排版上屏, 已上屏块永不重排;
    // 表格段不切(整表成形, 避免永久残缺), 纯文本模式回退旧路径
    if (b.segApplier != null && !segMode) {
        // 产物卡标签中途出现: 段式容器退役, 回退旧块化路径(产物卡描边只在旧路径)
        teardownSeg(b)
    }
    if (!b.isTable && !b.done && segMode) {
        // D30 段式流式(青春版节奏): 容器即建, 打字机追到哪段式重渲到哪, 末段原地更新
        if (b.segApplier == null && b.text.isNotBlank()) {
            ensureSegContainer(b)?.let {
                removeBodyDots()              // 首个字符上屏, 三点占位退役
                host.onTypeGrownFrame(false)  // 挂视图即增长, 注册同帧锚底
            }
        }
        b.typeActive = true
        TypewriterCenter.register(this)
    } else if (!b.isTable && !b.done && !ModeConfig.chatPlainText()) {
        // 旧块化路径(产物卡消息/段式回退): 原逻辑不动
        if (b.blocksView == null && b.text.isNotBlank()) {
            ensureBlockContainer(b)?.let {
                removeBodyDots()              // 首个字符上屏, 三点占位退役
                host.onTypeGrownFrame(false)  // 挂视图即增长, 注册同帧锚底
            }
        }
        b.typeActive = true
        TypewriterCenter.register(this)
    } else if (!b.done && !b.isTable && b.view == null && b.text.isNotBlank()) {
        // 纯文本模式: 活段 raw 文本视图逐字上屏(旧路径)
        attachContentView(b)?.let { tv ->
            tv.text = suppressCards(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
            keepBubbleWidth(b, tv)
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

// ===== 块级增量上屏(2026-10-31) =====
// 目标: 输出期不再"整段静默等收尾", 也不再逐帧重排(闪跳根源)。
// 做法: 每满 CHUNK_MAX 字即切出一块 -> 一次性排版 -> 追加进块容器上屏;
// 已上屏块是最终形态, 后续永不重排 —— 零闪跳从根上消除。
// 表格/未闭合代码围栏内挂起(整块成形), 其余硬切(中文无词间空格, 断口无感)。

/** 是否处于未闭合的 ``` 围栏内: 统计全文三反引号出现次数的奇偶 */
internal fun AiBubbleHolder.inOpenFence(s: CharSequence): Boolean {
    var n = 0
    var i = 0
    val len = s.length
    while (i + 2 < len) {
        if (s[i] == '`' && s[i + 1] == '`' && s[i + 2] == '`') { n++; i += 3 } else i++
    }
    return n % 2 == 1
}

/** 位置 p 是否处于未闭合的 ``` 围栏内(只看 p 之前的内容)。
 *  全文奇偶只能判断"缓冲末尾", 中段破口必须按位置判断——
 *  否则切进围栏会把 ``` 当普通文本漏给用户。 */
internal fun AiBubbleHolder.inFenceAt(s: CharSequence, p: Int): Boolean {
    var n = 0
    var i = 0
    while (i + 2 < p) {
        if (s[i] == '`' && s[i + 1] == '`' && s[i + 2] == '`') { n++; i += 3 } else i++
    }
    return n % 2 == 1
}

/** 从 from 起第一个 ``` 闭合位置(返回闭合后一位); 没有返回 -1 */
internal fun AiBubbleHolder.nextFenceClose(s: CharSequence, from: Int): Int {
    var i = maxOf(0, from)
    while (i + 2 < s.length) {
        if (s[i] == '`' && s[i + 1] == '`' && s[i + 2] == '`') return i + 3
        i++
    }
    return -1
}

/** p 所在行的行首索引 */
internal fun AiBubbleHolder.lineStartOf(s: CharSequence, p: Int): Int {
    var i = p
    while (i > 0 && s[i - 1] != '\n') i--
    return i
}

/** 截至 p(不含) 的最后一行文本(用于判断上一行是不是表格行) */
internal fun AiBubbleHolder.lineEndingAt(s: CharSequence, p: Int): String {
    var e = p
    if (e > 0 && s[e - 1] == '\n') e--
    var b = e
    while (b > 0 && s[b - 1] != '\n') b--
    return s.substring(b, e)
}

/** 行内标记安全位置: [start, cut0) 内 **粗体** / `代码` / ~~删除~~ / [链接](目标) 全部闭合。
 *  切点落在标记中间时, 前后两块各自解析都会把半截符号当普通文本渲染, 屏幕上就会
 *  出现 ** 或反引号。只在闭合处落刀, 符号永远不会外泄。返回最后一个闭合位置, 无则 -1
 *  (2026-11-30 补圆括号配对: 产物/附件链接 [x](att://..) 此前可从 URL 中间切开,
 *   两块各自成为裸文本残片, 流式期闪现原文) */
internal fun AiBubbleHolder.safeCutPos(s: CharSequence, start: Int, cut0: Int): Int {
    var bold = 0
    var ital = 0
    var code = 0
    var strike = 0
    var bracket = 0
    var paren = 0
    var last = -1
    var i = start
    while (i < cut0) {
        val c = s[i]
        when {
            c == '`' -> {
                var run = 0
                while (i + run < cut0 && s[i + run] == '`') run++
                if (run < 3) code = code xor 1        // 三反引号是围栏定界, 不计行内
                i += run
            }
            c == '*' && i + 1 < cut0 && s[i + 1] == '*' -> { bold = bold xor 1; i += 2 }
            c == '*' -> {
                // 两侧有空白(乘法/列表符)不算强调, 否则 5 * 3 会让切点永远不安全
                val nextSpace = i + 1 < cut0 && (s[i + 1] == ' ' || s[i + 1] == '\t')
                val prevSpace = i == 0 || s[i - 1] == ' ' || s[i - 1] == '\t' || s[i - 1] == '\n'
                if (!nextSpace && !prevSpace) ital = ital xor 1
                i++
            }
            c == '~' && i + 1 < cut0 && s[i + 1] == '~' -> { strike = strike xor 1; i += 2 }
            c == '[' -> { bracket++; i++ }
            c == ']' -> { if (bracket > 0) bracket--; i++ }
            c == '(' -> { paren++; i++ }
            c == ')' -> { if (paren > 0) paren--; i++ }
            else -> i++
        }
        if (bold == 0 && ital == 0 && code == 0 && strike == 0 && bracket == 0 && paren == 0) last = i
    }
    return last
}

/** p 处能否落刀: 不进围栏、不切表格行、不留只有标记符号的残片、行内标记闭合 */
internal fun AiBubbleHolder.canCutAt(s: CharSequence, start: Int, p: Int): Boolean {
    if (p <= start) return false
    if (inFenceAt(s, p)) return false
    val atLineStart = p == 0 || s[p - 1] == '\n'
    if (!atLineStart) {
        val t = s.substring(lineStartOf(s, p), p).trim()
        if (t.isEmpty()) return false
        if (t.startsWith("|")) return false                  // 表格行必须整行上屏
        var pipes = 0
        for (c in t) if (c == '|') pipes++
        if (pipes >= 2) return false
        var onlyMarks = true                                  // 只有 # - * _ > = | 的残片
        for (c in t) {
            if (c != '#' && c != '-' && c != '*' && c != '_' && c != '>' && c != '=' && c != '|') {
                onlyMarks = false; break
            }
        }
        if (onlyMarks) return false
        var numOnly = t.length in 1..3                        // "1." "12." 有序列表序号残片
        if (numOnly) {
            for (c in t) if (!c.isDigit() && c != '.') { numOnly = false; break }
        }
        if (numOnly) return false
    } else if (lineEndingAt(s, p).trim().startsWith("|")) {
        // 行边界: 上一行与下一行都是表格行 = 表格还没结束, 不许从中间劈开
        var e = p
        while (e < s.length && s[e] != '\n') e++
        if (s.substring(p, e).trim().startsWith("|")) return false
    }
    return safeCutPos(s, start, p) == p
}

/** 计算本块切点(绝对索引); 返回 <= start 表示暂不切 */
internal fun AiBubbleHolder.chunkCut(b: AiBubbleHolder.ContentBlock, final: Boolean, idle: Boolean, end: Int): Int {
    val s = b.text
    val start = b.chunkStart
    val remaining = end - start
    if (remaining <= 0) return -1
    if (final) return end                            // 收尾: 剩余全部切出(即使语法未闭合)
    if (inOpenFence(s) || inTableTail(s)) return -1  // 缓冲末尾仍在围栏/表格内: 整块等
    val floor = start + CHUNK_MIN
    if (idle) {                                      // 停顿兜底: 也只能切在安全位置
        var p = s.length
        while (p > floor) {
            if (canCutAt(s, start, p)) return p
            p--
        }
        return -1
    }
    if (remaining <= CHUNK_MAX) return -1
    val cut0 = start + CHUNK_MAX
    // 1) 优先: cut0 前 15 字内的换行(自然断口), 且该处安全
    val limit = maxOf(floor, cut0 - 15)
    var i = cut0
    while (i > limit) {
        if (s[i - 1] == '\n' && canCutAt(s, start, i)) return i
        i--
    }
    // 2) 兜底: 从 cut0 往回找最近的安全位置(块短一点也要保住语法完整)
    i = cut0
    while (i > floor) {
        if (canCutAt(s, start, i)) return i
        i--
    }
    // 3) 标记晚闭合(如一段 200 字的粗体 / 长代码块): 探针前移到语法闭合处再向后找,
    //    避免"整块永不切出"导致长时间不上屏
    var probe = cut0
    if (inFenceAt(s, probe)) {
        val close = nextFenceClose(s, probe)
        if (close > probe) probe = close
    }
    i = probe + 1
    val cap = minOf(end, probe + 300)
    while (i <= cap) {
        if (canCutAt(s, start, i)) return i
        i++
    }
    return -1
}

/** 切块 -> 排版 -> 追加上屏: 已上屏块不再改动, 新块只 append;
 *  D26: cap 限定切点上界(打字机指针), 指针没打到的内容不切不排, 追到哪切到哪 */
internal fun AiBubbleHolder.emitChunks(b: AiBubbleHolder.ContentBlock, final: Boolean, idle: Boolean = false, cap: Int = -1) {
    if (ModeConfig.chatPlainText()) return
    val end = if (cap < 0 || cap > b.text.length) b.text.length else cap
    var guard = 0
    while (guard++ < 64) {
        val start = b.chunkStart
        if (start >= end) break
        val cut = chunkCut(b, final, idle, end)
        if (cut <= start) break
        // 块间空白: 原文此处确有段落间隔(空行)才给 6dp 段间距, 否则 0(防豆腐块阵列)
        val gap = b.text.substring(maxOf(0, start - 2), start)
        val gapBlank = start > 0 && gap.count { it == '\n' } >= 2
        val raw = b.text.substring(start, cut)
        b.chunkStart = cut
        val chunk = raw.trim('\n')
        if (chunk.isNotBlank()) {
            val blocks = MdToBlocks.render(chunk)
            if (blocks.isNotEmpty()) {
                val first = b.blocksView == null
                val bv = ensureBlockContainer(b)
                if (bv == null) { b.chunkStart = start; break }
                bv.appendBlocks(blocks, if (gapBlank) host.dp(6) else 0)
                b.chunked = true
                keepBubbleWidth(b, bv)
                // 活尾巴: 新块切出后重挂到末尾(终切为空 = 撤除)
                bv.updateLiveTail(if (final) null else liveTailText(b, end))
                if (first) removeBodyDots()     // 首个真块上屏, 三点占位退役
                host.onTypeGrownFrame(false)    // 高度增长: 注册同帧锚底
            }
        }
        if (idle) break                          // 兜底只切一次
    }
}
