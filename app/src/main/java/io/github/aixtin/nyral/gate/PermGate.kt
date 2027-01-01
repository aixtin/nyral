package io.github.aixtin.nyral.gate

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tasks.NotifPerm
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.R

/**
 * 权限抽屉（2026-12-22 重新设计）：
 * - 干活时才要，按任务内容算缺项；格子里只摆官方名字 +「去授权」，不编说明、不摆图标、不摆已开启；
 * - 按数量自动排版：1 个说明式卡，2-4 个一行 2 个，5-8 个一行 3 个；
 * - 抽屉挂任务状态：点格子去系统设置，回来抽屉还在，代码现查，开好的格子消失；
 *   手动项无 API 读状态，回来先问「开好了吗」，点完成格子才消失，不自动算确认；
 *   全开完自动关、任务自动继续，没有「完成」按钮；
 * - 跳过只在缺的全是保障项时出现；取消 = 任务不要了；
 * - 拒绝打禁止标记：不再弹，模型同步知情；使用者在设置里打开后现查自动解除。
 */
@Suppress("TooManyFunctions") // 抽屉+标记+算缺项同属权限门禁一件事
object PermGate {

    enum class Kind { ALL_GRANTED, SKIPPED, CANCELLED }

    data class Outcome(
        val kind: Kind,
        /** 仍缺的（跳过/取消时）官方名字 */
        val missing: List<String> = emptyList(),
        /** 使用者已禁止、这次没弹的官方名字 */
        val forbidden: List<String> = emptyList()
    )

    private const val PREFS = "app_prefs"
    private const val KEY_FORBIDDEN = "perm_forbidden_ids"
    private const val KEY_MANUAL_DONE = "perm_manual_done_ids"

    /** 定时保障项：缺了可能迟到/被清/锁屏看不见，但任务本身能建。精确闹钟自授权，不进抽屉 */
    val TIMER_GUARD_IDS = listOf(
        "notification", "autostart", "battery", "background", "lockscreen", "popup"
    )

    fun columnsFor(count: Int): Int = when {
        count <= 1 -> 1
        count <= 4 -> 2
        else -> 3
    }

    // ===== 禁止标记 =====

    private fun idSet(ctx: Context, key: String): MutableSet<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun putIdSet(ctx: Context, key: String, set: Set<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(key, set).apply()
    }

    fun isForbidden(ctx: Context, id: String): Boolean = id in idSet(ctx, KEY_FORBIDDEN)

    fun markForbidden(ctx: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        putIdSet(ctx, KEY_FORBIDDEN, idSet(ctx, KEY_FORBIDDEN) + ids)
    }

    fun clearForbidden(ctx: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        putIdSet(ctx, KEY_FORBIDDEN, idSet(ctx, KEY_FORBIDDEN) - ids.toSet())
    }

    /** 代码现查：已开的自动解除禁止标记（使用者自己去设置里打开了） */
    fun syncGranted(act: Activity) {
        val opened = PermCatalog.build(act, rootGranted = -1)
            .filter { it.id.isNotEmpty() && !it.manual && runCatching { it.granted() }.getOrDefault(false) }
            .map { it.id }
        clearForbidden(act, opened)
    }

    private fun manualDone(ctx: Context): Set<String> = idSet(ctx, KEY_MANUAL_DONE)

    fun markManualDone(ctx: Context, id: String) {
        putIdSet(ctx, KEY_MANUAL_DONE, idSet(ctx, KEY_MANUAL_DONE) + id)
    }

    // ===== 按任务内容算缺项 =====

