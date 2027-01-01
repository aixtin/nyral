package io.github.aixtin.nyral.settings


import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.chat.ChatBackgroundActivity
import io.github.aixtin.nyral.chat.applyBubbleTheme
import io.github.aixtin.nyral.debug.CrashReportConfig
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.AskUserConfig
import io.github.aixtin.nyral.voice.VoiceConfig
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 外观设置（设置 → 外观 → 外观设置）— Discord 行式列表。
 * - 标题设置分组（置顶，避免键盘遮挡输入框）：主页标题 / 侧栏标题 / 侧栏便签 扁平化输入框，唯一保存按钮
 * - 聊天分组：聊天模式（开关）/ 聊天背景（值+箭头）/ 主题（值+箭头）
 * - 功能分组：输入澄清 / 行动轨道 / 崩溃上报（开关）
 */
class AppearanceActivity : Activity() {

    private lateinit var drawerTitleInput: EditText
    private lateinit var drawerNoteInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TitleConfig.init(this)
        ModeConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.settingsPageRoot(this)
        root.addView(Ui.settingsTitleBar(this, getString(R.string.appr_01)))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- 分组：标题设置 ----
        content.addView(Ui.groupLabel(this, getString(R.string.appr_02)))
        val cardTitle = Ui.settingsCard(this)
        // 主页标题已移除(2026-12-13): 顶栏标题改由 AI 人设名(PersonaConfig.aiName)驱动, 该项已无消费者
        // 侧栏标题
        cardTitle.addView(sectionTitle(getString(R.string.appr_06)))
        cardTitle.addView(flatInput(
            hint = getString(R.string.appr_07),
            current = TitleConfig.drawerTitle(),
            maxLen = 20,
            ref = { et -> drawerTitleInput = et }
        ))
        // 侧栏便签
        cardTitle.addView(sectionTitle(getString(R.string.appr_09)))
        cardTitle.addView(flatInput(
            hint = getString(R.string.appr_10),
            current = TitleConfig.drawerNote(),
            maxLen = 18,
            ref = { et -> drawerNoteInput = et },
            multiline = true
        ))
        cardTitle.addView(saveRow(getString(R.string.appr_12), {
            TitleConfig.setDrawerTitle(drawerTitleInput.text.toString().trim())
            TitleConfig.setDrawerNote(drawerNoteInput.text.toString().trim())
            Toast.makeText(this, getString(R.string.appr_13), Toast.LENGTH_SHORT).show()
        }))
        content.addView(cardTitle)

        // ---- 分组：聊天 ----
        content.addView(Ui.groupLabel(this, getString(R.string.appr_grp_chat)))
        val cardChat = Ui.settingsCard(this)
        cardChat.addView(switchRow(R.drawable.ic_appr_chat_mode, getString(R.string.appr_15), {
            ModeConfig.chatMode()
        }) { ModeConfig.setChatMode(it) })
        cardChat.addView(actionRow(R.drawable.ic_appr_bg, getString(R.string.appr_17), {
            when (ChatBackgroundActivity.loadType(this)) {
                "preset" -> getString(R.string.appr_37)
                "custom" -> getString(R.string.appr_38)
                else -> getString(R.string.appr_36)
            }
        }) { startActivity(Intent(this, ChatBackgroundActivity::class.java)) })
        cardChat.addView(actionRow(R.drawable.ic_appr_theme, getString(R.string.appr_29), {
            if (ThemeManager.followSystem(this)) getString(R.string.appr_follow_system)
            else getString(ThemeManager.current(this).nameRes)
        }) { showThemePicker() })
        content.addView(cardChat)

        // ---- 分组：功能 ----
        content.addView(Ui.groupLabel(this, getString(R.string.appr_grp_func)))
        val cardFunc = Ui.settingsCard(this)
        cardFunc.addView(switchRow(R.drawable.ic_appr_ask, getString(R.string.settings_ask_user), {
            AskUserConfig.enabled(this)
        }) { on -> AskUserConfig.setEnabled(this, on) })
        cardFunc.addView(switchRow(R.drawable.ic_appr_track, getString(R.string.appr_39), {
            ModeConfig.actionTrack()
        }) { on -> ModeConfig.setActionTrack(on) })
        cardFunc.addView(switchRow(R.drawable.ic_appr_crash, getString(R.string.appr_crash), {
            CrashReportConfig.enabled(this)
        }) { on -> CrashReportConfig.setEnabled(this, on) })
        cardFunc.addView(switchRow(R.drawable.ic_appr_crash, getString(R.string.appr_umeng), {
            UmengConfig.enabled(this)
        }) { on ->
            UmengConfig.setEnabled(this, on)
            Toast.makeText(this, getString(R.string.settings_umeng_next_launch), Toast.LENGTH_SHORT).show()
        })
        cardFunc.addView(actionRow(R.drawable.ic_voice_on, getString(R.string.appr_voice_title), { voiceLabel() }) { showVoicePicker() })
        content.addView(cardFunc)



