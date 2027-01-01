package io.github.aixtin.nyral.memory

import org.mozilla.javascript.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.aixtin.nyral.chat.snippet
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.model.ModelUpdater
import io.github.aixtin.nyral.tools.ScriptEngine
import io.github.aixtin.nyral.MainActivity

/** 会话内灰区召回的额度: 关键词取前 10 字, 全库搜索限 20 条, 输出最多 3 条每条 300 字 */
private const val SESSION_KW_CHARS = 10
private const val SESSION_SEARCH_LIMIT = 20
private const val SESSION_FALLBACK_MAX = 3
private const val SESSION_FALLBACK_CHARS = 300
private const val DEDUP_HEAD_CHARS = 40
/** 语义召回固定取 top3(原有行为, 抽函数后改为具名常量) */
private const val SEMANTIC_TOP_N = 3
private val SESSION_WS = Regex("\\s+")

object MemoryTools {

    @Volatile
    private var db: MemoryDb? = null

    @Volatile
    private var embedder: MemoryEmbedder? = null

    /** 由 MainActivity 注册: 返回当前会话标题, 记忆落库时快照会话名 */
    @Volatile
    var sessionTitleProvider: (() -> String?)? = null

    /** 由 MainActivity 注册: 返回当前会话 id, 用于会话内历史兜底召回(上下文窗口外的灰区消息) */
    @Volatile
    var currentSessionIdProvider: (() -> Long?)? = null

    /** 由 MainActivity 注册: 确定移出上下文窗口的消息 seq 上界(不含), 用于过滤仍在窗口内的消息 */
    @Volatile
    var outsideSeqLimitProvider: (() -> Int?)? = null

    private fun ensureInit(context: android.content.Context) {
        if (db == null) {
            synchronized(this) {
                if (db == null) {
                    val appCtx = context.applicationContext
                    db = MemoryDb(appCtx)
                    embedder = MemoryEmbedder(appCtx)
                }
            }
        }
    }

    fun getTime(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
    }

    private val NUMERIC_ONLY = Regex("[0-9+\\-*/().^\\s]+")
    private val WHITESPACE = Regex("\\s+")
    private const val MAX_EXPR_CHARS = 1500
    fun calc(expr: String): String {
        // 简化求值, 仅支持数字和四则运算
        var cleaned = expr.replace("×", "*").replace("÷", "/").replace("x", "*")
        // 2026-12-24: 模型顺手写 ** 幂运算, Rhino 老 JS 不认, 翻译成 Math.pow
        cleaned = Regex("""([0-9.]+|\([^()]*\))\s*(?:\*\*|\^)\s*([0-9.]+|\([^()]*\))""").replace(cleaned) { "Math.pow(${it.groupValues[1]},${it.groupValues[2]})" }
        // 2026-11-07 缺陷3: Rhino IRFactory 对超长表达式递归建树会爆栈(6000 项加法实测把进程打崩),
        // 按"压缩空白后的有效字符数"设上限: 空白无语义也不增递归深度, 不该占额度
        val compact = cleaned.replace(WHITESPACE, "")
        return when {
            !cleaned.replace(Regex("Math\\.pow|,"),"").matches(NUMERIC_ONLY) -> "仅支持数字和四则运算"
            compact.length > MAX_EXPR_CHARS -> "表达式过长(上限 $MAX_EXPR_CHARS 字符)，请拆成多步计算"
            else -> evaluate(cleaned)
        }
    }

    private fun evaluate(cleaned: String): String = try {
        val cx = Context.enter()
        try {
            // Android 上 Rhino 必须用解释模式(-1), 否则动态字节码生成报"无法加载类文件"
            cx.optimizationLevel = -1
            val scope = ScriptEngine.secureScope(cx)
            cx.evaluateString(scope, cleaned, "calc", 1, null).toString()
        } finally {
            Context.exit()
        }
    } catch (e: Exception) {
        "计算失败: ${e.message}"
    }

    /** 关键词兜底命中的固定相关度(低于语义命中的常见分值, 排序时自然排在语义结果之后) */
    // 余弦阈值门: 校准完成前保持 false, 只埋点不拦截 RECALLSRC_V1
    private const val COS_GATE_ENABLED = false
    private const val MIN_COS = 0.55f
    private const val KEYWORD_ONLY_SCORE = 0.30f

    // ===== 本轮检索来源记录(甲方案: 仅内存, 重启即失效) ===== RECALLSRC_V1
    data class Recalled(val memId: Long, val score: Float, val keywordOnly: Boolean, val snippet: String)
    private val roundHits = LinkedHashMap<Long, Recalled>()

