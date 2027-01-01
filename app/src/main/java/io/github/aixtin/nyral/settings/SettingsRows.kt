package io.github.aixtin.nyral.settings

import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.app.SlowBall
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.chat.TypewriterCenter
import io.github.aixtin.nyral.gate.PermActions
import io.github.aixtin.nyral.tools.RootCheck
import io.github.aixtin.nyral.R

/** 悬浮慢放球开关: 显示可拖动悬浮球, 一键切换全局慢放(免进设置页) */
internal fun SettingsActivity.buildSlowBallRow(): View {
    val ctx = this@buildSlowBallRow
    val sw = Ui.switch(ctx)
    sw.isChecked = SlowBall.isEnabled(ctx)
    sw.setOnCheckedChangeListener { on ->
        if (on == SlowBall.isEnabled(ctx)) return@setOnCheckedChangeListener
        if (on) {
            Thread {
                val rooted = RootCheck.isGranted()
                runOnUiThread {
                    if (!rooted) {
                        // 干活时才要权限：没悬浮窗就当场送去设置页，不再静默失败；
                        // 有悬浮窗但没 root 的，慢放本身写不了系统缩放，照旧说清要 root。
                        if (!Settings.canDrawOverlays(ctx)) {
                            Toast.makeText(
                                ctx, getString(R.string.settings_slow_ball_overlay), Toast.LENGTH_LONG
                            ).show()
                            PermActions.openOverlay(ctx)
                        } else {
                            Toast.makeText(
                                ctx, getString(R.string.settings_slow_ball_noroot), Toast.LENGTH_SHORT
                            ).show()
                        }
                        sw.isChecked = false
                        return@runOnUiThread
                    }
                    // ANR 修复(2026-12-11): show() 在主线程需补授权时改走后台等待, 同步返回
                    // false 不代表最终失败, 最终结果经 onDone 回传, 这里按 onDone 处理开关状态。
                    SlowBall.show(ctx) { ok ->
                        if (ok) SlowBall.setEnabled(ctx, true)
                        else {
                            sw.isChecked = false
                            Toast.makeText(ctx, getString(R.string.settings_slow_ball_fail), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.start()
        } else {
            SlowBall.hide()
            SlowBall.setEnabled(ctx, false)
        }
    }
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_slow_ball)))
        })
        addView(sw)
    }
}

/** 动画慢放开关: root 写 animator_duration_scale, 10x 慢速排查动画 bug */
internal fun SettingsActivity.buildAnimScaleRow(): View {
    val ctx = this@buildAnimScaleRow
    val sw = Ui.switch(ctx)
    sw.isChecked = animScaleOn()
    sw.setOnCheckedChangeListener { on ->
        if (on == animScaleOn()) return@setOnCheckedChangeListener
        if (on && !RootCheck.isGranted()) {
            Toast.makeText(ctx, getString(R.string.settings_anim_scale_noroot), Toast.LENGTH_SHORT).show()
            sw.isChecked = false
            return@setOnCheckedChangeListener
        }
        sw.isEnabled = false
        Thread {
            val ok = setAnimScale(if (on) 10f else 1f)
            runOnUiThread {
                sw.isEnabled = true
                if (ok) {
                    // 气泡打字机慢放联动(09-24): 系统动画缩放只管属性动画, 打字机走 Choreographer
                    // 虚拟时间, 需手动把慢放倍数同步给 TypewriterCenter, 慢放时气泡打字动画同步变慢
                    TypewriterCenter.setSlowMul(if (on) 10.0 else 1.0)
                } else {
                    sw.isChecked = !on
                    Toast.makeText(ctx, getString(R.string.settings_anim_scale_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_anim_scale)))
        })
        addView(sw)
    }
}

/** 当前是否处于动画慢放(系统 animator_duration_scale >= 2 视为已开) */
internal fun SettingsActivity.animScaleOn(): Boolean =
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) >= 2f

/** root 写 animator_duration_scale; 成功返回 true */
internal fun SettingsActivity.setAnimScale(v: Float): Boolean = try {
    val p = ProcessBuilder("su", "-c", "settings put global animator_duration_scale $v")
        .redirectErrorStream(true).start()
    if (p.waitFor(4000, TimeUnit.MILLISECONDS)) p.exitValue() == 0
    else { p.destroyForcibly(); false }
} catch (e: Exception) { false }

/** 调试服务弹窗: 启用开关 / 端口 / Token 展示与重置 / 局域网访问 */
