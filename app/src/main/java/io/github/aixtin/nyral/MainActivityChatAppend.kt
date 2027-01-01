package io.github.aixtin.nyral

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.memory.add
/** 流式行气泡盒入场: v8.7 去掉"上移+淡入"蹦出动画(使用者反馈消息是'蹦'出来的), 直接显示 */
internal fun MainActivity.enterBubble(v: View) {
    v.post { v.alpha = 1f; v.translationY = 0f }
}

internal fun MainActivity.appendUser(content: String) {
    // D23: 发送即退场——首屏空态只在空会话展示, 使用者气泡出现就移除欢迎卡(原先要等 AI 输出完全量重建才消失)
    removeWelcomeIntro()
    // 阶段4 时间标签: 首条消息或距上条消息 >=30 分钟时, 先插分组标签(appendUser 前 messages 已含本条)
    val last = messages.getOrNull(messages.size - 2)
    val ts = System.currentTimeMillis()
    if (last == null || ts - last.ts >= TIME_TAG_GAP) {
        // 稳定 id: 用消息时间戳 ms 作 rowId, 与重建公式一致, 全量重建后 DiffUtil 视为同一行不再"删+增"闪跳
        chatAdapter.add(ChatRow.TimeTag(ts, formatTimeTag(ts)))
    }
    // 稳定 id: 本条在 messages 中的索引(messages.add 在 appendUser 之后), 与重建公式一致;
    // fix4: 追底挂到 diff 提交后(onCommitted), itemCount 已是新值, 否则 skip 判断用旧值误跳过拉底
    chatAdapter.add(ChatRow.User(sessionBaseSeq + messages.size.toLong(), content, System.currentTimeMillis())) {
        // 新一轮从贴底开始(2026-12-06 抄底): 复位两标记, 使用者气泡落底, 之后交给 alignTurnToViewport 维护
        scrollUserScrolled = false
        chatRec.scrollToPosition(chatAdapter.itemCount - 1)
    }
}

/** 一键到底按钮自动消失延时(2026-12-07): 显示 1.5s 无滑动即藏, 使用者再滑动重现 */
private const val JUMP_FAB_AUTO_HIDE_MS = 1500L

/** 一键到底按钮显隐: 正文阶段(未跟随)且可向下滚动时显示 */
internal fun MainActivity.updateJumpFab() {
    val fab = jumpFab ?: return
    // 09-24 定稿: AI 输出中隐藏(跟随=看打字动画不是读消息, 输出中滚到底只是瞄进度,
    // 无按钮语义); 仅静态显示"跳到最新", 点击一次性回底, 无跟随
    // 12-07 自动消失: 到时隐藏的按钮不因程序化刷新调用重现, 只有使用者滑动清标记才重现
    val show = !session.aiBusy &&
        chatRec.canScrollVertically(1) && !jumpFabAutoHidden
    fab.visibility = if (show) View.VISIBLE else View.GONE
    // 显示即定时: 任何显隐刷新先撤旧定时再重排, 幂等; 到点只藏按钮, 不动滚动状态
    jumpFabHidePending?.let { fab.removeCallbacks(it) }
    jumpFabHidePending = null
    if (show) {
        val r = Runnable {
            jumpFabHidePending = null
            // 定时到点: 静态条件仍成立才藏(期间变忙/贴底由 updateJumpFab 撤定时负责)
            if (!session.aiBusy && chatRec.canScrollVertically(1)) {
                jumpFabAutoHidden = true
                fab.visibility = View.GONE
            }
        }
        jumpFabHidePending = r
        fab.postDelayed(r, JUMP_FAB_AUTO_HIDE_MS)
    }
}

internal fun MainActivity.appendSys(content: String) {
    chatAdapter.add(ChatRow.Sys(nextTempRowId(), content)) { chatRec.post { alignTurnToViewport() } }
}

/** 温和错误卡(带重试): 流式出错入行, 取代原红字 Sys 行(2026-10-29) */
internal fun MainActivity.appendError(msg: String, detail: String = "") {
    chatAdapter.add(ChatRow.Error(nextTempRowId(), msg, detail)) { chatRec.post { alignTurnToViewport() } }
}

/** 新会话开场介绍卡片：首启/新建会话时展示（文案集中在 strings.xml 便于迭代，预留可进化接口） */
internal fun MainActivity.appendWelcomeIntro() {
    // D23: 幂等——浏览器关闭恢复等路径可能重复调用, 已有欢迎卡不再叠加
    if (chatRows.any { it is ChatRow.Welcome }) return
    chatAdapter.add(ChatRow.Welcome(nextTempRowId())) {
        chatRec.post {
            // 12-09 冷启动跳动根因: 首启先上欢迎卡、随即打开最近会话, 本回调迟到时
            // 会话行已接管(chatRows 无欢迎卡), alignTurnToViewport 走"末行未布局"兜底
            // 把视口指到会话末行顶部(真机取证 LAST_NULL_TRACE), 落底前闪出"最新消息顶部"。
            // 欢迎卡已被移除时不再对齐, 落底交给 openSession 的 scrollAfterCommit。
            if (chatRows.any { it is ChatRow.Welcome }) alignTurnToViewport()
        }
    }
}

