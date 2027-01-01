package io.github.aixtin.nyral.settings

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.lightBtn
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.R

// ===================== Step2：填写 API Key =====================
internal fun GuideActivity.buildStep2(c: LinearLayout, bottom: LinearLayout) {
    val p = selectedProvider
    if (p == null) {
        showStep(1)
        return
    }
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_key_title, p.label)
        textSize = 26f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        setPadding(0, dp(26), 0, dp(20))
    })

    // 白底描边输入框（2026-12-01 二次改版：浅灰实底 → 白卡+细描边，与全站卡片语言一致）
    fun fieldBg(): GradientDrawable = GradientDrawable().apply {
        setColor(Ui.SURFACE)
        cornerRadius = dp(16).toFloat()
        setStroke(dp(1), Ui.STROKE)
    }

    keyInput = EditText(this).apply {
        hint = getString(R.string.guide_key_inline_hint)
        textSize = 14f
        setTextColor(Ui.TEXT)
        setHintTextColor(Ui.SUB)
        typeface = Typeface.MONOSPACE
        // Key 是单行串: 多行输入会把回车吃掉变成换行, IME 的"完成"就到不了我们手里
        setSingleLine(true)
        background = fieldBg()
        setPadding(dp(14), dp(13), dp(14), dp(13))
        // 显示明文: Key 需要使用者自己核对是否粘全, 打码反而制造"不知道错在哪"
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        setText(pendingKeys[p.id].orEmpty())
        setSelection(text.length)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val k = s?.toString()?.trim().orEmpty()
                if (k == pendingKeys[p.id].orEmpty()) return
                pendingKeys[p.id] = k
                // Key 变了, 之前拉到的模型列表就不再可信, 重置模型行等使用者重新拉取
                fetchedModelsMap.remove(p.id)
                selectedModels.remove(p.id)
                modelInput?.text = getString(R.string.guide_model_placeholder)
                modelInput?.setTextColor(Ui.SUB)
                connTv?.text = ""
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.hideSoftInputFromWindow(windowToken, 0)
                if (pendingKeys[p.id].orEmpty().isNotEmpty()) startFetchModels(p)
                true
            } else false
        }
    }
    c.addView(keyInput)

    // 模型行：只读显示当前选中模型（默认打分最优）+ 替换按钮（弹单选列表换模型）
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, 0)
        modelInput = TextView(this@buildStep2).apply {
            text = selectedModels[p.id] ?: getString(R.string.guide_model_placeholder)
            textSize = 14f
            setTextColor(if (selectedModels.containsKey(p.id)) Ui.TEXT else Ui.SUB)
            background = fieldBg()
            setPadding(dp(14), dp(13), dp(14), dp(13))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        addView(modelInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(Space(this@buildStep2), LinearLayout.LayoutParams(dp(8), 1))
        addView(Ui.lightBtn(this@buildStep2, getString(R.string.guide_replace_model)) { openReplaceModel(p) })
    })

    // ? 说明入口（整行可点）：首次默认展开，之后收起
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_key_hint)
        textSize = 12f
        setTextColor(GuidePalette.primary())
        setPadding(dp(2), dp(12), dp(2), dp(4))
        isClickable = true
        setOnClickListener { toggleHelp() }
    })
    helpCard = Ui.card(this).apply {
        addView(TextView(this@buildStep2).apply {
            text = getString(R.string.guide_key_help_title)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        })
        addView(TextView(this@buildStep2).apply {
            text = getString(R.string.guide_key_help_body)
            textSize = 13f
            setTextColor(Ui.SUB)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        })
    }
    val helpShown = prefs().getBoolean("guide_key_help_shown", false)
    if (!helpShown) {
        prefs().edit().putBoolean("guide_key_help_shown", true).apply()
    } else {
        helpCard?.visibility = View.GONE
    }
    c.addView(helpCard)

    // 官网获取 Key + 测试连接（胶囊次级按钮横排）
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(14), 0, 0)
        addView(TextView(this@buildStep2).apply {
            text = getString(R.string.guide_get_key)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Ui.TEXT)
            background = Ui.rounded(Ui.INPUT_BG, 22, this@buildStep2)
            setPadding(dp(6), dp(12), dp(6), dp(12))
            isClickable = true
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val url = keyUrlOf(p)
                if (url.isNotEmpty()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: Exception) {
                        Toast.makeText(this@buildStep2, getString(R.string.guide_no_browser), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
        addView(Space(this@buildStep2), LinearLayout.LayoutParams(dp(10), 1))
        addView(TextView(this@buildStep2).apply {
            text = getString(R.string.guide_test_conn)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(GuidePalette.primary())
            background = Ui.rounded(GuidePalette.primarySoft(), 22, this@buildStep2)
            setPadding(dp(6), dp(12), dp(6), dp(12))
            isClickable = true
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { testConnection(p) }
        })
    })

    connTv = TextView(this).apply {
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(dp(4), dp(8), dp(4), dp(2))
    }
    c.addView(connTv)

    // 底部操作（草稿）：「完成，进 App」主按钮 + 「稍后配置」次按钮；完成页已砍，校验成功直接进 App
    val doneBtn = TextView(this).apply {
        text = getString(R.string.guide_done_enter)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(GuidePalette.onPrimary())
        background = Ui.rounded(GuidePalette.primary(), 18, this@buildStep2)
        isClickable = true
        Ui.press(this)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))
        setOnClickListener {
            val key = pendingKeys[p.id].orEmpty()
            if (key.isEmpty()) {
                Toast.makeText(this@buildStep2, getString(R.string.guide_key_empty_hint), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            doneWithCheck(p, key)
        }
    }
    bottom.addView(doneBtn)
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_skip_config)
        textSize = 14f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(14), 0, dp(2))
        Ui.press(this)
        setOnClickListener { finishGuide() }
    })
}
