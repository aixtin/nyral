package io.github.aixtin.nyral.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.locks.ReentrantLock
import io.github.aixtin.nyral.debug.now

class MemoryDb(context: Context) : SQLiteOpenHelper(context, "memory.db", null, 18) {
    internal val appCtx = context.applicationContext

    companion object {
        const val DIM = 512

        /** 会话类型(v13): 普通 / 定时任务 —— 列表按类型分组, 互不挤占条数(历史 kind=2 打开时降级普通) */
        const val KIND_NORMAL = 0
        const val KIND_TIMER = 1
        const val MAX_FIELD_LEN = 200_000

        /** 时间戳 → 人类可读: 今天只显时刻, 跨天显月日+时刻, 跨年显年月日+时刻 */
        @JvmStatic
        fun fmtTs(ts: Long): String {
            if (ts <= 0) return ""
            val c = java.util.Calendar.getInstance()
            val now = java.util.Calendar.getInstance()
            c.timeInMillis = ts
            val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            if (c.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
                c.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)) {
                return fmt.format(java.util.Date(ts))
            }
            fmt.applyPattern(
                if (c.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) "MM-dd HH:mm" else "yy-MM-dd HH:mm"
            )
            return fmt.format(java.util.Date(ts))
        }
    }

    internal val lock = ReentrantLock()

    override fun onCreate(db: SQLiteDatabase) {
        createAll(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        openInit(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        upgradeAll(db, oldVersion)
    }

    data class Mem(val id: Long, val content: String, val ts: Long, val embedding: FloatArray, val sessionTitle: String?, val srcSessionId: Long? = null, val srcMsgNo: Int? = null)

    data class Pending(val id: Long, val role: String, val content: String, val ts: Long, val sessionId: Long? = null, val msgNo: Int? = null)

    data class SessionInfo(val id: Long, val title: String, val updatedAt: Long, val pinned: Boolean, val kind: Int = 0)

    /** 会话消息: role / content(正文) / thinking(AI 思考) / tools(工具调用序列 JSON) / timeline(思考+工具交错时间线 JSON, v8) / ts(消息时间戳 v10) / seq(会话内序号, 窗口化加载时用于定位) / date(消息日期 yyyy-MM-dd) */
    data class SessionMsg(val role: String, val content: String, val thinking: String = "", val tools: String = "", val timeline: String = "", val ts: Long = 0L, val seq: Int = -1, val rendered: String = "", val renderedVersion: Int = 0, val date: String = "", val model: String = "")

    /** 归档落库单元: 原文块 + 向量 + 来源指针(会话id + 消息序号) */
    data class PendingChunk(
        val content: String, val vec: FloatArray, val sessionId: Long?,
        val msgNo: Int?, val ts: Long = 0L
    )

    /** 重建 summary 用的轻量行(不带 embedding, 避免无谓反序列化) */
    data class ContentRow(val content: String, val ts: Long)

    /** v16 日记页: date=yyyy-MM-dd, prose=散文段落, daylog=时间线条目 */
    data class DiaryLog(val t: String, val text: String)
    data class DiaryPage(val date: String, val title: String, val prose: List<String>, val daylog: List<DiaryLog>, val updatedAt: Long)

    /** v14 索引行: 上下文注入的最小单元 */
    data class IndexRow(val memId: Long, val title: String, val status: Int, val ts: Long)

    /** v14 待精修行: 带原文, 供辅助AI生成标题/状态/锚点 */
    data class PendingIndexRow(val id: Long, val content: String, val ts: Long)

    /** 由时间戳格式化日期 yyyy-MM-dd；date 为空时的兜底派生 */

    data class SearchHit(
        val sessionId: Long,
        val title: String,
        val updatedAt: Long,
        val role: String,
        val seq: Int,
        val content: String,
        val thinking: String,
        val matchedField: Int,
        val score: Int
    )
}
