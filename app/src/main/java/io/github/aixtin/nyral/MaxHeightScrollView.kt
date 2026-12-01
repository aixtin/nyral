package io.github.aixtin.nyral

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView

/** 限高 ScrollView(轻量版同款, 2026-11-29): 内容超 maxHeight 时高度封顶并内部滚动,
 *  不够高时 wrap_content 自适应。用于思考抽屉——几千字思考不把气泡撑得无限长 */
internal class MaxHeightScrollView(context: Context) : ScrollView(context) {
    private val maxHeightPx = (200 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 父容器给定 EXACTLY 高度(固定高度 LayoutParams/动画帧)时必须照测:
        // 此前无条件改测 AT_MOST maxHeight, 两遍测量高度随宽度漂移
        // (宽 864->372px, 窄 724->429px), 父容器锁定第一遍高度后底部被裁成方角
        if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.EXACTLY) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        super.onMeasure(
            widthMeasureSpec,
            View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST),
        )
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // 手势独占(2026-12-01 真机复现): 抽屉可滚动时 DOWN 即向父级申请拦截豁免,
        // 否则外层聊天列表在首个 MOVE 的斜率竞争里先拦截, 抽屉永远滑不动(外层列表滚走)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val scrollable = canScrollVertically(1) || canScrollVertically(-1)
            parent?.requestDisallowInterceptTouchEvent(scrollable)
        }
        return super.onTouchEvent(ev)
    }
}
