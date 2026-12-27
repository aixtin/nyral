package io.github.aixtin.nyral.render

import org.commonmark.ext.gfm.tables.TableBlock

/**
 * 渲染核心内部的分段模型：主体看不到这些类型，只拿到不透明的 stableKey。
 */
internal sealed interface MarkdownSegment {
    val stableKey: String

    data class Text(val text: String) : MarkdownSegment {
        override val stableKey: String get() = "T:${text.length}:${text.hashCode()}"
    }

    data class Table(val block: TableBlock, val sourceKey: String) : MarkdownSegment {
        override val stableKey: String get() = "TABLE:$sourceKey"
    }

    /** 网页卡(2026-12-27): 她在 Markdown 里写围栏块 nyral-web 目标,
     *  气泡里只放静止截图占位(活 WebView 在气泡里自己跑, 首次打开上滑
     *  到卡片处卡顿一下, atin 真机实锤), 双击全屏才建活 WebView。
     *  目标两种: works/xxx.html 本地作品(external=false, path=相对路径),
     *  https://… 外部网页(external=true, path=完整网址, 浏览器内嵌气泡)。
     *  pending=流式围栏未闭合, 先占位不生成截图, 避免半截标记反复加载。
     *  heightDp 固定小档(120/180/240): 截图占位量不出内容高, 固定档也让
     *  键盘抬起时列表只重排不失效。 */
    data class Web(
        val path: String, val heightDp: Int, val pending: Boolean = false,
        val external: Boolean = false,
    ) : MarkdownSegment {
        override val stableKey: String
            get() = "WEB:${if (external) "ext" else "works"}:$path:$heightDp:${if (pending) 1 else 0}"
    }

    /** 公式段(2026-12-27): $$...$$ 独立成段, KaTeX 离屏渲染成图缓存。
     *  行内 $...$ 不走段, 见 InlineMath 的 ImageSpan 路径。 */
    data class Math(val latex: String, val pending: Boolean = false) : MarkdownSegment {
        override val stableKey: String get() = "MATH:${latex.hashCode()}:${if (pending) 1 else 0}"
    }
}
