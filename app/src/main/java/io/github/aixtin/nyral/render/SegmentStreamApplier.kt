package io.github.aixtin.nyral.render

import android.view.View
import android.widget.LinearLayout
import io.github.aixtin.nyral.memory.add

/**
 * 流式段式增量渲染(青春版 AiSegmentRenderer 同款):
 * 每次对当前可见前缀全量重切段, 按 stableKey 求公共前缀 diff——
 * 公共前缀段原样保留, 末尾变化段原地更新(段落复用 TextView, 表格复用 TableLayout 只改变化的 cell)。
 * 高度突变从根上消除: 除末段外整段布局不动。
 */
internal class SegmentStreamApplier(private val renderer: MarkdownContentRenderer) {

    internal var container: LinearLayout? = null
    private val segs = ArrayList<RenderSegment>()

    /** 最近一次 apply 真正变化的视图(墨迹淡入只染这些, 不染已完成段落/表格旧字) */
    private val touched = ArrayList<View>()

    fun touchedViews(): List<View> = touched

    /** 每次增量渲染真正改动视图树后回调(宿主用它给新段/新单元格补长按监听):
     *  末段原地更新会长出新子视图(表格新行新格), 只在建容器时挂一次必然漏 */
    var afterApply: ((LinearLayout) -> Unit)? = null

    fun bind(c: LinearLayout) {
        container = c
    }

    fun release() {
        container = null
        segs.clear()
        touched.clear()
    }

    /** 主线程调用: 用全文(或可见前缀)重切段并增量 diff 渲染；返回是否有内容变化。 */
    fun apply(fullText: String, streaming: Boolean): Boolean {
        val c = container ?: return false
        touched.clear()
        val newSegs = renderer.segments(fullText)

        var common = 0
        val minSize = minOf(segs.size, newSegs.size)
        while (common < minSize && segs[common].stableKey == newSegs[common].stableKey) {
            common++
        }

        if (common == segs.size && newSegs.size == segs.size) return false

        // 原地更新: 段落复用 TextView, 表格复用 TableLayout 且只改变化的 cell,
        // 避免每帧销毁/重建末尾整段(大表格时这是主要卡顿源)。
        val ctx = c.context
        for (i in common until newSegs.size) {
            val seg = newSegs[i]
            val existing = if (i < c.childCount) c.getChildAt(i) else null
            if (existing != null) {
                if (renderer.updateSegmentView(ctx, existing, seg, fullText, streaming)) {
                    touched.addAll(renderer.lastTouched)
                    continue
                }
                c.removeViewAt(i)
            }
            val nv = renderer.renderSegment(ctx, seg, fullText, streaming)
            c.addView(nv, i)
            touched.add(nv)
        }
        while (c.childCount > newSegs.size) {
            c.removeViewAt(c.childCount - 1)
        }
        segs.clear()
        segs.addAll(newSegs)
        afterApply?.invoke(c)
        return true
    }
}