        setContentView(root)
    }

    /** 行状态刷新器（开关翻转/弹窗取消/onResume 统一刷新） */
    private val rowRefreshers = mutableListOf<() -> Unit>()

    override fun onResume() {
        super.onResume()
        rowRefreshers.forEach { it() }
    }

    /** 行式设置行：左线条图标 + 名称，右侧由调用方填充 */
    private fun row(iconRes: Int, title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setPadding(dp(16), dp(13), dp(16), dp(13))
        addView(ImageView(this@AppearanceActivity).apply {
            setImageResource(iconRes)
            setColorFilter(Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })
        addView(TextView(this@AppearanceActivity).apply {
            text = title
            textSize = 15f
            setTextColor(Ui.TEXT)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) }
        })
        Ui.press(this)
    }

    /** 开关行：右侧自绘拨动开关，整行可点 */
    private fun switchRow(iconRes: Int, title: String, get: () -> Boolean, set: (Boolean) -> Unit): LinearLayout {
        val r = row(iconRes, title)
        val sw = Ui.switch(this).apply {
            isChecked = get()
            setOnCheckedChangeListener { on ->
                set(on)
                rowRefreshers.forEach { it() }
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(26)).apply { marginStart = dp(12) }
        }
        r.addView(sw)
        r.setOnClickListener { sw.performClick() }
        rowRefreshers.add { if (sw.isChecked != get()) sw.isChecked = get() }
        return r
    }

    /** 跳转行：右侧当前值 + 箭头，onResume 自动刷新值 */
    private fun actionRow(iconRes: Int, title: String, value: () -> String, onClick: () -> Unit): LinearLayout {
        val r = row(iconRes, title)
        r.addView(TextView(this@AppearanceActivity).apply {
            textSize = 13f
            setTextColor(Ui.SUB)
            text = value()
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.5f).toInt()
            rowRefreshers.add { text = value() }
        })
        r.addView(Ui.arrow(this))
        r.setOnClickListener { onClick() }
        return r
    }

    /** 分组小节标题（加粗） */
    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Ui.TEXT)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(12), dp(12), 0)
    }

    /** 扁平化输入框：浅灰圆角底、无边框，内嵌编辑；maxLen>0 时超长自动截断 */
    private fun flatInput(hint: String, current: String, maxLen: Int, ref: (EditText) -> Unit, multiline: Boolean = false): EditText {
        val et = Ui.input(this, hint).apply {
            setText(if (current.isEmpty()) "" else current)
            setSelection(text.length)
            if (multiline) {
                setSingleLine(false)
                minLines = 2
                gravity = Gravity.TOP or Gravity.START
            } else {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
            }
            background = Ui.rounded(Ui.INPUT_BG, 12, this@AppearanceActivity)
            setPadding(dp(12), dp(10), dp(12), dp(10))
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
                    if (s?.length ?: 0 > maxLen) {
                        val keep = s!!.substring(0, maxLen)
                        setText(keep)
                        setSelection(keep.length)
                    }
                }
            })
        }
        ref(et)
        return et
    }

    /** 保存按钮行（标题区唯一保存按钮，右对齐） */
    private fun saveRow(btnText: String, onSave: () -> Unit): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.END
        setPadding(dp(12), dp(10), dp(12), dp(14))
        addView(TextView(this@AppearanceActivity).apply {
            text = btnText
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = Ui.rounded(Ui.PRIMARY, 18, this@AppearanceActivity)
            setPadding(dp(18), dp(7), dp(18), dp(7))
            isClickable = true
            Ui.press(this)
            setOnClickListener { onSave() }
        })
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 主题选择弹窗：单选，选中即保存并全量即时生效 */
    /** 朗读声音：系统 TTS / DeepSeek 女声 / DeepSeek 男声 */
    private fun voiceLabel(): String = when {
        VoiceConfig.ttsEngine(this) != "deepseek" -> getString(R.string.appr_voice_system)
        VoiceConfig.deepseekVoice(this) == "tide" -> getString(R.string.appr_voice_male)
        else -> getString(R.string.appr_voice_female)
    }

    private fun showVoicePicker() {
        val (dlg, box) = Ui.dialog(this, getString(R.string.appr_voice_pick))
        val curEng = VoiceConfig.ttsEngine(this)
        val curVoice = VoiceConfig.deepseekVoice(this)
        val items = listOf(
            Triple(getString(R.string.appr_voice_system), "system", ""),
            Triple(getString(R.string.appr_voice_female), "deepseek", "stella"),
            Triple(getString(R.string.appr_voice_male), "deepseek", "tide")
        )
        for ((label, eng, voice) in items) {
            val selected = eng == curEng && (eng != "deepseek" || voice == curVoice)
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(15), dp(14), dp(15))
                isClickable = true
                Ui.press(this)
                setOnClickListener {
                    VoiceConfig.setTtsEngine(this@AppearanceActivity, eng)
                    if (voice.isNotEmpty()) VoiceConfig.setDeepseekVoice(this@AppearanceActivity, voice)
                    VoiceSpeaker.stop()
                    rowRefreshers.forEach { it() }
                    dlg.dismiss()
                }
            }
            item.addView(TextView(this).apply {
                text = if (selected) "\u25CF" else "\u25CB"
                textSize = 18f
                setTextColor(if (selected) Ui.PRIMARY else Ui.SUB)
            })
            item.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Ui.TEXT)
                setPadding(dp(12), 0, 0, 0)
            })
            box.addView(item)
        }
        dlg.show()
    }

    private fun showThemePicker() {
        val (dlg, box) = Ui.dialog(this, getString(R.string.appr_31))
        val cur = ThemeManager.current(this).id
        // 跟随系统置顶: 选它恢复跟随, 选下面任意一套即锁定手动
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(15), dp(14), dp(15))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                ThemeManager.setFollowSystem(this@AppearanceActivity, true)
                val t = ThemeManager.current(this@AppearanceActivity)
                Ui.applyTheme(t)
                applyBubbleTheme(t)
                dlg.dismiss()
                MainActivity.instance?.recreate()
                recreate()
            }
            addView(TextView(this@AppearanceActivity).apply {
                text = if (ThemeManager.followSystem(this@AppearanceActivity)) "\u25cf" else "\u25cb"
                textSize = 18f
                setTextColor(if (ThemeManager.followSystem(this@AppearanceActivity)) Ui.PRIMARY else Ui.SUB)
            })
            addView(TextView(this@AppearanceActivity).apply {
                text = getString(R.string.appr_follow_system)
                textSize = 15f
                setTextColor(Ui.TEXT)
                setPadding(dp(10), 0, 0, 0)
            })
        })
        ThemeManager.themes.forEachIndexed { idx, t ->
            val selected = !ThemeManager.followSystem(this) && t.id == cur
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(15), dp(14), dp(15))
                isClickable = true
                Ui.press(this)
                setOnClickListener {
                    ThemeManager.setTheme(this@AppearanceActivity, t.id)
                    // 即时生效：刷新全局语义色与气泡色，并重建本页 + 主页（若存活）
                    Ui.applyTheme(t)
                    applyBubbleTheme(t)
                    dlg.dismiss()
                    Toast.makeText(this@AppearanceActivity,
                        getString(R.string.appr_30, getString(t.nameRes)), Toast.LENGTH_SHORT).show()
                    MainActivity.instance?.recreate()
                    recreate()
                }
                addView(TextView(this@AppearanceActivity).apply {
                    text = if (selected) "●" else "○"
                    textSize = 18f
                    setTextColor(if (selected) t.primary else Ui.SUB)
                })
                addView(TextView(this@AppearanceActivity).apply {
                    text = getString(t.nameRes)
                    textSize = 15f
                    setTextColor(Ui.TEXT)
                    setPadding(dp(10), 0, 0, 0)
                })
            })
        }
        dlg.show()
    }
}
