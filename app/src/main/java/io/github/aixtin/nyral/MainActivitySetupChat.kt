package io.github.aixtin.nyral

import android.content.Context

import android.graphics.Outline
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import android.widget.ImageView
import android.widget.TextView
import io.github.aixtin.nyral.app.NyralLayoutManager
import io.github.aixtin.nyral.app.NyralRecyclerView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dismissGatePopup
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.drawerRadiusPx
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.openDrawer
import io.github.aixtin.nyral.app.outline
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.sBubblePlayers
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.app.toggleTokenPanel
import io.github.aixtin.nyral.chat.ChatAdapter
import io.github.aixtin.nyral.chat.catchUpTypewriter
import io.github.aixtin.nyral.debug.touch
import io.github.aixtin.nyral.files.isTouchInsideAttachPreview
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.settings.PersonaConfig
import io.github.aixtin.nyral.settings.PersonalityActivity
import io.github.aixtin.nyral.voice.VoiceConfig
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.voice.VoiceState
import io.github.aixtin.nyral.app.sScrolling
internal fun MainActivity.setupRootLayout() {
    root = object : FrameLayout(this) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (drawerDrag.onIntercept(ev)) return true
            return super.onInterceptTouchEvent(ev)
        }
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (drawerDrag.onTouch(ev)) return true
            return super.onTouchEvent(ev)
        }
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            // 侧栏门禁弹窗是非 focusable 浮层, 外部点击在这里统一收起
            if (ev.action == MotionEvent.ACTION_DOWN && gatePopup?.isShowing == true) {
                val pr = android.graphics.Rect()
                gatePopup?.contentView?.getGlobalVisibleRect(pr)
                if (!pr.contains(ev.rawX.toInt(), ev.rawY.toInt())) dismissGatePopup()
            }
            swipeDetector.onTouchEvent(ev)
            // 键盘弹起时, 点击输入区以外(消息区/背景/标题栏)收起键盘并清光标; 未弹键盘或点击输入框/按钮时不影响
            // 优化(2026-09-18 全面扫描): hideSoftInput 的 binder 同步调用会阻塞 UP 分发链, post 到下一帧执行
            if (ev.action == MotionEvent.ACTION_UP && inputBarOrNull() != null &&
                !isTouchInsideAttachPreview(ev.rawX, ev.rawY)) {
                val i3 = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                if (i3?.isActive == true) {
                    val loc = IntArray(2)
                    inputBar.getLocationInWindow(loc)
                    val inInputBar = ev.rawY.toInt() >= loc[1] - dp(8)
                    // 抽屉搜索有自己的输入框, 不能被主聊天页的“点外部收键盘”逻辑误伤
                    val searchRect = Rect()
                    val inDrawerSearch = searchWrap.getGlobalVisibleRect(searchRect) &&
                        searchRect.contains(ev.rawX.toInt(), ev.rawY.toInt())
                    // 浮层(安全面板等)自带输入框: 触点在浮层内容上时不代收键盘, 由浮层自管
                    val touchX = ev.rawX.toInt()
                    val touchY = ev.rawY.toInt()
                    if (!inInputBar && !inDrawerSearch && !FloatingIme.isInsideVisibleContent(touchX, touchY)) {
                        post {
                            i3.hideSoftInputFromWindow(input.windowToken, 0)
                            if (input.isFocused) input.clearFocus()
                        }
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        // root 作为透明壳: 壁纸改挂独立 bgLayer, 避免 adjustResize 下窗口被键盘压缩时背景跟随抬起
        setBackgroundColor(Color.TRANSPARENT)
    }
    // 独立固定背景层: 全屏高度锁死, 键盘弹出压缩 root 时背景保持顶部不动(壁纸不跟随抬起)
    bgLayer = FrameLayout(this).apply {
        setBackgroundColor(Color.TRANSPARENT)
    }
    root.addView(bgLayer, 0, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    main = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // 透明: 让挂在 bgLayer 的聊天背景(预设渐变/自定义图)透出来, 否则不透明底色会盖住背景
        setBackgroundColor(Color.TRANSPARENT)
    }
    // 抽屉展开联动: 主界面整体作为"下沉卡片", 圆角 0→20dp 由 outline 驱动(进度 0 时直角不裁剪)
    // bgLayer 是"卡片表面"(壁纸/底色都画在它上面), 抽屉推挤时它才是被看见的那张卡:
    // 圆角与裁剪必须给它, main 只是透明的内容层, 裁 main 什么也裁不到(同级视图不受影响)
    bgLayer.clipToOutline = true
    bgLayer.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, drawerRadiusPx())
        }
    }
    main.clipToOutline = true
    main.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height,
                drawerRadiusPx())
        }
    }

    // 标题栏
    titleBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        // 2026-12-13: 上下内边距收到 4dp —— 顶栏高度改成固定 48dp(见 addView), 不再由头像尺寸撑高
        setPadding(dp(Ui.SP2), dp(Ui.SP1), dp(Ui.SP2), dp(Ui.SP1))
        // 对侧圆角: 顶栏左下/右下两角圆角(内侧两角), 左上/右上直角贴屏顶; 抽屉联动时外侧两角圆角化
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            val r = dp(16).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
        }.also { titleBarBg = it }
        gravity = Gravity.CENTER_VERTICAL
    }
    // 左上角头像按钮(2026-12-13): 头像取代汉堡当抽屉入口——短按展开抽屉, 长按进个人资料。
    // 40dp 外圈(1dp 极浅描边环)包 36dp 头像: 不至于比标题更抢眼, 又保留了"这里能点开侧栏"的入口;
    // 没设头像时由 bindAvatar 兜底成品牌紫圆+首字母, 不会露出一个空灰圆。
    val avatarBtn = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            // 左边界与正文对齐(8dp 顶栏 padding + 16dp = 24dp)
            marginStart = dp(Ui.SP4)
            marginEnd = dp(Ui.SP2)
        }
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(1), (Ui.SUB and 0x00FFFFFF) or 0x26000000)
        }
        setPadding(dp(2), dp(2), dp(2), dp(2))
        setOnClickListener { openDrawer() }
        setOnLongClickListener {
            // 头像属于 AI 侧, 长按进 AI 人设页(使用者头像在侧栏个人资料里)
            startActivity(Intent(this@setupRootLayout, PersonalityActivity::class.java))
            true
        }
        Ui.press(this)
    }
    val avatarFace = TextView(this@setupRootLayout).apply {
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        gravity = Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
        setTextColor(Color.WHITE)
    }
    avatarBtn.addView(avatarFace)
    titleBar.addView(avatarBtn)
    // 顶栏代表的是"AI 这一侧"(2026-12-13): 头像取 AI 头像, 长按进 AI 人设页(可改头像与名字)
    bindAvatar(avatarFace, true, dp(36))
    titleAvatarFace = avatarFace
    titleBar.addView(TextView(this).apply {
        text = PersonaConfig.aiName()
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTypeface(typeface, Typeface.BOLD)
        // 顶栏标题用主题色(2026-12-13): 这里是 AI 的名字, 跟正文黑白拉开
        setTextColor(Ui.PRIMARY)
        // D5-2: 标题左对齐(Discord 频道名), 不再居中
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        // 点名字 = 改名字/人设(此前是外观设置入口); 外观设置仍在侧栏
        setOnClickListener { startActivity(Intent(this@setupRootLayout, PersonalityActivity::class.java)) }
        Ui.press(this)
    }.also { mainTitleText = it })
    // 右上角语音总开关: 关掉后不再自动朗读回复（手动点喇叭重听仍可用）
    val voiceToggle = ImageView(this).apply {
        setColorFilter(Ui.TEXT)
        setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
        setOnClickListener {
            val on = !VoiceConfig.enabled(this@setupRootLayout)
            VoiceConfig.setEnabled(this@setupRootLayout, on)
            if (!on) VoiceSpeaker.stop()
            VoicePulse.stop(this)
            setImageResource(if (on) R.drawable.ic_voice_on else R.drawable.ic_voice_off)
            android.widget.Toast.makeText(
                this@setupRootLayout,
                if (on) this@setupRootLayout.getString(R.string.voice_auto_on) else this@setupRootLayout.getString(R.string.voice_auto_off),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
        Ui.press(this)
        post { setImageResource(if (VoiceConfig.enabled(this@setupRootLayout)) R.drawable.ic_voice_on else R.drawable.ic_voice_off) }
    }
    titleBar.addView(voiceToggle)
    // 顶栏图标跟随播放态：播放中染主色，停下恢复正文色（关闭时始终是灰色划掉态）
    VoiceState.observe { on ->
        voiceToggle.post {
            if (on && VoiceConfig.enabled(this@setupRootLayout)) {
                VoicePulse.start(voiceToggle, Ui.PRIMARY)
            } else {
                VoicePulse.stop(voiceToggle)
                voiceToggle.setColorFilter(Ui.TEXT)
                voiceToggle.setImageResource(
                    if (VoiceConfig.enabled(this@setupRootLayout)) R.drawable.ic_voice_on
                    else R.drawable.ic_voice_off
                )
            }
        }
    }
    titleBar.addView(ImageView(this).apply {
        setColorFilter(Ui.TEXT)
        setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
        setOnClickListener { toggleTokenPanel() }
        Ui.press(this)
        post { setImageResource(R.drawable.lucide_gauge) }
    })
    // 栏高固定 48dp(2026-12-13): 之前是 WRAP_CONTENT, 头像从 30 加到 36dp 就把整条顶栏顶高了 6dp。
    // 高度不该跟着内容物变大, 内容垂直线程由 gravity 居中承担; 40dp 头像 + 4dp 上下内边距正好 48dp。
    main.addView(titleBar, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
    // 状态带: 24dp 细条, 左"模型 · 上下文 tok", 右侧圆点(输出中主色/空闲灰色)
    statusWrap = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // 右侧不留内边距, 与状态带底色右缘齐平
        setPadding(dp(Ui.SP3), 0, 0, 0)
        // D5-4: 状态带收进底栏(输入行上方), 融入底栏底色, 不再是独立浮动胶囊
        // D5-5: 模型名移附件行按钮/上下文看Σ, 状态带默认隐藏
        visibility = View.GONE
    }
    statusDot = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Ui.SUB)
        }
        layoutParams = LinearLayout.LayoutParams(dp(Ui.SP1), dp(Ui.SP1)).apply { rightMargin = dp(Ui.SP2) }
    }
    // 模型名: 唯一可压缩的一段, weight=1; 超长走中间省略, 保住尾部版本号
    statusModel = TextView(this).apply {
        textSize = 11f
        setTextColor(Ui.SUB)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.MIDDLE
        letterSpacing = 0.02f
        // 2026-11-10: 不再 weight=1 撑到右端; 模型名瘦身后让「上下文」紧跟其后
        maxWidth = dp(200)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        // 点状态带 = 展开 token 明细面板(与右上角 ∑ 同入口)
        setOnClickListener { toggleTokenPanel() }
        Ui.press(this)
    }
    statusWrap.addView(statusModel)
    // 上下文用量: wrap_content 不参与压缩, 模型名再长也挤不掉它(2026-11-10 修: 曾整条单 TextView, 长模型名把用量省略掉)
    statusCtx = TextView(this).apply {
        textSize = 11f
        setTextColor(Ui.SUB)
        isSingleLine = true
        letterSpacing = 0.02f
        setPadding(dp(Ui.SP2), 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { toggleTokenPanel() }
        Ui.press(this)
    }
    statusWrap.addView(statusCtx)
    statusStripReady = true
}
internal fun MainActivity.setupChatList() {
    // 消息区: RecyclerView 可回收传送带——只保留屏幕内可见的气泡, 滚出屏幕即回收销毁,
    // 滚回复用同一框架塞新内容, 不随聊天变长无限堆叠 View(解决 ScrollView+LinearLayout 长会话卡顿/内存增长)
    chatAdapter = ChatAdapter(chatRows, { row -> buildRowView(row) },
        { row -> chatRowPoolType(row) }, { v, row -> bindPooledView(v, row) })
    chatRec = NyralRecyclerView(this).apply {
        layoutManager = NyralLayoutManager(this@setupChatList)
        adapter = chatAdapter
        setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(30))
        // 底部让位区(padding)不透画: 消息滚过底栏上缘即被裁掉, 与顶栏一致——
        // 栏透明(alpha/毛玻璃)时消息不再透出底栏与文字图标叠画(2026-11-29 使用者反馈)
        clipToPadding = true
        clipChildren = false   // item 气泡阴影不被列表裁剪
        overScrollMode = View.OVER_SCROLL_ALWAYS
        // 修复1: 关闭 item 变化动画(流式中气泡高度增长触发重排动画=跳动) + 加大离屏缓存
        itemAnimator = null
        setItemViewCacheSize(20)
        // 触摸状态(2026-12-12 抄底): 不再用 OnTouchListener 维护"冻结/上翻"标记。气泡、工具卡、
        // 折叠头都是可点击子视图, 会吃掉 DOWN 与 UP, 列表只偶尔收到 MOVE, 粘性标记一旦置真就再也
        // 清不掉——打字机停半截、收尾揭示与自动滚动全部挂死(真机取证 12-12 16:58 卡 797/811 近两小时)。
        // 冻结改由 NyralRecyclerView.dispatchTouchEvent 记录的 fingerDown 驱动(松手自动恢复),
        // 上翻阅读标记由下方 onScrollStateChanged 的 DRAGGING 置位(只有真拖动才进入该状态)。
        // 使用者滚回底部附近时恢复自动追底(上翻阅读仅在离开底部期间让位, 复活旧 ScrollView 版 scrollUserScrolled 语义)
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            // fix6: Telegram 式拖动列表时收起键盘(使用者翻阅历史意图明确), 文字保留不清空
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                // QQ 式滚动暂停: 滚动起即暂停所有内嵌播放器(冻结帧停解码省资源),
                // 松手先"原地恢复"在屏播放器(不重建不从头重播), 再错峰补建无播放器的视频行。
                // 此前松手无条件 notify 所有可见视频行——连正在播的行也整行重建 → 从头重播闪变
                // + 整行重绑卡顿(09-19 使用者反馈"概率性播放、卡顿依旧"主因之一)
                val wasScrolling = sScrolling
                sScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                if (sScrolling && !wasScrolling) {
                    for (p in sBubblePlayers.toList()) { try { p.pause() } catch (_: Exception) {} }
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE && wasScrolling) {
                    // QQ 式统一对账: 以当前可见行为唯一真相, 杀离屏/续播可见/按序补建,
                    // 名额只发可见行, 不再有"离屏行抢名额"的打架(09-19 15 视频连续发送反馈重构)
                    // 补建放下一帧: 避免松手帧同步连建多个 ExoPlayer prepare 硬解码卡顿
                    rv.post { reconcileVideoBubbles(rv) }
                }
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    // 上翻阅读标记(2026-12-12): 只有真的拖动列表才进入 DRAGGING, 比 OnTouchListener
                    // 的 MOVE 判据可靠——后者会在气泡消费按下时收到"无 DOWN 的 MOVE", 拿陈旧坐标误判
                    scrollUserScrolled = true
                    scrollLog("DRAGGING -> scrollUserScrolled=true(使用者拖动, 自动跟随让位)")
                    // 静态上滑时刷新一键到底显隐(09-24): 输出中按钮隐藏后, 显隐刷新只剩
                    // 输出中的高频调用点, 静态滚动后无人调 -> 按钮永远不出现
                    updateJumpFab()
                    // 修复10: 包在 post 里——hideSoftInput 的 binder 同步调用会阻塞 touch 分发链,
                    // 拖动起始帧被卡 = "停顿一瞬才继续滚动"; post 到下一帧执行避开关键帧
                    rv.post {
                        val act = context as? android.app.Activity
                        val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        act?.currentFocus?.let { f ->
                            imm?.hideSoftInputFromWindow(f.windowToken, 0)
                            f.clearFocus()
                        }
                    }
                }
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateJumpFab()   // 惯性滚动停: 按最终位置刷新显隐(09-24)
                    // 贴底再上滑(2026-12-23 使用者复现): 已在底部继续上滑只进 DRAGGING
                    // 置 scrollUserScrolled, 位置不动、dy=0, onScrolled 的稳定贴底清除
                    // 永不触发, 残留标记挡死键盘 lift。停稳时若几何仍在底部, 按
                    // onScrolled 同款双帧确认派生解除(防单帧伪贴底误清)。
                    if (scrollUserScrolled && !rv.canScrollVertically(1)) {
                        rv.postOnAnimation {
                            if (scrollUserScrolled && !rv.canScrollVertically(1) &&
                                rv.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                                scrollUserScrolled = false
                                scrollLog("停稳贴底 -> scrollUserScrolled=false(派生解除, 恢复自动跟随)")
                                activeAiHolder?.catchUpTypewriter()
                                updateJumpFab()
                            }
                        }
                    }
                }
            }
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // 使用者再次滑动(2026-12-07): 清自动隐藏标记, 按钮重现并重新定时;
                // 无滑动 1.5s 后再消失(程序滚动同样重现, 静止后照常定时隐藏)
                if (dy != 0 && jumpFabAutoHidden) {
                    jumpFabAutoHidden = false
                    updateJumpFab()
                }
                // 覆盖式下拉面板不随 item 滚动: 一滚动立即收起(09-25)
                // 09-25 崩溃修复: onScrolled 可能在 RV 布局帧内同步回调, 直接 removeView
                // 会破坏 chatArea 正在进行的 layoutChildren 遍历(child.getVisibility NPE on null);
                // post 延迟到布局遍历完成后移除, 幂等(removeDropPanel 已判 parent)
                if (statusDropPanel != null) {
                    chatArea.post { if (statusDropPanel != null) dismissStatusDrop(false) }
                }
                // FAB 显隐兜底(09-24): 显隐刷新点不全(视口冻结恢复等程序滚动后无人调),
                // 每帧轻量比对期望态, 不一致才刷新(程序/使用者滚动全覆盖)
                val fabV = jumpFab
                if (fabV != null && (fabV.visibility == View.VISIBLE) !=
                    (!session.aiBusy &&
                        rv.canScrollVertically(1) && !jumpFabAutoHidden)) {
                    updateJumpFab()
                }
                if (!scrollUserScrolled) return
                // 吸底修复: 原判据 findLastVisibleItemPosition >= count-2 在长气泡场景恒真
                // (末条比视口高时上翻中视口底端始终"看得见"末条) → 误翻 false → 程序拉底畅通;
                // 改用 canScrollVertically(1): 真的无法再向下滚才算贴底
                // 吸底复发修复(2026-09-18 录屏13s形态): 占位→渲染替换使列表高度瞬时变化,
                // RV clamp 滚动位置会出现单帧"伪贴底"(canScrollVertically(1) 瞬时 false),
                // 旧逻辑一帧即解除 scrollUserScrolled 守卫, 随后流式/迟到拉底畅通无阻
                // = 上翻历史被瞬间抽到最新消息(快速吸底);
                // 改为 postOnAnimation 下一动画帧(当帧布局完成后)二次确认, 布局挤动的
                // 单帧误判被滤除, 只有真稳定贴底才恢复自动追底
                if (!rv.canScrollVertically(1)) {
                    rv.postOnAnimation {
                        if (!rv.canScrollVertically(1)) {
                            scrollUserScrolled = false
                            scrollLog("稳定贴底 -> scrollUserScrolled=false(恢复自动跟随)")
                            activeAiHolder?.catchUpTypewriter()   // 滚回底部: 追平积压(2026-12-12)
                            updateJumpFab()   // 贴底恢复追底: 按需隐藏按钮(09-24)
                        }
                    }
                }
            }
        })
    }
    chatAdapter.recyclerView = chatRec
    applyChatBackground()
}


