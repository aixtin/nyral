package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import kotlinx.coroutines.cancel
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.debug.now

/** 键盘动画进度日志采样: 每 200px 一桶, 只在桶内前 40px 打一行, 避免逐帧刷屏 */
private const val IME_LOG_BUCKET_PX = 200
private const val IME_LOG_BUCKET_EDGE_PX = 40

internal fun MainActivity.setupKeyboardInsets() {
    // 键盘检测: WindowInsets.ime()(API30+) 精确报告键盘高度(adjustNothing 下不被窗口吸收)。
    // setDecorFitsSystemWindows(false) 让系统不自动消化 insets, 完整派发到内容层(含 IME), 我们统一处理:
    // 主内容避开状态栏/导航栏(fitsSystemWindows 的替代), 键盘弹起 bodyWrap 高度压缩到键盘顶,
    // 键盘收起(返回键/下滑/点空白) bodyWrap 恢复满高且输入框光标跟随关闭, 再次点击输入框可恢复继续输入
    window.setDecorFitsSystemWindows(false)
    var imeFloating = false  // QQ 式悬浮模式: 惯性滚动中弹键盘, bodyWrap 不压缩, 仅输入区悬浮到键盘顶
    var imeAnimator: android.animation.ValueAnimator? = null
    // bodyWrapFullH 已提升为成员(面板高度需与视口共用同一满高基准)
    var lastImeH = 0
    var prevCompressH = 0  // 压缩模式上一帧 bodyWrap 高度, 用于末条不可见时按压缩增量滚动
    var lastProgressImeH = 0  // onProgress 最后一帧键盘高度, onEnd 据此判断动画方向(收起方向需兜底恢复)
    var animSbBottom = 0  // 动画开始前导航栏高快照: 动画期间 systemBars 读数会漂移(实测 sb 48->248), 恢复基准需用快照
    var animStartImeH = 0  // 动画开始前 ime 高快照: onEnd 判断动画方向(弹出/收回), 收回结束立即恢复不等最终 insets 回调
    var imeFloatingListener: RecyclerView.OnScrollListener? = null
    var lastImeAnimAt = 0L  // 键盘动画最近一帧时刻(onPrepare/onProgress/onEnd 更新), 对账判残留用
    // 键盘收回时 bodyWrap 平滑补完剩余距离: 系统 insets 动画最后几帧 onProgress 可能提前停止,
    // bodyWrap 停在中间高度, 直接恢复权重会从中间跳变到满高(停顿卡一下);
    // 用短动画把剩余高度补完再还原权重, 与键盘收回观感无缝衔接
    fun smoothRestoreBodyWrap() {
        // 补完动画已在跑: 不重启, 交给它收尾(insets 回调与 onEnd post 可能双触发)
        if (imeAnimator?.isRunning == true) return
        val lp0 = bodyWrap.layoutParams as LinearLayout.LayoutParams
        if (lp0.weight == 1f) return
        val remain = bodyWrapFullH - lp0.height
        if (remain <= dp(8)) {
            lp0.height = 0; lp0.weight = 1f
            bodyWrap.layoutParams = lp0
            prevCompressH = bodyWrapFullH
            // fix(09-22): 键盘收回 bodyWrap 恢复全高后聊天区视口变高,
            // 末条若在压缩态贴底则恢复后底部多出空白, 末条贴底对齐(翻历史时不动)
            imeLiftToBottom()
            return
        }
        val startH = lp0.height
        imeAnimator?.cancel()
        imeAnimator = android.animation.ValueAnimator.ofInt(startH, bodyWrapFullH).apply {
            duration = 60
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val lp2 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                val v = animatedValue as Int
                lp2.height = v
                bodyWrap.layoutParams = lp2
                prevCompressH = v
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    val lp3 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                    lp3.height = 0; lp3.weight = 1f
                    bodyWrap.layoutParams = lp3
                    prevCompressH = bodyWrapFullH
                    if (imeAnimator === a) imeAnimator = null
                    // fix(09-22): 平滑恢复动画结束后视口恢复变高, 末条贴底对齐
                    imeLiftToBottom()
                }
            })
            start()
        }
    }
    // 回前台对账(2026-12-22): 开着键盘切后台, 系统收键盘常不派发 insets/不走完动画回调,
    // inImeAnim 残留 true、imeTargetShown 残留 true。回来点输入框键盘瞬时弹出(无逐帧动画),
    // insets 监听见 inImeAnim 就跳过静态压缩 -> 消息不上移被键盘挡住(安卓17/ColorOS 稳定复现)。
    // 对账: 动画标记超 400ms 没新帧即判残留清掉(真动画逐帧更新, 不误伤);
    // 补完动画残留同理取消; 再强制重派 insets, 让监听按真实键盘高度压缩或恢复。
    imeReconcile = {
        val now = android.os.SystemClock.uptimeMillis()
        if (inImeAnim && now - lastImeAnimAt > 400L) {
            Diag.d("NyralIme", "reconcile clear stale inImeAnim idle=${now - lastImeAnimAt}ms " +
                "shown=$imeShown target=$imeTargetShown")
            inImeAnim = false
        }
        if (imeAnimator?.isRunning == true && (imeTargetShown || imeShown)) {
            Diag.d("NyralIme", "reconcile cancel stale restore animator")
            imeAnimator?.cancel()
            imeAnimator = null
        }
        root.requestApplyInsets()
    }
    root.setOnApplyWindowInsetsListener { v, insets ->
        val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
        main.setPadding(0, sb.top, 0, sb.bottom)
        // 抽屉悬浮于 root 上, 不参与 main 的 insets 派发, 需自行避开状态栏/导航栏,
        // 否则 setDecorFitsSystemWindows(false) 下顶部标题栏被状态栏遮挡、底部被导航栏顶低
        drawerPanelOrNull()?.setPadding(0, sb.top, 0, sb.bottom)
        // 汉堡面板悬浮于 root 最顶层: 顶/底不设 padding, URL 底栏贴面板底边(使用者要求无黑边)
        // 表情抽屉同样贴底避开导航栏(顶起式, 同键盘)
        val imeH = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
        lastImeH = imeH
        // 浮层键盘避让统一驱动(2026-12-06 抄底): 安全面板等浮层只注册, 位移在此一处算
        FloatingIme.applyAll(imeH, sb.bottom)
        // fix(11-21): insets 派发的是动画目标值 -> 直接用作用"键盘目标态",
        // 供面板开关判断(键盘正在弹出也算开), 避免动画未落地时的误判
        imeTargetShown = imeH > dp(80)
        if (imeH > dp(80)) setImeHeightVal(imeH)  // fix(11-21): 收口写入, 防异常派发污染基准
        // fix(11-21 抽屉残留): 全高基准改由 bodyWrap 布局回调采样(见下方 addOnLayoutChangeListener)。
        // insets 回调里读到的 height 是"上一次布局"的旧值(main 底部导航 padding 尚未生效),
        // 会采到偏大的窗口高; 曾导致键盘弹起后多压一截/少压一截(表现为键盘上方"隐形抽屉")。
        val lp = bodyWrap.layoutParams as LinearLayout.LayoutParams
        // 抽屉搜索框与聊天输入框共用窗口 insets: 抽屉打开时键盘属于搜索框, 不能压缩主聊天区,
        // 否则聊天输入栏会跟着抬起来(使用者反馈"开汉堡页搜东西, 下面输入框也在动")
        if (imeH > dp(80) && !drawerOpen) {
            // 诊断(2026-12-12): 键盘态一次性快照, 用于定位"键盘起来了输入栏没起来"
            (bodyWrap.layoutParams as? LinearLayout.LayoutParams)?.let {
                Diag.d("NyralIme", "apply ime=$imeH shown=$imeShown anim=$inImeAnim " +
                    "weight=${it.weight} h=${it.height} fullH=$bodyWrapFullH " +
                    "fullClean=$bodyWrapFullClean rootH=${root.height} sb=${sb.bottom}")
            }
            // 补完动画在跑(键盘收回补尾中): 尊重动画不重新压缩, 防"掉下去又上来又下去"震荡
            if (imeAnimator?.isRunning == true) return@setOnApplyWindowInsetsListener insets
            if (!imeShown) {
                // bodyWrapFullH 全高基准必须用公式计算(与 insets targetH 同款),
                // 不能用 bodyWrap.height: 抽屉切键盘时 bodyWrap 仍顶在抽屉顶位(压缩态),
                // 记录压缩高度当全高 -> 键盘收回按错误基准恢复: 输入框先被压到接近顶部、
                // 再停在中间高度卡顿、恢复权重才回底("收回键后跑到顶部又掉中间" bug)
                val tbF = IntArray(2)
                titleBar.getLocationInWindow(tbF)
                bodyWrapFullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                    else (root.height - animSbBottom - (tbF[1] + titleBar.height)).coerceAtLeast(dp(60))
                // fix8/9: 键盘弹出瞬间若列表还在滚动(惯性 SETTLING), 直接打断滚动走压缩分支(QQ 式"滚停即顶"):
                // 悬浮分支有"输入框一帧顶到最终位与键盘动画分家 + 惯性停止后切压缩掉落重合"两段瞬态,
                // 使用者意图本就是点输入框打字, 惯性打断符合预期; 消息顶起由 onProgress 逐帧跟随, 无跳变
                if (chatRec.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                    chatRec.stopScroll()
                }
                imeFloating = false   // fix8: 悬浮分支彻底禁用(硬编码), 统一走压缩分支
                // 键盘瞬时弹出(无动画)路径: 压缩前采样贴底判定, 与 onPrepare 同基准。
                // 切后台回来再点开时采样基准已被幻影压缩/恢复污染, 并上 onStop 存的判定
                // (使用者拖动接管时作废), 消费后清标记防下次误用
                imeFollowBottom = imeWasAtBottom() || (imeResumeFollow && !scrollUserScrolled)
                Diag.d("NyralIme", "static sample follow=$imeFollowBottom resumeFollow=$imeResumeFollow " +
                    "userScrolled=$scrollUserScrolled chatH=${chatRec.height}")
                imeResumeFollow = false
                lp.weight = 0f; lp.height = bodyWrapFullH
                bodyWrap.layoutParams = lp
                prevCompressH = bodyWrapFullH
            }
            imeShown = true
            // 键盘 insets 动画期间高度由 WindowInsetsAnimation.Callback 逐帧驱动(与键盘弹起同帧);
            // 此处仅在无动画(键盘瞬时出现/动画结束后最终 insets 兜底)时设置最终高度, 避免提前跳变
            if (!inImeAnim) {
                // fix(09-22) 转头跳变根因之稳基: 键盘 insets 稳定(无动画)弹到位时记录满高,
                // 供压缩/恢复基准。onPrepare 的 animStartImeH 在"弹出动画中途被切换打断"时
                // 是动画中途值, 不能作为满高(见 onPrepare 保护注释)
                // fix(11-21 自愈): 键盘稳定满态是唯一可信真值, 无条件覆盖基准;
                // 否则一次脏写入(如 1078)会让之后每次压缩都过头, 输入框悬空。
                imeHeightField = imeH
                imeHeightPending = imeH
                val tb = IntArray(2)
                titleBar.getLocationInWindow(tb)
                val titleBottom = tb[1] + titleBar.height
                // 底部占用=键盘高度(占位模型: 键盘弹出时抽屉已同步收起, 输入框只随键盘顶起)
                val bottomOccupy = imeH
                // fix(11-21 输入框悬空 340px): 键盘态下 titleBar.getLocationInWindow 读到的是
                // 窗口收缩瞬间的中间位置(实测反推 titleBottom 偏大 340), 用它反推 bodyWrap 全高
                // 会把内容区多压 340 -> 输入框悬在键盘上方。改用静息态采样的清洁全高,
                // 压缩量按"键盘高 - 导航栏"计算(内容区本就在导航栏上方)。
                val fullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                else ((root.height - kotlin.math.max(bottomOccupy, sb.bottom)) - titleBottom)
                val targetH = (fullH - kotlin.math.max(imeH - sb.bottom, 0)).coerceAtLeast(dp(60))
                val lpp = bodyWrap.layoutParams as LinearLayout.LayoutParams
                if (lpp.weight != 0f) {
                    lpp.weight = 0f
                }
                prevCompressH = targetH
                if (lpp.height != targetH) {
                    lpp.height = targetH
                    bodyWrap.layoutParams = lpp
                }
                // 顶起: 布局稳定后贴底跟随(09-24 静态键盘贴底: 最新消息底贴输入框顶, 仅!aiBusy)
                imeLiftToBottom()
            }
        } else if (imeShown) {
            // 键盘收起动画期间 insets 可能中途回调, 高度已由 WindowInsetsAnimation 逐帧恢复, 此处等动画结束后最终 insets 再收尾
            // 注意: onApplyWindowInsets 在动画开始时即派发目标值(imeH=0), 不代表键盘已收完;
            // 若此时提前恢复会让输入框比键盘先到位(动画慢放时明显)。恢复跟随 onProgress 逐帧, onEnd 兜底补尾。
            if (inImeAnim) return@setOnApplyWindowInsetsListener insets
            imeShown = false
            imeFloatingListener?.let { chatRec.removeOnScrollListener(it) }
            imeFloatingListener = null
            if (imeFloating) {
                // 收起悬浮模式: 输入区落回原位, 列表视口从未变化无需恢复
                imeFloating = false
                inputBar.animate().translationY(0f).setDuration(180)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                if (attachPreviewWrap.visibility == View.VISIBLE)
                    attachPreviewWrap.animate().translationY(0f).setDuration(180)
                        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            } else {
                // 收起同步: insets 动画期间每帧已随 imeH 递减同步恢复 bodyWrap 高度
                if (imeAnimator?.isRunning == true) {
                    // 补完动画进行中, 不动, onAnimationEnd 会恢复权重
                } else {
                    smoothRestoreBodyWrap()
                }
            }
            // 键盘已收起: 输入框光标跟随关闭
            if (input.isFocused) input.clearFocus()
        }
        insets
    }
    // 键盘 insets 动画逐帧驱动(API30+): 与系统键盘动画精确同帧, 替代独立压缩动画(延迟)与直接跟随(跳变)
    window.decorView.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(android.view.WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
        override fun onPrepare(animation: android.view.WindowInsetsAnimation) {
            if ((animation.typeMask and android.view.WindowInsets.Type.ime()) == 0) return
            inImeAnim = true
            lastImeAnimAt = android.os.SystemClock.uptimeMillis()
            Diag.d("NyralIme", "prepare startIme=$animStartImeH shown=$imeShown " +
                "drawer=$drawerOpen focus=${input.isFocused}")
            animSbBottom = try {
                window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())?.bottom ?: 0
            } catch (e: Exception) { 0 }
            animStartImeH = try {
                window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
            } catch (e: Exception) { 0 }
            // 键盘收回开始: 记录收回前键盘高, 供表情区撑高基准(一体式: 表情区目标高=键盘高)
            // fix(09-22) 转头跳变根因: 键盘弹出动画中途被 hideSoftInput 打断时, 系统启动的
            // 收回动画 animStartImeH 是"动画中途值"(非满高), 若覆盖 imeHeightField 会让互斥
            // 基准变小 -> 抽屉撑不满/输入框位移(使用者现场: 键盘上半闪原位、下半闪底再上来)。
            // 保护: 只有起点不低于已记录满高(容差 24dp)才更新, 中途值保留旧满高;
            // 满高兜底由 onApplyWindowInsets 无动画稳定分支持续刷新
            if (animStartImeH > dp(80) && animStartImeH + dp(24) >= imeHeightField) setImeHeightVal(animStartImeH)
            // 键盘开始弹出(animStartImeH<=80): 无条件进入压缩初始状态。
            // fix(09-22) 悬空根因: 转头/打断时 imeShown 可能残留 true, 旧逻辑 !imeShown 分支
            // 不执行 -> weight 保持 1f -> onProgress 设 height 无效(weight 主导分配)
            // -> bodyWrap 全高 + 键盘弹满 = 键盘比输入框低、输入框悬空可上下滑
            if (animStartImeH <= dp(80) && !drawerOpen) {
                // fix9: onPrepare 先于 onApplyWindowInsets 执行, 只改 insets 侧会被这里绕过
                // (悬浮挂起 bh 不压缩、惯性停后输入框才被拉起又掉下 = 使用者"分家"现场);
                // 此处同样 stopScroll + 禁用悬浮, 与 insets 侧两处同步拦截
                if (chatRec.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                    chatRec.stopScroll()
                }
                // 键盘弹出前采样贴底判定: 此刻视口尚未被压缩, 是唯一可信基准。
                // 回前台幻影压缩后点开走动画路径时视口已压缩, 并上 onStop 存的判定
                imeFollowBottom = imeWasAtBottom() || (imeResumeFollow && !scrollUserScrolled)
                imeResumeFollow = false
                imeShown = true
                // 全高基准用公式计算(同 insets 回调注释): 抽屉切键盘时 bodyWrap 仍处压缩态,
                // bodyWrap.height 会记录到抽屉顶压缩高度 -> 键盘收回输入框先顶到顶再卡中间
                val tbF = IntArray(2)
                titleBar.getLocationInWindow(tbF)
                bodyWrapFullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                    else (root.height - animSbBottom - (tbF[1] + titleBar.height)).coerceAtLeast(dp(60))
                imeFloating = false
                // fix(11-21 抖动): 键盘开始弹出后 bodyWrap 必须由 onProgress 独占驱动;
                // 若上一轮的 60ms 补完动画还在跑, 它会继续写中间旧值, 与逐帧压缩互相覆盖
                // = 输入栏上下抖。先取消(其 onEnd 已由 inImeAnim 守卫, 不会抢恢复权重)。
                imeAnimator?.cancel()
                imeAnimator = null
                val lp0 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                lp0.weight = 0f; lp0.height = bodyWrapFullH
                bodyWrap.layoutParams = lp0
                prevCompressH = bodyWrapFullH
            }
        }
        override fun onProgress(insets: android.view.WindowInsets, runningAnimations: MutableList<android.view.WindowInsetsAnimation>): android.view.WindowInsets {
            if (runningAnimations.none { (it.typeMask and android.view.WindowInsets.Type.ime()) != 0 }) return insets
            lastImeAnimAt = android.os.SystemClock.uptimeMillis()
            // 当前帧真实 ime 高度(动画中间值), 与键盘视觉逐帧同步
            val imeH = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            // 浮层键盘避让统一驱动: 动画逐帧跟随, 与键盘同帧
            FloatingIme.applyAll(imeH, sb.bottom)
            lastProgressImeH = imeH
            if (imeH % IME_LOG_BUCKET_PX < IME_LOG_BUCKET_EDGE_PX) {
                Diag.d("NyralIme", "progress ime=$imeH shown=$imeShown")
            }
            // 恢复(收起键盘)必须跟动画逐帧走, 即使抽屉正在打开: 否则键盘先回去, 输入栏要等
            // onEnd 的 220ms 补间再落下, 视觉上"键盘先收、输入框后收"
            if (imeShown) {
                // 压缩顶起/恢复: 高度随键盘动画进度逐帧同步, 锚定末条保留底部留白
                val tb = IntArray(2)
                titleBar.getLocationInWindow(tb)
                val titleBottom = tb[1] + titleBar.height
                // 占位式: bodyWrap 只随键盘高度压缩(输入框 dockContent 直接挂 bodyWrap 底部,
                // 随 bodyWrap 底部贴键盘顶; 表情抽屉已随键盘动画收起让位)
                val targetH = (bodyWrapFullH - (imeH - animSbBottom).coerceAtLeast(0)).coerceAtLeast(dp(60))
                val lpp = bodyWrap.layoutParams as LinearLayout.LayoutParams
                if (lpp.weight != 0f) {
                    lpp.weight = 0f
                }
                prevCompressH = targetH
                if (lpp.height != targetH) {
                    lpp.height = targetH
                    bodyWrap.layoutParams = lpp
                }
                // 09-24 静态键盘贴底: 动画逐帧压缩视口, 每帧 post 下一帧按真实视口算 gap 贴底(仅!aiBusy)
                imeLiftToBottom()
            }
            return insets
        }
        override fun onEnd(animation: android.view.WindowInsetsAnimation) {
            if ((animation.typeMask and android.view.WindowInsets.Type.ime()) == 0) return
            inImeAnim = false
            lastImeAnimAt = android.os.SystemClock.uptimeMillis()
            Diag.d("NyralIme", "end lastProgress=$lastProgressImeH shown=$imeShown startIme=$animStartImeH")
            // 键盘弹开结束不清跟随(2026-12-22 晚): 清掉后静态/回前台路径的 lift 被
            // gap 守卫挡掉, 只抬一半。跟随保留到键盘收起动画结束; 使用者拖动接管时
            // lift 内 scrollUserScrolled 守卫会停, 不会拽回阅读位。
            if (lastProgressImeH <= dp(80)) imeFollowBottom = false
            else imeLiftToBottom()  // 弹开落地再对账一次, 补齐动画中途漏抬的距离
            // 反悔打断保护: 系统取消本动画并启动反向新动画(键盘收回中切回抽屉/抽屉下滑中切回键盘),
            // 旧 onEnd 的收尾若按过时状态执行(恢复权重/收抽屉)会与反向动画打架,
            // 表现为键盘视觉"闪下去再出来"(键盘在下半时)或"闪上去再开始"(键盘在上半时)。
            // 收尾延迟 16ms 执行(见下), 让反向新动画 onPrepare 的 inImeAnim=true 抢先拦截。
            // 收起动画结束: 最终 insets 回调常被动画期间挡掉(imeShown 仍 true), bodyWrap 可能停在固定高度。
            // 补完交给最终 insets 回调(imeH=0 确认)执行 smoothRestoreBodyWrap, 不在 onEnd 立即补:
            // 立即补会与随后到达的 insets 回调(可能带中间残值>80)竞态 -> 补下去又被压回, 来回震荡
            // root.post 仅作兜底(最终 insets 回调被吞时)
            // v8 曾按 lastProgressImeH<=80 判断方向, 但动画被中途打断(如点击视频弹窗抢焦点)时
            // lastProgressImeH 停在中间值判定不恢复 -> 输入框卡在压缩中间位悬浮半空。
            // 改为立即复查真实键盘状态: 键盘已收(insets≈0)或输入框已失焦(键盘必然在收/已收) => 强制恢复权重撑满。
            // 立即执行(下一帧)而非延迟, 避免 bodyWrap 在中间高度停 300ms 造成"两段式"掉底观感。
            // 反悔打断收尾延迟: post 下一帧可能仍抢在反向新动画 onPrepare 之前执行(旧收尾误伤),
            // 延迟 16ms 让 onPrepare 先置 inImeAnim=true, 上方 !inImeAnim 检查即可拦截过时收尾。
            root.postDelayed({
                // fix(09-22) 转头竞态: 键盘动画强打断已由 requestIme(insetsController) 保证反向
                // 动画立即 onPrepare, 此处仅需 inImeAnim 拦截过时收尾(闪底/闪没再被拉回)
                if (!imeShown || inImeAnim) return@postDelayed
                val curImeH = try {
                    window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
                } catch (e: Exception) { 0 }
                // 用动画方向判据提前恢复: 动画从高位开始且末帧已到低位 => 收回, 不等最终回调
                val closing = lastProgressImeH <= dp(240) && animStartImeH > dp(240)
                // fix(09-22) 悬空误收尾: 键盘弹满时若输入框恰好失焦(收尾 clearFocus / 系统抢焦),
                // 旧 !focused 分支会把 bodyWrap 恢复全高 -> 键盘比输入框低。失焦分支也要求
                // 键盘确实收到底(curImeH 低位)才允许恢复全高
                if (curImeH <= dp(80) || (!input.isFocused && curImeH <= dp(240)) || (closing && curImeH <= dp(240))) {
                    if (imeFloating) {
                        imeFloating = false
                        inputBar.translationY = 0f
                        if (attachPreviewWrap.visibility == View.VISIBLE) attachPreviewWrap.translationY = 0f
                    }
                    // 平滑补完剩余距离(内部自判 weight), 消除中间高度跳变
                    smoothRestoreBodyWrap()
                    imeShown = false
                    if (input.isFocused) input.clearFocus()
                }
            }, 16L)
        }
    })
    // 全高基准自愈(抽屉残留): 只在"键盘关闭且已恢复权重"的布局落地后采样,
    // 此时 height 就是真实满高。压缩态(约 60% 窗口高)不会命中 75% 阈值;
    // 无条件覆盖而非取最大值, 保证导航栏/窗口尺寸变化后能双向纠正。
    bodyWrap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val l = bodyWrap.layoutParams as LinearLayout.LayoutParams
        if (l.weight > 0f && root.height > 0 &&
            bodyWrap.height > (root.height * 0.75f).toInt()
        ) {
            bodyWrapFullClean = bodyWrap.height
        }
    }
    // 键盘弹起时点击输入区以外收起键盘: 在 root.dispatchTouchEvent 实现(见 root 定义处), 无其它点击监听
}
