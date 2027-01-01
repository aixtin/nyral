package io.github.aixtin.nyral.memory

import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.model.ApiClient
import io.github.aixtin.nyral.model.ModelSnapshot
import io.github.aixtin.nyral.model.PromptText
import io.github.aixtin.nyral.model.authHeaders
import io.github.aixtin.nyral.update.markdown

/**
 * DiaryWriter: 记忆日记生成器。
 * 每天一次辅助模型调用, 把当天记忆写成 Nyral 的日记页(第一人称、猫格、记「我们」的日子)。
 * diary_pages 是纯派生物: 生成失败不标记, 下次触发自动重试, 无状态自愈。
 *
 * 什么时候跑、跑多少不归它管了: [MemoryKeeper] 一轮补写里先叫它写最近的几天,
 * 再把剩下的预算给索引精修。以前它有自己的线程, 一启动就把全部历史从最旧开始逐日写完,
 * 跟索引精修互不通气, 90 天旧库首启能排出约 300 次调用。
 */
object DiaryWriter {

    private const val DAY_API_GAP_MS = 500L   // 相邻两天生成的间隔
    private const val MAX_DAY_TEXT = 12_000   // 单日输入上限(字符)

    private lateinit var appContext: Context
    private lateinit var db: MemoryDb

    /** 由 MemoryKeeper.init() 注入上下文 */
    fun init(context: Context) {
        appContext = context.applicationContext
        db = MemoryDb(appContext)
    }

    /**
     * 写这一轮该写的日记: 欠账里最近的 [BackgroundBackfill.DIARY_PER_ROUND] 天, 今天不写。
     * 没写完的下次启动或归档接着补, 队列就是 diary_pages 缺哪天, 不用额外记进度。
     */
    @Suppress("ReturnCount") // 扫描失败/没欠账/跑完 各一条出口
    internal fun runRound(round: BackfillRound): SectionResult {
        val stale = try { db.staleDiaryDates() } catch (e: Exception) {
            LogStore.w(LogStore.MEM, "日记过期日期扫描失败: ${e.message}")
            return SectionResult(0, BackfillStop.NONE)
        }
        val today = BackgroundBackfill.today()
        val backlog = BackgroundBackfill.diaryBacklog(stale, today)
        if (backlog.isEmpty()) return SectionResult(0, BackfillStop.NONE)
        val planned = backlog.take(BackgroundBackfill.DIARY_PER_ROUND)
        LogStore.i(
            LogStore.MEM,
            "日记欠账 ${backlog.size} 天, 本轮补最近 ${planned.size} 天" +
                "(${planned.first()} 往前, 今天不写)"
        )
        val result = BackgroundBackfill.runSection(
            round, "日记补写", planned, DAY_API_GAP_MS, { it }
        ) { date, cfg -> writeDay(date, cfg) }
        if (result.done > 0) {
            LogStore.i(LogStore.MEM, "日记本轮写成 ${result.done} 天, 还剩 ${backlog.size - result.done} 天")
        }
        return result
    }

    /** 日记页提示用: 还欠多少天(今天不算)。查不到就当 0, 提示宁可不出也别报错 */
    internal fun backlogDays(context: Context): Int = try {
        BackgroundBackfill.diaryBacklog(
            MemoryDb(context).staleDiaryDates(), BackgroundBackfill.today()
        ).size
    } catch (e: Exception) {
        LogStore.w(LogStore.MEM, "日记欠账查询失败: ${e.message}")
        0
    }

    /**
     * 单日生成: 取当天记忆 -> 辅助模型 -> 解析 JSON -> 落库。
     * 配置整套来自 [cfg] 这份快照; 接口错误原样抛上去, 401/403 要靠状态码认,
     * 包一层 RuntimeException 就认不出来了。解析不出日记算这条失败, 不标记, 下轮再试。
     */
    @Suppress("ReturnCount") // 取原文失败/原文空/解析不出/写成, 每种结果预算口径都不一样
    private fun writeDay(date: String, cfg: ModelSnapshot): ItemOutcome {
        val text = try { db.diaryDayText(date) } catch (e: Exception) {
            LogStore.w(LogStore.MEM, "日记取原文失败 $date: ${e.message}")
            return ItemOutcome.NO_CALL
        }
        if (text.isBlank()) return ItemOutcome.NO_CALL

        val messages = JSONArray()
        val diarySystem = PromptText.memoryDiarySystem(PromptText.uiLocaleTag(appContext))
        messages.put(JSONObject().put("role", "system").put("content", diarySystem))
        messages.put(JSONObject().put("role", "user").put("content", text.take(MAX_DAY_TEXT)))

        val body = JSONObject()
        body.put("model", cfg.model)
        body.put("messages", messages)
        body.put("temperature", 0.7)

        val obj = ApiClient.postJson(
            cfg.chatUrl,
            body.toString(),
            headers = cfg.authHeaders(),
            connectMs = 20_000,
            readMs = 60_000,
        ).getOrElse { throw it }
        val raw = obj.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content").trim()
        // 辅助 AI token 统计: 有真实 usage 用真实值, 否则本地估算(仅成功请求计入)
        val usage = obj.optJSONObject("usage")
        val usedPrompt = if (usage != null) usage.optLong("prompt_tokens", 0) else 0L
        val usedCompletion = if (usage != null) usage.optLong("completion_tokens", 0) else 0L
        val promptTokens = if (usedPrompt > 0) usedPrompt else text.length / 3L
        val completionTokens = if (usedCompletion > 0) usedCompletion else raw.length / 3L
        if (::appContext.isInitialized) {
            TokenStore.recordAux(
                appContext,
                promptTokens.toInt().coerceAtLeast(0),
                completionTokens.toInt().coerceAtLeast(0)
            )
        }

        val out = parseDiary(raw)
        if (out == null) {
            LogStore.w(LogStore.MEM, "日记解析不出 $date, 留队列下轮再试 (" + cfg.logDesc() + ")")
            return ItemOutcome.FAILED
        }
        db.upsertDiaryPage(date, out.first, out.second, out.third)
        LogStore.i(LogStore.MEM, "日记已生成: $date「${out.first}」")
        return ItemOutcome.DONE
    }

    /** 解析模型输出: 剥 markdown 围栏, 取第一个 { 到最后一个 }; prose/daylog 缺省给空数组 */
    private fun parseDiary(raw: String): Triple<String, String, String>? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val obj = JSONObject(raw.substring(start, end + 1))
            val title = obj.optString("title").trim().take(10)
            val prose = obj.optJSONArray("prose") ?: JSONArray()
            val daylog = obj.optJSONArray("daylog") ?: JSONArray()
            Triple(title, prose.toString(), daylog.toString())
        } catch (e: Exception) {
            null
        }
    }
}
