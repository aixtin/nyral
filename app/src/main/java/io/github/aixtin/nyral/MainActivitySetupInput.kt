package io.github.aixtin.nyral

import android.content.Context

import android.graphics.Color
import android.media.MediaPlayer
import android.util.Log
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.Button
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
internal fun MainActivity.setupBodyAndInputArea() {
    // 内容容器: chatRec+inputBar 整体, 键盘弹出时高度动画缩小 = 消息+输入框上移, 标题栏与背景不动(同微信)
    bodyWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    // 消息区独立 FrameLayout: browserBar 悬浮 overlay 不占位, 聊天区高度恒定防气泡抖动
    chatArea = FrameLayout(this)
    chatArea.addView(chatRec, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // 安全确认微暗遮罩: 盖在消息区上(低于输入框), 有待确认申请时可见
    securityDim = View(this).apply {
        setBackgroundColor(Color.argb(70, 15, 15, 20))
        visibility = View.GONE
    }
    chatArea.addView(securityDim, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // 浮层结构(10-30 第二批): 消息区与输入栏同层叠放, 输入栏悬浮在消息区之上,
    // 气泡可从输入栏底下滚过(配合底部渐隐), 不再被切成上下两块互不相干的矩形
    overlayHost = FrameLayout(this)
    overlayHost.addView(chatArea, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    bodyWrap.addView(overlayHost, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    // 竞品式正文一键到底: 正文输出默认停滚(视口停留, 内容在屏外增长), 右下角悬浮按钮
    // 提示"有新内容", 点击后跳到底部并恢复正文跟随(锚底接管原地生长), 上翻阅读再次让位
    jumpFab = android.widget.TextView(this).apply {
        text = "↓"
        textSize = 18f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            // 主题主色 + 80% 透明度: 暗色主题(OLED 纯黑)下不再隐身, 浅色下作点缀
            setColor((Ui.PRIMARY and 0x00FFFFFF) or 0xCC000000.toInt())
        }
        visibility = View.GONE
        elevation = dp(6).toFloat()
        setOnClickListener {
            // 一键到底(09-24 定稿): 仅静态出现(输出中隐藏), 点击=一次性回最新消息,
            // 无跟随语义(跟随=看打字动画非阅读); 输出中想看进度直接手动滚到底即可
            scrollUserScrolled = false   // 解除上翻守卫, 允许回底
            activeAiHolder?.resumeTypewriter()   // 一键到底: 恢复慢打(09-25)
            scrollToBottom(true, force = true)
            updateJumpFab()
        }
    }
    chatArea.addView(jumpFab, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply {
        marginEnd = dp(Ui.SP4)
        bottomMargin = dp(Ui.SP4)
    })

    // 输入框整体(dockContent)直接挂 bodyWrap 底部(基础层), 表情抽屉在其下占位,
    // 抽屉展开时输入框被顶到抽屉上方(微信式)
    dockContent = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // 双指同时点"输入框 + 附件按钮"时, 默认的分发会让两个子控件在一次手势里各收一路
        // 触摸 -> 同一帧执行"开抽屉"和"关抽屉+弹键盘", 状态机被打乱(抽屉和键盘同时可见)。
        // 关闭后整条手势只归第一个落点的控件, 同帧不可能触发两个动作。
        isMotionEventSplittingEnabled = false
    }

    // 附件预览条: 选中附件出现在输入框上方, 可补文字后一并发送; 默认隐藏, 有附件才显示
    attachPreviewWrap = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
    }
    attachPreviewRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
    }
    attachPreviewWrap.addView(attachPreviewRow, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    dockContent.addView(attachPreviewWrap, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    // 输入区: 按钮在输入框右侧, 底对齐固定在右下角
    inputBar = LinearLayout(this).apply {
        // D5-4: 底栏改纵向, 上=状态带(模型/上下文+面板接管), 下=输入行
        orientation = LinearLayout.VERTICAL
        // 同 dockContent: 双指分别落在输入框与附件按钮时只认第一落点, 堵死"同帧双动作"
        isMotionEventSplittingEnabled = false
        setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
        // 对侧圆角: 底栏左上/右上两角圆角(内侧两角), 左下/右下直角贴屏底; 抽屉联动时外侧两角圆角化
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            val r = dp(16).toFloat()
            // 左上/右上圆角, 左下/右下直角(输入栏与下方附件行拼成一整块)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }.also { inputBarBg = it }
    }
    // D5-4: 状态带收进底栏, 原输入行降级为内层水平容器
    inputRowBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val inputRow = inputRowBar
    // D21c: 状态带固定 22dp——模型名/上下文隐藏后 wrap_content 会塌缩, 把面板/接管胶囊压扁
    inputBar.addView(statusWrap, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(22)).apply {
        bottomMargin = dp(2)
    })
    inputBar.addView(inputRow)
    input = object : EditText(this) {
        // 回车去重: DOWN 放行后系统默认 KeyListener 已插入 \n; 若 IME 再 commitText 纯 "\n" 则丢弃,
        // 防微信输入法(sendKeyEvent + commitText 双路径)导致的一次回车双换行
        var downPassed = false
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val base = super.onCreateInputConnection(outAttrs) ?: return null
            val self = this
            return object : InputConnectionWrapper(base, true) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    val t = text?.toString() ?: ""
                    if ((t == "\n" || t == "\r\n") && self.downPassed) {
                        self.downPassed = false
                        return true
                    }
                    return super.commitText(text, newCursorPosition)
                }
            }
        }
    }.apply {
        var lastEnterInsert = 0L
        var nlCount = 0
        hint = getString(R.string.ma_hint_input)
        textSize = 15f
        // 显式声明多行文本类型: 未设 MULTI_LINE 时部分输入法会错误地把回车按两次插入
        setInputType(EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE)
        setSingleLine(false)
        minLines = 1
        maxLines = 4
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
        background = inputPillBg(Ui.INPUT_BG)
        setTextColor(Ui.TEXT)
        setHintTextColor(Ui.SUB)
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { onSend(); true } else false
        }
        imeOptions = EditorInfo.IME_ACTION_SEND
        // 回车放行 DOWN(系统默认 KeyListener 插入 \n, 百度 sendKeyEvent 路径); 吞掉 UP/MULTIPLE 防重复。
        // 微信输入法在 DOWN 系统插入后还会 commitText("\n"), 由 InputConnection 包装层去重丢弃, 避免双换行。
        setOnKeyListener { v, keyCode, e ->
            if (keyCode != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
            when (e.action) {
                KeyEvent.ACTION_DOWN -> {
                    downPassed = true
                    false
                }
                KeyEvent.ACTION_UP -> true
                KeyEvent.ACTION_MULTIPLE -> true
                else -> false
            }
        }
        // 键盘收起(光标已清)后再次点击: 只恢复焦点与键盘; 不再强制 setSelection 到末尾,
        // 光标定位交给系统默认(点哪光标哪), 否则无法点击定位到任意文本位置
        setOnClickListener { view ->
            view.requestFocus()
            // 键盘目标态已置位时不再重复 showSoftInput(重复请求会打断正在跑的 insets 动画 -> 闪一下)
            if (!imeTargetShown) {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.showSoftInput(view, 0)
            }
        }
        // 底栏交互: 输入文字时隐藏麦克风显示发送按钮, 清空后恢复麦克风
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            // 曾在此把 \n\n 归一为单个 \n 兜底"输入法双行"——但会吞掉用户刻意连续换行/空行分段，
            // 导致回车只能换一行; 现 MULTI_LINE 输入类型 + Enter 深度拦截已防双行, 删除归一以支持自由多行
            override fun afterTextChanged(s: Editable?) {
                val n = s?.count { it == '\n' } ?: 0
                if (n > nlCount) lastEnterInsert = android.os.SystemClock.uptimeMillis()
                nlCount = n
                updateInputMode()
            }
        })
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // 输入区容器: 输入框与"按住说话"胶囊叠放在同一 FrameLayout 内, speakBar 作为浮层盖在 input 上
    // 语音模式下 input 用 INVISIBLE(仍占位不重排), 收起结束 INVISIBLE->VISIBLE 不触发 layout, 杜绝闪框
    val inputArea = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    inputArea.addView(input)
    modelBtn = Button(this).apply {
        // D5-5: 模型名移到附件行与拍照/相册/文件同列(挂载在 setupAttachPanelAndSideDrawer)
        // D5-5 fix: 去胶囊底, 次级灰模型名+下拉箭头, 与附件行无底图标同一视觉层级
        // D6-6b: 胶囊底保留但淡化(若隐若现): 半透明白底+描边降透明度
        background = GradientDrawable().apply {
            setColor(0x59FFFFFF)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), (0x4D shl 24) or (Ui.STROKE and 0x00FFFFFF))
        }
        isAllCaps = false
        minHeight = 0
        minWidth = 0
        setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), 0)
        textSize = 12f
        setTextColor(Ui.SUB)
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        maxWidth = dp(110)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply {
            marginEnd = dp(Ui.SP1)
        }
        setOnClickListener { showModelList() }
        Ui.press(this)
    }
    inputRow.addView(inputArea)
    // 按住说话条: 语音模式下以浮层盖在输入框上, 长按录音松手发送, 上滑取消, <1秒不发送
    speakBar = TextView(this).apply {
        text = getString(R.string.ma_hold_to_speak)
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = rounded(dp(22), Ui.SUB)
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        visibility = View.GONE
        setOnTouchListener { _, ev -> handleSpeakTouch(ev); true }
    }
    inputArea.addView(speakBar)
    // 录音入口(麦克风): 点击在 麦克风图标(文字输入) 与 键盘图标(语音模式) 间切换
    // 槽A: 固定 36dp, 与槽B(attachWrap)共同保证输入框左右宽距恒定
    // 无字→语音按钮; 输入文字→切换为附件按钮(原地替换, 不移动)
    val micWrap = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            dp(36), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(Ui.SP2)
        }
    }
    micBtn = Button(this).apply {
        text = ""
        background = micIconBg(false, density = resources.displayMetrics.density)
        isAllCaps = false
        minHeight = 0
        minWidth = 0
        setPadding(0, 0, 0, 0)
        layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
            // 底边距由下方 onGlobalLayout 统一精确计算, 此处只给初始占位值
            bottomMargin = dp(Ui.SP3)
        }
        // 仅当前模型支持语音时展示(预设查内置表, 手动按配置勾选)
        visibility = if (currentModelSupportsVoice()) View.VISIBLE else View.GONE
        setOnClickListener { toggleVoiceMode() }
    }
    micWrap.addView(micBtn)
    attachBtn2 = ImageView(this).apply {
        setImageResource(R.drawable.ic_perm_lock)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        // D6-5: 纯白底+1dp 描边, 告别 72% 透明灰底的浑浊感
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Ui.STROKE)
        }
        setColorFilter(Ui.PRIMARY)
        layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
            bottomMargin = dp(Ui.SP3)
        }
        // 默认隐藏: 输入文字后由 updateInputMode 切换为显示(语音槽让位给门禁)
        isFocusable = false
        visibility = View.GONE
        setOnClickListener { showGateMenu(this) }
    }
    micWrap.addView(attachBtn2)
    inputRow.addView(micWrap)
    // 附件入口(+): 输入框与发送按钮之间, 点击弹出相册/文件/音频
    attachWrap = FrameLayout(this).apply {
        // 固定 36dp 槽位: 附件/发送/停止 三按钮叠放共用此位置, 原地替换内容,
        // 输入框左右宽距与按钮位置全程恒定, 不再随文字状态跳动
        layoutParams = LinearLayout.LayoutParams(
            dp(36), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(Ui.SP2)
        }
    }
    attachBtn = ImageView(this).apply {
        setImageResource(R.drawable.ic_perm_lock)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        // D6-5: 纯白底+1dp 描边, 告别 72% 透明灰底的浑浊感
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Ui.STROKE)
        }
        setColorFilter(Ui.PRIMARY)
        layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
            // 底边距由 onGlobalLayout 统一计算, 此处只给初始占位值
            bottomMargin = dp(Ui.SP3)
        }
        isFocusable = false
        setOnClickListener { showGateMenu(this) }
    }
    attachWrap.addView(attachBtn)
    sendBtn = ImageView(this).apply {
        // D6-5e: 发送按钮换骷髅吉祥物(白骷髅坐按钮自带 blurple 底, 彩色版不去染色)
        setImageResource(R.drawable.ic_send_skull)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = rounded(dp(16), Ui.PRIMARY)
        setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
        layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
            bottomMargin = dp(Ui.SP3)
        }
        // 默认隐藏发送按钮, 输入文字时切换显示 (见 updateInputMode); 与附件按钮原地替换
        visibility = View.GONE
        setOnClickListener {
            // 发送轻震确认(与左抽屉同款, 尊重系统触觉开关, 无需 VIBRATE 权限)
            // 空输入且无附件时不震(与 doSend 判空一致)
            val hasContent = input.text.toString().trim().isNotEmpty() || pendingAttachments.isNotEmpty()
            if (hasContent) {
                performHapticFeedback(
                    if (android.os.Build.VERSION.SDK_INT >= 27)
                        android.view.HapticFeedbackConstants.CLOCK_TICK
                    else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                )
            }
            onSend()
        }
        Ui.press(this)
    }
    attachWrap.addView(sendBtn)
    stopBtn = ImageView(this).apply {
        setImageResource(R.drawable.lucide_square)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setColorFilter(Color.WHITE)
        background = rounded(dp(18), Ui.PRIMARY)
        setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
        visibility = View.GONE
        // 固定 36dp, 与附件/发送同槽位叠放
        layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
            bottomMargin = dp(Ui.SP3)
        }
        setOnClickListener {
            // 2026-10-31 三态停止: 第一击=软停(断链+进程组终止), 按钮保留可点并置灰;
            // 第二击=硬停(说明第一击没刹住, 直接 KILL 进程组重来一遍), 不再出现"点一次就死按钮"
            if (!LocalEngine.cancelRequested) {
                LocalEngine.requestCancel()
                stopBtn.alpha = 0.45f
                android.util.Log.i("Nyral", "stop clicked(soft)")
            } else {
                LocalEngine.requestCancelHard()
                stopBtn.alpha = 0.25f
                android.util.Log.i("Nyral", "stop clicked(hard, repeat)")
            }
        }
        Ui.press(this)
    }
    attachWrap.addView(stopBtn)

    // 记忆预取指示点(2026-11-15): 叠在发送按钮左上角外侧, 默认全透明不打扰
    memDot = View(this).apply {
        background = rounded(dp(3), Ui.SUB)
        layoutParams = FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP or Gravity.START)
        alpha = 0f
        visibility = View.GONE
    }
    attachWrap.addView(memDot)
    memDotReady = true
    inputRow.addView(attachWrap)
}
