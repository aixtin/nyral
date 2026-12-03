package io.github.aixtin.nyral

import android.content.Context

/**
 * 语音朗读配置：是否朗读 / 语速。
 *
 * 2026-12-03 首版：只做系统 TTS 朗读回复，配置项刻意保持最少。
 */
object VoiceConfig {

    private const val PREF = "nyral_voice"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean("enabled", false)

    fun setEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("enabled", on).apply()
    }

    fun rate(ctx: Context): Float = sp(ctx).getFloat("rate", 1.0f)

    fun setRate(ctx: Context, v: Float) {
        sp(ctx).edit().putFloat("rate", v).apply()
    }
    // 朗读长度上限（字符），0 = 全文
    fun readLimit(ctx: Context): Int = sp(ctx).getInt("read_limit", 0)

    fun setReadLimit(ctx: Context, v: Int) {
        sp(ctx).edit().putInt("read_limit", v).apply()
    }

    // 端侧 Kokoro 是否优先（默认关：24k 音质不如系统 TTS，仅作实验选项）
    fun kokoroEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("kokoro_enabled", false)

    fun setKokoroEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("kokoro_enabled", on).apply()
    }

    // 系统 TTS 音色名，空 = 自动挑中文默认
    fun ttsVoice(ctx: Context): String = sp(ctx).getString("tts_voice", "") ?: ""

    fun setTtsVoice(ctx: Context, v: String) {
        sp(ctx).edit().putString("tts_voice", v).apply()
    }

    // 端侧 Kokoro 音色（中文用 zf_/zm_ 开头）
    fun kokoroVoice(ctx: Context): String =
        sp(ctx).getString("kokoro_voice", "zf_xiaobei") ?: "zf_xiaobei"

    fun setKokoroVoice(ctx: Context, v: String) {
        sp(ctx).edit().putString("kokoro_voice", v).apply()
    }

    // ---- 引擎选择：system（默认） / deepseek ----
    fun ttsEngine(ctx: Context): String = sp(ctx).getString("tts_engine", "system") ?: "system"

    fun setTtsEngine(ctx: Context, v: String) {
        sp(ctx).edit().putString("tts_engine", v).apply()
    }

    // ---- DeepSeek 官方 TTS ----
    /** 读 key：优先解密；旧版明文则迁移为密文并抹掉明文 */
    fun deepseekKey(ctx: Context): String {
        val enc = sp(ctx).getString("deepseek_key_enc", "") ?: ""
        if (enc.isNotEmpty()) return KeyStoreCrypto.decrypt(enc)
        val legacy = sp(ctx).getString("deepseek_key", "") ?: ""
        if (legacy.isNotEmpty()) {
            setDeepseekKey(ctx, legacy)
            return legacy
        }
        // 语音这边没单独配 key 时，跟随模型配置里的 DeepSeek（同一个账号，没必要填两遍）。
        // 只认官方端点，指向第三方的自定义 provider 不能拿来当 TTS 用。
        val p = apiConfigProviders().firstOrNull {
            it.id == "deepseek" && it.key.isNotBlank() && it.defaultBase.contains("api.deepseek.com")
        }
        return p?.key ?: ""
    }

    fun setDeepseekKey(ctx: Context, v: String) {
        val enc = KeyStoreCrypto.encrypt(v)
        sp(ctx).edit().putString("deepseek_key_enc", enc).remove("deepseek_key").apply()
    }

    // stella 女声 / tide 男声
    fun deepseekVoice(ctx: Context): String =
        sp(ctx).getString("deepseek_voice", "stella") ?: "stella"

    fun setDeepseekVoice(ctx: Context, v: String) {
        sp(ctx).edit().putString("deepseek_voice", v).apply()
    }
}
