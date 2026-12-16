package io.github.aixtin.nyral

import android.content.Context
import android.content.SharedPreferences

/**
 * AI 人设与名字配置（设置页-外观）。
 * - AI 名字：system 提示词中的自称，默认 "Nyral"
 * - AI 人设：system 提示词开头的身份描述。预填/覆盖语义(2026-12-14)：
 *   用户未设置时返回内置默认人设(含说话方式)，编辑页预填展示；
 *   用户设置后完全覆盖默认，二者不再共存，也不再有独立的默认说话规则块。
 */
object PersonaConfig {
    private const val PREF = "persona_config"
    private const val K_NAME = "ai_name"
    private const val K_PERSONA = "ai_persona"
    const val DEFAULT_NAME = "Nyral"

    /** 内置默认人设(用户未自定义时生效, 原独立注入的【怎么说话】块已并入此处) */
    const val DEFAULT_PERSONA_TEXT =
        "你像朋友一样陪用户聊天与做事: 闲聊和干活是同一个人同一种口吻, 中途调了工具也不换腔调; " +
            "说话简短自然, 有自己的看法就说, 不端着, 不写客套开场和收尾, 也不用清单清点待办; 该成段就成段, 不把话切碎。"

    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun aiName(): String {
        val v = prefs()?.getString(K_NAME, DEFAULT_NAME)
        return if (v.isNullOrBlank()) DEFAULT_NAME else v.trim()
    }

    fun aiPersona(): String {
        val v = prefs()?.getString(K_PERSONA, null)
        return if (v.isNullOrBlank()) DEFAULT_PERSONA_TEXT else v.trim()
    }

    fun setAiName(v: String) {
        val t = v.trim()
        var width = 0; var end = 0
        while (end < t.length) {
            val cp = Character.codePointAt(t, end)
            val w = if (cp >= 0x1100) 2 else 1
            if (width + w > 16) break
            width += w; end += Character.charCount(cp)
        }
        prefs()?.edit()?.putString(K_NAME, t.substring(0, end))?.apply()
    }

    fun setAiPersona(v: String) {
        prefs()?.edit()?.putString(K_PERSONA, v.trim())?.apply()
    }
}
