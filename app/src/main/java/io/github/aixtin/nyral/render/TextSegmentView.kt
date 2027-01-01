package io.github.aixtin.nyral.render

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.TextView
import io.github.aixtin.nyral.chat.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.works.attachArtifactCardBorders
import io.github.aixtin.nyral.works.applyArtifactCardPadding
import io.noties.markwon.Markwon
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.chat.AttLinkSpan
import io.github.aixtin.nyral.chat.attachContentView
import io.github.aixtin.nyral.memory.update

/** 普通段落段：一个 TextView，内容变化时原地重渲染。 */
internal object TextSegmentView {

    fun create(context: Context, markwon: Markwon, renderLock: Any, text: String, maxWidthPx: Int, streaming: Boolean = false): TextView {
        val tv = TextView(context).apply {
            setTextColor(BUBBLE_AI_TEXT)
            applyBodyStyle(text)
            maxWidth = maxWidthPx
            synchronized(renderLock) { markwon.setMarkdown(this, CjkEmphasisFix.fix(text)) }
            attachCards(text)
            visibility = visibilityOf(text, streaming)
        }
        tv.cleanInlineCode()
        InlineMath.apply(tv)
        return tv
    }

    fun update(view: TextView, markwon: Markwon, renderLock: Any, text: String, streaming: Boolean = false) {
        view.visibility = visibilityOf(text, streaming)
        // 字号/字重/行距每次更新重算(2026-12-22): 此前只在 create 定格——流式首帧
        // 可见前缀恰好是单行小标题(**结论：**/# 标题)时整段被定成 17sp 加粗,
        // 后续正文长出来也不回落, 现场行距比历史恢复(全文判定 15sp)大一圈;
        // 反之首帧普通、收尾成小标题时现场又偏小。两条路径必须同口径。
        view.applyBodyStyle(text)
        synchronized(renderLock) { markwon.setMarkdown(view, CjkEmphasisFix.fix(text)) }
        view.attachCards(text)
        view.cleanInlineCode()
        InlineMath.apply(view)
    }

    /** 正文段样式单一口径: create/update 共用, 防流式与历史恢复行距漂移 */
    private fun TextView.applyBodyStyle(text: String) {
        // 小标题靠"字号档位+字重"立节奏锚点, 不再和正文同重同大(此前长回答被压成一片灰字)
        val heading = isHeadingLine(text)
        textSize = if (heading) Ui.FS_LG else Ui.FS_BASE
        if (heading) {
            setTypeface(typeface, Typeface.BOLD)
        } else {
            // 正文字重提一档 medium(看着小是观感问题); 清 fakeBold 防标题回落残留
            paint.isFakeBoldText = false
            setTypeface(Ui.bodyTypeface(typeface))
        }
        // 段间距单一来源: markwon blockMargin(段内段间); 此前另加段底 6dp,
        // 流式单段与历史多段组装时段距叠加不一致(2026-12-28 atin: 历史/实时行距不一样)
        setPadding(paddingLeft, paddingTop, paddingRight, 0)
        // 与气泡路径(attachContentView/MainActivityBubbles)同口径关字体留白,
        // 否则首末行行高多一截, 同消息流式与重进历史疏密不一
        includeFontPadding = false
        // 行距(2026-12-13): 原来这里是 mult=1f + 3dp, 等于几乎默认行高(实测行距 66px≈22dp),
        // 长段落读起来发挤; 统一走 Ui 里的正文行距取值
        setLineSpacing(Dimens.dp(context, Ui.AI_BODY_LINE_EXTRA_DP).toFloat(), Ui.AI_BODY_LINE_MULT)
    }

    /** 小标题识别(2026-12-13): 整段只有一行、形如 `**亮点分析：**` 或 `# 亮点分析`。
     *  不改提示词——模型本来就这么写, 此前只是被当成普通正文渲染, 没有节奏锚点。 */
    private val HEADING_LINE = Regex("""^(?:#{1,6}\s+\S[^\n]{0,23}|\*\*[^*\n]{1,23}\*\*[：:]?)$""")

    private fun isHeadingLine(s: String): Boolean {
        val t = s.trim('\n', ' ')
        return t.length in 2..32 && HEADING_LINE.matches(t)
    }

    /** 行内代码清理: 灰字无底色(2026-12-23), 只删 span 首尾空格, 见 InlineCodeCleanup */
    private fun TextView.cleanInlineCode() {
        (text as? android.text.Spannable)?.let { InlineCodeCleanup.cleanInlineCode(it) }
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
