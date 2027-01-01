package io.github.aixtin.nyral.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.model.ApiClient
import io.github.aixtin.nyral.model.ModelSnapshot
import io.github.aixtin.nyral.model.ModelUpdater
import io.github.aixtin.nyral.model.PromptText
import io.github.aixtin.nyral.model.authHeaders
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.MainActivity

/**
 * MemoryKeeper: 会话归档器(记忆管家)。
 * 独立后台线程整理记忆, 与主 AI 对话完全隔离, 使用者无感。
 *
 * 架构(2026-08-24 重写):
 *  - 短期: 当前会话在内存窗口(主AI buildHistory 最近N条)
 *  - 中期: 会话结束/攒够阈值 -> 原文分块全量入 memory 表(向量+原文, 无损)
 *  - 长期: 所有历史原文都在 memory 表, 语义检索 top-k 召回
 *  - 辅助: 每次归档生成 3~5 条主题索引合并进 summary, 主AI自动注入当导航
 *
 * 可靠性:
 *  - pending 表落盘, 进程被杀不丢消息
 *  - 原文入库优先: 即使索引生成失败, 原文已在 memory 表, 语义检索不丢
 *  - AtomicBoolean 防并发重复归档
 */
@Suppress("TooManyFunctions") // 归档、补写调度、索引精修本就是一个管家的活, 拆对象只会多一层转发
object MemoryKeeper {

    private const val ARCHIVE_SIZE = 40            // 攒够 40 条(约20轮)强制归档
    private const val IDLE_TIMEOUT_MS = 30 * 60 * 1000L // 30 分钟无消息 = 会话结束, 归档
    private const val CHUNK_CHARS = 800            // 归档块大小(字符), 每块一条向量
    private const val MAX_INDEX_TEXT = 6000        // 单条索引生成的输入上限
    // 精修条数不再自己定: 跟日记共用一轮的预算, 见 BackgroundBackfill(旧版首启一轮 200 条)
    private const val INDEX_API_GAP_MS = 300L      // 相邻两次索引生成的间隔, 让出 CPU/限流
    private const val BATCH_SIZE = 10              // 每次向量化+落库的条数上限(2026-10-20 发热修复)
    private const val BATCH_GAP_MS = 800L          // 批次间隔, 让出 CPU 防止持续 200% 占用

    private lateinit var appContext: Context
    private lateinit var db: MemoryDb
    private lateinit var embedder: MemoryEmbedder

    // 独立单线程: 与主对话线程池互不干扰; 低优先级避免与前台交互抢 CPU(2026-10-20 发热修复)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "memory-keeper").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val archiving = AtomicBoolean(false)

    /** 上一轮补写结束的时刻, 用来合并紧挨着排的两轮(启动+归档后) */
    @Volatile private var lastBackfillEndedAt = 0L

    /** MainActivity 重建会再 init 一次, 启动那轮补写每进程只排一次 */
    private val startupBackfillScheduled = AtomicBoolean(false)

