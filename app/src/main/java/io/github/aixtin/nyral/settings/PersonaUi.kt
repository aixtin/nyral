package io.github.aixtin.nyral.settings

import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.R

/** 人设页 UI 构件：资料卡 / 头像 / 列表项 / 编辑弹窗（PersonalityActivity 扩展）。 */

internal fun PersonalityActivity.personaCard(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setPadding(0, 0, 0, 0)
    background = Ui.rounded(Ui.SURFACE, 16, this@personaCard)
    // 仅 AI 头像（weight=1 居中占满）
    addView(avatarCell(
        avatar = avatarBig(),
        name = PersonaConfig.aiName(),
        hint = if (AvatarConfig.hasAiAvatar()) getString(R.string.persona_hint_avatar_set) else getString(R.string.persona_hint_change)
    ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
}

/** 单个头像单元：大头像 + 名字 + 提示，整块可点击 */
internal fun PersonalityActivity.avatarCell(avatar: View, name: String, hint: String): LinearLayout =
    LinearLayout(this@avatarCell).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(18), dp(20), dp(18))
        isClickable = true
        setOnClickListener {
            showAvatarDialog()
        }
        Ui.press(this)
        addView(avatar)
        addView(TextView(this@avatarCell).apply {
            text = name
            textSize = 16f
            setTextColor(Ui.TEXT)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        addView(TextView(this@avatarCell).apply {
            text = hint
            textSize = 12f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
    }

/** 大头像：有自定义头像用圆形图片，否则文字占位（同聊天页视觉） */
internal fun PersonalityActivity.avatarBig(): TextView {
    val s = dp(64)
    val custom = AvatarConfig.avatarDrawable(AvatarConfig.aiAvatarFile(), s)
    return TextView(this).apply {
        if (custom != null) {
            background = custom
        } else {
            text = ""
            background = AvatarConfig.letterDrawable(
                "N", Color.parseColor("#5A6478"), s)
        }
        layoutParams = LinearLayout.LayoutParams(s, s)
    }
}

// ==================== 编辑弹窗 ====================

internal fun PersonalityActivity.showTitleEdit(title: String, current: String, onSave: (String) -> Unit, hint: String = getString(R.string.persona_hint_edit, title), multiline: Boolean = false, maxLength: Int = 0) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.persona_dialog_edit, title))
    val input = Ui.input(this, hint).apply {
        setText(current)
        setSelection(text.length)
        if (multiline) {
            setSingleLine(false)
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
        }
    }
    box.addView(input)
    var counter: TextView? = null
    if (maxLength > 0) {
        counter = TextView(this).apply {
            textSize = 11f
            setTextColor(Ui.SUB)
            gravity = Gravity.END
            setPadding(0, dp(4), dp(2), 0)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val len = s?.length ?: 0
                if (len > maxLength) {
                    val keep = s!!.substring(0, maxLength)
                    input.setText(keep)
                    input.setSelection(keep.length)
                }
                counter?.text = "${input.text.length}/$maxLength"
            }
        })
        counter.text = "${input.text.length}/$maxLength"
        box.addView(counter)
    }
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
        addView(Ui.dialogCancelBtn(this@showTitleEdit, getString(R.string.settings_btn_save), {
            onSave(input.text.toString().trim())
            dlg.dismiss()
        }))
        val cancelBtn = Ui.dialogCancelBtn(this@showTitleEdit, getString(R.string.dialog_cancel), { dlg.dismiss() })
        cancelBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }
        addView(cancelBtn)
    })
    dlg.show()
}


