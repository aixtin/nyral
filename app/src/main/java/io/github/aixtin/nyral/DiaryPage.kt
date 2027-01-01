package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.outline
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.memory.DiaryLog
import io.github.aixtin.nyral.memory.fmtDate

// 记忆日记: 内页骨架/页头正文概要渲染/翻页跳转(自 DiaryActivity 纯重排拆出)

/** 页面模型: 同一天拆两页(prose 非空→日记页, daylog 非空→概要页), 与原型 buildPages 一致(原 DiaryActivity.Pg) */
internal class DiaryPg(val date: String, val kind: String, val title: String,
                       val prose: List<String>, val daylog: List<DiaryLog>, val fin: Boolean)

/** 日期格式拆分结果(原 DiaryActivity.Fmt) */
internal class DiaryFmt(val md: String, val full: String, val y: String, val wd: String)

/** 打开的书: 左装订条 + 内容滚动区(当前页整页重建) */
internal fun DiaryActivity.buildOpenBook(slot: FrameLayout) {
    openBook = DiaryBookFrame(this).apply {
        background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat())
            setColor(Ui.SURFACE)
            setStroke(dp(1), alpha(Ui.PRIMARY, 50))
        }
        visibility = View.GONE
        elevation = dp(10).toFloat()
        // 覆盖翻页的页面滑出书框的部分必须裁掉, 圆角也跟着裁。
        // 不能靠背景 GradientDrawable 的 outline: 它用的是四角不同的
        // cornerRadii, 系统给的 outline 是个方矩形, 静止时背景本身有圆角
        // 看不出来, 一滑动快照和压暗层就把四角填方了。这里自己给路径。
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val path = Path()
                path.addRoundRect(
                    RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                    pageRadii, Path.Direction.CW)
                outline.setPath(path)
            }
        }
        clipToOutline = true
    }
    // 左侧装订感
    openBook.addView(View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(alpha(Ui.BG, 255), Color.TRANSPARENT))
    }, FrameLayout.LayoutParams(dp(16), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
    // 页头固定在滚动区外, 只有正文滑动
    pageContent = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    pageHeaderBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(30), dp(22), dp(22), 0)
    }
    pageContent.addView(pageHeaderBox, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    pageScroll = ScrollView(this).apply {
        clipToPadding = false
        isVerticalScrollBarEnabled = false
    }
    pageBody = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(30), dp(6), dp(22), dp(22))
    }
    pageScroll.addView(pageBody, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    val bodyFrame = FrameLayout(this)
    bodyFrame.addView(pageScroll, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    // 概要卡片框固定, 只有卡片内时间线滑动
    summaryHolder = FrameLayout(this).apply {
        visibility = View.GONE
        setPadding(dp(30), dp(6), dp(22), dp(22))
    }
    bodyFrame.addView(summaryHolder, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    // 页头下方渐隐: 只在正文真的滑上去时出现, 在顶部/不需滑动时完全透明
    val headerFade = View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Ui.SURFACE, Color.TRANSPARENT))
        isClickable = false
        alpha = 0f
    }
    bodyFrame.addView(headerFade, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, dp(20), Gravity.TOP))
    pageScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
        headerFade.alpha = (scrollY.toFloat() / dp(20)).coerceIn(0f, 1f)
    }
    pageContent.addView(bodyFrame, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    openBook.addView(pageContent, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    slideLayer = FrameLayout(this).apply { visibility = View.GONE }
    openBook.addView(slideLayer, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    slot.addView(openBook, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    // 封面滑动层在书槽一级(底下是真内页), 按书框圆角裁:
    // 封面滑出书框的部分切掉, 跟内页覆盖翻页同一套几何
    coverLayer = DiaryCoverLayer(this).apply {
        visibility = View.GONE
        // 真凶是 elevation: openBook 有 10dp 投影高度, 这层没高度,
        // 封面整个被压在内页底下, 只在书外探个头(录屏抽帧实锤)。
        // 高度给到内页之上。但带 elevation 的层 clipChildren 不生效,
        // 封面会滑出书框外(录屏实锤), 所以 CoverLayer 在绘制时
        // 用书框圆角路径硬裁一遍。
        elevation = dp(12).toFloat()
        clipChildren = true
    }
    slot.addView(coverLayer, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
}

internal fun DiaryActivity.navArrow(ch: String): TextView = TextView(this).apply {
    text = ch
    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
    gravity = Gravity.CENTER
    setTextColor(Ui.SUB)
    background = Ui.roundedBorder(alpha(Ui.TEXT, 26), 21, 1, this@navArrow)
    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
}

internal fun DiaryActivity.changePage(d: Int) {
    if (coverAnim != null || current < 0) return
    // 连点不锁死: 在飞的那页先落定, 再翻下一页
    if (slide != null) settleSlideNow()
    if (beginSlide(d)) animateSlide(true)
}

/** 直接跳转(目录/回到最新/数据刷新): 不演翻页, 瞬间到位 */
internal fun DiaryActivity.goToPage(i: Int) {
    if (i < 0 || i >= totalPages()) return
    if (slide != null) {
        slideAnim?.cancel(); slideAnim = null
        slide = null
        slideLayer.removeAllViews()
        slideLayer.visibility = View.GONE
    }
    current = i
    pageContent.visibility = View.VISIBLE
    pageContent.translationX = 0f
    pageContent.alpha = 1f
    renderPage(i)
    pageScroll.scrollTo(0, 0)
    updateNav(i)
    precacheNeighbors()
}


internal fun DiaryActivity.renderPage(i: Int) {
    pageHeaderBox.removeAllViews()
    pageBody.removeAllViews()
    summaryHolder.removeAllViews()
    if (pages.isEmpty()) {
        pageHeaderBox.visibility = View.GONE
        summaryHolder.visibility = View.GONE
        pageScroll.visibility = View.VISIBLE
        pageBody.addView(TextView(this).apply {
            text = getString(R.string.diary_empty)
            textSize = Ui.FS_BASE
            setTextColor(Ui.SUB)
            setLineSpacing(0f, 1.6f)
        })
        return
    }
    val p = pages[i]
    pageHeaderBox.visibility = View.VISIBLE
    pageHeaderBox.addView(pageHeader(i, p))
    if (p.kind == "diary") {
        summaryHolder.visibility = View.GONE
        pageScroll.visibility = View.VISIBLE
        for (s in p.prose) {
            pageBody.addView(TextView(this).apply {
                text = s
                textSize = Ui.FS_BASE
                setTextColor(Ui.TEXT)
                setLineSpacing(0f, 1.7f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(16)
                }
            })
        }
    } else {
        pageScroll.visibility = View.GONE
        summaryHolder.visibility = View.VISIBLE
        summaryHolder.addView(summaryBox(p), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
}

/** 页头: No.丝带 + 日期/星期/标签/定稿角标 + ⋯菜单 */
internal fun DiaryActivity.pageHeader(i: Int, p: DiaryPg): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(18)
        }
    }
    val f = fmtDate(p.date)
    row.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(0f, 0f, dp(5).toFloat(), dp(5).toFloat(), dp(5).toFloat(), dp(5).toFloat(), 0f, 0f)
            setColor(Ui.PRIMARY)
        }
        setPadding(dp(9), dp(7), dp(9), dp(12))
        addView(TextView(this@pageHeader).apply {
            text = "No."
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9f)
            setTextColor(alpha(Color.WHITE, 217))
        })
        addView(TextView(this@pageHeader).apply {
            text = String.format("%02d", i + 1)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
    })
    val meta = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), 0, 0, 0)
    }
    meta.addView(TextView(this).apply {
        text = f.md
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 18f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
    })
    val sub = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    sub.addView(TextView(this).apply {
        text = "${f.y} · ${f.wd}"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
        setTextColor(Ui.SUB)
    })
    sub.addView(TextView(this).apply {
        text = getString(if (p.kind == "diary") R.string.diary_kind_diary else R.string.diary_kind_summary)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Ui.FS_CAP)
        setTextColor(Ui.PRIMARY)
        background = GradientDrawable().apply {
            setColor(alpha(Ui.PRIMARY, 38))
            cornerRadius = dp(10).toFloat()
        }
        setPadding(dp(8), dp(2), dp(8), dp(2))
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        marginStart = dp(8)
    })
    if (p.fin) {
        sub.addView(TextView(this).apply {
            text = getString(R.string.diary_final)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
            setTextColor(Ui.PRIMARY)
            background = Ui.roundedBorder(alpha(Ui.PRIMARY, 102), 8, 1, this@pageHeader)
            setPadding(dp(6), dp(1), dp(6), dp(1))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })
    }
    meta.addView(sub)
    row.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(TextView(this).apply {
        text = "⋯"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 17f)
        setTextColor(Ui.SUB)
        setPadding(dp(6), dp(2), dp(2), dp(2))
        isClickable = true
        Ui.press(this)
        setOnClickListener { pageMenu(i) }
    })
    return row
}