    /**
     * 任务内容 -> 功能项 id。只认明确信号，不猜：
     * 读/写手机文件 -> 所有文件访问；Python/脚本/Termux -> Termux；装应用 -> 安装未知应用。
     */
    fun functionalIdsFor(goal: String, allowKeys: Collection<String> = emptyList()): List<String> {
        val g = goal.lowercase()
        val keys = allowKeys.joinToString(" ").lowercase()
        val out = mutableListOf<String>()
        val fileWords = listOf(
            "文件", "下载目录", "download", "/storage/", "读取", "读一下", "查看目录",
            "文件夹", "保存到手机", "写入手机"
        )
        if (fileWords.any { g.contains(it) } || keys.contains("file") || keys.contains("workdir")) {
            out += "all_files"
        }
        val scriptWords = listOf("python", "termux", "脚本", "sh_run", "shell", "运行命令", "跑命令")
        if (scriptWords.any { g.contains(it) } || keys.contains("sh_run")) out += "termux"
        val installWords = listOf("安装", "装好", "装上", "装 qq", "装qq", "install", ".apk")
        if (installWords.any { g.contains(it) }) out += "install_unknown"
        return out
    }

    /** 一项现在算不算缺：不需要的、已开的、手动确认过的都不缺。状态永远现查，不靠记忆 */
    @Suppress("ReturnCount") // 不需要/手动/现查三条出口
    fun isMissing(ctx: Context, spec: PermSpec): Boolean {
        if (!runCatching { spec.required() }.getOrDefault(false)) return false
        if (spec.manual) return spec.id !in manualDone(ctx)
        return !runCatching { spec.granted() }.getOrDefault(false)
    }

    /**
     * 定时任务缺项 = 保障项 + 按内容算出的功能项，减去已开的、手动确认过的、使用者禁止的。
     * 返回 (要弹抽屉的, 已禁止没弹的)。
     */
    fun timerNeeds(
        act: Activity,
        goal: String,
        allowKeys: Collection<String> = emptyList()
    ): Pair<List<PermSpec>, List<PermSpec>> {
        syncGranted(act)
        val ids = (TIMER_GUARD_IDS + functionalIdsFor(goal, allowKeys)).distinct()
        val byId = PermCatalog.build(act, rootGranted = -1).associateBy { it.id }
        val missing = ids.mapNotNull { byId[it] }.filter { isMissing(act, it) }
        return missing.partition { !isForbidden(act, it.id) }
    }

    /** 单项缺项（通知/所有文件这类干活时要的）；已禁止返回空 + forbidden 名单 */
    @Suppress("ReturnCount") // 无此项/不缺/禁止/要弹
    fun singleNeed(act: Activity, id: String): Pair<List<PermSpec>, List<PermSpec>> {
        syncGranted(act)
        val spec = PermCatalog.build(act, rootGranted = -1).firstOrNull { it.id == id }
            ?: return emptyList<PermSpec>() to emptyList()
        if (!isMissing(act, spec)) return emptyList<PermSpec>() to emptyList()
        return if (isForbidden(act, id)) emptyList<PermSpec>() to listOf(spec)
        else listOf(spec) to emptyList()
    }

    // ===== 抽屉 =====

