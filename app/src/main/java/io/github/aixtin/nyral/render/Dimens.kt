package io.github.aixtin.nyral.render

import android.content.Context
import io.github.aixtin.nyral.app.dp

/** 渲染核心内共用的 dp 换算。 */
internal object Dimens {
    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
