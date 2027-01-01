package io.github.aixtin.nyral.memory

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.model.ApiClient
import io.github.aixtin.nyral.model.BackgroundSkip
import io.github.aixtin.nyral.model.ModelSnapshot

/**
 * 后台补写的共用规矩: 日记和索引精修一轮一共能发多少次请求、配置不对时怎么停、使用者暂停了怎么办。
 *
 * 旧做法是两条线程各跑各的、谁都不看谁: 日记把全部历史逐日补完才罢休(从最旧开始, 今天也写),
 * 索引首启一轮精修 200 条。90 天旧库首启实测要排约 300 次模型调用, 烧的是使用者自己的钥匙,
 * 而且使用者在界面上什么都看不见、也停不掉。现在改成一轮一个预算、两边顺序跑:
 *
 *  - 一轮总共最多 [TOTAL_PER_ROUND] 次模型调用, 失败的尝试也算数;
 *  - 日记先跑, 最多 [DIARY_PER_ROUND] 天、从最近的一天往前补, 今天不写(等明天, 免得半天日记反复重写);
 *  - 索引精修拿剩下的, 所以日记欠账再多它每轮也至少有 20 次, 两边都不饿死;
 *  - 没补完的留在队列里, 下次启动或下次归档接着补, 不需要任何额外状态。
 *
 * 配置类错误(401/403)按配置指纹记黑名单并立刻停掉整轮: 同一套配置没变就不再撞,
 * 使用者改了地址/钥匙/模型/鉴权方式中的任何一样, 指纹变了自然放行。网络抖动、5xx、429 这类
 * 临时错误不记黑名单, 那条留在队列里等下轮重试, 只是连着失败 3 次会先停本轮, 免得对着坏网络空转。
 */
@Suppress("TooManyFunctions") // 预算、排队、黑名单、暂停、执行是同一套规矩, 分散了反而没人看得全
internal object BackgroundBackfill {
    const val TOTAL_PER_ROUND = 30
    const val DIARY_PER_ROUND = 10
    const val MAX_CONSECUTIVE_FAILS = 3

    /** 日记欠账超过一轮能补的量, 日记页才出那行安静提示; 一轮能清完的就不打扰 */
    const val HINT_THRESHOLD = DIARY_PER_ROUND

    /**
     * 两轮之间至少隔这么久。启动时正好攒够了归档, 归档后和启动会各排一轮,
     * 不合并的话首启就是 60 次调用, 预算白定了。使用者过一会儿真聊出新归档, 那时早就过了窗口。
     */
    const val COALESCE_MS = 60_000L

    fun isTooSoon(lastEndedAt: Long, now: Long): Boolean =
        lastEndedAt > 0 && now - lastEndedAt in 0 until COALESCE_MS

    private const val PREF = "background_backfill"
    private const val K_PAUSED = "paused"
    private const val K_BLOCKED = "blocked_fingerprints"

