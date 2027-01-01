package io.github.aixtin.nyral.settings

import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.R

/** AI 名字与人设输入区（PersonalityActivity 扩展）。 */

/** AI 名字：平面化单行输入框（浅灰圆角底，无边框，仿 AI 人设样式） */
internal fun PersonalityActivity.aiNameEdit(current: String): EditText {
    aiNameReady = false
    val et = Ui.input(this, getString(R.string.persona_hint_ai_name)).apply {
        setText(if (current.isEmpty()) "" else current)
        setSelection(text.length)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        background = Ui.rounded(Ui.INPUT_BG, 12, this@aiNameEdit)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(12), dp(8), dp(12), 0)
        }
        addTextChangedListener(object : TextWatcher {
            private var trimming = false
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (trimming || s == null) return
                var width = 0; var end = 0
                while (end < s.length) {
                    val cp = Character.codePointAt(s, end)
                    val w = if (cp >= 0x1100) 2 else 1
                    if (width + w > 16) break
                    width += w; end += Character.charCount(cp)
                }
                if (end < s.length) {
                    trimming = true
                    val keep = s.substring(0, end)
                    setText(keep)
                    setSelection(keep.length)
                    trimming = false
                }
            }
        })
    }
    aiNameInput = et
    aiNameReady = true
    return et
}

/** AI 名字：提示行（保存按钮已合并到 AI 人设区，随人设一起保存） */
internal fun PersonalityActivity.aiNameHint(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(12), 0, dp(12), dp(14))
    addView(TextView(this@aiNameHint).apply {
        text = getString(R.string.persona_hint_ai_name_sub)
        textSize = 12f
        setTextColor(Ui.SUB)
    })
}

/** AI 人设：平面化多行输入框（浅灰圆角底，无边框） */
internal fun PersonalityActivity.personaEdit(current: String, ref: (EditText) -> Unit): EditText {
    personaInputReady = false
    val et = Ui.input(this, getString(R.string.persona_hint_ai_persona)).apply {
        setText(if (current.isEmpty()) "" else current)
        setSelection(text.length)
        setSingleLine(false)
        minLines = 4
        gravity = Gravity.TOP or Gravity.START
        background = Ui.rounded(Ui.INPUT_BG, 12, this@personaEdit)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(12), dp(8), dp(12), 0)
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (s?.length ?: 0 > 2000) {
                    val keep = s!!.substring(0, 2000)
                    setText(keep)
                    setSelection(keep.length)
                }
            }
        })
    }
    ref(et)
    personaInputReady = true
    return et
}

/** AI 人设：保存按钮 */
internal fun PersonalityActivity.personaHint(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(12), dp(10), dp(12), dp(14))
    addView(TextView(this@personaHint).apply {
        text = getString(R.string.persona_hint_ai_persona_sub)
        textSize = 12f
        setTextColor(Ui.SUB)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    addView(TextView(this@personaHint).apply {
        text = getString(R.string.settings_btn_save)
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = Ui.rounded(Ui.PRIMARY, 18, this@personaHint)
        setPadding(dp(18), dp(7), dp(18), dp(7))
        isClickable = true
        Ui.press(this)
        setOnClickListener {
            if (personaInputReady && aiNameReady) {
                PersonaConfig.setAiPersona(aiPersonaInput.text.toString().trim())
                PersonaConfig.setAiName(aiNameInput.text.toString().trim())
                rebuildPersonaCard()
                Toast.makeText(this@personaHint, getString(R.string.persona_toast_saved), Toast.LENGTH_SHORT).show()
            }
        }
    })
}


