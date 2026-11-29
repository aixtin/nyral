package io.github.aixtin.nyral
import android.text.Spanned
import android.widget.TextView
import android.util.Log
import android.view.View
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.ArrayList
import android.util.LruCache

/** Markdown 渲染/测量域(MainActivity 扩展): 预编译缓存/高度探测/漂移补偿/渲染回写 —— 自 MainActivity.kt 拆出 */
/** 占位净化(09-28 气泡缩短修复): 长文本未命中/滑动中 defer 时上屏的占位, 剔除
 *  markdown 渲染后不占行的源码行(``` 围栏、表格分隔行), 使占位高度≈渲染后高度,
 *  消除"占位(高)→渲染(矮)"的二次刷新视觉缩短; 校验随之改为比较净化占位文本 */
internal fun MainActivity.mdPlaceholder(md: String): String {
    val sb = StringBuilder(md.length)
    for (line in md.lineSequence()) {
        val t = line.trim()
        if (t.startsWith("```")) continue
        if (t.contains("|") && t.contains("-") && t.all { it == '|' || it == '-' || it == ':' || it.isWhitespace() }) continue
        sb.append(line).append('\n')
    }
    // 附件/产物占位净化(2026-11-02): 滑动/预热期占位不得露出 [产物:x](att://..) 原文
    // (重启恢复闪帧的根源), 统一替换为与流式占位/成品卡片同形态的轻量标记
    var out = sb.toString().trimEnd('\n')
    out = Regex("""\[产物:([^\]]*)\]\(att://[^)]*\)""").replace(out) { m -> ModeConfig.artifactCardLabel(m.groupValues[1]) }
    out = Regex("""\[📦 产物 · ([^\]]*)\]\(att://[^)]*\)""").replace(out) { m -> ModeConfig.artifactCardLabel(m.groupValues[1]) }
    out = out.replace(Regex("""\[\uD83D\uDCE6[^\]\n]*\]\(att://[^)]*\)"""), "\uD83D\uDCE6 产物")
    out = out.replace(Regex("""\[文件:([^\]]*)\]\(att://[^)]*\)"""), "\uD83D\uDCCE $1")
    out = out.replace(Regex("""\[视频:([^\]]*)\]\(att://[^)]*\)"""), "\uD83D\uDCCE $1")
    out = out.replace(Regex("""\[音频\]\(att://[^)]*\)"""), "\uD83C\uDFA4 音频")
    out = out.replace(Regex("""\[图片\]\(att://[^)]*\)"""), "\uD83D\uDDBC\uFE0F 图片")
    out = out.replace(Regex("""\[[^\]\n]*\]\(att://[^)]*\)"""), "\uD83D\uDCCE 附件")
    return out
}
/** 高度缓存 key: md 分片内容 + 当前气泡宽度(px) 分档, 宽度变化不串档 */
internal fun MainActivity.heightKey(md: String) = md + "@" + chatMaxW()

/** 探测 TextView(复用): 完全复刻真实 AiRich 分片气泡配置, 用于预渲染完成后离线测量最终高度 */
internal fun MainActivity.ensureMdProbe(): TextView {
    mdProbeTv?.let { return it }
    return TextView(this).apply {
        // 必须有 LayoutParams: setText->checkForRelayout 会读 mLayoutParams.width, null 即 NPE
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        textSize = 15f
        setLineSpacing(dp(3).toFloat(), 1f)
        includeFontPadding = false
        setTextColor(BUBBLE_AI_TEXT)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        maxWidth = chatMaxW()
    }.also { mdProbeTv = it }
}
/** 预渲染完成入队测量: 主线程串行消化, 每条双层 post(等表格二次 setText)后测量最终高度入 mdHeightCache */
internal fun MainActivity.enqueueMdMeasure(md: String, spanned: Spanned) {
    if (mdHeightCache.get(heightKey(md)) != null) return
    mdMeasureQueue.add(md to spanned)
    if (!mdMeasureBusy) scheduleMdMeasure()
}
internal fun MainActivity.scheduleMdMeasure() {
    mdMeasureBusy = true
    chatRec.post {
        val item = mdMeasureQueue.poll()
        if (item == null) { mdMeasureBusy = false; return@post }
        val (md, spanned) = item
        val key = heightKey(md)
        if (mdHeightCache.get(key) != null) { scheduleMdMeasure(); return@post }
        val probe = ensureMdProbe()
        probe.maxWidth = chatMaxW()
        // setParsedMarkdown 内部对表格插件 post 二次 setText(布局最终高度), 双 post 确保其先执行再测量
        markwon.setParsedMarkdown(probe, spanned)
        chatRec.post {
            probe.measure(
                View.MeasureSpec.makeMeasureSpec(probe.maxWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            mdHeightCache.put(key, probe.measuredHeight)
            scheduleMdMeasure()   // 串行处理下一条
        }
    }
}
/** 真实气泡渲染/替换完成后记录最终高度(双层 post 等表格二次测量后的最终布局) */
internal fun MainActivity.recordMdHeight(tv: TextView, md: String) {
    if (tv.height <= 0) return
    chatRec.post {
        chatRec.post {
            if (tv.height > 0) mdHeightCache.put(heightKey(md), tv.height)
        }
    }
}

internal fun MainActivity.schedulePendingFlush() {
    if (pendingFlushScheduled) return
    pendingFlushScheduled = true
    chatRec.postDelayed({
        pendingFlushScheduled = false
        if (!sScrolling && pendingMdReplacements.isNotEmpty()) {
            Log.d("DRIFTDBG", "flush-pending timeout n=" + pendingMdReplacements.size)
            flushPendingMdReplacements()
        }
    }, 1500)
}

internal fun MainActivity.flushPendingMdReplacements() {
    if (pendingMdReplacements.isEmpty() || sScrolling) return
    val n = minOf(FLUSH_BATCH, pendingMdReplacements.size)
    val pend = ArrayList<Runnable>(n)
    repeat(n) { pend.add(pendingMdReplacements.removeAt(0)) }
    for (r in pend) r.run()
    if (pendingMdReplacements.isNotEmpty()) {
        chatRec.post { flushPendingMdReplacements() }
    }
}
