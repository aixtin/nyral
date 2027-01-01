package io.github.aixtin.nyral.tasks

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.chip
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.fieldLabel
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.memory.saveSession
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.R

/**
 * 岗位编辑页(2026-11-14, 新建/编辑共用)。
 *
 * 为什么从弹窗改成全屏页: 目标是一段多行提示词, 在 0.8 屏弹窗里写会被键盘和滚动条反复挤压。
 * 时间输入也彻底去掉手填 cron —— 使用者只需要选一个时刻, 剩下的"每天 HH:mm"由页面拼,
 * 格式错误从"使用者要学语法"变成"不可能输错"。
 */
class TimerTaskEditActivity : Activity() {

    private var taskId: Long = -1L
    private lateinit var db: TimerTaskDb
    private var existing: TimerTaskDb.Task? = null

    private lateinit var nameEt: EditText
    private lateinit var goalEt: EditText
    private lateinit var timeValue: TextView
    private lateinit var allowValue: TextView
    private lateinit var saveBtn: TextView
    private val chips = mutableListOf<Pair<TextView, Int>>() // (chip, 分钟数)

    private var hh = 9
    private var mm = 0
    /** 一次性任务的日期分量(2026-12-21), null 表示每日重复。编辑页不能把提醒悄悄改成每天响 */
    private var onceYmd: IntArray? = null
    private var allowTools = ""
    // 返回键: targetSdk 35+ 起系统改走 OnBackInvokedCallback, onBackPressed 不再被调用
    private var backCallback: OnBackInvokedCallback? = null
    private var timeLabel: TextView? = null

    // 进入页面时的快照: 返回时用它判断有没有未保存的修改
    private var initName = ""
    private var initGoal = ""
    private var initHh = 9
    private var initMm = 0
    private var initAllow = ""
    private var initOnce: String? = null

    private val presets = listOf(7 * 60, 9 * 60, 12 * 60, 21 * 60)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { confirmExit() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        Ui.statusBar(this)
        ApiConfig.init(this)
        MemoryApiConfig.init(this)
        ModeConfig.init(this)
        db = TimerTaskDb(this)
        taskId = intent.getLongExtra("task_id", -1L)
        existing = if (taskId > 0L) db.get(taskId) else null
        existing?.let {
            allowTools = it.allowTools
            TimerScheduler.hhmmOf(it.cronDesc)?.let { hm -> hh = hm.first; mm = hm.second }
            TimerScheduler.onceParts(it.cronDesc)?.let { v ->
                onceYmd = intArrayOf(v[0], v[1], v[2]); hh = v[3]; mm = v[4]
            }
        }
        initName = existing?.name.orEmpty()
        initGoal = existing?.goal.orEmpty()
        initHh = hh
        initMm = mm
        initAllow = allowTools
        initOnce = onceYmd?.joinToString("-")

        val page = Ui.pageRoot(this)
        // 尾随 lambda 会绑定到最后一个参数 right, 返回动作必须用命名参数
        page.addView(Ui.titleBar(this, if (existing == null) getString(R.string.timer_edit_new) else getString(R.string.timer_edit_title), onBack = { confirmExit() }))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }

        // 名称
        content.addView(Ui.fieldLabel(this, getString(R.string.timer_field_name)))
        nameEt = Ui.input(this, getString(R.string.timer_name_hint)).apply {
            setSingleLine(true)
            setText(existing?.name.orEmpty())
        }
        content.addView(nameEt)