    @Synchronized
    fun beginRound() {
        roundHits.clear()
    }

    @Synchronized
    fun collectRound(list: List<Recalled>) {
        for (r in list) if (!roundHits.containsKey(r.memId)) roundHits[r.memId] = r
    }

    @Synchronized
    fun takeRound(): List<Recalled> {
        val out = roundHits.values.toList()
        roundHits.clear()
        return out
    }


    /**
     * 双路召回: 语义相似 top3 + 关键词 LIKE 兜底。
     * v14: 出口带 #id 与相关度, 按相关度主序(旧版按时间重排会把"哪条最相关"抹平)
     */
    fun search(context: android.content.Context, query: String): String {
        return try {
            ensureInit(context)
            val e = embedder!!
            val d = db!!
            val kwHits = d.searchKeyword(query.trim().take(10), 3)

            // id -> (记忆, 相关度, 是否语义命中)
            val merged = LinkedHashMap<Long, Triple<MemoryDb.Mem, Float, Boolean>>()
            // 语义召回仅当本地模型就绪; 未就绪自动降级为关键词召回(不阻塞记忆检索)
            appendSemanticHits(merged, e, d, query)
            for (mem in kwHits) {
                if (!merged.containsKey(mem.id)) merged[mem.id] = Triple(mem, KEYWORD_ONLY_SCORE, false)
            }

            // 第三路召回(灰区兜底): 当前会话里掉出上下文窗口、又还没归档进 memory 主表的消息
            val sessionFallback = collectSessionFallback(d, query, merged.values.map { it.first.content })

            if (merged.isEmpty() && sessionFallback.isEmpty()) return "记忆中暂无相关内容。"
            // 相关度主序: 语义命中在前, 关键词兜底在后; 同分再按时间新->旧
            val ordered = merged.values.sortedWith(
                compareByDescending<Triple<MemoryDb.Mem, Float, Boolean>> { it.second }
                    .thenByDescending { it.first.ts }
            )
            val df = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val sb = StringBuilder(
                "相关记忆(按相关度排序, 越靠前越相关; 同主题多条以时间最新为准, 旧版未被覆盖的细节仍有效; #编号为该记忆的全局 id):\n"
            )
            val gated = if (COS_GATE_ENABLED) ordered.filter { it.third || it.second >= MIN_COS } else ordered
            val _top = ordered.maxOfOrNull { it.second } ?: 0f
            val _min = ordered.minOfOrNull { it.second } ?: 0f
            LogStore.i(LogStore.MEM, "[recall] q=" + query.length + "ch#" + Integer.toHexString(query.hashCode()) + " hits=" + gated.size + "/" + ordered.size +
                " top=" + String.format(java.util.Locale.US, "%.3f", _top) +
                " min=" + String.format(java.util.Locale.US, "%.3f", _min) +
                " gate=" + (if (COS_GATE_ENABLED) "on" else "off"))
            // 记录本轮命中, 供长按弹窗展示来源 RECALLSRC_V1
            collectRound(gated.map { item ->
                Recalled(item.first.id, item.second, !item.third,
                    item.first.content.take(24).replace("\n", " "))
            })
            gated.forEachIndexed { i, item ->
                val mem = item.first
                sb.append("${i + 1}. #${mem.id} [${df.format(Date(mem.ts))}] ")
                if (item.third) sb.append("(相关度 ").append(String.format(Locale.US, "%.2f", item.second)).append(") ")
                sb.append(mem.content).append("\n")
            }
            if (sessionFallback.isNotEmpty()) sb.append("\n").append(sessionFallback)
            sb.toString().trim()
        } catch (e: Exception) {
            "记忆检索失败: ${e.message}"
        }
    }

    fun save(context: android.content.Context, content: String): String {
        return try {
            ensureInit(context)
            val e = embedder!!
            val d = db!!
            if (!e.isReady()) {
                // v2.9.7: 不再有 assets 兜底, 首次安装下载期间保存会走到这里
                ModelUpdater.ensureDownloaded()
                return "语义模型正在准备(后台下载中), 请稍后再保存这条记忆。"
            }
            val v = e.embed(content)
            d.add(content, v, sessionTitleProvider?.invoke())
            "已保存到记忆 (共${d.count()}条): $content"
        } catch (e: Exception) {
            "记忆保存失败: ${e.message}"
        }
    }
}

