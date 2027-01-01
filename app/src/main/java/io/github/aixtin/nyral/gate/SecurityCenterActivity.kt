package io.github.aixtin.nyral.gate


import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.iconBadgeRes
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.settings.AvatarConfig
import io.github.aixtin.nyral.settings.PersonaConfig
import io.github.aixtin.nyral.settings.TitleConfig
import io.github.aixtin.nyral.R

/**
 * 安全中心(2026-10-04):
 * - 危险操作门禁三档切换(严格/自动/放行), 仅使用者 UI 可改(AI 的 security_set 工具已摘除, 方案 A)
 * - 切档动作写审计 approvedBy=ui_user / channel=security_center
 * - 审计历史入口 → AuditActivity
 */
class SecurityCenterActivity : Activity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private lateinit var rbStrict: RadioButton
    private lateinit var rbAuto: RadioButton
    private lateinit var rbOff: RadioButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        MemoryApiConfig.init(this)
        TitleConfig.init(this)
        PersonaConfig.init(this)
        AvatarConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.sec_center_title)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // 分组1: 危险操作门禁
        content.addView(Ui.groupLabel(this, getString(R.string.sec_group_gate)))
        val card = Ui.card(this)
        var mode = SecurityConfig.dangerMode(this)
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(12))
        }

        rbStrict = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.sec_mode_strict)
            textSize = 15f
            buttonTintList = ColorStateList.valueOf(Ui.PRIMARY)
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        rbAuto = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.sec_mode_auto)
            textSize = 15f
            buttonTintList = ColorStateList.valueOf(Ui.PRIMARY)
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        rbOff = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.sec_mode_off)
            textSize = 15f
            buttonTintList = ColorStateList.valueOf(Ui.PRIMARY)
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        group.addView(rbStrict)
        group.addView(rbAuto)
        group.addView(rbOff)


        fun currentId(): Int = when (SecurityConfig.dangerMode(this@SecurityCenterActivity)) {
            "strict" -> rbStrict.id
            "off" -> rbOff.id
            else -> rbAuto.id
        }
        group.check(currentId())

        // 2026-10-04 修复: 改用 RadioButton 点击监听, 避免 setOnCheckedChangeListener + 取消回退 group.check()
        // 触发重入二次弹窗(编程 setChecked 不会触发 setOnClickListener)
        fun trySwitch(newMode: String) {
            if (newMode == mode) { group.check(currentId()); return }
            if (newMode == "off") {
                // 放行档二次确认
                SecurityUi.confirmDisableGate(this@SecurityCenterActivity,
                    onConfirm = {
                        SecurityConfig.setDangerMode(this@SecurityCenterActivity, "off")
                        SecurityConfig.audit(this@SecurityCenterActivity, "security_mode", "off", "ui_user", "security_center")
                        mode = "off"
                    },
                    onCancel = { group.check(currentId()) })
            } else {
                SecurityConfig.setDangerMode(this@SecurityCenterActivity, newMode)
                SecurityConfig.audit(this@SecurityCenterActivity, "security_mode", newMode, "ui_user", "security_center")
                mode = newMode
            }
        }
        rbStrict.setOnClickListener { trySwitch("strict") }
        rbAuto.setOnClickListener { trySwitch("auto") }
        rbOff.setOnClickListener { trySwitch("off") }

        card.addView(group)
        content.addView(card)

        // 分组2: 审计
        content.addView(Ui.groupLabel(this, "审计"))
        val cardAudit = Ui.card(this)
        cardAudit.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            isClickable = true
            setOnClickListener {
                startActivity(Intent(this@SecurityCenterActivity, AuditActivity::class.java))
            }
            Ui.press(this)
            addView(Ui.iconBadgeRes(this@SecurityCenterActivity, R.drawable.ic_settings_log))
            addView(LinearLayout(this@SecurityCenterActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(12), 0, dp(8), 0)
                }
                addView(Ui.itemTitle(this@SecurityCenterActivity, getString(R.string.sec_audit_title)))
                addView(TextView(this@SecurityCenterActivity).apply {
                    text = getString(R.string.sec_audit_sub)
                    textSize = 12f
                    setTextColor(Ui.SUB)
                    setPadding(0, dp(3), 0, 0)
                })
            })
            addView(Ui.arrow(this@SecurityCenterActivity))
        })
        content.addView(cardAudit)

        // 横屏修复(2026-12-09): 高度变窄时内容可滚动, 不再被斩断(与设置页同款 fillViewport)
        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }
}
