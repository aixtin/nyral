package io.github.aixtin.nyral

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.UiMotion
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.settings.AvatarConfig
import io.github.aixtin.nyral.settings.PersonaConfig

// 记忆日记: 封面构建/书名头像刷新/开合书动画/相邻页快照缓存(自 DiaryActivity 纯重排拆出)

/** 封面(合上的书): 书脊+渐变封面+内框线+猫头像+书名 */
internal fun DiaryActivity.buildClosedBook(slot: FrameLayout) {
    closedBook = FrameLayout(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(alpha(Ui.PRIMARY, 26), Ui.SURFACE)).apply {
            cornerRadii = floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                dp(10).toFloat(), dp(10).toFloat(), dp(6).toFloat(), dp(6).toFloat())
            setStroke(dp(1), alpha(Ui.PRIMARY, 64))
        }
        isClickable = true
        Ui.press(this)
        setOnClickListener { openBook() }
    }
    // 左侧书脊
    closedBook.addView(View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(alpha(Ui.BG, 255), alpha(Ui.PRIMARY, 18))).apply {
            cornerRadii = floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), 0f, 0f, 0f, 0f, dp(6).toFloat(), dp(6).toFloat())
        }
    }, FrameLayout.LayoutParams(dp(18), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
    // 内框装饰线
    closedBook.addView(View(this).apply {
        background = Ui.roundedBorder(alpha(Ui.PRIMARY, 90), 4, 1, this@buildClosedBook)
    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
        setMargins(dp(26), dp(14), dp(14), dp(14))
    })
    // 内框第二道细线(双线框)
    closedBook.addView(View(this).apply {
        background = Ui.roundedBorder(alpha(Ui.PRIMARY, 44), 3, 1, this@buildClosedBook)
    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
        setMargins(dp(31), dp(19), dp(19), dp(19))
    })
    // 右上书签丝带
    closedBook.addView(View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(alpha(Ui.PRIMARY, 215), alpha(Ui.PRIMARY, 120))).apply {
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(3).toFloat(), dp(3).toFloat(), dp(3).toFloat(), dp(3).toFloat())
        }
    }, FrameLayout.LayoutParams(dp(20), dp(180), Gravity.TOP or Gravity.END).apply {
        marginEnd = dp(38)
    })
    val cover = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(30), dp(36), dp(30), dp(36))
    }
    cover.addView(TextView(this).apply {
        text = "MEMORY · DIARY"
        maxLines = 1
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f)
        setTextColor(alpha(Ui.PRIMARY, 190))
        letterSpacing = 0.32f
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
    })
    // 弹性留白: 显示大小最小时书变高, 内容上下撑开不挤在中间
    cover.addView(View(this), LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.2f))
    coverAvatar = TextView(this).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 52f)
        includeFontPadding = false
        gravity = Gravity.CENTER
    }
    refreshCoverAvatar()
    val avatarRing = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), alpha(Ui.PRIMARY, 150))
        }
    }
    avatarRing.addView(coverAvatar, FrameLayout.LayoutParams(dp(140), dp(140), Gravity.CENTER))
    cover.addView(avatarRing, LinearLayout.LayoutParams(dp(150), dp(150)).apply {
        bottomMargin = dp(24)
    })
    coverTitle = TextView(this).apply {
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        letterSpacing = 0.12f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(16), 0, dp(16), 0)
    }
    refreshCoverTitle()
    cover.addView(coverTitle, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    coverSince = TextView(this).apply {
        maxLines = 1
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
        setTextColor(Ui.PRIMARY)
        letterSpacing = 0.15f
    }
    cover.addView(coverSince, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, dp(10), 0, dp(7))
    })
    coverStats = TextView(this).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
        setTextColor(Ui.SUB)
        letterSpacing = 0.06f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(16), 0, dp(16), 0)
    }
    cover.addView(coverStats, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    coverQuote = TextView(this).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
        setTextColor(alpha(Ui.TEXT, 165))
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setLineSpacing(0f, 1.45f)
        setPadding(dp(18), 0, dp(18), 0)
    }
    cover.addView(coverQuote, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, dp(26), 0, 0)
    })
    cover.addView(View(this), LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    cover.addView(TextView(this).apply {
        text = getString(R.string.diary_cover_tap)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
        setTextColor(Ui.SUB)
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    closedBook.addView(cover, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    slot.addView(closedBook, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
}

/** 按显示宽度截断名字(中文/emoji=2, 英文/数字/符号=1), 保证后缀不被挤出屏幕 */
internal fun DiaryActivity.displayAiName(maxWidth: Int): String {
    var name = PersonaConfig.aiName().trim()
    if (name.isEmpty()) name = PersonaConfig.DEFAULT_NAME
    var width = 0
    val sb = StringBuilder()
    var i = 0
    while (i < name.length) {
        val cp = Character.codePointAt(name, i)
        val w = if (cp >= 0x1100) 2 else 1
        if (width + w > maxWidth) {
            sb.append("…")
            break
        }
        sb.appendCodePoint(cp)
        width += w
        i += Character.charCount(cp)
    }
    return sb.toString()
}

/** 封面书名跟随 AI 名字; 长名缩字号+截断, 防撑爆布局 */
internal fun DiaryActivity.refreshCoverTitle() {
    if (!coverTitleIsInit()) return
    val shown = displayAiName(16)
    coverTitle.text = getString(R.string.diary_cover_title, shown)
    // 实测宽度自适应字号: 长名自动缩小, 保证「的日记」完整在可视区内
    coverTitle.letterSpacing = if (shown.length <= 8) 0.12f else 0.02f
    var size = 22f
    while (size > 11f) {
        coverTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
        val w = coverTitle.paint.measureText(coverTitle.text.toString()) +
            coverTitle.letterSpacing * size * resources.displayMetrics.density *
            coverTitle.text.length
        if (w <= dp(218)) break
        size -= 1f
    }
    coverTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
}

/** 封面头像跟随软件内 AI 头像; 没设置时回退 🐱 */
internal fun DiaryActivity.refreshCoverAvatar() {
    if (!coverAvatarIsInit()) return
    val custom = AvatarConfig.avatarDrawable(AvatarConfig.aiAvatarFile(), dp(140))
    if (custom != null) {
        coverAvatar.text = ""
        coverAvatar.background = custom
    } else {
        coverAvatar.text = ""
        coverAvatar.background = AvatarConfig.letterDrawable(
            "🐱", alpha(Ui.PRIMARY, 36), dp(140),
            strokeColor = alpha(Ui.PRIMARY, 128), strokePx = dp(2).toFloat())
    }
}

// ---- 开合书 ----


/** 按已知尺寸强制排一遍没参与过布局的视图, 好同步截图 */
internal fun DiaryActivity.forceLayout(v: View, ref: View) {
    if (ref.width <= 0 || ref.height <= 0) return
    v.measure(
        View.MeasureSpec.makeMeasureSpec(ref.width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(ref.height, View.MeasureSpec.EXACTLY))
    v.layout(ref.left, ref.top, ref.right, ref.bottom)
}

internal fun DiaryActivity.openBook() {
    if (coverAnim != null || current >= 0) return
    val cover = captureView(closedBook, Ui.BG)?.let { roundCorners(it, coverRadii) }
    pageEdges.forEach { it.visibility = View.VISIBLE }
    closedBook.visibility = View.GONE
    openBook.visibility = View.VISIBLE
    navBar.visibility = View.VISIBLE
    btnClose.visibility = View.VISIBLE
    btnToc.visibility = View.VISIBLE
    goToPage(0)
    // 刚进日记页时 openBook 从没参与过布局(GONE), width 还是 0。
    // 旧代码直接拿这个 0 当滑行距离, 封面原地不动等动画播完才消失,
    // 看着就是"卡一下直接跳内页"。同一次 Activity 里开过书再合上,
    // 宽度留着, 所以只在重新进入时犯。这里按封面尺寸强制排版,
    // 内页快照和滑行距离都拿到真值。
    if (openBook.width <= 0) forceLayout(openBook, closedBook) else forceLayoutNow()
    val page = liveSnapshot()
    if (cover != null && page != null) animateCover(cover, page, opening = true) {}
}

internal fun DiaryActivity.closeBook() {
    if (coverAnim != null) return
    // 翻页中途返回: 先按已定方向落定并清层, 合书滑走的才是干净的内页
    if (slide != null) settleSlideNow()
    tracking = false; boundaryDrag = false
    pageContent.translationX = 0f
    if (current < 0) return
    val page = liveSnapshot()
    current = -1
    // 封面一直 GONE 没参与排版, 按 openBook 尺寸强制排一遍再截
    closedBook.visibility = View.VISIBLE
    forceLayout(closedBook, openBook)
    val cover = captureView(closedBook, Ui.BG)?.let { roundCorners(it, coverRadii) }
    // 动画期间封面快照垫底, 内页整张向右滑走露出它, 落定才换真封面
    closedBook.visibility = View.GONE
    navBar.visibility = View.INVISIBLE
    btnClose.visibility = View.GONE
    btnToc.visibility = View.GONE
    fun done() {
        closedBook.visibility = View.VISIBLE
        openBook.visibility = View.GONE
        pageEdges.forEach { it.visibility = View.GONE }
    }
    if (cover != null && page != null) animateCover(cover, page, opening = false) { done() } else done()
}

/**
 * 封面跟内页同一套覆盖滑动, 方向也对齐(2026-12-19 真机纠正)。
 *
 * 整本书只有一种方向语言, 跟 applySlide 一模一样:
 * 往后走, 新内容整张从右侧滑进来盖住旧的; 往前退, 当前内容整张
 * 向右滑走露出底下的。所以打开书等于向后翻一页——封面垫底,
 * 内页从右侧滑进来; 合上等于往前翻——封面还是垫底, 内页向右
 * 滑走。移动的永远是内页那张纸, 封面只做底页的视差和压暗。
 * 旧版让封面自己滑, 打开像往前翻、合上像往后翻, 跟内页正好拧着。
 */
internal fun DiaryActivity.animateCover(cover: Bitmap, page: Bitmap, opening: Boolean, onEnd: () -> Unit) {
    coverAnim?.cancel()
    coverLayer.removeAllViews()
    fun img(b: Bitmap) = ImageView(this).apply {
        setImageBitmap(b)
        scaleType = ImageView.ScaleType.FIT_XY
    }
    val under = img(cover)
    val shade = View(this).apply {
        background = GradientDrawable().apply {
            cornerRadii = coverRadii
            setColor(Color.BLACK)
        }
        alpha = 0f
    }
    val edge = DiarySlideEdgeShadow(this)
    val top = img(slideSheet(page))
    val full = { FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT) }
    coverLayer.addView(under, full())
    coverLayer.addView(shade, full())
    coverLayer.addView(edge, FrameLayout.LayoutParams(
        dp(8), FrameLayout.LayoutParams.MATCH_PARENT))
    coverLayer.addView(top, full())
    coverLayer.visibility = View.VISIBLE
    // 滑行距离拿快照的真实宽度, 不读可能还没布局的视图
    val w = page.width.toFloat()
    fun apply(p: Float) {
        // p: 0 = 封面盖满(合着), 1 = 内页盖满(开着); 公式照抄 applySlide
        if (opening) {
            top.translationX = w * (1f - p)
            under.translationX = -w * 0.07f * p
            shade.alpha = 0.10f * p
        } else {
            // 合上时 p 从 0 走到 1 表示退完, 对应 applySlide 的 dir=-1
            top.translationX = w * p
            under.translationX = -w * 0.07f * (1f - p)
            shade.alpha = 0.10f * (1f - p)
        }
        shade.translationX = under.translationX
        edge.translationX = top.translationX - dp(8)
        edge.alpha = if (top.translationX <= 0f || top.translationX >= w) 0f else 1f
    }
    apply(0f)
    val a = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = UiMotion.DURATION_PAGE_SLIDE
        interpolator = UiMotion.easeOut()
        addUpdateListener { apply(it.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                coverAnim = null
                coverLayer.removeAllViews()
                coverLayer.visibility = View.GONE
                if (!cancelled || !opening) onEnd()
                if (opening && current >= 0) precacheNeighbors()
            }
        })
    }
    coverAnim = a
    a.start()
}

/**
 * 某一页在顶部的快照。没缓存就同步换渲染截一张再换回来——全程在一个帧里
 * 做完, 屏幕上不会闪。换回来时把正文/时间线滚动位置原样恢复。
 */
internal fun DiaryActivity.snapshotPage(i: Int): Bitmap? {
    if (i < 0 || i >= totalPages()) return null
    pageSnapshots[i]?.let { if (it.width == openBook.width && it.height == openBook.height) return it }
    if (i == current) return liveSnapshot()
    val keep = current
    val bodyY = pageScroll.scrollY
    val timeY = timelineScrollView()?.scrollY ?: 0
    renderPage(i)
    pageScroll.scrollTo(0, 0)
    forceLayoutNow()
    val bmp = liveSnapshot()
    if (keep >= 0) {
        renderPage(keep)
        forceLayoutNow()
        pageScroll.scrollTo(0, bodyY)
        timelineScrollView()?.scrollTo(0, timeY)
    }
    if (bmp != null) {
        pageSnapshots[i] = bmp
        // 只留当前页的邻居, 一张全屏位图好几 MB, 别攒一本
        pageSnapshots.keys.retainAll(setOf(current - 1, current + 1, i))
    }
    return bmp
}

/** 落定后闲时把前后页拍好, 起手那一帧只截当前页 */
internal fun DiaryActivity.precacheNeighbors() {
    val token = ++precacheToken
    val page = current
    openBook.postDelayed({
        if (token != precacheToken || current != page || slide != null ||
            tracking || coverAnim != null || openBook.visibility != View.VISIBLE) return@postDelayed
        snapshotPage(page + 1)
        openBook.post({
            if (token == precacheToken && current == page && slide == null && !tracking)
                snapshotPage(page - 1)
        })
    }, 140L)
}
