package io.github.aixtin.nyral.render

import android.content.Context
import android.view.View
import android.widget.TextView
import io.github.aixtin.nyral.BUBBLE_AI_TEXT
import io.noties.markwon.Markwon

/** 普通段落段：一个 TextView，内容变化时原地重渲染。 */
internal object TextSegmentView {

    fun create(context: Context, markwon: Markwon, renderLock: Any, text: String, maxWidthPx: Int): TextView =
        TextView(context).apply {
            setTextColor(BUBBLE_AI_TEXT)
            textSize = 15f
            setLineSpacing(Dimens.dp(context, 3).toFloat(), 1f)
            maxWidth = maxWidthPx
            synchronized(renderLock) { markwon.setMarkdown(this, text) }
            visibility = visibilityOf(text)
        }

    fun update(view: TextView, markwon: Markwon, renderLock: Any, text: String) {
        view.visibility = visibilityOf(text)
        synchronized(renderLock) { markwon.setMarkdown(view, text) }
    }

    /** 流式初期只收到 ```lang 这一行时，先隐藏，避免渲染出一块空的代码底色。 */
    private fun visibilityOf(text: String): Int =
        if (FENCE_ONLY.matches(text.trim())) View.GONE else View.VISIBLE

    private val FENCE_ONLY = Regex("^(`{3,}|~{3,})[^\\n]*$")
}