    /**
     * 主线程展示抽屉。specs 为空直接 ALL_GRANTED。
     * @param titleFor 标题随剩余数量变（多项时）；单项不用标题，摆名字卡
     * @param skipLabel 跳过按钮文案；null = 不给跳过（功能项缺着时调用方传 null 也行，
     *   抽屉内部还会再判：剩余有功能项就藏跳过）
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList", "ReturnCount")
    fun show(
        act: Activity,
        specs: List<PermSpec>,
        titleFor: (Int) -> String,
        skipLabel: String?,
        cancelLabel: String,
        forbiddenNames: List<String> = emptyList(),
        onResult: (Outcome) -> Unit
    ) {
        if (specs.isEmpty()) {
            onResult(Outcome(Kind.ALL_GRANTED, forbidden = forbiddenNames))
            return
        }
        if (act.isFinishing || act.isDestroyed) {
            onResult(Outcome(Kind.CANCELLED, specs.map { it.name }, forbiddenNames))
            return
        }
        // 权限授权中上岛: 小胶囊「去授权」, 展开写清等哪几项; 抽屉关即恢复阶段
        TaskService.updateWaiting(
            act,
            act.getString(R.string.ts_wait_perm, specs.joinToString("、") { it.name }),
            R.string.ts_short_granting
        )
        val visitedManual = mutableSetOf<String>()
        var pendingManual: PermSpec? = null
        var confirmingManual: PermSpec? = null
        var leftForManual = false
        var finished = false
        var lifecycle: Application.ActivityLifecycleCallbacks? = null
        var lastLeftIds = specs.map { it.id }

        val dlg = Dialog(act)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dlg.setCanceledOnTouchOutside(false)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(act, 20), Ui.dp(act, 14), Ui.dp(act, 20), Ui.dp(act, 20))
            background = GradientDrawable().apply {
                setColor(Ui.BG)
                val r = Ui.dp(act, 20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        // 顶部拖动条：与门禁面板同款
        box.addView(android.view.View(act).apply {
            background = Ui.rounded(Ui.DIVIDER, 2, act)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(act, 36), Ui.dp(act, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = Ui.dp(act, 12)
            }
        })
        val content = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        box.addView(content)
        dlg.setContentView(box)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT
        )
        dlg.window?.setGravity(Gravity.BOTTOM)
        dlg.window?.setDimAmount(0.35f)

        val handler = Handler(Looper.getMainLooper())
        lateinit var poll: Runnable

        fun remaining(): List<PermSpec> = specs.filter { spec ->
            when {
                spec.id in visitedManual -> false
                spec.manual -> spec.id !in manualDone(act)
                else -> !runCatching { spec.granted() }.getOrDefault(false)
            }
        }

        fun finish(kind: Kind) {
            if (finished) return
            finished = true
            handler.removeCallbacks(poll)
            lifecycle?.let {
                runCatching { act.application.unregisterActivityLifecycleCallbacks(it) }
            }
            val left = remaining()
            if (kind == Kind.CANCELLED) {
                // 拒绝打禁止标记：功能项与单项记仇，保障项不记（跳过/取消任务不等于禁权限）
                val toForbid = if (specs.size == 1) left.map { it.id }
                else left.filter { it.functional }.map { it.id }
                markForbidden(act, toForbid)
                if (left.any { it.id == "notification" }) NotifPerm.markAsked(act)
            }
            runCatching { dlg.dismiss() }
            TaskService.clearWaiting(act)
            onResult(Outcome(kind, left.map { it.name }, forbiddenNames))
        }

        fun requestSpec(spec: PermSpec) {
            if (spec.id == "notification") NotifPerm.markAsked(act)
            if (spec.manual) {
                pendingManual = spec
                leftForManual = false
            }
            runCatching { spec.request(act) }
        }

        fun cell(spec: PermSpec): TextView = TextView(act).apply {
            text = spec.name + "\n" + act.getString(R.string.perm_drawer_go)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Ui.TEXT)
            background = Ui.rounded(Ui.INPUT_BG, 14, act)
            setPadding(Ui.dp(act, 8), Ui.dp(act, 14), Ui.dp(act, 8), Ui.dp(act, 14))
            isClickable = true
            Ui.press(this)
            setOnClickListener { requestSpec(spec) }
        }

        fun render() {
            val left = remaining()
            if (left.isEmpty()) {
                finish(Kind.ALL_GRANTED)
                return
            }
            content.removeAllViews()
            // 手动项从设置回来先问是否完成：点「完成」格子才消失，点「没有」格子还在
            confirmingManual?.let { spec ->
                content.addView(TextView(act).apply {
                    text = act.getString(R.string.perm_drawer_manual_done_q, spec.name)
                    textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT)
                })
                content.addView(
                    Ui.primaryBtn(act, act.getString(R.string.perm_drawer_manual_done)) {
                        visitedManual += spec.id
                        markManualDone(act, spec.id)
                        confirmingManual = null
                        lastLeftIds = remaining().map { it.id }
                        render()
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 16) }
                )
                content.addView(
                    Ui.dialogCancelBtn(act, act.getString(R.string.perm_drawer_manual_not_yet)) {
                        confirmingManual = null
                        render()
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 8) }
                )
                return
            }
            if (left.size == 1 && specs.size == 1) {
                // 单个权限说明式卡：名字 + 来自这台设备，允许 / 以后再说，按钮贴内容
                val spec = left[0]
                content.addView(TextView(act).apply {
                    text = spec.name
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT)
                })
                content.addView(TextView(act).apply {
                    text = act.getString(R.string.perm_drawer_from_device)
                    textSize = 13f
                    setTextColor(Ui.SUB)
                    setPadding(0, Ui.dp(act, 4), 0, 0)
                })
                // 上岛开关: 第一次问通知时顺带查, 没开多一句引导+跳转, 话术不承诺
                if (spec.id == "notification" && Build.VERSION.SDK_INT >= 36 &&
                    !runCatching {
                        (act.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                            .canPostPromotedNotifications()
                    }.getOrDefault(true)
                ) {
                    content.addView(TextView(act).apply {
                        text = act.getString(R.string.perm_drawer_promoted_hint)
                        textSize = 13f
                        setTextColor(Ui.SUB)
                        setPadding(0, Ui.dp(act, 10), 0, 0)
                    })
                    content.addView(
                        Ui.dialogCancelBtn(act, act.getString(R.string.perm_drawer_promoted_go)) {
                            runCatching {
                                act.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, act.packageName)
                                )
                            }.onFailure {
                                runCatching {
                                    act.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, act.packageName)
                                    )
                                }
                            }
                        },
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = Ui.dp(act, 8) }
                    )
                }
                content.addView(
                    Ui.primaryBtn(act, act.getString(R.string.perm_drawer_allow)) {
                        requestSpec(spec)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 16) }
                )
                content.addView(
                    Ui.dialogCancelBtn(act, act.getString(R.string.perm_drawer_later)) {
                        finish(Kind.CANCELLED)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 8) }
                )
                return
            }
            content.addView(TextView(act).apply {
                text = titleFor(left.size)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT)
            })
            val cols = columnsFor(left.size)
            left.chunked(cols).forEach { rowSpecs ->
                val row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 8) }
                }
                rowSpecs.forEachIndexed { i, spec ->
                    row.addView(
                        cell(spec),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { if (i > 0) leftMargin = Ui.dp(act, 8) }
                    )
                }
                // 末行不满补空位，格子宽度不乱跳
                repeat(cols - rowSpecs.size) {
                    row.addView(
                        android.view.View(act),
                        LinearLayout.LayoutParams(0, 1, 1f)
                            .apply { leftMargin = Ui.dp(act, 8) }
                    )
                }
                content.addView(row)
            }
            // 跳过只在缺的全是保障项时出现；有功能项缺着，跳过等于建废任务，不给
            if (skipLabel != null && left.none { it.functional }) {
                content.addView(
                    Ui.primaryBtn(act, skipLabel) { finish(Kind.SKIPPED) },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = Ui.dp(act, 14) }
                )
            }
            content.addView(
                Ui.dialogCancelBtn(act, cancelLabel) { finish(Kind.CANCELLED) },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(act, 8) }
            )
        }

        // 手动项离开/返回检测走 Activity 生命周期：抽屉是 Dialog，Activity 本来就没有
        // 窗口焦点，hasWindowFocus 回来也永远是 false（2026-12-22 真机实锤询问不弹）。
        // 跳设置 -> onActivityPaused，返回 -> onActivityResumed，这时才问是否完成。
        lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(a: Activity) {
                if (a === act && pendingManual != null) leftForManual = true
            }

            override fun onActivityResumed(a: Activity) {
                val pm = pendingManual
                val backFromManual = a === act && leftForManual && !finished
                if (pm != null && backFromManual) {
                    confirmingManual = pm
                    pendingManual = null
                    leftForManual = false
                    render()
                }
            }

            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        }
        poll = Runnable {
            if (finished) return@Runnable
            val leftIds = remaining().map { it.id }
            if (confirmingManual == null && leftIds != lastLeftIds) {
                lastLeftIds = leftIds
                render()
            }
            if (!finished) handler.postDelayed(poll, 600L)
        }
        dlg.setOnCancelListener { finish(Kind.CANCELLED) }
        render()
        if (!finished) {
            lifecycle?.let { act.application.registerActivityLifecycleCallbacks(it) }
            dlg.show()
            handler.postDelayed(poll, 600L)
        }
    }

    /**
     * 阻塞版（工具线程调用）：模型挂起等抽屉结果，不超时、不编失败。
     * 使用者按停止（cancelRequested）才放行取消。无前台 Activity 时返回 CANCELLED 带缺项名。
     */
    @Suppress("ReturnCount", "LongParameterList") // 空/无前台/取消/结果
    fun blocking(
        context: Context,
        specs: List<PermSpec>,
        titleFor: (Int) -> String,
        skipLabel: String?,
        cancelLabel: String,
        forbiddenNames: List<String> = emptyList()
    ): Outcome {
        if (specs.isEmpty()) return Outcome(Kind.ALL_GRANTED, forbidden = forbiddenNames)
        val act = (context as? Activity) ?: SecurityUi.foregroundActivity()
        if (act == null || act.isFinishing || act.isDestroyed) {
            return Outcome(Kind.CANCELLED, specs.map { it.name }, forbiddenNames)
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<Outcome>()
        act.runOnUiThread {
            show(act, specs, titleFor, skipLabel, cancelLabel, forbiddenNames) { outcome ->
                ref.set(outcome)
                latch.countDown()
            }
        }
        while (true) {
            if (latch.await(200, TimeUnit.MILLISECONDS)) break
            if (LocalEngine.cancelRequested) {
                return Outcome(Kind.CANCELLED, specs.map { it.name }, forbiddenNames)
            }
        }
        return ref.get() ?: Outcome(Kind.CANCELLED, specs.map { it.name }, forbiddenNames)
    }

    /** 命令是不是在给自己开权限(pm grant / appops set 指向本包或特殊权限 op) */
    fun isSelfGrantCommand(script: String, pkg: String): Boolean {
        val t = script.lowercase()
        val grantLike = t.contains("pm grant") || t.contains("appops set") ||
            t.contains("cmd appops") || t.contains("pm set-permission")
        if (!grantLike) return false
        return t.contains(pkg.lowercase()) ||
            listOf("manage_external_storage", "system_alert_window", "request_install_packages",
                "post_notifications", "record_audio", "run_command").any { t.contains(it) }
    }

    /** 脚本里引用了工作目录外的共享存储路径(没所有文件访问时读不到, 还会假装空) */
    fun outsideStoragePaths(script: String, workDisplayPath: String): List<String> {
        val re = Regex("""/storage/emulated/0/[^\s'"\\;|&)]*""")
        return re.findAll(script).map { it.value.trimEnd('/', '.', ',') }
            .filter { it.isNotEmpty() && !it.startsWith(workDisplayPath.trimEnd('/')) }
            .distinct().toList()
    }

    /** 抽屉结果给模型的话：说清现状和下一步，不让模型传话、不让它绕 */
    fun outcomeNote(outcome: Outcome): String {
        val parts = mutableListOf<String>()
        if (outcome.kind == Kind.SKIPPED && outcome.missing.isNotEmpty()) {
            parts += "权限抽屉结果：使用者跳过了「${outcome.missing.joinToString("、")}」，" +
                "任务照常创建。不要再提醒使用者开这些，也不要绕路替代。"
        }
        if (outcome.forbidden.isNotEmpty()) {
            parts += "使用者已禁止「${outcome.forbidden.joinToString("、")}」权限，" +
                "不要再提、不要再弹、不要绕路；只有使用者明确说想重新授权时才重新申请。"
        }
        return if (parts.isEmpty()) "" else " " + parts.joinToString(" ")
    }
}
