package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi

/**
 * 门禁/询问底部确认面板(2026-12-06 改版):
 * - PENDING 申请从底部滑入(遮罩+面板一体), 大按钮决策, 拇指友好且不会错过;
 * - 决策后面板收起, 聊天流不再插确认卡(决策留痕统一走审计页, SecurityConfig.audit 全量记录);
 * - 多条申请 FIFO 排队, 面板始终展示队首 PENDING, 决策后自动切换下一条或收起;
 * - 遮罩点击不关闭: 必须显式决策, 2 分钟超时由 SecurityUi 兜底自动拒绝;
 * - question 壳(2026-12-06 合并 ask_user): 问题+选项点选+可选自定义输入, 文本决策不进审计。
 */
internal fun MainActivity.ensureSecuritySheetHost() {
    if (securitySheetHost != null) return
    val host = FrameLayout(this).apply {
        visibility = View.GONE
        // 层级抄底(2026-12-07): 宿主必须自带 Z——elevation 只在兄弟节点间比较, 子层(面板 8dp)
        // 抬不过父层兄弟(字幕条/输入栏 6dp, 且字幕条后挂必在上)。7dp = 盖过字幕条/输入栏(6dp),
        // 仍低于侧边抽屉(8dp), 保持"抽屉打开时面板被盖住"的原约定
        elevation = dp(7).toFloat()
    }
    // 挂 root 最上层(main 之后): 盖住消息区+输入栏, 但低于后加的抽屉(抽屉打开时面板被盖住, 合理)
    root.addView(host, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    securitySheetHost = host
}

/** 队列同步入口: 有 PENDING 就展示队首, 没有就收起 */
internal fun MainActivity.syncSecuritySheet(list: List<SecurityUi.PendingRequest>) {
    val host = securitySheetHost ?: return
    val req = list.firstOrNull { it.status == "PENDING" }
    if (req == null) {
        hideSecuritySheet()
        return
    }
    // 同一条申请已在展示中: 不重建(避免决策按钮被动画打断);
    // host 被旧收起动画误清(childCount<2)时不算在展示, 必须重建, 否则岛待确认却无抽屉卡死
    if (securitySheetReqId == req.requestId && host.visibility == View.VISIBLE &&
        host.childCount >= 2) return
    showSecuritySheet(req)
}

private fun MainActivity.showSecuritySheet(req: SecurityUi.PendingRequest) {
    val host = securitySheetHost ?: return
    securitySheetReqId = req.requestId
    cancelSheetAnimations(host)
    host.removeAllViews()
    host.visibility = View.VISIBLE
    // 遮罩: 点击不关闭(必须决策), 只做视觉聚焦
    val dim = View(this).apply { setBackgroundColor(Color.argb(110, 15, 15, 20)) }
    host.addView(dim, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    val sheet = buildSecuritySheet(req)
    host.addView(sheet, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    // 滑入: 先压到屏外一帧, 再弹起(Decelerate 收尾, 与全局动效手感一致)
    sheet.translationY = dp(480).toFloat()
    dim.alpha = 0f
    sheet.post {
        // 已被决策收起/被下一条顶替时, 迟到的滑入动画不得把旧面板顶回来
        if (securitySheetReqId != req.requestId) return@post
        sheet.animate().translationY(0f).setDuration(240L)
            .setInterpolator(DecelerateInterpolator(1.2f)).start()
        dim.animate().alpha(1f).setDuration(200L).start()
    }
    // 键盘避让(2026-12-06 抄底收口): 浮层只注册, 位移由 FloatingIme 统一驱动
    // (见 MainActivityFloatingIme + MainActivityKeyboardInsets), 键盘收起自动回落
    FloatingIme.register(sheet)
}

/** 取消宿主内旧面板/遮罩动画: 连续门禁时旧收起动画的结束回调不得误清新抽屉 */
private fun cancelSheetAnimations(host: FrameLayout) {
    for (i in 0 until host.childCount) host.getChildAt(i).animate().cancel()
}

internal fun MainActivity.hideSecuritySheet() {
    val host = securitySheetHost ?: return
    securitySheetReqId = null
    if (host.childCount > 1) FloatingIme.unregister(host.getChildAt(1))
    if (host.visibility == View.GONE || host.childCount < 2) {
        host.visibility = View.GONE
        host.removeAllViews()
        return
    }
    val sheet = host.getChildAt(1)
    val dim = host.getChildAt(0)
    sheet.animate().translationY(sheet.height.toFloat()).setDuration(200L)
        .setInterpolator(DecelerateInterpolator()).withEndAction {
            // 竞态守卫(2026-12-22): 收起动画 200ms 内下一个门禁已展示新抽屉时,
            // 旧动画结束回调只收自己这一张, 不得把新抽屉清掉(否则岛待确认、无抽屉卡死)
            if (securitySheetReqId == null && host.childCount >= 2 &&
                host.getChildAt(1) === sheet) {
                host.visibility = View.GONE
                host.removeAllViews()
            }
        }.start()
    dim.animate().alpha(0f).setDuration(180L).start()
}

private fun MainActivity.buildSecuritySheet(req: SecurityUi.PendingRequest): View {
    val isQuestion = req.template == "question"
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            val r = dp(20).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP5), dp(Ui.SP5))
        elevation = dp(8).toFloat()
    }
    // 顶部拖动条: 视觉暗示"这是从底部上来的层"
    sheet.addView(View(this).apply {
        background = Ui.rounded(Ui.DIVIDER, 2, this@buildSecuritySheet)
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(Ui.SP3)
        }
    })
    // 标题行: 标题 + 风险档徽标(question 壳不标风险)
    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    head.addView(TextView(this).apply {
        text = req.title ?: getString(R.string.security_confirm_title)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    if (!isQuestion) head.addView(securityRiskBadge(req.risk))
    sheet.addView(head)
    // 她想干啥(2026-12-28): 人话标题在工具名和命令原文前面, 使用者先懂目的再核命令
    if (req.template == "tool_exec" && req.intent.isNotBlank()) {
        sheet.addView(TextView(this).apply {
            text = req.intent
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(0, dp(Ui.SP2), 0, 0)
        })
    }
    // 工具名(tool_exec 壳显示; 泛化壳标题已表意, 不重复)
    if (req.template == "tool_exec") {
        sheet.addView(TextView(this).apply {
            text = getString(R.string.security_tool, req.tool)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(0, dp(Ui.SP2), 0, 0)
        })
    }
    // 可滚动内容区: 门禁=参数摘要; 询问=问题+选项+可选自定义输入
    val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (isQuestion) {
        content.addView(TextView(this).apply {
            textSize = 14f
            setTextColor(Ui.TEXT)
            text = req.body ?: req.arg
            setPadding(0, dp(Ui.SP2), 0, 0)
        })
        req.options.forEach { opt ->
            content.addView(TextView(this).apply {
                text = opt
                textSize = 15f
                gravity = Gravity.CENTER
                isClickable = true
                setTextColor(Ui.PRIMARY)
                background = Ui.rounded(Ui.PRIMARY_LIGHT, 12, this@buildSecuritySheet)
                setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
                Ui.press(this)
                setOnClickListener {
                    SecurityUi.decideText(req.requestId,
                        getString(R.string.ask_user_pick, opt))
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(Ui.SP2)
            })
        }
        if (req.allowCustom) {
            val edit = Ui.input(this, getString(R.string.ask_user_custom_hint))
            content.addView(edit, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(Ui.SP2)
            })
            content.addView(TextView(this).apply {
                text = getString(R.string.ask_user_submit)
                textSize = 15f
                gravity = Gravity.CENTER
                isClickable = true
                setTextColor(Color.WHITE)
                background = Ui.rounded(Ui.PRIMARY, 12, this@buildSecuritySheet)
                setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
                Ui.press(this)
                setOnClickListener {
                    val t = edit.text.toString().trim()
                    if (t.isEmpty()) {
                        Toast.makeText(this@buildSecuritySheet,
                            getString(R.string.ask_user_empty), Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    SecurityUi.decideText(req.requestId,
                        getString(R.string.ask_user_typed, t))
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(Ui.SP2)
            })
        }
        // 取消作答: 等价原对话框 dismiss, 文本回注"使用者取消"
        content.addView(TextView(this).apply {
            text = getString(R.string.ask_user_cancel)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.SUB)
            setPadding(0, dp(Ui.SP3), 0, 0)
            Ui.press(this)
            setOnClickListener {
                SecurityUi.decideText(req.requestId,
                    getString(R.string.ask_user_cancel))
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    } else {
        // 参数摘要: 限高 40% 屏高, 防超长参数把按钮顶出屏
        val argText = when {
            req.template != "tool_exec" && !req.body.isNullOrBlank() -> req.body!!
            else -> (req.display ?: req.arg).trim().ifBlank { getString(R.string.sheet_no_args) }
        }
        content.addView(TextView(this).apply {
            textSize = 13f
            setTextColor(Ui.SUB)
            setLineSpacing(dp(2).toFloat(), 1f)
            text = argText
        })
    }
    val argLp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP2)
        bottomMargin = dp(Ui.SP4)
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(content)
    }
    // 高度自适应: 内容多高面板就多高, 超过 70% 屏高才内部滚动(选项多/带输入框时不再被压扁)
    scroll.post {
        val maxH = (root.height * 0.7f).toInt()
        argLp.height = if (content.height > maxH) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
        scroll.layoutParams = argLp
    }
    sheet.addView(scroll, argLp)
    // 决策按钮: 仅门禁壳(允许/拒绝); question 壳的决策在内容区(选项/提交/取消)
    if (!isQuestion) {
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnRow.addView(TextView(this).apply {
            text = req.rejectLabel.ifBlank { getString(R.string.req_reject) }
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Ui.DANGER)
            background = Ui.rounded(Ui.DANGER_LIGHT, 14, this@buildSecuritySheet)
            setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
            Ui.press(this)
            setOnClickListener { SecurityUi.decide(this@buildSecuritySheet, req.requestId, false) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(Ui.SP3)
        })
        btnRow.addView(TextView(this).apply {
            text = req.allowLabel.ifBlank { getString(R.string.req_allow) }
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.rounded(Ui.PRIMARY, 14, this@buildSecuritySheet)
            setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
            Ui.press(this)
            setOnClickListener { SecurityUi.decide(this@buildSecuritySheet, req.requestId, true) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sheet.addView(btnRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    return sheet
}

/** 风险档徽标: 低绿/中橙/高红/严重深红 */
private fun MainActivity.securityRiskBadge(risk: SecurityConfig.RiskLevel): TextView {
    val (label, color) = when (risk) {
        SecurityConfig.RiskLevel.LOW -> getString(R.string.risk_low) to Ui.OK
        SecurityConfig.RiskLevel.MEDIUM -> getString(R.string.risk_medium) to 0xFFB26A00.toInt()
        SecurityConfig.RiskLevel.HIGH -> getString(R.string.risk_high) to Ui.DANGER
        SecurityConfig.RiskLevel.CRITICAL -> getString(R.string.risk_critical) to 0xFFB71C1C.toInt()
    }
    return TextView(this).apply {
        text = label
        textSize = 11f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color)
        background = GradientDrawable().apply {
            setColor((color and 0x00FFFFFF) or 0x22000000)
            cornerRadius = dp(8).toFloat()
        }
        setPadding(dp(Ui.SP2), dp(Ui.SP1), dp(Ui.SP2), dp(Ui.SP1))
    }
}

// ===== 只读查看面板(2026-12-07): 过程全文等查看场景, 与门禁/询问共用同一底座 =====

/** 打开只读面板: 点遮罩即关, 无决策按钮; 门禁申请到来时被队列同步顶替(门禁优先) */
internal fun MainActivity.showViewerSheet(title: String, text: String) {
    ensureSecuritySheetHost()
    val host = securitySheetHost ?: return
    securitySheetReqId = null
    cancelSheetAnimations(host)
    host.removeAllViews()
    host.visibility = View.VISIBLE
    val dim = View(this).apply { setBackgroundColor(Color.argb(110, 15, 15, 20)) }
    dim.setOnClickListener { hideSecuritySheet() }
    host.addView(dim, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    val sheet = buildViewerSheet(title, text)
    host.addView(sheet, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    // 滑入: 与门禁/询问壳同款动效
    sheet.translationY = dp(480).toFloat()
    dim.alpha = 0f
    sheet.post {
        sheet.animate().translationY(0f).setDuration(240L)
            .setInterpolator(DecelerateInterpolator(1.2f)).start()
        dim.animate().alpha(1f).setDuration(200L).start()
    }
}

private fun MainActivity.buildViewerSheet(title: String, text: String): View {
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            val r = dp(20).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP5), dp(Ui.SP5))
        elevation = dp(8).toFloat()
    }
    // 顶部拖动条: 同款视觉暗示
    sheet.addView(View(this).apply {
        background = Ui.rounded(Ui.DIVIDER, 2, this@buildViewerSheet)
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(Ui.SP3)
        }
    })
    sheet.addView(TextView(this).apply {
        setText(title)
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
    })
    val body = TextView(this).apply {
        textSize = 13f
        setTextColor(Ui.TEXT)
        setLineSpacing(dp(2).toFloat(), 1f)
        setText(text)
    }
    val lp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP3)
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(body)
    }
    // 高度自适应: 内容多高就多高, 超过 70% 屏高才内部滚动(与询问壳同规则)
    scroll.post {
        val maxH = (root.height * 0.7f).toInt()
        lp.height = if (body.height > maxH) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
        scroll.layoutParams = lp
    }
    sheet.addView(scroll, lp)
    return sheet
}
