package io.github.aixtin.nyral

import android.content.Context
import android.view.View
import android.widget.ScrollView

/** 限高 ScrollView(轻量版同款, 2026-11-29): 内容超 maxHeight 时高度封顶并内部滚动,
 *  不够高时 wrap_content 自适应。用于思考抽屉——几千字思考不把气泡撑得无限长 */
internal class MaxHeightScrollView(context: Context) : ScrollView(context) {
    private val maxHeightPx = (200 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST),
        )
    }
}