/** 概要页: 卡片 + 时间线(圆点+竖线) */
internal fun DiaryActivity.summaryBox(p: DiaryPg): View {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.rounded(Ui.INPUT_BG, Ui.R_MD, this@summaryBox)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    val title = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    title.addView(TextView(this).apply {
        text = getString(R.string.diary_summary_title, displayAiName(16))
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.PRIMARY)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    title.addView(TextView(this).apply {
        text = "DAY LOG"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
        setTextColor(Ui.SUB)
        letterSpacing = 0.1f
    })
    box.addView(title, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(14)
    })
    val timeline = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    for (k in p.daylog.indices) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        // 左列: 圆点 + 连接线(最后一条不画线)
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rail.addView(View(this@summaryBox).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Ui.PRIMARY)
            }
        }, LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            topMargin = dp(5)
        })
        if (k < p.daylog.size - 1) {
            rail.addView(View(this@summaryBox).apply {
                setBackgroundColor(alpha(Ui.PRIMARY, 50))
            }, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins(0, dp(4), 0, 0)
            })
        }
        item.addView(rail, LinearLayout.LayoutParams(dp(9), ViewGroup.LayoutParams.MATCH_PARENT))
        item.addView(TextView(this).apply {
            text = if (p.daylog[k].t.isBlank()) p.daylog[k].text else "${p.daylog[k].t} ${p.daylog[k].text}"
            textSize = Ui.FS_SM
            setTextColor(Ui.TEXT)
            setLineSpacing(0f, 1.5f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
        })
        timeline.addView(item, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = if (k < p.daylog.size - 1) dp(13) else 0
        })
    }
    val timelineScroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
    }
    timelineScroll.addView(timeline, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    val timelineFrame = FrameLayout(this)
    timelineFrame.addView(timelineScroll, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    val timelineFade = View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Ui.INPUT_BG, Color.TRANSPARENT))
        isClickable = false
        alpha = 0f
    }
    timelineFrame.addView(timelineFade, FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, dp(16), Gravity.TOP))
    timelineScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
        timelineFade.alpha = (scrollY.toFloat() / dp(16)).coerceIn(0f, 1f)
    }
    box.addView(timelineFrame, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    return box
}
