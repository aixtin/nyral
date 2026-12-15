package io.github.aixtin.nyral

import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DiaryWriter: 记忆日记生成器。
 * 每天一次辅助模型调用, 把当天记忆写成 Nyral 的日记页(第一人称、猫格、记「我们」的日子)。
 * diary_pages 是纯派生物: 生成失败不标记, 下次触发自动重试, 无状态自愈。
 */
object DiaryWriter {

    private const val DAY_API_GAP_MS = 500L   // 相邻两天生成的间隔
    private const val MAX_DAY_TEXT = 12_000   // 单日输入上限(字符)
    private const val MAX_FAILS = 3           // 连续 API 异常中断本轮, 防空转烧额度

    // 独立单线程: 与归档/索引线程互不干扰; 低优先级避免抢 CPU
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diary-writer").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val running = AtomicBoolean(false)
    private lateinit var appContext: Context
    private lateinit var db: MemoryDb

    /** 由 MemoryKeeper.init() 注入上下文 */
    fun init(context: Context) {
        appContext = context.applicationContext
        db = MemoryDb(appContext)
    }

    /** 归档后由 MemoryKeeper 调用: 把本批涉及的日期排进队列 */
    fun enqueue(dates: Collection<String>) {
        if (dates.isEmpty()) return
        executor.execute { refresh() }
    }

    /** 扫描过期日期并逐日生成; 可重入, 正在跑时直接返回 */
    fun refresh() {
        if (!running.compareAndSet(false, true)) return
        executor.execute {
            try {
                val dates = try { db.staleDiaryDates() } catch (e: Exception) {
                    LogStore.w(LogStore.MEM, "日记过期日期扫描失败: ${e.message}")
                    return@execute
                }
                if (dates.isEmpty()) return@execute
                LogStore.i(LogStore.MEM, "日记待生成 ${dates.size} 天: $dates")
                var fails = 0
                for (d in dates) {
                    val ok = try {
                        writeDay(d)
                    } catch (e: Exception) {
                        LogStore.w(LogStore.MEM, "日记生成异常 $d: ${e.message}")
                        false
                    }
                    if (ok) {
                        fails = 0
                    } else {
                        fails++
                        if (fails >= MAX_FAILS) {
                            LogStore.w(LogStore.MEM, "日记生成连续失败 $fails 次, 本轮中断(下次触发继续)")
                            break
                        }
                    }
                    try { Thread.sleep(DAY_API_GAP_MS) } catch (_: InterruptedException) {}
                }
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "日记生成失败: ${e.message}")
            } finally {
                running.set(false)
            }
        }
    }

    /** 单日生成: 取当天记忆 -> 辅助模型 -> 解析 JSON -> 落库; 失败返回 false(不标记, 下次重试) */
    private fun writeDay(date: String): Boolean {
        val text = try { db.diaryDayText(date) } catch (e: Exception) { return false }
        if (text.isBlank()) return false

        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", PromptText.MEMORY_DIARY_SYSTEM))
        messages.put(JSONObject().put("role", "user").put("content", text.take(MAX_DAY_TEXT)))

        val body = JSONObject()
        body.put("model", MemoryApiConfig.model())
        body.put("messages", messages)
        body.put("temperature", 0.7)

        val obj = ApiClient.postJson(
            MemoryApiConfig.chatUrl(),
            body.toString(),
            headers = ApiClient.bearer(MemoryApiConfig.apiKey()),
            connectMs = 20_000,
            readMs = 60_000,
        ).getOrElse { throw RuntimeException("API 失败: ${it.message}") }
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

        val out = parseDiary(raw) ?: return false
        db.upsertDiaryPage(date, out.first, out.second, out.third)
        LogStore.i(LogStore.MEM, "日记已生成: $date「${out.first}」")
        return true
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
