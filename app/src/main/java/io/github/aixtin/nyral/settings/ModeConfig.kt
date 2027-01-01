package io.github.aixtin.nyral.settings

import android.content.Context
import android.content.SharedPreferences
import io.github.aixtin.nyral.MainActivity

/**
 * 界面皮肤配置(2026-12-14 重新定位)：聊天皮肤 / 全宽皮肤。
 * - chatMode=true(聊天皮肤)：带头像(使用者/AI 并排)、气泡窄栏
 * - chatMode=false(全宽皮肤)：不展示头像、正文通栏
 * 它只是外观开关, 不参与模型行为: 请求参数(温度)、提示词、工具策略、记忆策略、会话池都不再读它。
 * 切换皮肤(以及平板旋转/折叠屏展开导致的宽度变化)时由 MainActivity 整表重建当前会话,
 * 气泡宽度在构建期写死, 不能跨宽度复用。
 */
object ModeConfig {
    private const val PREFS = "mode_config"
    private const val KEY_CHAT_MODE = "chat_mode"
    private const val KEY_ACTION_TRACK = "action_track"
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 当前是否聊天模式 */
    fun chatMode(): Boolean = prefs.getBoolean(KEY_CHAT_MODE, false)

    /** 切换聊天/Agent 模式 */
    fun setChatMode(on: Boolean) {
        prefs.edit().putBoolean(KEY_CHAT_MODE, on).apply()
    }

    /** 行动轨道开关(方案A): AI 流式输出以时间轴行动轨道+无框文本轨道呈现, 替代气泡形态。
     *  2026-11-30 使用者定: 默认关闭(不分模式), 手动开关显式覆盖。 */
    fun actionTrack(): Boolean = prefs.getBoolean(KEY_ACTION_TRACK, false)

    /** 切换行动轨道 */
    fun setActionTrack(on: Boolean) {
        prefs.edit().putBoolean(KEY_ACTION_TRACK, on).apply()
    }

    /** 表情气泡开关: 仅聊天模式可用(有头像场景); Agent 模式(无头像)两端均禁发表情气泡 */

    /** 聊天模式正文协议前缀硬兜底(与 MD 开关无关, 所有渲染路径统一先剥):
     * 思考:/TOOL: 行整体剔除(思考已由 thinking 区承载, TOOL 走原生 function calling), 答案: 仅去前缀保留正文。全半角兼容。
     * 根因: 本地模型按 fmtRules(thinkingOff=false) 仍输出 思考:/答案: 前缀, 聊天模式原生 tools 分支不做行级剥离,
     * 前缀会漏进正文。
     */
    fun stripChatProtocolPrefix(s: String): String {
        if (s.isBlank()) return s
        // 产物通道(2026-11-02): 产物链接文案统一为卡片样式(仅渲染层改写, 不动消息原文), markwon/自研链两路一致
        var t0 = s.replace(Regex("\\[产物\\s*[:：]\\s*([^\\]]+)\\]\\((att://[^)]+)\\)")) { m ->
            "[${artifactCardLabel(m.groupValues[1])}](${m.groupValues[2]})"
        }
        // 一排一个(2026-11-02): 每张产物卡独立成段, 长名/多卡不与正文挤在一行
        t0 = rebuildArtifactLines(t0)
        return t0.replace(Regex("(?m)^\\s*思考\\s*[:：][^\\r\\n]*\\r?\\n?"), "")
            .replace(Regex("(?m)^\\s*TOOL\\s*[:：][^\\r\\n]*\\r?\\n?"), "")
            .replace(Regex("(?m)^\\s*答案\\s*[:：]\\s*"), "")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    /** 产物名宽度: CJK/全角记 2, 半角记 1 */
    private fun artNameW(c: Char): Int = if (c.code > 0x2E7F) 2 else 1

    /** 产物名展示(2026-11-02): 超长名中间省略(头部 60% + 省略号 + 尾部 40%, 扩展名可见), 预算内原样; 幂等 */
    fun artifactDisplayName(name: String, budget: Int = 28): String {
        if (name.sumOf { artNameW(it) } <= budget) return name
        val headBudget = (budget - 1) * 3 / 5
        val tailBudget = (budget - 1) * 2 / 5
        var acc = 0; var headEnd = 0
        while (headEnd < name.length && acc + artNameW(name[headEnd]) <= headBudget) { acc += artNameW(name[headEnd]); headEnd++ }
        var tailStart = name.length; acc = 0
        while (tailStart > headEnd && acc + artNameW(name[tailStart - 1]) <= tailBudget) { acc += artNameW(name[tailStart - 1]); tailStart-- }
        return name.substring(0, headEnd) + "…" + name.substring(tailStart)
    }

    /** 产物名预算(2026-11-08): 按当前模式气泡的"实际可用宽"换算成 artNameW 单位(半角=1)。
     *  Agent 模式气泡=屏宽, 聊天模式(有头像)气泡=屏宽-120dp; 原来固定 28 单位只在 Agent 宽度下放得下,
     *  聊天模式窄气泡里超长产物名(连续英文/数字 token 不可断行)会顶出气泡右侧。
     *  换算: 15sp 下 1 单位≈7.5dp; 前缀"📦 产物 · "≈62dp; 气泡左右 padding 24dp; 描边+缩进余量 16dp。 */
    fun artifactNameBudget(): Int {
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val d = if (dm.density > 0f) dm.density else 3f
        val bubbleDp = dm.widthPixels / d - if (chatMode()) 120f else 0f
        val nameDp = bubbleDp - 24f - 16f - 62f
        return (nameDp / 7.5f).toInt().coerceIn(10, 28)
    }

    /** 产物卡标签: "📦 产物 · 展示名"(展示名已按当前模式气泡宽度的预算中间省略) */
    fun artifactCardLabel(name: String): String = "📦 产物 · " + artifactDisplayName(name, artifactNameBudget())

    private val ART_LINK = Regex("\\[📦 产物 · [^\\]]*\\]\\(att://[^)]*\\)")

    /** 一排一个(2026-11-02): 逐行扫描, 含产物卡的行重建为 独立段(卡前有文字另起段/卡与卡之间空行/卡后接文字另起段) */
    fun rebuildArtifactLines(s: String): String =
        s.split('\n').joinToString("\n") { line ->
            if (!line.contains("📦 产物 · ")) line
            else {
                val out = StringBuilder(); var rest = line
                while (true) {
                    val m = ART_LINK.find(rest) ?: break
                    val before = rest.substring(0, m.range.first).trim()
                    if (before.isNotEmpty()) { out.append(before).append("\n\n") }
                    out.append(m.value).append("\n\n")
                    rest = rest.substring(m.range.last + 1)
                }
                val tail = rest.trim()
                if (tail.isNotEmpty()) { out.append(tail).append("\n\n") }
                // 卡所在行结尾补一个换行: 相邻两卡间/卡与后续文字间的单个换行会被渲染器当软换行并回一行, 强制成段
                out.toString().trimEnd('\n', ' ') + "\n"
            }
        }
}
