package io.github.aixtin.nyral
import io.github.aixtin.nyral.app.dp

/**
 * fix(11-21 输入框悬空/抽屉顶过头): imeHeightField 是"键盘满高基准", 面板目标高(tgt)与
 * bodyWrap 压缩、面板互斥公式全部由它派生。一旦被异常派发(动画中途值、键盘被交叉点击打断
 * 的中间 insets、键盘态 systemBars 膨胀)写成偏大值(实测 1078 vs 真实 738), 之后每次点抽屉/
 * 点输入框都按脏基准撑高, 输入框会整体悬空约 (脏值-真值), 且不会自行恢复。
 * 收口写入: 超出屏幕 55% 直接丢弃; 与已知基准差异 >60dp 时需连续两次一致才采纳。
 */
internal fun MainActivity.setImeHeightVal(v: Int) {
    if (v <= dp(80)) return
    if (v > (root.height * 0.55f).toInt()) return
    if (imeHeightField > dp(80) && kotlin.math.abs(v - imeHeightField) > dp(60)) {
        if (kotlin.math.abs(v - imeHeightPending) <= dp(8)) {
            imeHeightField = v
            imeHeightPending = v
        } else {
            imeHeightPending = v
        }
        return
    }
    imeHeightField = v
    imeHeightPending = v
}
