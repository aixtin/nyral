package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
/** 流式行气泡盒入场: v8.7 去掉"上移+淡入"蹦出动画(用户反馈消息是'蹦'出来的), 直接显示 */
internal fun MainActivity.enterBubble(v: View) {
    v.post { v.alpha = 1f; v.translationY = 0f }
}

internal fun MainActivity.appendUser(content: String) {
    // 阶段4 时间标签: 首条消息或距上条消息 >=30 分钟时, 先插分组标签(appendUser 前 messages 已含本条)
    val last = messages.getOrNull(messages.size - 2)
    val ts = System.currentTimeMillis()
    if (last == null || ts - last.ts >= TIME_TAG_GAP) {
        // 稳定 id: 用消息时间戳 ms 作 rowId, 与重建公式一致, 全量重建后 DiffUtil 视为同一行不再"删+增"闪跳
        chatAdapter.add(ChatRow.TimeTag(ts, formatTimeTag(ts)))
    }
    // 稳定 id: 本条在 messages 中的索引(messages.add 在 appendUser 之后), 与重建公式一致;
    // fix4: 追底挂到 diff 提交后(onCommitted), itemCount 已是新值, 否则 skip 判断用旧值误跳过拉底
    chatAdapter.add(ChatRow.User(sessionBaseSeq + messages.size.toLong(), content, System.currentTimeMillis())) {
        scrollToBottom()   // 用户气泡照常拉底
    }
}

/** 一键到底按钮显隐: 正文阶段(未跟随)且可向下滚动时显示 */
internal fun MainActivity.updateJumpFab() {
    val fab = jumpFab ?: return
    // 09-24 定稿: AI 输出中隐藏(跟随=看打字动画不是读消息, 输出中滚到底只是瞄进度,
    // 无按钮语义); 仅静态显示"跳到最新", 点击一次性回底, 无跟随
    val show = !session.aiBusy && !session.contentFollow && chatRec.canScrollVertically(1)
    fab.visibility = if (show) View.VISIBLE else View.GONE
}

internal fun MainActivity.appendSys(content: String) {
    chatAdapter.add(ChatRow.Sys(nextTempRowId(), content)) { scrollToBottom(true) }
}

/** 温和错误卡(带重试): 流式出错入行, 取代原红字 Sys 行(2026-10-29) */
internal fun MainActivity.appendError(msg: String, detail: String = "") {
    chatAdapter.add(ChatRow.Error(nextTempRowId(), msg, detail)) { scrollToBottom(true) }
}

/** 新会话开场介绍卡片：首启/新建会话时展示（文案集中在 strings.xml 便于迭代，预留可进化接口） */
internal fun MainActivity.appendWelcomeIntro() {
    chatAdapter.add(ChatRow.Welcome(nextTempRowId())) { scrollToBottom() }
}



/**
 * 空会话欢迎区(2026-11-14 二版)。
 *
 * 空会话本身就是一个"整屏空态", 再套一层描边卡片会显得多余;
 * 这一版去掉卡片壳, 内容直接坐在聊天背景上、垂直居中, 与 APP 融为一体:
 *  - 一句标题 + 一行副标题, 只回答"这里能干嘛"
 *  - 三条起手式(只填充输入框, 不自动发送, 避免误触产生调用)
 *  - 门禁三档用分段控件, 选中态唯一
 * 介绍类内容已由引导页承担, 这里不再重复。
 */
