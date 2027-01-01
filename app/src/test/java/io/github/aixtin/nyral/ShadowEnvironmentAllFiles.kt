package io.github.aixtin.nyral

import android.os.Environment
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import io.github.aixtin.nyral.files.WorkDir

/**
 * minSdk 29→31(2026-11-30) 后, WorkDir.hasBroadFileAccess 的 SDK_INT 守卫被清理,
 * Robolectric 未 shadow Environment.isExternalStorageManager(), 冷启动冒烟在 JVM 上炸
 * ArrayIndexOutOfBoundsException(旧版靠 sdk=29 的版本守卫绕开)。此处补 shadow, 授权态按 true。
 */
@Implements(Environment::class)
class ShadowEnvironmentAllFiles : Shadow() {
    companion object {
        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = true
    }
}
