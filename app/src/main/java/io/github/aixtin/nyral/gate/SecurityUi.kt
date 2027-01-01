package io.github.aixtin.nyral.gate

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.tools.ToolIntent
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.bubble

/**
 * 危险工具硬门禁确认桥 v3(2026-10-04):
 * - 三档决策在 SecurityConfig.needsConfirm, 本对象只负责"确认通道 + 并发队列"
 * - 前台通道: 消息流气泡确认(每申请独立气泡, 队列 FIFO 排队延伸, ✔/✘ 决策后留态)
 * - 后台通道: 系统通知(允许/拒绝两个 Action, PendingIntent FLAG_IMMUTABLE, 2 分钟超时自动拒绝)
 * - 并发: 多条申请同时命中时排队, 各自独立 latch, 决策后各自放行/拒绝
 */
object SecurityUi {
    @Volatile
    private var activity: Activity? = null

    data class PendingRequest(
        val requestId: String,
        val code: Int,
        val tool: String,
        val arg: String,
        val display: String?,
        val risk: SecurityConfig.RiskLevel,
        val channel: String,            // "bubble" / "notification"
        val latch: CountDownLatch,
        val result: AtomicReference<Boolean?>,
        val deadlineMs: Long,
        // ===== 弹窗底座泛化(2026-10-13): 共用底座 + 不同壳 =====
        val template: String = "tool_exec",   // tool_exec / task_create / question / confirm / raw
        val title: String? = null,            // 弹窗标题, null 用默认"安全确认"
        val body: String? = null,             // 结构化正文(按 template 渲染), null 用默认工具摘要
        val allowLabel: String = "",
        val rejectLabel: String = "",
        // 决策回调: 非空时替代默认 grantTicket(如 task_create 壳做打包授权入库); 允许/拒绝/超时均收到结果
        val decision: ((Boolean) -> Unit)? = null,
        // ===== question 壳(2026-12-06 合并 ask_user): 选项点选 + 可选自定义输入 =====
        val options: List<String> = emptyList(),
        val allowCustom: Boolean = false,
        // 文本决策回调: question 壳专用, decideText 触发, 不进审计
        val textResult: ((String) -> Unit)? = null,
        // 她自报的这一步人话标题(2026-12-28): 门禁先说清想干啥, 再亮命令原文
        val intent: String = ""
    ) {
        @Volatile var status: String = "PENDING"  // PENDING / ALLOWED / REJECTED / TIMEOUT
    }

    private val queue = ConcurrentLinkedQueue<PendingRequest>()
    private val pending = ConcurrentHashMap<String, PendingRequest>()
    private val counter = AtomicLong(0)

    /** R3-2(2026-10-04): 通知通道 PendingIntent 唯一自增 requestCode(替代 requestId.hashCode(), 杜绝并发碰撞) */
    private val piSeq = AtomicInteger(1)

    /** 主界面回调: 队列增删/状态变化时通知(消息流气泡行刷新 + 聊天区背景微暗) */
    @Volatile
    var onQueueChanged: ((List<PendingRequest>) -> Unit)? = null

    private const val CHANNEL_ID = "nyral_security_confirm"
    private const val REQUEST_TIMEOUT_MS = 2 * 60 * 1000L

    @JvmStatic
    fun register(act: Activity) { activity = act }

    @JvmStatic
    fun unregister(act: Activity? = null) { if (act == null || activity === act) activity = null }

    /** question 壳前置判断: 前台有界面才走底部面板, 否则调用方降级为文本回注 */
    @JvmStatic
    fun hasForeground(): Boolean = activity != null

    /** 前台 Activity（权限抽屉等共用底座借它展示）；无前台返回 null */
    @JvmStatic
    fun foregroundActivity(): Activity? = activity

    fun snapshot(): List<PendingRequest> = queue.toList()

