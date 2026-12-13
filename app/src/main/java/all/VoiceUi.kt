package io.github.aixtin.nyral

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 设置页「语音」卡片：朗读开关 + 语速 + 引擎（系统/云端）+ 云端 Key 与音色。
 *
 * 2026-12-03 首版。云端走 OpenAI 兼容 /v1/audio/speech（默认硅基流动 CosyVoice2）。
 */
internal fun SettingsActivity.buildVoiceCard(): View {
    val ctx = this
    val card = Ui.card(ctx)

    val sub = Ui.itemSub(ctx, voiceSubText())
    val sw = Ui.switch(ctx)
    sw.isChecked = VoiceConfig.enabled(ctx)
    sw.setOnCheckedChangeListener { on ->
        if (on == VoiceConfig.enabled(ctx)) return@setOnCheckedChangeListener
        VoiceConfig.setEnabled(ctx, on)
        if (!on) VoiceSpeaker.stop()
        sub.text = voiceSubText()
    }

    card.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_voice_read)))
            addView(sub)
        })
        addView(sw)
    })

    // 边生成边朗读(DeepSeek WebSocket 流式 TTS)
    card.addView(Ui.divider(ctx, 12))
    val streamSw = Ui.switch(ctx)
    streamSw.isChecked = VoiceConfig.streamTts(ctx)
    streamSw.setOnCheckedChangeListener { on ->
        if (on == VoiceConfig.streamTts(ctx)) return@setOnCheckedChangeListener
        VoiceConfig.setStreamTts(ctx, on)
        if (!on) VoiceSpeaker.stop()
        sub.text = voiceSubText()
    }
    card.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_voice_stream)))
            addView(Ui.itemSub(ctx, getString(R.string.settings_voice_stream_sub)))
        })
        addView(streamSw)
    })

    // 语速
    card.addView(Ui.divider(ctx, 12))
    val rates = floatArrayOf(0.8f, 1.0f, 1.2f)
    val rateChips = ArrayList<Pair<Float, TextView>>()
    fun refreshRateChips() {
        for ((r, tv) in rateChips) Ui.chip(tv, VoiceConfig.rate(ctx) == r, ctx)
    }
    val rateRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8))
        addView(
            Ui.itemTitle(ctx, getString(R.string.settings_voice_rate)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
    }
    for (r in rates) {
        val tv = TextView(ctx).apply {
            text = String.format("%.1fx", r)
            gravity = Gravity.CENTER
            setOnClickListener {
                VoiceConfig.setRate(ctx, r)
                refreshRateChips()
                sub.text = voiceSubText()
            }
        }
        rateChips.add(r to tv)
        rateRow.addView(tv, LinearLayout.LayoutParams(0, Ui.dp(ctx, 36), 1f).apply {
            setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0)
        })
    }
    refreshRateChips()
    card.addView(rateRow)

    // 朗读长度
    card.addView(Ui.divider(ctx, 12))
    val limits = listOf(
        60 to getString(R.string.settings_voice_limit_short),
        150 to getString(R.string.settings_voice_limit_para),
        0 to getString(R.string.settings_voice_limit_full)
    )
    val limitChips = ArrayList<Pair<Int, TextView>>()
    fun refreshLimitChips() {
        val cur = VoiceConfig.readLimit(ctx)
        for ((v, tv) in limitChips) Ui.chip(tv, cur == v, ctx)
    }
    val limitRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8))
        addView(
            Ui.itemTitle(ctx, getString(R.string.settings_voice_limit)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
    }
    for ((v, label) in limits) {
        val tv = TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            setOnClickListener {
                VoiceConfig.setReadLimit(ctx, v)
                refreshLimitChips()
            }
        }
        limitChips.add(v to tv)
        limitRow.addView(tv, LinearLayout.LayoutParams(0, Ui.dp(ctx, 36), 1f).apply {
            setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0)
        })
    }
    refreshLimitChips()
    card.addView(limitRow)

    return card
}

private fun SettingsActivity.voiceSubText(): String {
    val rate = VoiceConfig.rate(this)
    val prefix = if (VoiceConfig.enabled(this)) getString(R.string.settings_voice_on) else getString(R.string.settings_voice_off)
    val stream = if (VoiceConfig.streamTts(this)) " · " + getString(R.string.settings_voice_stream_on) else ""
    return "$prefix · " + String.format("%.1fx", rate) + stream
}
