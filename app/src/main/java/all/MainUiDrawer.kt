package io.github.aixtin.nyral
import io.github.aixtin.nyral.R

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.animateDrawer
internal fun MainActivity.buildDrawer() {
    drawerPanel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.SURFACE)
        translationX = -DRAWER_WIDTH.toFloat()
        elevation = dp(8).toFloat()
    }
    // 头部: 与主页标题栏同款白底深色, 去掉蓝色大色块; 右上角迷你搜索框, 点击向左展开成可输入态
    drawerPanel.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP5), dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP4))
        setBackgroundColor(Ui.SURFACE)
        // 左侧标题列(weight=1)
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
        // 右上角迷你搜索框: 折叠态=仅右侧极简放大镜(无背景), 点击放大镜向左展开成输入框(果冻), 再点放大镜收起
        searchWrap = LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
        // 极简放大镜图标(右侧, 无背景): 点击展开输入框, 再次点击收起
        searchWrap.addView(View(this@buildDrawer).apply {
            background = searchIconBg(resources.displayMetrics.density)
            isClickable = true
            setOnClickListener { toggleSearchBox() }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        })
        addView(searchWrap)
    })
    drawerPanel.addView(View(this).apply {
        setBackgroundColor(Ui.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    })

    // 中间区域：新会话 + 会话记录
    sessionList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    drawerPanel.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), 0)
        // 中间区域顶部按钮行(2026-10-19 老板): 任务 / 新会话 / 知识库(开关开启后显示)
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            // 左: 任务(原定时任务)
            addView(TextView(this@buildDrawer).apply {
                text = getString(R.string.mui_timer_task)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.PRIMARY)
                gravity = Gravity.CENTER
                background = rounded(dp(16), Ui.PRIMARY_LIGHT)
                setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP3))
                isClickable = true
                setOnClickListener {
                    this@buildDrawer.startActivity(
                        android.content.Intent(this@buildDrawer, TimerTaskActivity::class.java)
                    )
                }
                Ui.press(this)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            // 间距
            addView(View(this@buildDrawer).apply {
                layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
            })
            // 中: 新会话（抽屉主操作，全页唯一实心主色块 — 设计宪法 CTA 位）
            addView(TextView(this@buildDrawer).apply {
                text = getString(R.string.mui_new_chat)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(android.graphics.Color.WHITE)
                gravity = Gravity.CENTER
                background = rounded(dp(16), Ui.PRIMARY)
                setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP3))
                isClickable = true
                setOnClickListener { startNewSession() }
                Ui.press(this)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            // 间距
            addView(View(this@buildDrawer).apply {
                layoutParams = LinearLayout.LayoutParams(dp(6), dp(1))
            })
            // 右: 知识库(默认隐藏; 外观快捷开关开启后 openDrawer 显示)
            addView(TextView(this@buildDrawer).apply {
                text = getString(R.string.appr_kb)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.PRIMARY)
                gravity = Gravity.CENTER
                background = rounded(dp(16), Ui.PRIMARY_LIGHT)
                setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP3))
                isClickable = true
                visibility = View.GONE
                setOnClickListener {
                    this@buildDrawer.startActivity(
                        android.content.Intent(this@buildDrawer, KnowledgeBaseActivity::class.java)
                    )
                }
                Ui.press(this)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }.also { this@buildDrawer.kbEntryBtn = it })
        })
        // 设备面板入口(2026-10-30 老板): 只读设备面板 —— CPU/温度/内存/电池实时读数 + 曲线,
        // 不做消费级体检打分。样式用浅底副按钮, 不与"新会话"主 CTA 抢位。
        addView(TextView(this@buildDrawer).apply {
            text = getString(R.string.mui_records)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP5), dp(Ui.SP1))
        })
        addView(ScrollView(this@buildDrawer).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
            addView(sessionList)
        })
    })
    drawerPanel.addView(View(this).apply {
        setBackgroundColor(Ui.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    })
    // 门禁状态行(2026-11-01): 经两轮调换后回到上方, 仅保留状态
    drawerPanel.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP5), dp(Ui.SP3))
        setBackgroundColor(Ui.BG)
        addView(TextView(this@buildDrawer).apply {
            text = "安全模式"
            textSize = 13f
            setTextColor(Ui.TEXT)
        })
        addView(TextView(this@buildDrawer).apply {
            text = SecurityConfig.modeText(SecurityConfig.dangerMode(this@buildDrawer))
            textSize = 13f
            setTextColor(Ui.SUB)
            gateStatusTv = this
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(Ui.SP2), 0, 0, 0)
            }
        })
    })
    drawerPanel.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(View(this@buildDrawer).apply {
            setBackgroundColor(Ui.DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(90), dp(1))
        })
    })
            // 底部三入口横向一行(2026-11-01): 与门禁状态行再次调换后位于下方, 左安全中心 / 中文档 / 右设置
    drawerPanel.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
        setBackgroundColor(Ui.BG)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        // 左: 安全中心
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, SecurityCenterActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_settings_security)
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    setMargins(0, 0, dp(Ui.SP2), 0)
                }
            })
            addView(TextView(this@buildDrawer).apply {
                text = "安全"
                textSize = 15f
                setTextColor(Ui.TEXT)
            })
        })
        // 竖分隔线
        addView(View(this@buildDrawer).apply {
            setBackgroundColor(Ui.DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins(0, dp(2), 0, dp(2))
            }
        })
        // 中: 文档
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, DocPlaceholderActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(ImageView(this@buildDrawer).apply {
                setImageResource(R.drawable.ic_settings_doc)
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    setMargins(0, 0, dp(Ui.SP2), 0)
                }
            })
            addView(TextView(this@buildDrawer).apply {
                text = "文档"
                textSize = 15f
                setTextColor(Ui.TEXT)
            })
        })
        // 竖分隔线
        addView(View(this@buildDrawer).apply {
            setBackgroundColor(Ui.DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins(0, dp(2), 0, dp(2))
            }
        })
        // 右: 设置
        addView(LinearLayout(this@buildDrawer).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                closeDrawer()
                startActivity(Intent(this@buildDrawer, SettingsActivity::class.java))
            }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@buildDrawer).apply {
                text = getString(R.string.mui_settings)
                textSize = 15f
                setTextColor(Ui.TEXT)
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
    // 知识库入口显隐随开关联动(2026-10-19 老板): 开启则显示第三个入口, 关闭则隐藏
    kbEntryBtn?.visibility = if (KnowledgeBaseConfig.isEnabled(this)) View.VISIBLE else View.GONE
    // 面板/遮罩/主界面下沉三路统一动画
    animateDrawer(true, 220)
}

internal val MainActivity.searchCollapsedW get() = dp(34)
