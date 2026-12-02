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
}
