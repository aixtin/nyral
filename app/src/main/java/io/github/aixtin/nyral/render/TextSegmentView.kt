package io.github.aixtin.nyral.render

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.TextView
import io.github.aixtin.nyral.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.Ui
import io.github.aixtin.nyral.attachArtifactCardBorders
import io.github.aixtin.nyral.applyArtifactCardPadding
import io.noties.markwon.Markwon

/** 普通段落段：一个 TextView，内容变化时原地重渲染。 */
internal object TextSegmentView {

    fun create(context: Context, markwon: Markwon, renderLock: Any, text: String, maxWidthPx: Int, streaming: Boolean = false): TextView {
        val tv = TextView(context).apply {
            setTextColor(BUBBLE_AI_TEXT)
            // 小标题靠"字号档位+字重"立节奏锚点, 不再和正文同重同大(此前长回答被压成一片灰字)
            val heading = isHeadingLine(text)
            textSize = if (heading) Ui.FS_LG else 15f
            if (heading) setTypeface(typeface, Typeface.BOLD)
            // 行距(2026-12-13): 原来这里是 mult=1f + 3dp, 等于几乎默认行高(实测行距 66px≈22dp),
            // 长段落读起来发挤; 统一走 Ui 里的正文行距取值
            setLineSpacing(Dimens.dp(context, Ui.AI_BODY_LINE_EXTRA_DP).toFloat(), Ui.AI_BODY_LINE_MULT)
            maxWidth = maxWidthPx
            synchronized(renderLock) { markwon.setMarkdown(this, CjkEmphasisFix.fix(text)) }
            // 长无空格串(代码块内 URL/路径)插零宽断行点: 修复长 URL 不折行、画出代码块底色
            // 右缘且尾部被屏幕裁掉(12-18 真机取证); 只动渲染层 Spannable, 原文不受影响
            this.text = BreakAll.codeBlocks(this.text)
            attachCards(text)
            visibility = visibilityOf(text, streaming)
        }
        tv.markInfoSpans()
        return tv
    }

    fun update(view: TextView, markwon: Markwon, renderLock: Any, text: String, streaming: Boolean = false) {
        view.visibility = visibilityOf(text, streaming)
        synchronized(renderLock) { markwon.setMarkdown(view, CjkEmphasisFix.fix(text)) }
        view.text = BreakAll.codeBlocks(view.text)
        view.attachCards(text)
        view.markInfoSpans()
    }

    /** 小标题识别(2026-12-13): 整段只有一行、形如 `**亮点分析：**` 或 `# 亮点分析`。
     *  不改提示词——模型本来就这么写, 此前只是被当成普通正文渲染, 没有节奏锚点。 */
    private val HEADING_LINE = Regex("""^(?:#{1,6}\s+\S[^\n]{0,23}|\*\*[^*\n]{1,23}\*\*[：:]?)$""")

    private fun isHeadingLine(s: String): Boolean {
        val t = s.trim('\n', ' ')
        return t.length in 2..32 && HEADING_LINE.matches(t)
    }

    /** 信息型内联高亮(包名/路径/版本号等), 见 InlineInfoSpan; 底色取 SUB 的 10%, 圆角 4dp */
    private fun TextView.markInfoSpans() {
        (text as? android.text.Spannable)?.let {
            InlineInfoSpan.apply(it, (Ui.SUB and 0x00FFFFFF) or 0x1A000000, BUBBLE_AI_TEXT, Dimens.dp(context, 4).toFloat())
        }
    }

    /** 产物卡描边(第四批): 含"📦 产物"标签的段在渲染后挂描边/图标/呼吸空间,
     *  与旧 span 路径同视觉; 流式占位(无 AttLinkSpan)自然 no-op */
    private fun TextView.attachCards(text: String) {
        if (!text.contains("\uD83D\uDCE6 产物")) return
        (this.text as? android.text.Spannable)?.let { attachArtifactCardBorders(it) }
        applyArtifactCardPadding(this)
    }

    /** 收尾只收到 ```lang 这一行时隐藏，避免渲染出一块空的代码底色；
     *  流式中容器先行(竞品同款): 代码块底色占位先出现, 内容边到边填。 */
    private fun visibilityOf(text: String, streaming: Boolean): Int =
        if (FENCE_ONLY.matches(text.trim()) && !streaming) View.GONE else View.VISIBLE

    private val FENCE_ONLY = Regex("^(`{3,}|~{3,})[^\\n]*$")
}
