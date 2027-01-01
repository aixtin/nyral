package io.github.aixtin.nyral.app

import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * 全局动效规范(2026-12-10 统一收口)。
 *
 * 之前同一类交互各自写死时长/插值器: 搜索框展开 300ms Overshoot(2.2) 而收起
 * 220ms Overshoot(1.2), 三个果冻弹窗展开 260ms 而收起 160ms 且收起无插值器、
 * 收起缩到 0.45 而展开从 0.7 起, 浏览器滑入的位移与透明度还是两次 animate() 调用。
 * 此后同类交互只用这里的常量/插值器, 不要再在调用点写死数字。
 *
 * 抽屉不在这里: 它是临界阻尼弹簧(OMEGA=18, 约 220ms), 由 DrawerMotion 独占。
 */
internal object UiMotion {
    /** 搜索框展开 / 收起 */
    const val DURATION_SEARCH_IN = 240L
    const val DURATION_SEARCH_OUT = 200L
    /**
     * 搜索框收起专用回弹量(2026-12-11): 微乎其微, 只留一点点。
     * Overshoot(0.2) 在 96dp 行程上的超调约 1-2dp, 宽度绝不明显冲过 34dp 目标值。
     * 之前收起用 easeOut 也会在结构上挤压放大镜, 见 MainUiSearch.collapseSearchBox,
     * 所以收起的果冻感要靠结构(先清 padding/先藏输入框) + 这个小回弹一起修, 不能只调数字。
     */
    const val SEARCH_OUT_OVERSHOOT = 0.2f
    /** 果冻弹窗(Token/门禁/模型)展开 / 收起 */
    const val DURATION_JELLY_IN = 240L
    const val DURATION_JELLY_OUT = 200L
    /** 果冻弹窗展开起点与收起终点: 对称, 都是 0.7 */
    const val JELLY_FROM_SCALE = 0.7f
    const val JELLY_HIDE_SCALE = 0.7f
    /** ease-out 的减速强度与果冻展开的超调量 */
    private const val EASE_OUT_POWER = 1.2f
    private const val JELLY_OVERSHOOT = 0.8f
    /** 日记翻页平移过渡 */
    const val DURATION_PAGE_SLIDE = 320L
    /** 通用 ease-out, 与抽屉/浏览器/汉堡面板同款 */
    fun easeOut(): DecelerateInterpolator = DecelerateInterpolator(EASE_OUT_POWER)
    /** 果冻弹窗展开的轻回弹 */
    fun jelly(): OvershootInterpolator = OvershootInterpolator(JELLY_OVERSHOOT)
    /** 搜索框收起插值器: Overshoot(0.2), 几乎无回弹 */
    fun searchOut(): OvershootInterpolator = OvershootInterpolator(SEARCH_OUT_OVERSHOOT)
}
