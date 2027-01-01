package io.github.aixtin.nyral

import android.view.View
import io.github.aixtin.nyral.memory.add

/**
 * 浮动层键盘避让统一入口(2026-12-06 抄底收口):
 * 浮层(安全面板等)挂 root, 不随 bodyWrap 压缩, 键盘避让此前各自为政(逐视图挂监听, 特例越积越多)。
 * 现统一: 浮层只调 register(view), 位移由 root 的 insets 回调 + insets 动画回调统一驱动
 * (见 MainActivityKeyboardInsets), 上移量 = 键盘高 - 导航栏高, 键盘收起自动回落。
 * 触摸收键盘的全局拦截(root.dispatchTouchEvent)经 isInsideVisibleContent 识别浮层, 不代浮层收键盘。
 */
object FloatingIme {
    private val lifts = ArrayList<View>()

    /** 浮层内容 view 注册(非全屏遮罩, 是实际承载输入/按钮的内容层) */
    @JvmStatic
    fun register(v: View) {
        if (lifts.none { it === v }) lifts.add(v)
    }

    @JvmStatic
    fun unregister(v: View) {
        lifts.removeAll { it === v }
    }

    /** 触点是否落在某个可见浮层内容上(用于全局"点输入区以外收键盘"的豁免) */
    @JvmStatic
    fun isInsideVisibleContent(x: Int, y: Int): Boolean {
        lifts.forEach { v ->
            if (v.visibility == View.VISIBLE && v.width > 0 && v.height > 0) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                if (x >= loc[0] && x <= loc[0] + v.width &&
                    y >= loc[1] && y <= loc[1] + v.height) return true
            }
        }
        return false
    }

    /** 统一驱动: 由键盘 insets 回调调用, ime=0 时自然回落 */
    internal fun applyAll(ime: Int, nav: Int) {
        val offset = (ime - nav).coerceAtLeast(0).toFloat()
        lifts.forEach { it.translationY = -offset }
    }
}
