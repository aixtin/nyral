package io.github.aixtin.nyral

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** SSH 配置列表渲染（SshConfigActivity 扩展）。 */

internal fun SshConfigActivity.refreshList() {
    configList.removeAllViews()
    if (configs.isEmpty()) {
        configList.addView(TextView(this).apply {
            text = getString(R.string.ssh_empty)
            textSize = 13f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(32), 0, dp(32))
        })
        return
    }
    val card = Ui.card(this)
    configs.forEachIndexed { i, cfg ->
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            setOnClickListener { showEditDialog(i) }
            Ui.press(this)
            addView(Ui.iconBadge(this@refreshList, cfg.name, cfg.host.hashCode()))
            addView(LinearLayout(this@refreshList).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(12), 0, dp(8), 0)
                }
                addView(Ui.itemTitle(this@refreshList, cfg.name))
                addView(Ui.itemSub(this@refreshList, buildDesc(cfg)))
            })
            addView(Ui.arrow(this@refreshList))
        }
        card.addView(item)
        if (i < configs.size - 1) card.addView(Ui.divider(this))
    }
    configList.addView(card)
}

internal fun SshConfigActivity.buildDesc(cfg: SshConfigStore.SshConfig): String {
    val sb = StringBuilder("${cfg.user}@${cfg.host}:${cfg.port}")
    if (cfg.password != null) sb.append(getString(R.string.ssh_desc_pwd))
    if (cfg.privateKey != null) sb.append(getString(R.string.ssh_desc_key))
    if (cfg.hasProxy) sb.append(getString(R.string.ssh_desc_proxy, cfg.proxyUser ?: "", cfg.proxyHost))
    return sb.toString()
}


