@file:Suppress("InvalidPackageDeclaration") // all/ 目录沿用 io.github.aixtin.nyral 包名，与同目录既有文件一致

package io.github.aixtin.nyral.memory

import android.content.Context
import java.io.IOException
import io.github.aixtin.nyral.tools.connect

/**
 * 跨轮中断记忆（2026-12-04）：让模型知道"上一回合我是断在哪的"。
 *
 * 动机：流式断链/重试耗尽/上游卡死在当前轮内已有续跑，但一旦重试预算用光，
 * 使用者看到的是错误气泡，下一条消息里模型却完全不知道自己上次说到哪、断在哪，
 * 只能从使用者措辞里猜。这里把"原因 + 已输出字数"记一票，下一轮开头注入 system 一次即清。
 *
 * 边界：只对紧接着的那一轮生效（TTL 30 分钟 + 读后清空），避免变成长期上下文噪音，
 * 也避免模型在无关新话题里翻旧账；使用者主动停止不记录（那是正常操作，使用者自己知道）。
 */
internal object InterruptMemo {
    private const val PREF = "nyral_interrupt"
    private const val KEY_TS = "ts"
    private const val KEY_KIND = "kind"
    private const val KEY_LEN = "len"
    private const val TTL_MS = 30L * 60 * 1000

    fun record(context: Context, kind: String, accLen: Int, cause: String = "") {
        runCatching {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putLong(KEY_TS, System.currentTimeMillis())
                .putString(KEY_KIND, if (cause.isBlank()) kind else "$kind|$cause")
                .putInt(KEY_LEN, accLen)
                .apply()
        }
    }

    /** 非网络异常不必记（工具报错、模型拒答等都属于"这轮正常结束"） */
    fun looksLikeNet(e: Throwable): Boolean {
        if (e is IOException) return true
        val m = (e.message ?: "").lowercase()
        return m.contains("timeout") || m.contains("timed out") || m.contains("network") ||
            m.contains("connect") || m.contains("socket") || m.contains("unreachable") ||
            m.contains("reset") || m.contains("broken pipe") || m.contains("eof")
    }

    /** 取一次即清；没有或已过期返回 null */
    @Suppress("ReturnCount") // 早退语义就是"没记录/过期/读不到"三种干净出口，嵌套 if 反而更绕
    fun take(context: Context): String? {
        val p = runCatching { context.getSharedPreferences(PREF, Context.MODE_PRIVATE) }.getOrNull() ?: return null
        val ts = p.getLong(KEY_TS, 0L)
        if (ts <= 0L) return null
        val kindRaw = p.getString(KEY_KIND, "").orEmpty()
        val len = p.getInt(KEY_LEN, 0)
        runCatching { p.edit().clear().apply() }
        if (System.currentTimeMillis() - ts > TTL_MS) return null
        val kind = kindRaw.substringBefore('|')
        val cause = kindRaw.substringAfter('|', "")
        val what = when (kind) {
            "network" -> "网络断链或请求失败"
            "connect" -> "请求没连上(网络不可达/连接超时)"
            "stall" -> "上游长时间不返回数据, 被超时收口"
            else -> "连接异常中断"
        }
        val causeNote = if (cause.isBlank()) "" else "(cause=$cause)"
        val body = if (len > 0) {
            "你上一次回复输出到第 $len 字时因" + what + causeNote + "中断了, 使用者只看到这段已输出的内容, 后半段没有送达。"
        } else {
            "你上一次回复一个字都没能输出就因" + what + causeNote + "中断了, 使用者没看到任何内容。"
        }
        return "【上一回合中断记录】" + body +
            "如果使用者此刻是让你继续、追问同一件事，请直接从断点续写剩余部分，不要重复已输出的内容，" +
            "也不要表现得像上次已经讲完；如果使用者说的是新话题，忽略本条，正常回答。"
    }
}
