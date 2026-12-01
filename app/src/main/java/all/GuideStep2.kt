package io.github.aixtin.nyral

import android.content.Context
import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// ===================== Step2：填写 API Key =====================
internal fun GuideActivity.buildStep2(c: LinearLayout, bottom: LinearLayout) {
    val p = selectedProvider
    if (p == null) {
        showStep(1)
        return
    }
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_key_title, p.label)
        textSize = 24f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        setPadding(0, dp(12), 0, dp(8))
    })

    // 白底描边输入框（2026-12-01 二次改版：浅灰实底 → 白卡+细描边，与全站卡片语言一致）
    fun fieldBg(): GradientDrawable = GradientDrawable().apply {
        setColor(Ui.SURFACE)
        cornerRadius = dp(14).toFloat()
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
        // 显示明文: Key 需要用户自己核对是否粘全, 打码反而制造"不知道错在哪"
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
                // Key 变了, 之前拉到的模型列表就不再可信, 重置模型行等用户重新拉取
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
        setTextColor(Ui.PRIMARY)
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
            setTextColor(Ui.PRIMARY)
            background = Ui.rounded(Ui.PRIMARY_LIGHT, 22, this@buildStep2)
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

    // 底部操作：左「上一步」回选服务商，右「下一步」自动校验连接并保存（同 Step1 布局）
    bottom.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val prevBtn = Ui.lightBtn(this@buildStep2, getString(R.string.guide_back)) { showStep(1) }
        prevBtn.textSize = 15f
        prevBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        addView(prevBtn)
        addView(Space(this@buildStep2), LinearLayout.LayoutParams(dp(10), 1))
        val nextBtn = Ui.primaryBtn(this@buildStep2, getString(R.string.guide_next)) {
            val key = pendingKeys[p.id].orEmpty()
            if (key.isEmpty()) {
                Toast.makeText(this@buildStep2, getString(R.string.guide_key_empty_hint), Toast.LENGTH_SHORT).show()
                return@primaryBtn
            }
            doneWithCheck(p, key)
        }
        nextBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        addView(nextBtn)
    })

    // 稍后配置：跳过 Key，直接进权限页
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_skip_config)
        textSize = 14f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(14), 0, 0)
        Ui.press(this)
        setOnClickListener { finishGuide() }
    })
}