/** D23: 移除首屏欢迎卡(发送消息/打开浏览器时), 无欢迎卡时空跑 */
internal fun MainActivity.removeWelcomeIntro() {
    val w = chatRows.firstOrNull { it is ChatRow.Welcome } ?: return
    chatAdapter.remove(w)
}



/**
 * 空会话首屏(2026-11-29 三版): 极简品牌空态。
 * D6-3: 透明底标志(桌面图标原图带米色圆角底, app 内白底上有贴纸感)。
 * D6-3e: 使用者自绘气泡N标志下加回标题+副标题(参照使用者提供的参考图排版)。
 * D6-4: 空态换骷髅吉祥物(skull-1 内层 + blurple 圆底, VectorDrawable 任意尺寸)。
 */
internal fun MainActivity.welcomeCardView(): View {
    return object : android.widget.LinearLayout(this) {
        // D22: 内容自然高缓存(logo+文案+间距, 不含底留白)。键盘压缩视口时卡片高度变小,
        // 竖向 LinearLayout 按剩余空间测量尾部子项 -> 标题/副标题被裁(副标题归零)。
        // 底部留白按"卡高 - 内容自然高"收缩让位, 满高视口仍是 96dp 不变
        private var naturalH = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                if (naturalH == 0) {
                    var sum = 0
                    for (i in 0 until childCount) {
                        val c = getChildAt(i)
                        c.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                        val mlp = c.layoutParams as ViewGroup.MarginLayoutParams
                        sum += c.measuredHeight + mlp.topMargin + mlp.bottomMargin
                    }
                    naturalH = sum
                }
                setPadding(0, 0, 0, minOf(dp(96), maxOf(0,
                    MeasureSpec.getSize(heightMeasureSpec) - naturalH - dp(16))))
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        // D6-7: 整体上移(底部留白把居中内容顶上去), 使用者反馈默认居中偏下不耐看
        setPadding(0, 0, 0, dp(96))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addView(android.widget.ImageView(this@welcomeCardView).apply {
            setImageResource(R.drawable.welcome_brand)
            layoutParams = LinearLayout.LayoutParams(dp(250), dp(250))
        })
        addView(TextView(this@welcomeCardView).apply {
            text = getString(R.string.welcome_title)
            textSize = 20f
            setTextColor(Ui.TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(24)
            }
        })
        addView(TextView(this@welcomeCardView).apply {
            text = getString(R.string.welcome_subtitle)
            textSize = 14f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        })
    }
}

/** AI ask_user 澄清对话框: 标题+问题正文+候选选项按钮(全宽浅色), 可选自定义输入; 点外部/返回视为取消 */
internal fun MainActivity.showAskUserDialog(question: String, options: List<String>, allowCustom: Boolean, onPick: (String) -> Unit) {
    val picked = AtomicBoolean(false)
    val (dlg, box) = Ui.dialog(this, getString(R.string.ask_user_title), maxHeightRatio = 0.75)
    dlg.setOnDismissListener {
        if (!picked.get()) {
            picked.set(true)
            onPick(getString(R.string.ask_user_cancel))
        }
    }
    box.addView(Ui.dialogText(this, question))
    options.forEach { opt ->
        box.addView(TextView(this).apply {
            text = opt
            textSize = 15f
            gravity = Gravity.CENTER
            isClickable = true
            setTextColor(Ui.PRIMARY)
            background = Ui.rounded(Ui.PRIMARY_LIGHT, 12, this@showAskUserDialog)
            setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
            Ui.press(this)
            setOnClickListener {
                picked.set(true)
                dlg.dismiss()
                onPick(getString(R.string.ask_user_pick, opt))
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP2)
        })
    }
    if (allowCustom) {
        val edit = Ui.input(this, getString(R.string.ask_user_custom_hint))
        // 与选项行同款间距(2026-12-02): 输入框原本贴着最后一个选项, 补 8dp 上边距
        box.addView(edit, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP2)
        })
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(Ui.SP3), 0, 0)
            addView(Ui.dialogCancelBtn(this@showAskUserDialog, getString(R.string.ask_user_submit), {
                val t = edit.text.toString().trim()
                if (t.isEmpty()) {
                    Toast.makeText(this@showAskUserDialog, getString(R.string.ask_user_empty), Toast.LENGTH_SHORT).show()
                    return@dialogCancelBtn
                }
                picked.set(true)
                dlg.dismiss()
                onPick(getString(R.string.ask_user_typed, t))
            }))
        })
    }
    dlg.show()
}
