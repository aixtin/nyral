package io.github.aixtin.nyral

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 定时任务保障检查单（2026-12-22）：引导页权限屏删除后，定时任务那 6 项改到
 * 第一次创建任务/提醒时再问。缺哪项列哪项，点一下直达对应设置页（复用
 * PermCatalog 的清单与跳转）；拒绝不拦人，任务照样能建，后果在文案里说清。
 * 只在首次创建时弹一次，之后去「设置 → 权限管理」补。
 */
object TimerPermCheck {
    private const val PREF_SHOWN = "timer_perm_check_shown"

    /** 定时保障组 + 通知里还没就绪的项（厂商手动项状态不可读，首次一并列出供确认；
     *  通知不在保障组，但提醒没通知等于白响，首次创建一并确认） */
    fun missing(act: Activity): List<PermSpec> {
        val all = PermCatalog.build(act, rootGranted = -1)
        val notif = all.firstOrNull { it.group == PermSpec.GROUP_BASE && it.required() && !it.granted() }
        val timer = all.filter { it.group == PermSpec.GROUP_TIMER && it.required() && (it.manual || !it.granted()) }
        return listOfNotNull(notif) + timer
    }

    /** 聊天里创建时给模型的话：缺项点名，让模型转告用户去哪补，不拦创建 */
    @Suppress("ReturnCount") // 无 Activity/不缺项/缺项 三条出口
    fun missingNote(context: Context): String {
        val act = context as? Activity ?: return ""
        val miss = missing(act).filter { !it.manual }
        if (miss.isEmpty()) return ""
        return "提醒一句：保障项还没开齐（${miss.joinToString("、") { it.name }}），" +
            "提醒可能迟到或被省电清掉。请告诉用户去「设置 → 权限管理」补开，任务本身已创建不受影响。"
    }

    /**
     * 首次创建前弹检查单；已弹过或一项不缺则直接放行。
     * @param onProceed 用户点继续（或无需检查）后回调，创建流程从这里往下走
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod") // 检查单一张弹窗: 文案+缺项列表+两按钮, 拆开反而看不清全貌
    fun maybeShow(act: Activity, onProceed: () -> Unit) {
        val prefs = act.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_SHOWN, false)) {
            onProceed()
            return
        }
        val miss = missing(act)
        if (miss.isEmpty()) {
            prefs.edit().putBoolean(PREF_SHOWN, true).apply()
            onProceed()
            return
        }
        prefs.edit().putBoolean(PREF_SHOWN, true).apply()
        val (dlg, box) = Ui.dialog(act, act.getString(R.string.timer_perm_check_title))
        box.addView(TextView(act).apply {
            text = act.getString(R.string.timer_perm_check_body)
            textSize = 13f
            setTextColor(Ui.SUB)
            setLineSpacing(Ui.dp(act, 3).toFloat(), 1f)
        })
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        miss.forEach { spec ->
            list.addView(LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(act, 14), Ui.dp(act, 12), Ui.dp(act, 14), Ui.dp(act, 12))
                background = Ui.rounded(Ui.INPUT_BG, 14, act)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(act, 8) }
                isClickable = true
                Ui.press(this)
                setOnClickListener {
                    // 检查单里点过通知项就算问过, 别换个入口再弹一次
                    if (spec.group == PermSpec.GROUP_BASE) NotifPerm.markAsked(act)
                    spec.request(act)
                }
                addView(LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(act).apply {
                        text = spec.name
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Ui.TEXT)
                    })
                    addView(TextView(act).apply {
                        text = spec.desc
                        textSize = 12f
                        setTextColor(Ui.SUB)
                        setPadding(0, Ui.dp(act, 2), 0, 0)
                    })
                })
                addView(TextView(act).apply {
                    text = act.getString(R.string.guide_perm_go)
                    textSize = 13f
                    setTextColor(Ui.PRIMARY)
                    setPadding(Ui.dp(act, 10), 0, 0, 0)
                })
            })
        }
        box.addView(
            ScrollView(act).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 320))
        )
        box.addView(Ui.primaryBtn(act, act.getString(R.string.timer_perm_check_continue)) {
            dlg.dismiss()
            onProceed()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(act, 14)
        })
        box.addView(Ui.dialogCancelBtn(act, act.getString(R.string.timer_perm_check_later)) {
            dlg.dismiss()
            onProceed()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(act, 10)
        })
        dlg.show()
    }
}
