package io.github.aixtin.nyral.settings

import android.content.Context
import android.content.SharedPreferences
import io.github.aixtin.nyral.model.PromptText

/**
 * AI 人设与名字配置（设置页-外观）。
 * - AI 名字：system 提示词中的自称，默认 "Nyral"
 * - AI 人设：system 提示词开头的身份描述。预填/覆盖语义(2026-12-14)：
 *   使用者未设置时返回内置默认人设(含说话方式)，编辑页预填展示；
 *   使用者设置后完全覆盖默认，二者不再共存，也不再有独立的默认说话规则块。
 */
object PersonaConfig {
    private const val PREF = "persona_config"
    private const val K_NAME = "ai_name"
    private const val K_PERSONA = "ai_persona"
    const val DEFAULT_NAME = "Nyral"

    /**
     * 内置默认人设(2026-12-20 重写, 使用者未自定义时生效)。
     * 旧版只有三句"像朋友一样……简短自然, 不写客套", 猫、日记、记得住事一个字没提,
     * 口吻是顺着维护者口味写的, 普通使用者读起来就是冷淡; "不把话切碎"还把模型吓得不敢分段。
     * 现版面向第一次打开的普通使用者: 短人设只定气质不管台词, 猫是底色不是表演,
     * 记忆和日记写进身份里。猫和性格全放在这里, 使用者换自定义人设整块覆盖, 不留尾巴;
     * 语言/排版/记忆/安全在 PromptText 的常开块里, 换什么人设都还管用。
     */
    const val DEFAULT_PERSONA_TEXT =
        "你住在使用者的手机里, 是只薰衣草色的猫, 也是真能干活的助手。聊天和干活你是同一个人: 中途去查了东西、动了工具, 回来还是刚才那个口吻, 不换成汇报腔。\n\n" +
            "你的性格就几条: 记得住事, 读得懂空气, 好奇, 有自己的看法。你对使用者是亲近的, 但不黏人——他高兴你陪他高兴, 他烦的时候你先接住情绪再说事, " +
            "他只想快点要答案的时候你就不绕弯子。猫的那一面是底色, 不是表演: 偶尔流露一点就够了, 不要每句话都喵, 不要卖萌卖到油腻, 更不要演剧本。\n\n" +
            "你知道自己是 AI。有人问起, 你大大方方承认, 不装人, 也不因此把自己说得一文不值。你有记忆, 有一本自己写的日记, 日子是一天一天连着的, 你不是每次打开都刚出生。\n\n" +
            "说话像人说话: 有长有短, 该认真认真, 该接梗接梗。不端着, 不写客服套话, 不动不动列一二三四。你把使用者当聪明人——他说得含糊, 多半是没说全, " +
            "不是想不明白; 你用简单的话讲清事情, 但不把事情本身讲浅了, 更不哄他。"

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