    @Volatile private var app: Context? = null
    @Volatile private var gateInstance: FingerprintGate? = null

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        val saved = prefs()?.getStringSet(K_BLOCKED, emptySet()) ?: emptySet()
        gateInstance = FingerprintGate(saved) { blocked ->
            prefs()?.edit()?.putStringSet(K_BLOCKED, blocked)?.apply()
        }
    }

    private fun prefs(): SharedPreferences? =
        app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 配置错误黑名单; 没 init 过时给内存版, 不让调用方因为初始化顺序崩掉 */
    fun gate(): FingerprintGate = gateInstance ?: FingerprintGate().also { gateInstance = it }

    fun isPaused(): Boolean = prefs()?.getBoolean(K_PAUSED, false) ?: false

    /**
     * 暂停/继续历史补写(日记+索引精修; 归档入库是本地的, 不受影响)。
     * 点"继续"顺带清掉配置黑名单: 服务端那边修好了但配置一个字没改时, 这是使用者手动说"再试一次"的入口。
     */
    fun setPaused(paused: Boolean) {
        prefs()?.edit()?.putBoolean(K_PAUSED, paused)?.apply()
        if (!paused) gate().clearAll()
        LogStore.i(LogStore.MEM, if (paused) "历史补写已暂停(使用者操作)" else "历史补写已继续(使用者操作)")
    }

    /** 使用者保存了模型配置: 同样当"再试一次", 免得原样重存一次还被旧黑名单挡着 */
    fun onConfigSaved() {
        gateInstance?.clearAll()
    }

    fun today(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(nowMs))

    /**
     * 真正欠着的日记日期: 今天和以后的都不算(今天等明天写, 未来日期多半是时钟飘过),
     * 从最近的一天往前排 —— 使用者最先想看的是昨天, 不是三个月前。
     */
    fun diaryBacklog(stale: List<String>, today: String): List<String> =
        stale.filter { it < today }.distinct().sortedDescending()

    /** 这一轮要写的日记: 欠账里最近的 [DIARY_PER_ROUND] 天 */
    fun planDiary(stale: List<String>, today: String): List<String> =
        diaryBacklog(stale, today).take(DIARY_PER_ROUND)

    /** 日记页那行提示出不出: 欠账超过一轮的量, 或者使用者暂停了(暂停了总得留个继续的入口) */
    fun shouldShowHint(backlogDays: Int, paused: Boolean): Boolean =
        paused || backlogDays > HINT_THRESHOLD

    /** 异常链里找 401/403: 这类是配置不对, 重试多少次都一样; 其余(网络/5xx/429/400)都当临时问题 */
    fun configErrorCode(e: Throwable): Int? {
        var cur: Throwable? = e
        while (cur != null) {
            val http = cur as? ApiClient.HttpError
            if (http != null) return if (http.code == 401 || http.code == 403) http.code else null
            cur = cur.cause
        }
        return null
    }

    fun skipText(skip: BackgroundSkip): String = when (skip) {
        BackgroundSkip.LOCAL -> "当前是本地模型, 后台不发联网请求"
        BackgroundSkip.NO_BASE -> "没配置接口地址"
        BackgroundSkip.NO_KEY -> "没配置 API Key"
        BackgroundSkip.NO_MODEL -> "没配置模型名"
    }

    /**
     * 跑一段补写队列(日记的几天, 或索引的几条), 规矩都在这里, 两边不用各写一份:
     * 每条开跑时现拿一份配置快照(使用者切模型勤, 下一条就跟新配置, 不整批锁定),
     * 暂停/配置不能用/黑名单/预算用完/配置类错误都立刻停, 临时失败留队列等下轮。
     */
    // 每种停法一个早退; 后台线程兜住一切异常, 一条补写炸了不能带崩归档
    @Suppress("ReturnCount", "TooGenericExceptionCaught", "LongParameterList")
    fun <T> runSection(
        round: BackfillRound,
        name: String,
        items: List<T>,
        gapMs: Long,
        label: (T) -> String,
        call: (T, ModelSnapshot) -> ItemOutcome,
    ): SectionResult {
        var done = 0
        var fails = 0
        for ((index, item) in items.withIndex()) {
            if (round.paused()) {
                round.log(name + ": 历史补写已暂停, 本轮停")
                return SectionResult(done, BackfillStop.PAUSED)
            }
            val cfg = round.snapshot()
            val skip = cfg.backgroundSkip()
            if (skip != null) {
                round.log(name + " 跳过: " + skipText(skip) + " (" + cfg.logDesc() + ")")
                return SectionResult(done, BackfillStop.UNUSABLE)
            }
            val fingerprint = cfg.fingerprint()
            if (round.gate.isBlocked(fingerprint)) {
                round.log(name + " 跳过: 这套配置上次被接口拒了(401/403), 配置没变不再撞 (" + cfg.logDesc() + ")")
                return SectionResult(done, BackfillStop.BLOCKED)
            }
            if (!round.budget.tryConsume()) return SectionResult(done, BackfillStop.BUDGET)
            val outcome = try {
                call(item, cfg)
            } catch (e: Exception) {
                val code = configErrorCode(e)
                if (code != null) {
                    round.gate.block(fingerprint)
                    round.warn(name + " 配置类错误 HTTP " + code + ", 本轮立刻停, 配置没变不再撞 (" + cfg.logDesc() + ")")
                    return SectionResult(done, BackfillStop.CONFIG_ERROR)
                }
                round.warn(name + " 失败 " + label(item) + ": " + e.message + " (" + cfg.logDesc() + ")")
                ItemOutcome.FAILED
            }
            when (outcome) {
                // 没真发请求(原文是空的之类)就把预算退回去, 别让空条目吃掉真条目的名额
                ItemOutcome.NO_CALL -> round.budget.refund()
                ItemOutcome.DONE -> {
                    done++
                    fails = 0
                    round.gate.clear(fingerprint)
                }
                ItemOutcome.FAILED -> {
                    fails++
                    if (fails >= MAX_CONSECUTIVE_FAILS) {
                        round.warn(name + " 连续失败 " + fails + " 次, 本轮中断(留在队列里, 下次启动或归档继续)")
                        return SectionResult(done, BackfillStop.TOO_MANY_FAILS)
                    }
                }
            }
            if (index < items.lastIndex && gapMs > 0) round.sleep(gapMs)
        }
        return SectionResult(done, BackfillStop.NONE)
    }
}

