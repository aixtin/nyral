package io.github.aixtin.nyral

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.memory.InterruptMemo
import io.github.aixtin.nyral.tools.connect

/** 跨轮中断记忆: 写入/一次性取用/过期丢弃/后写覆盖前写 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class InterruptMemoTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun recordThenTakeOnce() {
        InterruptMemo.record(ctx, "network", 1234, "retry_exhausted")
        val hint = InterruptMemo.take(ctx)
        assertNotNull(hint)
        assertTrue(hint!!.contains("第 1234 字"))
        assertTrue(hint.contains("retry_exhausted"))
        assertTrue(hint.contains("续写"))
        assertNull(InterruptMemo.take(ctx))
    }

    @Test
    fun zeroOutputWording() {
        InterruptMemo.record(ctx, "connect", 0, "retry_exhausted")
        val hint = InterruptMemo.take(ctx)!!
        assertTrue(hint.contains("一个字都没能输出"))
        assertFalse(hint.contains("第 0 字"))
    }

    @Test
    fun expiredIsDropped() {
        val p = ctx.getSharedPreferences("nyral_interrupt", Context.MODE_PRIVATE)
        p.edit().putLong("ts", System.currentTimeMillis() - 31L * 60 * 1000)
            .putString("kind", "network|retry_exhausted").putInt("len", 500).apply()
        assertNull(InterruptMemo.take(ctx))
    }

    @Test
    fun laterRecordWins() {
        InterruptMemo.record(ctx, "connect", 0, "a")
        InterruptMemo.record(ctx, "stall", 900, "WATCHDOG")
        val hint = InterruptMemo.take(ctx)!!
        assertTrue(hint.contains("第 900 字"))
        assertTrue(hint.contains("WATCHDOG"))
    }
}
