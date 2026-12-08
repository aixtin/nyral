package io.github.aixtin.nyral.render

import android.content.Context
import android.view.View
import android.widget.TextView
import io.github.aixtin.nyral.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.attachArtifactCardBorders
import io.github.aixtin.nyral.applyArtifactCardPadding
import io.noties.markwon.Markwon

/** 普通段落段：一个 TextView，内容变化时原地重渲染。 */
internal object TextSegmentView {

    fun create(context: Context, markwon: Markwon, renderLock: Any, text: String, maxWidthPx: Int, streaming: Boolean = false): TextView =
        TextView(context).apply {
            setTextColor(BUBBLE_AI_TEXT)
            textSize = 15f
            setLineSpacing(Dimens.dp(context, 3).toFloat(), 1f)
            maxWidth = maxWidthPx
            synchronized(renderLock) { markwon.setMarkdown(this, CjkEmphasisFix.fix(text)) }
            attachCards(text)
            visibility = visibilityOf(text, streaming)
        }

    fun update(view: TextView, markwon: Markwon, renderLock: Any, text: String, streaming: Boolean = false) {
        view.visibility = visibilityOf(text, streaming)
        synchronized(renderLock) { markwon.setMarkdown(view, CjkEmphasisFix.fix(text)) }
        view.attachCards(text)
    }

    /** 产物卡描边(第四批): 含"📦 产物"标签的段在渲染后挂描边/图标/呼吸空间,
     *  与旧 span 路径同视觉; 流式占位(无 AttLinkSpan)自然 no-op */
    private fun TextView.attachCards(text: String) {
        if (!text.contains("\uD83D\uDCE6 产物")) return
        (this.text as? android.text.Spannable)?.let { attachArtifactCardBorders(it) }
        applyArtifactCardPadding(this)
    }

    /** 收尾只收到 ```lang 这一行时隐藏，避免渲染出一块空的代码底色；
     *  流式中容器先行(DeepSeek 同款): 代码块底色占位先出现, 内容边到边填。 */
    private fun visibilityOf(text: String, streaming: Boolean): Int =
        if (FENCE_ONLY.matches(text.trim()) && !streaming) View.GONE else View.VISIBLE

    private val FENCE_ONLY = Regex("^(`{3,}|~{3,})[^\\n]*$")
}
