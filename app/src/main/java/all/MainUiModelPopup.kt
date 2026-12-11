package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
/** 模型选择弹窗(思维链式): 点击供应商行向下展开子模型列表, 点击子模型切换 */
private const val SUB_INDENT_DP = 28  // 子模型块相对供应商行的左缩进
internal fun MainActivity.showModelList() {
    // 未配置(API 且未填 Key)的供应商不展示; 本地模型无 Key, 始终展示
    val providers = ApiConfig.providers().filter { p -> p.type == "local" || p.key.isNotBlank() }
    if (providers.isEmpty()) return
    // 弹窗已显示时再次点击 modelBtn: 直接收起(开关切换), 不重复弹出
    if (modelPopup?.isShowing == true) {
        dismissModelPopup()
        return
    }
    var expandedId: String? = null

    fun rebuild() {
        val act = this@showModelList
        val list = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Ui.SP2), dp(Ui.SP1), dp(Ui.SP2), dp(Ui.SP1))
            background = GradientDrawable().apply {
                // D5-3: Discord 浅色菜单=白底+细描边, 靠阴影与描边和白底聊天区分层
                // D6-6b: 补圆角(用户指认"圆角不见了"指此弹窗)
                setColor(Ui.BG)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Ui.STROKE)
            }
        }
        val curId = ApiConfig.providerId()
        // 思考强度区（手动模型=全量 7 档；预设模型按能力动态出档；已保存档位不适用时回退"自动"）
        val curP = ApiConfig.providerById(curId)
        val manual = curP?.isPreset != true
        val levels = if (manual) ApiConfig.THINK_LEVEL_KEYS
            else ApiConfig.thinkingLevelsOf(curId, ApiConfig.currentModelOf(curId))
        val curEffort = ApiConfig.thinkingEffortOf(curId)
        val eff = if (levels.any { it == curEffort }) curEffort else ApiConfig.THINK_AUTO
        list.addView(TextView(this).apply {
            text = getString(R.string.mui_think_intensity)
            textSize = 11f
            setTextColor(Ui.SUB)
            setPadding(dp(Ui.SP5), dp(Ui.SP2), dp(Ui.SP2), dp(2))
        })
        val effortRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Ui.SP4), dp(2), dp(Ui.SP4), dp(Ui.SP2))
        }
        levels.forEach { key ->
            val sel = key == eff
            effortRow.addView(TextView(this).apply {
                text = ApiConfig.thinkLabel(context, key)
                textSize = 12f
                isAllCaps = false
                setPadding(dp(Ui.SP3), dp(Ui.SP1), dp(Ui.SP3), dp(Ui.SP1))
                setTextColor(if (sel) Color.WHITE else Ui.PRIMARY)
                background = rounded(dp(15), if (sel) Ui.PRIMARY else Ui.PRIMARY_LIGHT)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(Ui.SP2)
                }
                setOnClickListener {
                    ApiConfig.setThinkingEffort(curId, key)
                    rebuild()
                }
            })
        }
        list.addView(effortRow)
        list.addView(View(this).apply {
            setBackgroundColor(Ui.INPUT_BG)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })
        providers.forEach { p ->
            val isCur = p.id == curId
            val curModel = ApiConfig.currentModelOf(p.id)
            val hasSub = p.models.isNotEmpty()
            val expanded = p.id == expandedId
            // 供应商行: 整行可点(有子模型=展开/收起, 无子模型=直接选中); 仅当前供应商带卡片底色
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                background = if (isCur) rounded(dp(10), Ui.INPUT_BG) else null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, dp(2), 0, dp(2))
                }
                setOnClickListener {
                    if (!hasSub) {
                        ApiConfig.setCurrent(p.id)
                        dismissModelPopup()
                        refreshVoiceButton()
                        refreshStatusStrip()
                    } else {
                        expandedId = if (expanded) null else p.id
                        rebuild()
                    }
                }
                Ui.press(this)
            }
            row.addView(TextView(this).apply {
                text = run {
                    val sb = android.text.SpannableStringBuilder(p.label)
                    if (isCur) {
                        sb.append("  ")
                        val s = sb.length
                        sb.append("●")
                        sb.setSpan(Ui.centerDot(act, Ui.GREEN, 6), s, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    sb
                }
                textSize = 14f
                isAllCaps = false
                setPadding(dp(Ui.SP5), dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3))
                setTextColor(if (isCur) Ui.PRIMARY else Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            // 右侧: 当前子模型名 + 展开箭头
            row.addView(TextView(this).apply {
                text = if (hasSub) curModel else ""
                textSize = 11f
                setPadding(dp(Ui.SP1), dp(Ui.SP3), dp(2), dp(Ui.SP3))
                setTextColor(Ui.SUB)
            })
            row.addView(TextView(this).apply {
                text = if (hasSub) (if (expanded) "▾" else "›") else ""
                textSize = 16f
                setPadding(dp(Ui.SP2), dp(Ui.SP1), dp(Ui.SP3), dp(Ui.SP1))
                setTextColor(Ui.SUB)
            })
            list.addView(row)
            // 展开的子模型行（模型名 + 能力 chips）
            if (expanded && hasSub) {
                p.models.forEach { m ->
                    // 仅当前生效供应商且为该供应商当前模型时高亮勾选（避免未选供应商的模型也显示●）
                    val isCurModel = isCur && m == curModel
                    val caps = ApiConfig.modelCapabilities(p.id, m)
                    // 整块(模型名+能力 chips)作为可点区域: 点任意位置即切换, 不要求精确点中文字;
                    // 仅当前模型带卡片底色(与汉堡页会话卡片一致), 其余保持原样无底色
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        isClickable = true
                        background = if (isCurModel) rounded(dp(10), Ui.INPUT_BG) else null
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            setMargins(dp(Ui.SP3), dp(2), dp(Ui.SP3), dp(2))
                        }
                        setOnClickListener {
                            ApiConfig.setSelectedModel(p.id, m)
                            ApiConfig.setCurrent(p.id)
                            dismissModelPopup()
                            refreshVoiceButton()
                            refreshStatusStrip()
                        }
                        Ui.press(this)
                    }
                    val subRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(SUB_INDENT_DP), dp(Ui.SP2), dp(Ui.SP4), dp(2))
                    }
                    subRow.addView(TextView(this).apply {
                        text = run {
                        val sb = android.text.SpannableStringBuilder("· " + m)
                        if (isCurModel) {
                            sb.append("  ")
                            val s = sb.length
                            sb.append("●")
                        sb.setSpan(Ui.centerDot(act, Ui.GREEN, 6), s, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        sb
                    }
                        textSize = 13f
                        isAllCaps = false
                        setTextColor(if (isCurModel) Ui.PRIMARY else Ui.TEXT)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    item.addView(subRow)
                    // 能力 chips 行：文本固定展示，其余按实际能力渲染（参考 ModelEditActivity.renderSelectedModels）
                    val capsRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(SUB_INDENT_DP), dp(2), dp(Ui.SP4), dp(Ui.SP2))
                    }
                    val allCaps = listOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
                    allCaps.forEach { cap ->
                        if (cap in caps) {
                            val label = ApiConfig.capLabel(this, cap)
                            capsRow.addView(TextView(this).apply {
                                text = label
                                textSize = 11f
                                isAllCaps = false
                                setTextColor(Ui.TEXT)
                                background = rounded(dp(10), Ui.SURFACE)
                                setPadding(dp(Ui.SP2), dp(2), dp(Ui.SP2), dp(2))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    rightMargin = dp(Ui.SP1)
                                }
                            })
                        }
                    }
                    item.addView(capsRow)
                    list.addView(item)
                }
            }
        }
        val wrap = ScrollView(this).apply {
            removeAllViews()
            addView(list)
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        // 分屏/小窗适配: 高度上限取锚点上方可用空间(窗格顶到 modelBtn), 宽度上限取窗格内宽,
        // 避免 PopupWindow 按 WRAP_CONTENT 全量展开后顶部溢出窗格被屏幕边缘裁切
        val rootV = modelBtn.rootView
        val winLoc = IntArray(2)
        rootV.getLocationOnScreen(winLoc)
        val btnLoc = IntArray(2)
        modelBtn.getLocationOnScreen(btnLoc)
        val availH = btnLoc[1] - winLoc[1] - dp(8)
        val maxH = maxOf(dp(120), minOf(dp(420), availH))
        val maxW = rootV.width - dp(24)
        wrap.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        val popW = minOf(wrap.measuredWidth, maxW)
        val popH = minOf(wrap.measuredHeight, maxH)
        if (modelPopup == null) {
            // focusable=false: 不抢输入框焦点, 键盘保持弹出; 弹窗浮在键盘上方
            modelPopup = PopupWindow(wrap, popW, popH, false).apply {
                elevation = dp(10).toFloat()
                isTouchable = true
                isOutsideTouchable = true
                setBackgroundDrawable(GradientDrawable()) // 透明背景+非null: 才能收到 ACTION_OUTSIDE
                // 外部点击关闭(避开 modelBtn: 按钮点击走 toggle): focusable=false 收不到自动 dismiss,
                // 须靠 setTouchInterceptor 拦截 ACTION_OUTSIDE 自己关; 点 modelBtn 时直接收起并消费事件,
                // 避免事件穿透到 modelBtn 的 onClick 导致"点几次都重新弹出"
                setTouchInterceptor { _, e ->
                    if (e.action == MotionEvent.ACTION_OUTSIDE) {
                        val p = IntArray(2)
                        modelBtn.getLocationOnScreen(p)
                        val inBtn = e.rawX >= p[0] && e.rawX <= p[0] + modelBtn.width &&
                                e.rawY >= p[1] && e.rawY <= p[1] + modelBtn.height
                        if (inBtn) {
                            dismissModelPopup()
                            return@setTouchInterceptor true
                        }
                        dismissModelPopup()
                    }
                    false
                }
            }
            modelPopup?.showAsDropDown(modelBtn, 0, -(popH + modelBtn.height + dp(6)))
            // 果冻展开: 弹窗向上弹出(锚定 modelBtn), 锚点=弹窗左下角, 向右上弹性弹出
            wrap.pivotX = 0f
            wrap.pivotY = wrap.height.toFloat()
            wrap.scaleX = 0.7f
            wrap.scaleY = 0.7f
            wrap.alpha = 0f
            wrap.post {
                wrap.pivotX = 0f
                wrap.pivotY = wrap.height.toFloat()
                wrap.animate()
                    .scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(UiMotion.DURATION_JELLY_IN)
                .setInterpolator(UiMotion.jelly())
                    .start()
            }
        } else {
            // 已显示且要更新内容: 先关闭再重建, 避免 update 坐标语义导致弹窗跑位
            modelPopup?.dismiss()
            modelPopup = null
            rebuild()
            return
        }
    }
    rebuild()
}

/** 模型弹窗收起: 果冻缩小动画结束后再 dismiss, 与展开对称 */
internal fun MainActivity.dismissModelPopup() {
    val p = modelPopup ?: return
    if (modelClosing) return
    modelClosing = true
    val v = p.contentView
    v.animate().cancel()
    v.animate()
        .scaleX(UiMotion.JELLY_HIDE_SCALE).scaleY(UiMotion.JELLY_HIDE_SCALE).alpha(0f)
        .setDuration(UiMotion.DURATION_JELLY_OUT)
        .setInterpolator(UiMotion.easeOut())
        .withEndAction {
            modelClosing = false
            if (modelPopup === p) {
                p.dismiss()
                modelPopup = null
            }
        }
        .start()
}

// ============================================================