    /**
     * 通用确认申请(2026-10-13 弹窗底座泛化):
     * 共用确认队列/通道/超时, 按 template 决定壳渲染; decision 回调可替代默认票据签发。
     * 返回: true=使用者允许; false=使用者拒绝/超时自动拒绝; null=无可用通道(主线程调用)。
     */
    @JvmStatic
    fun request(
        ctx: Context,
        tool: String,
        arg: String,
        risk: SecurityConfig.RiskLevel,
        display: String? = null,
        template: String = "tool_exec",
        title: String? = null,
        body: String? = null,
        allowLabel: String = "",
        rejectLabel: String = "",
        decision: ((Boolean) -> Unit)? = null,
        options: List<String> = emptyList(),
        allowCustom: Boolean = false,
        textResult: ((String) -> Unit)? = null
    ): Boolean? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val req = PendingRequest(
            requestId = "${System.currentTimeMillis()}_${counter.incrementAndGet()}",
            code = piSeq.getAndIncrement(),
            tool = tool, arg = arg, display = display, risk = risk,
            channel = if (activity != null) "bubble" else "notification",
            latch = CountDownLatch(1),
            result = AtomicReference(null),
            deadlineMs = System.currentTimeMillis() + REQUEST_TIMEOUT_MS,
            template = template, title = title, body = body,
            allowLabel = allowLabel, rejectLabel = rejectLabel, decision = decision,
            options = options, allowCustom = allowCustom, textResult = textResult,
            intent = if (template == "tool_exec") ToolIntent.currentTitle() else ""
        )
        pending[req.requestId] = req
        queue.add(req)
        if (req.channel == "bubble") {
            notifyQueueChanged()
        } else {
            postNotification(ctx, req)
        }
        // 门禁中上岛: 小胶囊「待确认」, 展开写清等什么, 已等时长走 chronometer;
        // 岛上按钮只能回应用确认, 不能直接批准。决策/超时后恢复阶段。
        TaskService.updateWaiting(
            ctx,
            when {
                template == "question" -> ctx.getString(R.string.ts_wait_question)
                // 胶囊明说哪一步在等确认(2026-12-28): 意图标题 + 等你确认
                req.intent.isNotBlank() ->
                    req.intent + " · " + ctx.getString(R.string.tool_waiting_confirm)
                else -> ctx.getString(R.string.ts_wait_gate)
            }
        )
        // 等待决策: 使用者点 ✔/✘ (decide 触发 countDown) 或 2 分钟超时
        val done = try {
            req.latch.await(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            TaskService.clearWaiting(ctx)
        }
        if (req.channel == "notification") cancelNotification(ctx, req)
        if (!done) {
            req.status = "TIMEOUT"
            req.result.set(false)
            req.decision?.invoke(false)
            SecurityConfig.audit(ctx, req.tool, req.arg, "timeout", req.channel)
            pending.remove(req.requestId)
            queue.remove(req)
            notifyQueueChanged()
        }
        return req.result.get()
    }

    /**
     * 工具执行确认快捷入口(兼容 v3 原有 5 个调用点, 零改动):
     * 即 tool_exec 壳, 默认标题/摘要/票据签发。
     */
    @JvmStatic
    fun requestConfirm(ctx: Context, name: String, arg: String, risk: SecurityConfig.RiskLevel, display: String? = null): Boolean? {
        return request(ctx, tool = name, arg = arg, risk = risk, display = display, template = "tool_exec")
    }

    /** 使用者决策入口(气泡 ✔/✘ 按钮、通知 Action 回调; 任意线程可调) */
    @JvmStatic
    fun decide(ctx: Context, requestId: String, allowed: Boolean) {
        val req = pending[requestId] ?: return
        req.status = if (allowed) "ALLOWED" else "REJECTED"
        // 底座泛化: 有自定义决策回调(如 task_create 壳打包授权入库)时替代默认票据签发
        if (req.decision != null) {
            req.decision.invoke(allowed)
        } else if (allowed) {
            SecurityConfig.grantTicket(req.tool, req.arg)
        }
        SecurityConfig.audit(ctx, req.tool, req.arg, if (allowed) "user" else "rejected", req.channel)
        req.result.set(allowed)
        req.latch.countDown()
        pending.remove(requestId)
        queue.remove(req)
        if (req.channel == "notification") cancelNotification(ctx, req)
        notifyQueueChanged()
    }

