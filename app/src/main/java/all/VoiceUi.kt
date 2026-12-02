package io.github.aixtin.nyral

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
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
    val limits = listOf(60 to "简短", 150 to "一段", 0 to "全文")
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

    // 引擎
    card.addView(Ui.divider(ctx, 12))
    val engines = listOf("system" to getString(R.string.settings_voice_engine_system), "cloud" to getString(R.string.settings_voice_engine_cloud))
    val engineChips = ArrayList<Pair<String, TextView>>()
    val cloudBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12), Ui.dp(ctx, 12))
    }
    fun refreshEngineChips() {
        val cur = VoiceConfig.engine(ctx)
        for ((id, tv) in engineChips) Ui.chip(tv, cur == id, ctx)
        cloudBox.visibility = if (cur == "cloud") View.VISIBLE else View.GONE
    }
    val engineRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8))
        addView(
            Ui.itemTitle(ctx, getString(R.string.settings_voice_engine)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
    }
    for ((id, label) in engines) {
        val tv = TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            setOnClickListener {
                if (VoiceConfig.engine(ctx) == id) return@setOnClickListener
                VoiceSpeaker.stop()
                VoiceConfig.setEngine(ctx, id)
                refreshEngineChips()
                sub.text = voiceSubText()
            }
        }
        engineChips.add(id to tv)
        engineRow.addView(tv, LinearLayout.LayoutParams(Ui.dp(ctx, 64), Ui.dp(ctx, 36)).apply {
            setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0)
        })
    }
    card.addView(engineRow)

    // 云端：Key + 音色
    cloudBox.addView(Ui.fieldLabel(ctx, getString(R.string.settings_voice_cloud_key)))
    val keyEdit = Ui.input(ctx, "sk-...")
    keyEdit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    keyEdit.setText(VoiceConfig.cloudKey(ctx))
    keyEdit.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            VoiceConfig.setCloudKey(ctx, s?.toString()?.trim().orEmpty())
        }
    })
    cloudBox.addView(keyEdit)

    cloudBox.addView(Ui.fieldLabel(ctx, getString(R.string.settings_voice_cloud_voice)))
    val voices = listOf("anna", "bella", "alex", "benjamin")
    val voiceChips = ArrayList<Pair<String, TextView>>()
    fun refreshVoiceChips() {
        val cur = VoiceConfig.cloudVoice(ctx).substringAfterLast(':')
        for ((id, tv) in voiceChips) Ui.chip(tv, cur == id, ctx)
    }
    val voiceRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, 0)
    }
    for (v in voices) {
        val tv = TextView(ctx).apply {
            text = v
            gravity = Gravity.CENTER
            setOnClickListener {
                VoiceConfig.setCloudVoice(ctx, "FunAudioLLM/CosyVoice2-0.5B:$v")
                refreshVoiceChips()
            }
        }
        voiceChips.add(v to tv)
        voiceRow.addView(tv, LinearLayout.LayoutParams(0, Ui.dp(ctx, 36), 1f).apply {
            setMargins(Ui.dp(ctx, 2), 0, Ui.dp(ctx, 2), 0)
        })
    }
    refreshVoiceChips()
    cloudBox.addView(voiceRow)

    card.addView(cloudBox)
    refreshEngineChips()

    return card
}

private fun SettingsActivity.voiceSubText(): String {
    val rate = VoiceConfig.rate(this)
    val prefix = if (VoiceConfig.enabled(this)) getString(R.string.settings_voice_on) else getString(R.string.settings_voice_off)
    val engine = if (VoiceConfig.engine(this) == "cloud") "CosyVoice" else getString(R.string.settings_voice_engine_system)
    return "$prefix · $engine · " + String.format("%.1fx", rate)
}
