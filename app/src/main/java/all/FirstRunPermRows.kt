package io.github.aixtin.nyral

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** 首启引导权限清单与列表渲染（FirstRunSetupActivity 扩展）。 */

internal class PermItem(
    val iconRes: Int,
    val name: String,
    val desc: String,
    val required: () -> Boolean,
    val granted: () -> Boolean,
    val request: (FirstRunSetupActivity) -> Unit,
    /** 是否为 Root 权限项(特殊三态渲染 + 后台探测, 不跳转任何授权软件) */
    val isRoot: Boolean = false
)

/** 后台实时探测 root 授权(不依赖进程级缓存, 用户去授权工具回来后能即时刷新);
 *  首次探测到已授权时用 root 静默补齐自身权限(尽力而为, 失败保持手动入口) */
internal fun FirstRunSetupActivity.refreshPerms() {
    val box = listBox ?: return
    box.removeAllViews()
    var first = true
    items().forEach { item ->
        if (!first) box.addView(Ui.divider(this))
        first = false
        box.addView(buildPermRow(item))
    }
}

internal fun FirstRunSetupActivity.buildPermRow(item: PermItem): LinearLayout {
    val required = item.required()
    val granted = item.granted()
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(Ui.iconBadgeRes(this@buildPermRow, item.iconRes, item.name.hashCode(), 40))
        addView(LinearLayout(this@buildPermRow).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(12), 0, dp(8), 0)
            }
            addView(Ui.itemTitle(this@buildPermRow, item.name))
            addView(TextView(this@buildPermRow).apply {
                text = item.desc
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        })
        // 右侧状态/按钮：不需要=灰字提示；已授权=绿色"已完成"；未授权=蓝色"去授权"按钮
        addView(TextView(this@buildPermRow).apply {
            textSize = 13f
            val detecting = item.isRoot && rootGranted == -1
            when {
                !required -> {
                    text = getString(R.string.perm_17)
                    setTextColor(Ui.SUB)
                }
                detecting -> {
                    // root 检测中: 灰色提示不可点
                    text = getString(R.string.perm_26)
                    setTextColor(Ui.SUB)
                }
                granted -> {
                    text = getString(R.string.guide_perm_done)
                    setTextColor(Ui.OK)
                }
                else -> {
                    text = getString(R.string.guide_perm_go)
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    typeface = Typeface.DEFAULT_BOLD
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Ui.PRIMARY)
                    }
                    isClickable = true
                    setOnClickListener { item.request(this@buildPermRow) }
                }
            }
        })
    }
}

/** Root 未授权提示: 不内置各家授权框架包名, 不跳转, 引导用户去系统授权工具手动授权 */
internal fun FirstRunSetupActivity.rootHint() {
    Toast.makeText(this, getString(R.string.perm_27), Toast.LENGTH_LONG).show()
}


internal fun FirstRunSetupActivity.items(): List<PermItem> = listOf(
    PermItem(R.drawable.ic_perm_notification, getString(R.string.perm_05), getString(R.string.perm_06), {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }, {
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }, { a ->
        a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), FirstRunSetupActivity.REQ_RUNTIME)
    }),
    PermItem(R.drawable.ic_perm_mic, getString(R.string.perm_07), getString(R.string.perm_08), {
        true
    }, {
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }, { a ->
        a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), FirstRunSetupActivity.REQ_RUNTIME)
    }),
    PermItem(R.drawable.ic_perm_overlay, getString(R.string.perm_09), getString(R.string.perm_10), {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    }, {
        Settings.canDrawOverlays(this)
    }, { a -> a.openOverlay() }),
    PermItem(R.drawable.ic_perm_folder, getString(R.string.perm_11), getString(R.string.perm_12), {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }, {
        // 2026-11-16: 上面的 showIf 已经限定 API>=30, 但 lint 不跨 lambda 识别, 且 API<30 直呼会抛
        // NoSuchMethodError(Error 系)。这里再守一道, 两道都不依赖对方。
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    }, { a -> a.openAllFiles() }),
    PermItem(R.drawable.ic_perm_package, getString(R.string.perm_13), getString(R.string.perm_14), {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    }, {
        packageManager.canRequestPackageInstalls()
    }, { a -> a.openUnknownSources() }),
    // Root 权限: 通用探测不依赖具体授权框架, 不跳转任何授权软件, 只展示是否已授权
    PermItem(R.drawable.ic_perm_root, getString(R.string.perm_24), getString(R.string.perm_25), {
        RootCheck.deviceRooted()
    }, {
        rootGranted == 1
    }, { a ->
        a.rootHint()
    }, isRoot = true)
)
