package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R

/**
 * 首启授权页（替代原模式选择弹窗，独立 Activity 全屏承载，根治 Translucent Dialog 的状态栏变黑）。
 * 内容：需要授权项清单（图标+名称+状态[未授权/授权]+去授权/已完成按钮）
 *       + Agent/聊天模式二选一 + 底部主按钮"进入 APP"（含"暂不授权，跳过"）。
 * 授权状态在 onResume（从系统授权页返回）与授权回调后自动刷新。
 */
class FirstRunSetupActivity : Activity() {

    internal var listBox: LinearLayout? = null
    private var modeBox: LinearLayout? = null
    /** root 授权状态: -1=检测中/未知, 0=未授权, 1=已授权(后台线程实时探测, 无进程级缓存) */
    internal var rootGranted = -1
    /** 本次进程内是否已用 root 自动补齐过自身权限(仅一次, 幂等) */
    @Volatile private var rootAutoGranted = false

    private fun probeRoot() {
        Thread {
            val g = RootCheck.isGranted()
            if (g && !rootAutoGranted) {
                rootAutoGranted = true
                RootCheck.grantSelf(this)
            }
            val act = this@FirstRunSetupActivity
            act.runOnUiThread {
                rootGranted = if (g) 1 else 0
                refreshPerms()
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)
        ApiConfig.init(this)
        ModeConfig.init(this)
        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.guide_perm_title)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }

        // 引导语
        content.addView(TextView(this).apply {
            text = getString(R.string.guide_perm_intro)
            textSize = 13f
            setTextColor(Ui.SUB)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })

        // 权限列表卡
        val permCard = Ui.card(this)
        permCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }.also { box -> listBox = box })
        content.addView(permCard)

        // 定时岗位保活指引(2026-11-12): 通知 + 厂商自启动白名单是定时任务能否到点出声的硬前提，
        // 实测未放开自启动时"杀后台 → 通知不出现 → 任务静默"，用户无从判断是权限问题还是功能没做
        content.addView(TextView(this).apply {
            text = getString(R.string.keepalive_card_title)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            setPadding(dp(4), dp(18), dp(4), dp(8))
        })
        content.addView(Ui.card(this).apply {
            addView(LinearLayout(this@FirstRunSetupActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                addView(TextView(this@FirstRunSetupActivity).apply {
                    text = getString(R.string.keepalive_card_desc)
                    textSize = 12.5f
                    setTextColor(Ui.SUB)
                    setLineSpacing(dp(3).toFloat(), 1f)
                })
                addView(Ui.primaryBtn(this@FirstRunSetupActivity, getString(R.string.keepalive_card_btn)) {
                    openAutoStart()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                        setMargins(0, dp(12), 0, 0)
                    }
                })
                addView(TextView(this@FirstRunSetupActivity).apply {
                    text = getString(R.string.keepalive_notif_btn)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(Ui.PRIMARY)
                    setPadding(0, dp(12), 0, 0)
                    isClickable = true
                    Ui.press(this)
                    setOnClickListener {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            )
                        } catch (e: Exception) {
                            Toast.makeText(this@FirstRunSetupActivity, getString(R.string.keepalive_toast_fail), Toast.LENGTH_LONG).show()
                        }
                    }
                })
            })
        })

        // 模式选择卡
        content.addView(TextView(this).apply {
            text = getString(R.string.guide_mode_card_title)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            setPadding(dp(4), dp(18), dp(4), dp(8))
        })
        val modeCard = Ui.card(this)
        modeBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modeCard.addView(modeBox)
        content.addView(modeCard)
        content.addView(TextView(this).apply {
            text = getString(R.string.guide_mode_tip)
            textSize = 11f
            setTextColor(Ui.SUB)
            setPadding(dp(4), dp(8), dp(4), dp(4))
        })

        // 底部主按钮：进入 APP
        content.addView(Ui.primaryBtn(this, getString(R.string.guide_perm_enter)) {
            goMain(skip = false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply {
                setMargins(0, dp(14), 0, 0)
            }
        })

        // 跳过：暂不授权，之后在 设置→权限管理 补开
        content.addView(TextView(this).apply {
            text = getString(R.string.guide_perm_skip)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Ui.SUB)
            setPadding(0, dp(14), 0, dp(8))
            isClickable = true
            Ui.press(this)
            setOnClickListener { goMain(skip = true) }
        })

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)
        refreshPerms()
        renderMode()
    }

    override fun onResume() {
        super.onResume()
        refreshPerms()
        // 实时探测 root 授权(每次进入/返回都探测, 用户去授权工具回来后即时刷新)
        probeRoot()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPerms()
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, getString(R.string.perm_04), Toast.LENGTH_LONG).show()
        }
    }

    private fun goMain(skip: Boolean) {
        // 2026-09-14 修正: 逐项授权页(去授权/已完成)由用户自主处理完毕后, 无论是否跳过都标记
        // first_run_perms_done, 避免进主界面后 MainActivity 旧强制引导再把全部权限轰炸一遍;
        // 未授权的权限(通知/麦克风/悬浮窗/文件/未知来源)改走功能按需请求。
        getSharedPreferences("app_prefs", MODE_PRIVATE)
            .edit().putBoolean("first_run_perms_done", true).apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun renderMode() {
        val box = modeBox ?: return
        box.removeAllViews()
        box.addView(modeCard(
            iconRes = R.drawable.ic_guide_chat,
            title = getString(R.string.guide_mode_chat_title),
            desc = getString(R.string.guide_mode_chat_d),
            checked = ModeConfig.chatMode(),
            onPick = { ModeConfig.setChatMode(true); renderMode() }
        ))
        box.addView(Space(this), LinearLayout.LayoutParams(dp(10), 1))
        box.addView(modeCard(
            iconRes = R.drawable.ic_guide_tool,
            title = getString(R.string.guide_mode_agent_title),
            desc = getString(R.string.guide_mode_agent_d),
            checked = !ModeConfig.chatMode(),
            onPick = { ModeConfig.setChatMode(false); renderMode() }
        ))
    }

    /** 并排双卡（图标左置横排），选中态高亮，无需功能点描述 */
    private fun modeCard(iconRes: Int, title: String, desc: String, checked: Boolean, onPick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(if (checked) Ui.PRIMARY_LIGHT else 0xFFFFFFFF.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), if (checked) Ui.PRIMARY else 0xFFE5E7EB.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isClickable = true
            setOnClickListener { onPick() }
            addView(ImageView(this@FirstRunSetupActivity).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            })
            addView(LinearLayout(this@FirstRunSetupActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(dp(10), 0, 0, 0)
                addView(TextView(this@FirstRunSetupActivity).apply {
                    text = title
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT)
                })
                addView(TextView(this@FirstRunSetupActivity).apply {
                    text = desc
                    textSize = 11f
                    maxLines = 1
                    setTextColor(Ui.SUB)
                    setPadding(0, dp(3), 0, 0)
                })
            })
        }

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    internal companion object {
        const val REQ_RUNTIME = 2001
    }
}