/** 语义召回: top3 写入 merged。模型未就绪 / 异常时只触发下载, 不阻塞关键词召回 */
@Suppress("TooGenericExceptionCaught")
private fun appendSemanticHits(
    merged: LinkedHashMap<Long, Triple<MemoryDb.Mem, Float, Boolean>>,
    e: MemoryEmbedder,
    d: MemoryDb,
    query: String,
) {
    if (!e.isReady()) return
    try {
        val qv = e.embed(query)
        val scored = d.allCached().map { mem ->
            mem to e.cosine(qv, mem.embedding)
        }.sortedWith(
            compareByDescending<Pair<MemoryDb.Mem, Float>> { it.second }
                .thenByDescending { it.first.ts }
        )
        for ((mem, score) in scored.take(SEMANTIC_TOP_N)) {
            merged[mem.id] = Triple(mem, score, true)
        }
    } catch (ex: IllegalStateException) {
        // 语义召回失败时只触发模型下载, 关键词召回仍然可用
        LogStore.w(LogStore.MEM, "[recall] semantic failed: " + ex.message)
        ModelUpdater.ensureDownloaded()
    } catch (ex: IllegalArgumentException) {
        LogStore.w(LogStore.MEM, "[recall] semantic arg failed: " + ex.message)
        ModelUpdater.ensureDownloaded()
    } catch (ex: RuntimeException) {
        // native/解释器侧的其它运行时异常: 同样只降级, 不能让整个 memory_search 失败
        LogStore.w(LogStore.MEM, "[recall] semantic runtime failed: " + ex.message)
        ModelUpdater.ensureDownloaded()
    }
}

/**
 * 第三路召回取数: 只查当前会话, 关键词过短 / 提供者未注册 / 搜索异常时都静默跳过,
 * 绝不能让 memory_search 整体失败。
 */
private fun collectSessionFallback(
    d: MemoryDb,
    query: String,
    memoryContents: List<String>,
): String {
    val sessionId = MemoryTools.currentSessionIdProvider?.invoke()
    val maxSeqExclusive = MemoryTools.outsideSeqLimitProvider?.invoke() ?: 0
    val kw = query.trim().take(SESSION_KW_CHARS)
    // maxSeqExclusive <= 0 表示没有窗口外消息, 直接跳过, 避免把仍在上下文里的消息误标为"窗口外"
    val eligible = sessionId != null && kw.length >= 2 && maxSeqExclusive > 0
    val hits = if (eligible) {
        try {
            d.searchChatMessages(kw, SESSION_SEARCH_LIMIT, sessionId)
        } catch (e: android.database.SQLException) {
            LogStore.w(LogStore.MEM, "[recall] session fallback failed: " + e.message)
            emptyList()
        }
    } else emptyList()
    return if (sessionId == null) "" else formatSessionFallback(hits, sessionId, memoryContents, maxSeqExclusive)
}

/**
 * 会话内灰区召回的纯格式化: 只留当前会话、seq 在窗口外、最多 3 条、每条 300 字,
 * 并与 memory 主表结果去重。
 */
internal fun formatSessionFallback(
    hits: List<MemoryDb.SearchHit>,
    sessionId: Long?,
    memoryContents: List<String>,
    maxSeqExclusive: Int,
): String {
    if (sessionId == null) return ""
    val df = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    val sb = StringBuilder()
    val lines = hits.mapNotNull { formatSessionHit(it, sessionId, maxSeqExclusive, memoryContents, df) }
        .take(SESSION_FALLBACK_MAX)
    if (lines.isNotEmpty()) {
        sb.append("本会话较早消息(窗口外, 按关键词匹配):\n")
        lines.forEach { sb.append(it).append("\n") }
    }
    return sb.toString().trim()
}

/** 单条会话消息的格式化; 不属于当前会话 / 仍在窗口内 / 与记忆主表重复 / 正文为空时返回 null */
private fun formatSessionHit(
    h: MemoryDb.SearchHit,
    sessionId: Long,
    maxSeqExclusive: Int,
    memoryContents: List<String>,
    df: SimpleDateFormat,
): String? {
    val raw = if (h.matchedField == 1 && h.content.isBlank()) h.thinking else h.content
    val text = SESSION_WS.replace(raw.trim(), " ")
    // 同一段内容若已在 memory 主表命中过, 不重复输出
    val duplicate = memoryContents.any { it.contains(text.take(DEDUP_HEAD_CHARS)) }
    return when {
        // seq 从 0 起连续编号: 只有 seq < 上界才算真的在上下文窗口外
        h.sessionId != sessionId || h.seq >= maxSeqExclusive || text.isBlank() || duplicate -> null
        else -> {
            val shown = if (text.length > SESSION_FALLBACK_CHARS) {
                text.take(SESSION_FALLBACK_CHARS) + "…"
            } else text
            "[" + h.role + " " + df.format(Date(h.updatedAt)) + "] " + shown
        }
    }
}