    /** 供日记修订等场景向量化; 模型未就绪返回 null, 调用方自行降级 */
    fun embedOnce(text: String): FloatArray? {
        if (!::embedder.isInitialized || !embedder.isReady()) return null
        return try { embedder.embed(text) } catch (e: Exception) { null }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        LogStore.init(appContext)
        MemoryApiConfig.init(appContext)   // 保证归档线程一定能读到独立辅助配置
        BackgroundBackfill.init(appContext) // 补写预算/暂停/配置黑名单
        db = MemoryDb(appContext)
        ModelUpdater.init(appContext)
        embedder = MemoryEmbedder(appContext)
        DiaryWriter.init(appContext)
        // 恢复残留队列: 若上次会话已结束则归档, 否则等新消息
        maybeArchive()
        // 启动补写一轮: 先把索引缺口补上本地占位标题(零模型成本), 再日记和索引共用
        // 一个预算顺序跑。旧版是两条线程各跑各的, 日记补全部历史、索引首启 200 条。
        if (!startupBackfillScheduled.compareAndSet(false, true)) return
        executor.execute {
            try {
                val gap = db.backfillTitlesLocal()
                LogStore.i(LogStore.MEM, "索引占位已补齐, 待精修 $gap 条")
                runBackfillRound("启动")
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "启动补写失败: ${e.message}")
            }
        }
    }

    /** 主对话每轮消息实时入队(落盘, 不阻塞) */
    fun push(role: String, content: String, sessionId: Long? = null, msgNo: Int? = null) {
        if (!::db.isInitialized) return
        db.addPending(role, content, sessionId, msgNo)
        // 使用者明确表达"记住"意图时立即归档, 不等攒够阈值/空闲超时
        maybeArchive(force = role == "user" && content.contains("记住"))
    }

    /** 触发条件: 攒够阈值 或 会话空闲超时(force=true 则跳过门槛直接归档) -> 丢后台线程, 立即返回 */
    private fun maybeArchive(force: Boolean = false) {
        val n = db.pendingCount()
        if (n == 0) return
        if (!force && n < ARCHIVE_SIZE) {
            val last = db.pendingLastTs()
            if (last <= 0 || System.currentTimeMillis() - last < IDLE_TIMEOUT_MS) return
        }
        if (!archiving.compareAndSet(false, true)) return
        executor.execute {
            val ok = try {
                archive()
            } catch (e: Exception) {
                Diag.e("MemoryKeeper", "归档异常", e)
                false
            }
            archiving.set(false)
            // 仅成功后继续处理新到消息; 失败不自动重试, 等下次 push/init 再触发, 防空转死循环
            if (ok) maybeArchive()
        }
    }

    private fun archive(): Boolean {
        return try {
            // 语义模型未就绪: 触发下载, 本次归档暂缓(pending 保留, 下载完成后下次触发再归档)
            // 2026-10-20 发热修复: 未就绪返回 false, 不再视为"成功"导致 maybeArchive 立即递归空转
            if (!embedder.isReady()) {
                LogStore.i(LogStore.MEM, "语义模型未就绪, 触发下载, 归档暂缓")
                ModelUpdater.ensureDownloaded()
                return false
            }
            val batch = db.pendingAll()
            if (batch.isEmpty()) return true
            // 每条消息带时间戳(如 user[09-02 14:30]: ...), 让原文记忆与主题索引都具备时间观念
            val text = batch.joinToString("\n") { p ->
                val t = MemoryDb.fmtTs(p.ts)
                if (t.isEmpty()) "${p.role}: ${p.content}" else "${p.role}[$t]: ${p.content}"
            }
            LogStore.i(LogStore.MEM, "开始归档: ${batch.size} 条 / ${text.length} 字符")

            // 1) 原文分块 + 向量化: 每条消息独立成块(不跨消息混合), 超长消息内部按行切块
            //    每块携带来源指针(session_id + msg_no), 删除时按来源联动清同源块
            // 2026-10-20 发热修复: 分批处理, 批间 sleep 让出 CPU, 防止大量 pending 一口气全量向量化导致持续 200% 占用
            var processed = 0
            while (processed < batch.size) {
                val sub = batch.subList(processed, minOf(processed + BATCH_SIZE, batch.size))
                val chunks = ArrayList<MemoryDb.PendingChunk>()
                for (p in sub) {
                    val line = if (MemoryDb.fmtTs(p.ts).isEmpty()) "${p.role}: ${p.content}" else "${p.role}[${MemoryDb.fmtTs(p.ts)}]: ${p.content}"
                    for (seg in chunkText(line, CHUNK_CHARS)) {
                        if (seg.isBlank()) continue
                        chunks.add(MemoryDb.PendingChunk(seg, embedder.embed(seg), p.sessionId, p.msgNo, p.ts))
                    }
                }
                // 2) 原子"入库 + 清队列": 同一事务, 索引生成即使失败也不会导致同一批 pending 重复入库
                db.consumePending(sub.map { it.id }, chunks, MemoryTools.sessionTitleProvider?.invoke())
                processed += sub.size
                if (processed < batch.size) {
                    LogStore.i(LogStore.MEM, "批次 ${processed}/${batch.size} 已入库, 让出 CPU ${BATCH_GAP_MS}ms")
                    Thread.sleep(BATCH_GAP_MS)
                }
            }
            LogStore.i(LogStore.MEM, "原文已入库")

            // 3) 索引占位先补齐(零成本, 只补缺口), 然后跑一轮后台补写:
            //    日记最近几天 + 索引精修, 共用预算。补写失败不影响原文入库, 也不影响队列状态。
            try {
                val pending = db.backfillTitlesLocal()
                LogStore.i(LogStore.MEM, "索引占位已补齐, 待精修 $pending 条, 配置: ${MemoryApiConfig.statusText()}")
                runBackfillRound("归档后")
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "后台补写失败(不影响原文): ${e.message}")
                Diag.w("MemoryKeeper", "后台补写失败(不影响原文): ${e.message}")
            }
            true
        } catch (e: Exception) {
            // 归档失败(embed/DB异常): 队列保留, 下次触发自动重试
            LogStore.e(LogStore.MEM, "归档失败: ${e.message}")
            Diag.e("MemoryKeeper", "归档失败", e)
            false
        }
    }

    /** 按行拼块, 尽量在消息边界切分 */
    private fun chunkText(text: String, size: Int): List<String> {
        val chunks = mutableListOf<String>()
        val sb = StringBuilder()
        for (line in text.lines()) {
            // B2 修复(2026-10-20): 单行超过 size 时按 size 硬切(码点安全), 保证向量与块内容对应
            var rest = line
            while (rest.length > size) {
                if (sb.isNotEmpty()) {
                    chunks.add(sb.toString().trim())
                    sb.clear()
                }
                var cut = size
                if (Character.isLowSurrogate(rest[cut - 1])) {
                    cut = if (cut >= 2 && Character.isHighSurrogate(rest[cut - 2])) cut - 2 else cut - 1
                }
                chunks.add(rest.substring(0, cut).trim())
                rest = rest.substring(cut)
            }
            if (sb.isNotEmpty() && sb.length + rest.length > size) {
                chunks.add(sb.toString().trim())
                sb.clear()
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(rest)
        }
        if (sb.isNotBlank()) chunks.add(sb.toString().trim())
        return chunks
    }

    /**
     * 一轮后台补写: 日记先跑(最多 10 天、最近优先、今天不写), 索引精修拿剩下的预算,
     * 一轮模型调用总共不超过 30 次。日记撞了配置错误/被暂停/配置不能用, 整轮就停,
     * 索引不拿同一套配置再撞一次。没补完的留在队列里, 下次启动或归档接着来。
     */
    private fun runBackfillRound(trigger: String) {
        if (BackgroundBackfill.isPaused()) {
            LogStore.i(LogStore.MEM, "后台补写跳过($trigger): 使用者已暂停历史补写")
            return
        }
        if (BackgroundBackfill.isTooSoon(lastBackfillEndedAt, System.currentTimeMillis())) {
            LogStore.i(LogStore.MEM, "后台补写合并($trigger): 刚跑完一轮, 这轮不重复跑")
            return
        }
        try {
            val round = BackfillRound()
            val diary = DiaryWriter.runRound(round)
            val index = if (diary.stopsRound) SectionResult(0, diary.stop) else refineIndexes(round)
            if (round.budget.used > 0 || diary.done > 0 || index.done > 0) {
                LogStore.i(
                    LogStore.MEM,
                    "后台补写一轮($trigger): 日记 ${diary.done} 天, 索引 ${index.done} 条, " +
                        "模型调用 ${round.budget.used}/${round.budget.total} 次"
                )
            }
        } finally {
            lastBackfillEndedAt = System.currentTimeMillis()
        }
    }

    /**
     * 逐条精修占位索引: 一条记忆一次调用, 生成「标题|状态|触发词|锚点」, 条数由本轮剩下的预算定。
     * 失败分两种:
     *  - API 调用异常: 不写任何标记, 该行留在队列里; 配置类错误(401/403)整轮立刻停,
     *    临时错误连着 3 次也先停本轮(规矩在 BackgroundBackfill.runSection);
     *  - 内容为空/解析不出标题(脏数据): 把 anchor 写成空串标记"已尝试", 不再反复重试。
     */
    @Suppress("ReturnCount") // 没初始化/预算空/查库失败/没待精修 各一条出口
    private fun refineIndexes(round: BackfillRound): SectionResult {
        if (!::db.isInitialized || round.budget.remaining <= 0) {
            return SectionResult(0, BackfillStop.BUDGET)
        }
        val rows = try {
            db.pendingIndexRows(round.budget.remaining)
        } catch (e: Exception) {
            LogStore.w(LogStore.MEM, "取待精修行失败: ${e.message}")
            return SectionResult(0, BackfillStop.NONE)
        }
        if (rows.isEmpty()) return SectionResult(0, BackfillStop.NONE)
        return BackgroundBackfill.runSection(
            round, "索引精修", rows, INDEX_API_GAP_MS, { "memId=" + it.id }
        ) { row, cfg -> refineOne(row, cfg) }
    }

    /** 精修一条并落库; 原文是空的就不发请求, 直接标记已尝试 */
    private fun refineOne(row: MemoryDb.PendingIndexRow, cfg: ModelSnapshot): ItemOutcome {
        if (row.content.isBlank()) {
            markIndexTried(row)
            return ItemOutcome.NO_CALL
        }
        val out = callIndexOne(row.content, cfg)
        return try {
            if (out != null) {
                db.upsertMemIndex(row.id, out.title, out.status, row.ts, out.anchor, out.triggers)
            } else {
                // 解析不出有效标题: 标记已尝试(anchor 写空串, 非 NULL), 不再进队列; 标题保留本地占位
                db.upsertMemIndex(row.id, null, 0, row.ts, "", "")
            }
            ItemOutcome.DONE
        } catch (e: Exception) {
            LogStore.w(LogStore.MEM, "索引写库失败 memId=${row.id}: ${e.message}")
            ItemOutcome.FAILED
        }
    }

    private fun markIndexTried(row: MemoryDb.PendingIndexRow) {
        try {
            db.upsertMemIndex(row.id, null, 0, row.ts, "", "")
        } catch (e: Exception) {
            LogStore.w(LogStore.MEM, "索引占位标记失败 memId=${row.id}: ${e.message}")
        }
    }

    /** 索引解析结果: 一条记忆对应一行 */
    private data class IdxOut(val title: String, val status: Int, val triggers: String, val anchor: String)

    /**
     * 单条记忆 -> 一行索引: 「标题|状态|触发词|锚点」。
     * 不与旧索引拼接、不整段覆盖, 从根上消除"索引条数忽 3 忽 5"和"删了记忆还在摘要里"的问题。
     */
    private fun callIndexOne(content: String, cfg: ModelSnapshot): IdxOut? {
        val text = content.take(MAX_INDEX_TEXT)
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", PromptText.MEMORY_INDEX_SYSTEM))
        messages.put(JSONObject().put("role", "user").put("content", text))

        val body = JSONObject()
        body.put("model", cfg.model)
        body.put("messages", messages)
        body.put("temperature", 0.1)

        // 地址/钥匙/模型/鉴权整套来自快照; 接口错误原样抛, 401/403 要靠状态码认
        val obj = ApiClient.postJson(
            cfg.chatUrl,
            body.toString(),
            headers = cfg.authHeaders(),
            connectMs = 20_000,
            readMs = 60_000,
        ).getOrElse { throw it }
        val content = obj.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content").trim()
        // 辅助 AI token 统计: 有真实 usage 用真实值, 否则本地估算(仅成功请求计入)
        val usage = obj.optJSONObject("usage")
        val usedPrompt = if (usage != null) usage.optLong("prompt_tokens", 0) else 0L
        val usedCompletion = if (usage != null) usage.optLong("completion_tokens", 0) else 0L
        val promptTokens = if (usedPrompt > 0) usedPrompt else text.length / 3L
        val completionTokens = if (usedCompletion > 0) usedCompletion else content.length / 3L
        if (::appContext.isInitialized) {
            TokenStore.recordAux(
                appContext,
                promptTokens.toInt().coerceAtLeast(0),
                completionTokens.toInt().coerceAtLeast(0)
            )
        }
        return parseIdx(content)
    }

    /** 解析「标题|状态|触发词|锚点」; 只取第一行有效内容, 容错小模型的多余前缀 */
    private fun parseIdx(raw: String): IdxOut? {
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() } ?: return null
        val clean = line.replace(Regex("^[\\s\\-*\u2022\u00b7\\d.\u3001)\uff09]+"), "").trim()
        if (clean.isEmpty()) return null
        val parts = clean.split('|').map { it.trim() }
        val title = (parts.getOrNull(0) ?: return null)
            .trim('\u300c', '\u300d', '"', '\u201c', '\u201d', '[', ']', '#', '\u300a', '\u300b')
            .trim()
            .take(20)
        if (title.isEmpty()) return null
        val statusText = parts.getOrNull(1) ?: ""
        val status = when {
            statusText.contains("进行") -> 1
            statusText.contains("待办") || statusText.contains("待做") || statusText.contains("计划") -> 2
            statusText.contains("完成") || statusText.contains("已做") -> 3
            statusText.contains("废弃") || statusText.contains("作废") || statusText.contains("放弃") -> 4
            else -> 0
        }
        val triggers = (parts.getOrNull(2) ?: "").take(120)
        val anchor = (parts.getOrNull(3) ?: "").take(80)
        return IdxOut(title, status, triggers, anchor)
    }
}