internal fun MainActivity.welcomeCardView(): View {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(16), dp(24), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addView(LinearLayout(this@welcomeCardView).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@welcomeCardView).apply {
                text = "有什么可以帮你？"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@welcomeCardView).apply {
                text = "直接提问，或从下面挑一个开始"
                textSize = 13f
                setTextColor(Ui.SUB)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })

            // 起手式: 点击只填入输入框, 不直接发送
            listOf("帮我做一次手机体检", "创建一个每天 9 点的岗位", "总结一下最近的聊天").forEachIndexed { i, s ->
                addView(LinearLayout(this@welcomeCardView).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(dp(14), Ui.INPUT_BG)
                    setPadding(dp(Ui.SP3), dp(Ui.SP2) + dp(2), dp(Ui.SP3), dp(Ui.SP2) + dp(2))
                    isClickable = true
                    Ui.press(this)
                    setOnClickListener {
                        input.setText(s)
                        input.setSelection(input.text.length)
                        input.requestFocus()
                    }
                    addView(TextView(this@welcomeCardView).apply {
                        text = s
                        textSize = 14f
                        setTextColor(Ui.TEXT)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(TextView(this@welcomeCardView).apply {
                        text = "›"
                        textSize = 16f
                        setTextColor(Ui.SUB)
                        setPadding(dp(Ui.SP2), 0, 0, 0)
                    })
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (i == 0) dp(28) else dp(10)
                })
            }

            // ===== 危险操作门禁三档快捷切换(保留原逻辑, 视觉改分段控件) =====
            addView(TextView(this@welcomeCardView).apply {
                text = "危险操作门禁"
                textSize = 12f
                setTextColor(Ui.SUB)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(30)
            })
            val modeHint = TextView(this@welcomeCardView).apply {
                textSize = 11f
                setTextColor(Ui.SUB)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
            addView(modeHint)
            val modeBtns = LinkedHashMap<String, TextView>()
            var currentMode = SecurityConfig.dangerMode(this@welcomeCardView)
            fun refreshModeBtns() {
                modeBtns.forEach { (k, b) ->
                    val sel = k == currentMode
                    b.setTextColor(if (sel) Color.WHITE else Ui.SUB)
                    b.background = if (sel) rounded(dp(9), Ui.PRIMARY) else null
                }
                modeHint.text = when (currentMode) {
                    "strict" -> "每次危险操作都要你确认"
                    "auto" -> "低风险自动放行，高风险仍要确认"
                    else -> "全部放行，风险自负"
                }
            }
            // 其它入口(设置页/底栏弹窗)改档时, 同步刷新首屏分段控件选中态与说明
            welcomeGateRefresh = {
                currentMode = SecurityConfig.dangerMode(this@welcomeCardView)
                refreshModeBtns()
            }
            fun applyMode(m: String) {
                SecurityConfig.setDangerMode(this@welcomeCardView, m)
                SecurityConfig.audit(this@welcomeCardView, "security_mode", m, "ui_user", "welcome_card")
                currentMode = m
                refreshModeBtns()
            }
            addView(LinearLayout(this@welcomeCardView).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(dp(12), Ui.INPUT_BG)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                val modes = listOf("strict" to "严格", "auto" to "自动", "off" to "放行")
                modes.forEachIndexed { i, (key, label) ->
                    val b = TextView(this@welcomeCardView).apply {
                        text = label
                        textSize = 13f
                        gravity = Gravity.CENTER
                        isClickable = true
                        setPadding(0, dp(Ui.SP2), 0, dp(Ui.SP2))
                        Ui.press(this)
                        setOnClickListener {
                            if (key == currentMode) return@setOnClickListener
                            if (key == "off") {
                                SecurityUi.confirmDisableGate(this@welcomeCardView, onConfirm = { applyMode("off") })
                            } else {
                                applyMode(key)
                            }
                        }
                    }
                    modeBtns[key] = b
                    addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i > 0) leftMargin = dp(3)
                    })
                }
                refreshModeBtns()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

/** AI ask_user 澄清对话框: 标题+问题正文+候选选项按钮(全宽浅色), 可选自定义输入; 点外部/返回视为取消 */
internal fun MainActivity.showAskUserDialog(question: String, options: List<String>, allowCustom: Boolean, onPick: (String) -> Unit) {
    val picked = AtomicBoolean(false)
    val (dlg, box) = Ui.dialog(this, getString(R.string.ask_user_title), maxHeightRatio = 0.75)
    dlg.setOnDismissListener {
        if (!picked.get()) {
            picked.set(true)
            onPick(getString(R.string.ask_user_cancel))
        }
    }
    box.addView(Ui.dialogText(this, question))
    options.forEach { opt ->
        box.addView(TextView(this).apply {
            text = opt
            textSize = 15f
            gravity = Gravity.CENTER
            isClickable = true
            setTextColor(Ui.PRIMARY)
            background = Ui.rounded(Ui.PRIMARY_LIGHT, 12, this@showAskUserDialog)
            setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
            Ui.press(this)
            setOnClickListener {
                picked.set(true)
                dlg.dismiss()
                onPick(getString(R.string.ask_user_pick, opt))
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP2)
        })
    }
    if (allowCustom) {
        val edit = Ui.input(this, getString(R.string.ask_user_custom_hint))
        box.addView(edit)
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(Ui.SP3), 0, 0)
            addView(Ui.dialogCancelBtn(this@showAskUserDialog, getString(R.string.ask_user_submit), {
                val t = edit.text.toString().trim()
                if (t.isEmpty()) {
                    Toast.makeText(this@showAskUserDialog, getString(R.string.ask_user_empty), Toast.LENGTH_SHORT).show()
                    return@dialogCancelBtn
                }
                picked.set(true)
                dlg.dismiss()
                onPick(getString(R.string.ask_user_typed, t))
            }))
        })
    }
    dlg.show()
}
