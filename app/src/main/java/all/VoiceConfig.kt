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
    // ---- 云端引擎（OpenAI 兼容 /v1/audio/speech）----
    fun engine(ctx: Context): String = sp(ctx).getString("engine", "system") ?: "system"

    fun setEngine(ctx: Context, v: String) {
        sp(ctx).edit().putString("engine", v).apply()
    }

    fun cloudBase(ctx: Context): String =
        sp(ctx).getString("cloud_base", "https://api.siliconflow.cn/v1")
            ?: "https://api.siliconflow.cn/v1"

    fun cloudKey(ctx: Context): String = sp(ctx).getString("cloud_key", "") ?: ""

    fun setCloudKey(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_key", v).apply()
    }

    fun cloudModel(ctx: Context): String =
        sp(ctx).getString("cloud_model", "FunAudioLLM/CosyVoice2-0.5B")
            ?: "FunAudioLLM/CosyVoice2-0.5B"

    fun cloudVoice(ctx: Context): String =
        sp(ctx).getString("cloud_voice", "FunAudioLLM/CosyVoice2-0.5B:anna")
            ?: "FunAudioLLM/CosyVoice2-0.5B:anna"

    fun setCloudVoice(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_voice", v).apply()
    }

    // 朗读长度上限（字符），0 = 全文
    fun readLimit(ctx: Context): Int = sp(ctx).getInt("read_limit", 150)

    fun setReadLimit(ctx: Context, v: Int) {
        sp(ctx).edit().putInt("read_limit", v).apply()
    }
}
