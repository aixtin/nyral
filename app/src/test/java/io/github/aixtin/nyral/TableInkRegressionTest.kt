package io.github.aixtin.nyral

import android.app.Application
import android.graphics.Color
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.aixtin.nyral.render.MarkdownContentRenderer
import io.github.aixtin.nyral.render.SegmentStreamApplier
import io.noties.markwon.Markwon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class TableInkRegressionTest {

    @Test
    fun `表格流式与收尾始终保持整行同一透明度`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val renderer = MarkdownContentRenderer(Markwon.builder(context).build(), Any()) { 1000 }
        val applier = SegmentStreamApplier(renderer)
        val container = LinearLayout(context)
        applier.bind(container)

        val first = "| 甲 | 乙 |\n| --- | --- |\n| 一 | 二 |"
        val complete = first + "\n| 三 | 四 |"
        assertTrue(applier.apply(first, true))
        assertTrue(applier.apply(complete, true))
        assertTrue(applier.touchedViews().isNotEmpty())

        // 无新内容的流式帧不得继续认领上一帧的单元格。
        assertFalse(applier.apply(complete, true))
        assertTrue(applier.touchedViews().isEmpty())

        val table = (container.getChildAt(0) as HorizontalScrollView).getChildAt(0) as TableLayout
        for (i in 0 until table.childCount) {
            assertEquals("流式整行不应压暗", 1f, table.getChildAt(i).alpha, 0f)
        }

        // 相同内容的收尾不得重新引入另一套明暗状态。
        assertFalse(applier.apply(complete, false))
        for (i in 0 until table.childCount) {
            assertEquals("收尾整行不应残留暗色", 1f, table.getChildAt(i).alpha, 0f)
        }
        assertTrue(applier.touchedViews().isEmpty())
        applier.release()
    }

    @Test
    fun `墨迹只染目标文字且清理后不残留颜色Span`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val target = TextView(context).apply {
            setTextColor(Color.WHITE)
            setText(SpannableStringBuilder("新字"), TextView.BufferType.SPANNABLE)
        }
        val other = TextView(context).apply {
            setTextColor(Color.WHITE)
            setText(SpannableStringBuilder("旧字"), TextView.BufferType.SPANNABLE)
        }

        applyInkAlpha(listOf(target), 1, INK_FROM_ALPHA)
        val targetText = target.text as Spannable
        val otherText = other.text as Spannable
        assertEquals(1, targetText.getSpans(0, targetText.length, ForegroundColorSpan::class.java).size)
        assertEquals(0, otherText.getSpans(0, otherText.length, ForegroundColorSpan::class.java).size)

        applyInkAlpha(listOf(target), 1, 1f)
        assertEquals(0, targetText.getSpans(0, targetText.length, ForegroundColorSpan::class.java).size)
    }
}