    /**
     * question 壳文本决策入口(2026-12-06 合并 ask_user):
     * 等价 decide(allowed=true) 但不签票据不进审计, 结果经 textResult 回传给阻塞中的调用方。
     */
    @JvmStatic
    fun decideText(requestId: String, text: String) {
        val req = pending[requestId] ?: return
        req.status = "ALLOWED"
        req.textResult?.invoke(text)
        req.result.set(true)
        req.latch.countDown()
        pending.remove(requestId)
        queue.remove(req)
        notifyQueueChanged()
    }

    private fun notifyQueueChanged() {
        onQueueChanged?.invoke(snapshot())
        GateGlobal.onQueueChanged()
    }

    // ===== 后台通知通道 =====
    private fun postNotification(ctx: Context, req: PendingRequest) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, ctx.getString(R.string.notif_channel_security), NotificationManager.IMPORTANCE_HIGH))

        val allow = Intent(ctx, SecurityConfirmReceiver::class.java)
            .setAction(SecurityConfirmReceiver.ACTION_ALLOW)
            .putExtra("requestId", req.requestId)
        val reject = Intent(ctx, SecurityConfirmReceiver::class.java)
            .setAction(SecurityConfirmReceiver.ACTION_REJECT)
            .putExtra("requestId", req.requestId)
        // R3-2(2026-10-04): 每个 Action 独立自增 requestCode, 避免 hashCode 碰撞致旧通知批准新操作
        val codeAllow = piSeq.getAndIncrement()
        val codeReject = piSeq.getAndIncrement()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val piAllow = PendingIntent.getBroadcast(ctx, codeAllow, allow, flags)
        val piReject = PendingIntent.getBroadcast(ctx, codeReject, reject, flags)
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(req.title ?: ctx.getString(R.string.sec_notif_title))
            .setContentText(ctx.getString(R.string.sec_notif_text, req.tool))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                req.body ?: ((if (req.intent.isNotBlank()) req.intent + "\n" else "") +
                    ctx.getString(R.string.sec_notif_body, req.tool, (req.display ?: req.arg).take(300)))))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setOngoing(true)
            .addAction(0, req.allowLabel.ifBlank { ctx.getString(R.string.req_allow) }, piAllow)
            .addAction(0, req.rejectLabel.ifBlank { ctx.getString(R.string.req_reject) }, piReject)
            .build()
        nm.notify(req.code, n)
    }

    private fun cancelNotification(ctx: Context, req: PendingRequest) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(req.code)
    }
    /** 放行档二次确认(2026-10-04): 安全中心与欢迎卡片共用, Ui.dialog 主题弹窗替代原始 AlertDialog */
    @JvmStatic
    fun confirmDisableGate(a: Activity, onConfirm: () -> Unit, onCancel: () -> Unit = {}) {
        val (dlg, box) = Ui.dialog(a, a.getString(R.string.sec_gate_off_title))
        dlg.setCancelable(false)
        dlg.setCanceledOnTouchOutside(false)
        box.addView(Ui.dialogText(a,
            a.getString(R.string.sec_off_warn)))
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(a, 14), 0, 0)
            addView(Ui.dialogCancelBtn(a, a.getString(R.string.btn_cancel)) { dlg.dismiss(); onCancel() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(a).apply {
                text = a.getString(R.string.sec_confirm_off)
                textSize = 15f
                gravity = Gravity.CENTER
                isClickable = true
                setTextColor(Color.WHITE)
                background = Ui.rounded(Ui.PRIMARY, 14, a)
                setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12))
                Ui.press(this)
                setOnClickListener { dlg.dismiss(); onConfirm() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = Ui.dp(a, 10)
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dlg.show()
    }
}

