package io.github.aixtin.nyral.app

import android.view.WindowInsets

/** WindowInsets.Type 统一入口。 */
object InsetsX {

    fun systemBars(insets: WindowInsets?): android.graphics.Insets = if (insets == null) {
        android.graphics.Insets.NONE
    } else {
        insets.getInsets(WindowInsets.Type.systemBars())
    }

    fun ime(insets: WindowInsets?): android.graphics.Insets = if (insets != null) {
        insets.getInsets(WindowInsets.Type.ime())
    } else {
        android.graphics.Insets.NONE
    }

    fun imeBottom(insets: WindowInsets?): Int = ime(insets).bottom

    fun systemBarsBottom(insets: WindowInsets?): Int = systemBars(insets).bottom
}