        // 目标
        content.addView(Ui.fieldLabel(this, getString(R.string.timer_field_goal)))
        goalEt = Ui.input(this, getString(R.string.timer_goal_hint)).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            setText(existing?.goal.orEmpty())
        }
        content.addView(goalEt, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 执行时间: 整行点击 TimePicker + 常用时刻胶囊
        content.addView(Ui.fieldLabel(this, getString(R.string.timer_field_time)))
        content.addView(Ui.card(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            Ui.press(this)
            setOnClickListener { pickTime() }
            addView(LinearLayout(this@TimerTaskEditActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Ui.itemTitle(this@TimerTaskEditActivity,
                    onceYmd?.let { String.format(java.util.Locale.US, "一次 %04d-%02d-%02d", it[0], it[1], it[2]) }
                        ?: getString(R.string.timer_daily)).apply { textSize = 13f; timeLabel = this })
                timeValue = TextView(this@TimerTaskEditActivity).apply {
                    textSize = 20f
                    setTextColor(Ui.PRIMARY)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(2), 0, 0)
                }
                addView(timeValue)
            })
            addView(Ui.arrow(this@TimerTaskEditActivity))
        })
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
            presets.forEach { minutes ->
                val chip = TextView(this@TimerTaskEditActivity).apply {
                    text = String.format("%02d:%02d", minutes / 60, minutes % 60)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(7), dp(14), dp(7))
                    isClickable = true
                    Ui.press(this)
                    setOnClickListener {
                        hh = minutes / 60
                        mm = minutes % 60
                        updateTimeUi()
                    }
                }
                chips.add(chip to minutes)
                addView(chip, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(8)
                })
            }
        })

        // 能力授权
        content.addView(Ui.fieldLabel(this, getString(R.string.allow_title)))
        content.addView(Ui.card(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                TimerTaskUi.allowDialog(this@TimerTaskEditActivity, getString(R.string.allow_title), TimerTaskUi.allowKeys(allowTools)) { s ->
                    allowTools = s
                    allowValue.text = TimerTaskUi.allowLabel(this@TimerTaskEditActivity, s)
                }
            }
            addView(LinearLayout(this@TimerTaskEditActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Ui.itemTitle(this@TimerTaskEditActivity, getString(R.string.timer_preauth)).apply { textSize = 14f })
                allowValue = TextView(this@TimerTaskEditActivity).apply {
                    textSize = 12f
                    setTextColor(Ui.SUB)
                    setPadding(0, dp(3), 0, 0)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                addView(allowValue)
            })
            addView(Ui.arrow(this@TimerTaskEditActivity))
        })

        page.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部主按钮: 名称/目标为空时置灰不可点
        saveBtn = Ui.primaryBtn(this, if (existing == null) getString(R.string.timer_create) else getString(R.string.menu_save)) { save() }
        page.addView(LinearLayout(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(14))
            setBackgroundColor(Ui.SURFACE)
            addView(saveBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        setContentView(page)

        updateTimeUi()
        allowValue.text = TimerTaskUi.allowLabel(this, allowTools)
        listOf(nameEt, goalEt).forEach { et ->
            et.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateSaveState()
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        updateSaveState()
    }

    private fun updateSaveState() {
        val ready = nameEt.text.toString().trim().isNotEmpty() && goalEt.text.toString().trim().isNotEmpty()
        saveBtn.isEnabled = ready
        saveBtn.alpha = if (ready) 1f else 0.45f
    }

    /** 有没有未保存的修改(名称/目标按去空格后比较) */
    private fun hasChanges(): Boolean =
        nameEt.text.toString().trim() != initName ||
            goalEt.text.toString().trim() != initGoal ||
            hh != initHh || mm != initMm || allowTools != initAllow ||
            onceYmd?.joinToString("-") != initOnce

    /** 返回前拦截: 有改动才确认, 没改动直接退出(别让使用者多点一次) */
    private fun confirmExit() {
        if (!hasChanges()) {
            finish()
            return
        }
        val (dlg, box) = Ui.dialog(this, getString(R.string.timer_discard_title))
        box.addView(Ui.dialogText(this, getString(R.string.timer_discard_msg)))
        box.addView(Ui.primaryBtn(this, getString(R.string.timer_keep_editing)) { dlg.dismiss() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        box.addView(Ui.dangerBtn(this, getString(R.string.timer_discard)) {
            dlg.dismiss()
            finish()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        dlg.show()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
    }

    // API 33 以下仍由系统回调此方法; 33+ 已注册 OnBackInvokedCallback, 这里只作低版本兜底
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        confirmExit()
    }

    private fun updateTimeUi() {
        timeValue.text = String.format("%02d:%02d", hh, mm)
        val cur = hh * 60 + mm
        chips.forEach { (tv, minutes) -> Ui.chip(tv, minutes == cur, this) }
    }

    private fun pickTime() {
        val ymd = onceYmd
        if (ymd != null) {
            // 一次性先选日期再选钟点, 两步都走现有弹窗底座
            val (ddlg, dbox) = Ui.dialog(this, getString(R.string.timer_pick_time))
            val dpv = android.widget.DatePicker(this).apply {
                init(ymd[0], ymd[1] - 1, ymd[2], null)
            }
            dbox.addView(dpv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            dbox.addView(Ui.primaryBtn(this, getString(R.string.btn_ok)) {
                onceYmd = intArrayOf(dpv.year, dpv.month + 1, dpv.dayOfMonth)
                timeLabel?.text = String.format(java.util.Locale.US, "一次 %04d-%02d-%02d", dpv.year, dpv.month + 1, dpv.dayOfMonth)
                ddlg.dismiss()
                pickClock()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
            ddlg.show()
            return
        }
        pickClock()
    }

    private fun pickClock() {
        val (dlg, box) = Ui.dialog(this, getString(R.string.timer_pick_time))
        val tp = TimePicker(this).apply {
            setIs24HourView(true)
            hour = hh
            minute = mm
        }
        box.addView(tp, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(Ui.primaryBtn(this, getString(R.string.btn_ok)) {
            hh = tp.hour
            mm = tp.minute
            dlg.dismiss()
            updateTimeUi()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        dlg.show()
    }

    private fun save() {
        val name = nameEt.text.toString().trim()
        val goal = goalEt.text.toString().trim()
        if (name.isEmpty() || goal.isEmpty()) return
        val cron = onceYmd?.let {
            String.format(java.util.Locale.US, "一次 %04d-%02d-%02d %02d:%02d", it[0], it[1], it[2], hh, mm)
        } ?: String.format(getString(R.string.timer_daily_time), hh, mm)
        val old = existing
        if (old == null) {
            // 每个岗位创建即绑定一个专属会话
            val id = db.insert(name, goal, cron, allowTools)
            val sessionId = MemoryDb(this).saveSession(name, emptyList(), kind = MemoryDb.KIND_TIMER)
            db.bindSession(id, sessionId)
            TimerScheduler.schedule(this, id, cron)
            SecurityConfig.audit(this, "timer_task_register", "$name / $goal", "ui_user", "timer_task")
            Toast.makeText(this, getString(R.string.timer_created, name), Toast.LENGTH_SHORT).show()
        } else {
            db.update(old.id, name, goal, cron, allowTools)
            // 停用的岗位只改配置, 不重排闹钟; 启用中的按新时刻重排
            if (old.enabled) TimerScheduler.schedule(this, old.id, cron)
            SecurityConfig.audit(this, "timer_task_update", "${old.name}(id=${old.id}) -> $name / $cron", "ui_user", "timer_task")
            Toast.makeText(this, getString(R.string.timer_saved), Toast.LENGTH_SHORT).show()
        }
        // 改到过去的一次性不躺着: 立刻走补跑
        if (TimerScheduler.onceAt(cron)?.let { it <= System.currentTimeMillis() } == true) {
            TimerRecovery.sweepCatchUpAsync(this, "once_edited_due")
        }
        TimerKeepAliveService.ensure(this)
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