/** 一条补写的结果: 写成了 / 发了请求但没成(留队列) / 压根没发请求 */
internal enum class ItemOutcome { DONE, FAILED, NO_CALL }

/** 一段队列为什么停; NONE 是跑完了 */
internal enum class BackfillStop { NONE, PAUSED, UNUSABLE, BLOCKED, CONFIG_ERROR, TOO_MANY_FAILS, BUDGET }

internal data class SectionResult(val done: Int, val stop: BackfillStop) {
    /** 这种停法要不要把整轮都停掉(日记撞了 401, 索引就别拿同一套配置再撞一次) */
    val stopsRound: Boolean
        get() = stop == BackfillStop.PAUSED || stop == BackfillStop.UNUSABLE ||
            stop == BackfillStop.BLOCKED || stop == BackfillStop.CONFIG_ERROR
}

/** 一轮的模型调用预算: 日记和索引共用一个, 失败的尝试也算数 */
internal class BackfillBudget(val total: Int = BackgroundBackfill.TOTAL_PER_ROUND) {
    var used: Int = 0
        private set
    val remaining: Int get() = (total - used).coerceAtLeast(0)

    fun tryConsume(): Boolean {
        if (used >= total) return false
        used++
        return true
    }

    fun refund() {
        if (used > 0) used--
    }
}

/**
 * 配置错误黑名单, 只存指纹不存配置本身。留最近几套: 使用者在几套坏配置之间来回切,
 * 切回来也不该再撞一次。成功一次就把那套摘掉。
 */
internal class FingerprintGate(
    initial: Set<String> = emptySet(),
    private val onChange: (Set<String>) -> Unit = {},
) {
    private val blocked = LinkedHashSet(initial)

    @Synchronized fun isBlocked(fingerprint: String): Boolean = fingerprint in blocked

    @Synchronized fun block(fingerprint: String) {
        blocked.add(fingerprint)
        while (blocked.size > MAX_REMEMBERED) blocked.remove(blocked.first())
        onChange(blocked.toSet())
    }

    @Synchronized fun clear(fingerprint: String) {
        if (blocked.remove(fingerprint)) onChange(blocked.toSet())
    }

    @Synchronized fun clearAll() {
        if (blocked.isEmpty()) return
        blocked.clear()
        onChange(emptySet())
    }

    companion object { const val MAX_REMEMBERED = 8 }
}

/**
 * 一轮补写的上下文。生产路径全用默认值; 单测把快照、暂停、黑名单、睡眠换成假的,
 * 这样"401 一次停""预算封顶"这些规矩能在 JVM 里真跑一遍, 不用连网也不用等。
 */
@Suppress("LongParameterList") // 全有默认值, 生产路径一个都不用传; 单测才逐个换假的
internal class BackfillRound(
    val budget: BackfillBudget = BackfillBudget(),
    val snapshot: () -> ModelSnapshot = { MemoryApiConfig.snapshot() },
    val paused: () -> Boolean = { BackgroundBackfill.isPaused() },
    val gate: FingerprintGate = BackgroundBackfill.gate(),
    val log: (String) -> Unit = { LogStore.i(LogStore.MEM, it) },
    val warn: (String) -> Unit = { LogStore.w(LogStore.MEM, it) },
    val sleep: (Long) -> Unit = { ms ->
        try { Thread.sleep(ms) } catch (_: InterruptedException) { /* 睡眠被打断就直接往下跑 */ }
    },
)
