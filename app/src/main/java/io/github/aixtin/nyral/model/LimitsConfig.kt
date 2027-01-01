package io.github.aixtin.nyral.model

import android.content.Context
import android.content.SharedPreferences

/**
 * 上下文上限与工具轮次上限(2026-12-29 atin 拍板自定义填数字)。
 * 不设下限: 填多少是多少, 只拦空的和不是数字的(设置页弹窗校验)。
 * 默认值: 历史 token 预算 60000(2026-12-29 由 6000 调高, 工具结果一轮几万 token, 6000 装不下)、工具轮次 40。已存设置不受默认变更影响。
 */
object LimitsConfig {
    private const val PREF = "limits_config"
    private const val K_CONTEXT_TOKENS = "context_tokens"
    private const val K_TOOL_ROUNDS = "tool_rounds"
    const val DEFAULT_CONTEXT_TOKENS = 60000
    const val DEFAULT_TOOL_ROUNDS = 40

    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 历史原文 token 预算上限 */
    fun contextTokens(): Int = prefs()?.getInt(K_CONTEXT_TOKENS, DEFAULT_CONTEXT_TOKENS) ?: DEFAULT_CONTEXT_TOKENS

    fun setContextTokens(v: Int) {
        prefs()?.edit()?.putInt(K_CONTEXT_TOKENS, v)?.apply()
    }

    /** 单轮对话工具调用轮次上限 */
    fun toolRounds(): Int = prefs()?.getInt(K_TOOL_ROUNDS, DEFAULT_TOOL_ROUNDS) ?: DEFAULT_TOOL_ROUNDS

    fun setToolRounds(v: Int) {
        prefs()?.edit()?.putInt(K_TOOL_ROUNDS, v)?.apply()
    }
}
