package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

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
            text = "N"
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#5A6478"))
            }
        }
        layoutParams = LinearLayout.LayoutParams(s, s)
    }
}

// ==================== 列表项与编辑弹窗 ====================

internal fun PersonalityActivity.settingsItem(title: String, subtitle: String, icon: String, seed: Int, onClick: () -> Unit, subRef: ((TextView) -> Unit)? = null): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        isClickable = true
        setOnClickListener { onClick() }
        Ui.press(this)
        addView(Ui.iconBadge(this@settingsItem, icon, seed))
        addView(LinearLayout(this@settingsItem).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(12), 0, dp(8), 0)
            }
            addView(Ui.itemTitle(this@settingsItem, title))
            addView(TextView(this@settingsItem).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                subRef?.invoke(this)
            })
        })
        addView(Ui.arrow(this@settingsItem))
    }
}

internal fun PersonalityActivity.showTitleEdit(title: String, current: String, onSave: (String) -> Unit, hint: String = getString(R.string.persona_hint_edit, title), multiline: Boolean = false, maxLength: Int = 0) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.persona_dialog_edit, title), jellyOvershoot = 1.4f, animate = false)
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


