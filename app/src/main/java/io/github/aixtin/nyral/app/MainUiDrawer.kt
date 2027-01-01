package io.github.aixtin.nyral.app

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.gate.SecurityCenterActivity
import io.github.aixtin.nyral.settings.AppearanceActivity
import io.github.aixtin.nyral.settings.DocPlaceholderActivity
import io.github.aixtin.nyral.settings.SettingsActivity
import io.github.aixtin.nyral.settings.TitleConfig
import io.github.aixtin.nyral.tasks.TimerTaskActivity
import io.github.aixtin.nyral.tools.TerminalActivity
import io.github.aixtin.nyral.works.WorksShelfActivity
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
internal fun MainActivity.buildDrawer() {
    // 推挤式(2026-12-09): 面板沉底常驻, 关闭态 GONE(主界面透明, 常驻会透出), 开启后垫在主界面之下;
    // 浅灰底(#EDEDED 主题灰)承托白卡片; 加宽 48dp 兜住弹簧过冲区(内容 wrapper 仍按 DRAWER_WIDTH 布局)
    drawerPanel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.BG)
        visibility = View.GONE
    }
    // 内容视差 wrapper: 推挤时内容滞后于露出边缘, 由 DrawerMotion.renderDrawer 驱动
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    drawerBody = body
    drawerPanel.addView(body, android.widget.FrameLayout.LayoutParams(
        DRAWER_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT))
    // 头部: 左侧标题/副标题, 右侧放大镜; 点击后搜索框在同一行向左展开
    body.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP5), dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP4))
        setBackgroundColor(Ui.BG)
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@buildDrawer).apply {
                text = TitleConfig.drawerTitle()
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.TEXT)
            }.also { drawerTitleText = it })
            addView(TextView(this@buildDrawer).apply {
                text = TitleConfig.drawerNote()
                textSize = 13f
                setTextColor(Ui.SUB)
                setPadding(0, dp(Ui.SP1), 0, 0)
            }.also { drawerNoteText = it })
        })
        searchWrap = LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            // 贴右: 输入框 GONE 时(收起动画/搜索后)图标仍钉在右端, 不会瞬间跳到左边
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }
        searchEdit = EditText(this@buildDrawer).apply {
            hint = getString(R.string.mui_hint_search)
            setHintTextColor(Ui.SUB)
            textSize = 13f
            setTextColor(Ui.TEXT)
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            visibility = View.GONE
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    performSearch(text?.toString().orEmpty())
                    true
                } else false
            }
        }
        searchWrap.addView(searchEdit, LinearLayout.LayoutParams(0, dp(30), 1f))
        searchWrap.addView(View(this@buildDrawer).apply {
            background = searchIconBg(resources.displayMetrics.density)
            isClickable = true
            setOnClickListener { toggleSearchBox() }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        })
        addView(searchWrap)
    })
    // D8b: 头部分隔线删除, 改用留白分层(使用者反馈横线突兀)

    // 中间区域：新会话 + 会话记录
    sessionList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    body.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), 0)
        // D8: 按钮区降级为行式入口 — 左「+ 新会话」与列表同语言, 右任务/终端小图标
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(6), dp(12), dp(6))
            // 新会话只占左半, 点间隙不误触(2026-12-24)
            addView(LinearLayout(this@buildDrawer).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { startNewSession() }
                Ui.press(this)
                setPadding(0, dp(6), dp(12), dp(6))
            }.also { row ->
                row.addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_fab_add)
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
                row.addView(TextView(this@buildDrawer).apply {
                text = getString(R.string.mui_new_chat)
                textSize = 14f
                setTextColor(Ui.TEXT)
                setPadding(dp(Ui.SP2), 0, 0, 0)
                })
            })
            addView(View(this@buildDrawer).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            // 右: 任务
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_appr_task)
                setColorFilter(Ui.SUB)
                isClickable = true
                setOnClickListener {
                    this@buildDrawer.startActivity(
                        android.content.Intent(this@buildDrawer, TimerTaskActivity::class.java)
                    )
                }
                Ui.press(this)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                }
            })
            // 右: 作品架(2026-12-26): 顶替已砍知识库的位置, 她造的东西都收在这里
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_appr_works)
                setColorFilter(Ui.SUB)
                isClickable = true
                contentDescription = "她的作品架"
                setOnClickListener {
                    this@buildDrawer.startActivity(
                        android.content.Intent(this@buildDrawer, WorksShelfActivity::class.java)
                    )
                }
                Ui.press(this)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                }
            })
            // 右: 终端(2026-12-24): 与 AI 共用同一终端, 嫌 AI 慢可以自己干
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_appr_terminal)
                setColorFilter(Ui.SUB)
                isClickable = true
                setOnClickListener {
                    this@buildDrawer.startActivity(
                        android.content.Intent(this@buildDrawer, TerminalActivity::class.java)
                    )
                }
                Ui.press(this)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                }
            })
        })
        addView(ScrollView(this@buildDrawer).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
            addView(sessionList)
        })
    })
    body.addView(View(this).apply {
        setBackgroundColor(Ui.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    })
            // D8: 底部收成一行纯图标(盾/文档/齿轮), 安全模式状态缩为盾图标右上色点
    body.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP5), dp(Ui.SP3))
        setBackgroundColor(Ui.BG)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        // 左: 安全中心(盾图标 + 模式色点)
        addView(FrameLayout(this@buildDrawer).apply {
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, SecurityCenterActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            addView(FrameLayout(this@buildDrawer).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                addView(ImageView(this@buildDrawer).apply {
                    setImageResource(R.drawable.ic_settings_security)
                    setColorFilter(Ui.TEXT)
                    layoutParams = FrameLayout.LayoutParams(dp(24), dp(24))
                })
                addView(View(this@buildDrawer).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Ui.PRIMARY)
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(7), dp(7), Gravity.END or Gravity.TOP)
                }.also { this@buildDrawer.gateDot = it })
            })
        })
        // 中: 文档
        addView(FrameLayout(this@buildDrawer).apply {
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, DocPlaceholderActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_settings_doc)
                setColorFilter(Ui.TEXT)
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
        })
        // 中: 外观设置(2026-12-13: 顶栏标题点击改去 AI 人设后, 外观设置在这里保留唯一入口)
        addView(FrameLayout(this@buildDrawer).apply {
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, AppearanceActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_appr_theme)
                setColorFilter(Ui.TEXT)
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
        })
        // 右: 设置
        addView(FrameLayout(this@buildDrawer).apply {
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, SettingsActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.lucide_settings)
                imageTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
        })
    })
}

internal fun MainActivity.drawerItem(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP5), dp(Ui.SP4), dp(Ui.SP5), dp(Ui.SP4))
        isClickable = true
        setOnClickListener { onClick() }
        Ui.press(this)
        addView(TextView(this@drawerItem).apply {
            text = title
            textSize = 16f
            setTextColor(Ui.TEXT)
        })
        addView(TextView(this@drawerItem).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, dp(Ui.SP1), 0, 0)
        })
    }
}

internal fun MainActivity.openDrawer() {
    if (drawerOpen) return
    // 打开汉堡页前自动收起键盘，避免主页残留键盘顶起汉堡页内容
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    drawerOpen = true
    refreshSessionList()
    // 面板/遮罩/主界面下沉三路统一动画
    animateDrawerTo(true)
}

internal val MainActivity.searchCollapsedW get() = dp(34)
