package io.github.aixtin.nyral

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 设置页「语音」卡片：朗读开关 + 语速。
 *
 * 2026-12-03 首版：只暴露两个必要项，其余（音色/引擎）留到接 MediaPipe TTS 时再开。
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

    card.addView(Ui.divider(ctx, 12))

    val rates = floatArrayOf(0.8f, 1.0f, 1.2f)
    val chips = ArrayList<Pair<Float, TextView>>()
    fun refreshChips() {
        for ((r, tv) in chips) Ui.chip(tv, VoiceConfig.rate(ctx) == r, ctx)
    }
    val rateRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 12))
        addView(Ui.itemTitle(ctx, getString(R.string.settings_voice_rate)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    for (r in rates) {
        val tv = TextView(ctx).apply {
            text = String.format("%.1fx", r)
            gravity = Gravity.CENTER
            setOnClickListener {
                VoiceConfig.setRate(ctx, r)
                refreshChips()
            }
        }
        chips.add(r to tv)
        rateRow.addView(tv, LinearLayout.LayoutParams(0, Ui.dp(ctx, 36), 1f).apply {
            setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0)
        })
    }
    refreshChips()
    card.addView(rateRow)

    return card
}

private fun SettingsActivity.voiceSubText(): String {
    val rate = VoiceConfig.rate(this)
    val prefix = if (VoiceConfig.enabled(this)) getString(R.string.settings_voice_on) else getString(R.string.settings_voice_off)
    return "$prefix · " + String.format("%.1fx", rate) + " · " + getString(R.string.settings_voice_sub_hint)
}
