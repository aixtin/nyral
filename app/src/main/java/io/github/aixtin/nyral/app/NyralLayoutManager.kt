package io.github.aixtin.nyral.app

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.aixtin.nyral.MainActivity

// v8.6 取证版已清版(2026-09-18 全面扫描): scrollVerticallyBy/onLayoutChildren 的
// 每帧日志与 range 计算(12ms 节流仍高频)在长会话/键盘动画期间拖慢主线程。
// 类壳保留(MainActivity 引用不变), 行为回归原生 LinearLayoutManager。
class NyralLayoutManager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : LinearLayoutManager(context, attrs, defStyleAttr, defStyleRes) {
    // 12-09 冷启动闪动根治: 会话打开在 diff submit 前挂锚底标记, 首次布局直接锚定末行,
    // 消除"旧锚点首帧(会话顶部)上屏 1-2 帧后才落底"的闪跳; locateSeq 定位路径不挂标记
    var pendingAnchorBottom = false

    // 首次布局消费标记: 锚定末行, 消除冷启动"旧锚点首帧上屏后才落底"的闪跳
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        if (pendingAnchorBottom && !state.isPreLayout && itemCount > 1) {
            pendingAnchorBottom = false
            scrollToPosition(itemCount - 1)
        }
        super.onLayoutChildren(recycler, state)
    }
}
