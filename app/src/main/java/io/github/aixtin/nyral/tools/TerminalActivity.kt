package io.github.aixtin.nyral.tools

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import kotlin.concurrent.thread
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.debug.inputText
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.LocalEngine

/**
 * 使用者终端(2026-12-24): 与 AI 共用同一终端/日志/锁。
 * 输入画在画布最后一行 $ 后面, 隐藏输入框接键盘, 新输出往下长不插入重排。
 */
class TerminalActivity : Activity() {
    private lateinit var termView: TerminalView
    private lateinit var input: EditText
    private val history = mutableListOf<String>()
    private var histIdx = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)
        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, "终端"))
        termView = TerminalView(this).apply { textColor = 0xFFD8D8E0.toInt() }
        root.addView(termView, LinearLayout.LayoutParams(-1, 0, 1f))
        input = EditText(this).apply {
            typeface = Typeface.MONOSPACE
            setSingleLine()
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(-1, 2)
            setTextColor(android.graphics.Color.TRANSPARENT)
            setHintTextColor(android.graphics.Color.TRANSPARENT)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                    submit(); true
                } else false
            }
        }
        root.addView(input)
        val keys = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xFF101014.toInt()) }
        fun key(label: String, act: () -> Unit) {
            keys.addView(Button(this).apply {
                text = label; textSize = 12f
                setTextColor(0xFFD8D8E0.toInt())
                background = Ui.rounded(0xFF23232B.toInt(), 8, this@TerminalActivity)
                setOnClickListener { act() }
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(6, 6, 6, 6)
                }
            })
        }
        key("Ctrl+C") { LocalEngine.cancelRequested = true; append("^C") }
        key("↑") { if (histIdx > 0) { histIdx--; input.setText(history[histIdx]); input.setSelection(input.text.length) } }
        key("↓") { if (histIdx < history.size - 1) { histIdx++; input.setText(history[histIdx]) } else { histIdx = history.size; input.text.clear() } }
        key("清屏") { termView.clear() }
        root.addView(keys)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            val ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            val nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            v.setPadding(0, top, 0, maxOf(ime, nav))
            termView.scrollToBottom(); termView.invalidate()
            insets
        }
        setContentView(root)
        append("敲 help 列工具, 工具名 --help 看说明书")
        // 历史回放 + AI 同步(2026-12-24): 共用屏幕历史, 退出再进不丢
        TerminalExec.screenTail().forEach { append(it) }
        TerminalExec.screenListener = { entry -> runOnUiThread { if (entry == "\u0000CLEAR") termView.clear() else append(entry) } }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { termView.inputText = e?.toString() ?: "" }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        termView.onTap = {
            input.requestFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.showSoftInput(input, 0)
        }
        input.requestFocus()
        input.postDelayed({
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.showSoftInput(input, 0)
        }, 300)
    }

    private fun submit() {
        val line = input.text.toString().trim()
        if (line.isEmpty()) return
        input.text.clear()
        history.add(line); histIdx = history.size
        thread { TerminalExec.run(this, line, TermLock.Holder.USER) }
    }

    private fun append(s: String) { termView.append(s) }

    override fun onDestroy() {
        TerminalExec.screenListener = null
        super.onDestroy()
    }
}
