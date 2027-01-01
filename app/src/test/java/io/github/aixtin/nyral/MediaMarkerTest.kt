package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import io.github.aixtin.nyral.files.FRAME_MARKER
import io.github.aixtin.nyral.files.stripMediaMarkers

/** 媒体注入标记(2026-12-25): terminal 转手后工具名变 terminal, 注入/剥离认标记不认名 */
class MediaMarkerTest {

    @Test
    fun frameMarkerStopsAtTerminalExitLine() {
        val result = "[image_view] x.jpg 已读取(800x600), 图片已注入本轮供查看 FRAME:data:image/jpeg;base64,QUJD\n" +
            "exit=0  9ms"
        val found = FRAME_MARKER.findAll(result).map { it.groupValues[1] }.toList()
        assertEquals(listOf("QUJD"), found)
    }

    @Test
    fun stripRemovesPayloadKeepsSummaryAndExit() {
        val result = "[image_view] x.jpg 已读取 FRAME:data:image/jpeg;base64,QUJDREVG\nexit=0  9ms"
        val clean = stripMediaMarkers(result)
        assertFalse(clean.contains("QUJDREVG"))
        assertFalse(clean.contains("FRAME:"))
        assertEquals(true, clean.contains("exit=0"))
    }

    @Test
    fun chainedTwoImagesBothFound() {
        val result = "a FRAME:data:image/jpeg;base64,QQ==\n---\nb FRAME:data:image/jpeg;base64,Qg==\nexit=0  1ms"
        val found = FRAME_MARKER.findAll(result).map { it.groupValues[1] }.toList()
        assertEquals(listOf("QQ==", "Qg=="), found)
    }

    @Test
    fun plainTextUntouched() {
        val result = "普通工具结果, 没有标记"
        assertEquals(result, stripMediaMarkers(result))
    }
}
