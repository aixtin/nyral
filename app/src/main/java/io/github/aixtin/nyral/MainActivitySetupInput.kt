package io.github.aixtin.nyral

import android.content.Context

import android.graphics.Color
import io.github.aixtin.nyral.Diag as Log
import android.graphics.drawable.GradientDrawable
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
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.micIconBg
import io.github.aixtin.nyral.app.onSend
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.updateInputMode
import io.github.aixtin.nyral.chat.catchUpTypewriter
import io.github.aixtin.nyral.chat.showMoreSheet
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.requestCancel
import io.github.aixtin.nyral.model.requestCancelHard
import io.github.aixtin.nyral.app.handleSpeakTouch
import io.github.aixtin.nyral.app.toggleVoiceMode
internal fun MainActivity.setupBodyAndInputArea() {
    // 内容容器: chatRec+inputBar 整体, 键盘弹出时高度动画缩小 = 消息+输入框上移, 标题栏与背景不动(同微信)
    bodyWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    // 消息区独立 FrameLayout: 浮层 overlay 不占位, 聊天区高度恒定防气泡抖动
    chatArea = FrameLayout(this)
    chatArea.addView(chatRec, FrameLayout.LayoutParams(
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
            activeAiHolder?.catchUpTypewriter()   // 一键到底: 追平积压(2026-12-12)
            jumpToBottom()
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

    // 三件独立悬浮: 状态带只占位, 输入行本身不再包白卡
    inputBar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isMotionEventSplittingEnabled = false
        clipChildren = false
        clipToPadding = false
        setPadding(dp(13), dp(10), dp(13), 0)
        background = null
    }
    inputRowBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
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
        minHeight = dp(44)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP4), dp(Ui.SP2), dp(Ui.SP4), dp(Ui.SP2))
        background = inputPillBg(Ui.INPUT_BG)
        setTextColor(Ui.TEXT)
        setHintTextColor(0xFF9A9CA6.toInt())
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
            // 曾在此把 \n\n 归一为单个 \n 兜底"输入法双行"——但会吞掉使用者刻意连续换行/空行分段，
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
    plusBtn = ImageView(this).apply {
        setImageResource(R.drawable.ic_plus)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(9), dp(9), dp(9), dp(9))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        elevation = dp(2).toFloat()
        setColorFilter(0xFF3A3D47.toInt())
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            marginEnd = dp(10)
        }
        setOnClickListener { showMoreSheet() }
        Ui.press(this)
    }
    inputRow.addView(plusBtn)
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
    // 右侧独立操作钮: 空态语音 / 输入后渐变发送 / 输出时停止, 共用 42dp 槽位
    actionWrap = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            marginStart = dp(10)
        }
    }
    micBtn = ImageView(this).apply {
        setImageDrawable(micIconBg(false, density = resources.displayMetrics.density))
        // 12-15: 与左侧加号钮同款——白底圆钮 + 9dp 内边距 + 投影, 图标同色
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(9), dp(9), dp(9), dp(9))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        elevation = dp(2).toFloat()
        layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
        visibility = if (currentModelSupportsVoice()) View.VISIBLE else View.GONE
        setOnClickListener { toggleVoiceMode() }
        Ui.press(this)
    }
    actionWrap.addView(micBtn)
    sendBtn = ImageView(this).apply {
        setImageResource(R.drawable.ic_send_plane)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xFF8D98EB.toInt(), 0xFFB79BF0.toInt())
        ).apply { shape = GradientDrawable.OVAL }
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
        visibility = View.GONE
        setOnClickListener {
            val hasContent = input.text.toString().trim().isNotEmpty() || pendingAttachments.isNotEmpty()
            if (hasContent) {
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            onSend()
        }
        Ui.press(this)
    }
    actionWrap.addView(sendBtn)
    stopBtn = ImageView(this).apply {
        setImageResource(R.drawable.lucide_square)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setColorFilter(Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Ui.PRIMARY)
        }
        setPadding(dp(10), dp(10), dp(10), dp(10))
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
        setOnClickListener {
            if (!LocalEngine.cancelRequested) {
                LocalEngine.requestCancel()
                stopBtn.alpha = 0.45f
                Log.i("Nyral", "stop clicked(soft)")
            } else {
                LocalEngine.requestCancelHard()
                stopBtn.alpha = 0.25f
                Log.i("Nyral", "stop clicked(hard, repeat)")
            }
        }
        Ui.press(this)
    }
    actionWrap.addView(stopBtn)

    memDot = View(this).apply {
        background = rounded(dp(3), Ui.SUB)
        layoutParams = FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP or Gravity.START)
        alpha = 0f
        visibility = View.GONE
    }
    actionWrap.addView(memDot)
    memDotReady = true
    inputRow.addView(actionWrap)
}

/** 当前模型是否支持语音输入: 预设=内置能力表, 手动=使用者配置勾选(与附件弹窗能力判断同一来源; 原在已删的浏览器面板文件, 迁到输入区) */
internal fun MainActivity.currentModelSupportsVoice(): Boolean =
    ApiConfig.snapshot().hasCap(ApiConfig.CAP_AUDIO)
