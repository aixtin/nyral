package io.github.aixtin.nyral

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.os.Build
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.Toast
import java.io.File
import io.github.aixtin.nyral.files.LocalFileProvider

/** 帧驱动打字机回调接口与全局打字机中心已抽离至 Typewriter.kt */

internal fun MainActivity.pickFile() {
    startPick(Intent.ACTION_OPEN_DOCUMENT, "*/*", REQ_FILE)
}

/** 相册: 图片选择. 13+ 走系统 Photo Picker(可多选); 低版本走系统图库 ACTION_PICK(同 DeepSeek),
 *  不再用 OPEN_DOCUMENT 全类型 —— 那会落到"文件"选择器, 与"其他文件"长得一样。
 *  低版本图库只放行图片, 视频仍可从"其他文件"选。 */
internal fun MainActivity.pickMedia() {
    if (Build.VERSION.SDK_INT >= 33) {
        try {
            startActivityForResult(
                Intent(MediaStore.ACTION_PICK_IMAGES)
                    .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 6)
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*")),
                REQ_MEDIA
            )
            return
        } catch (e: Exception) {
            // 设备无 Photo Picker 组件, 降级图库
        }
    }
    try {
        startActivityForResult(
            Intent(Intent.ACTION_PICK).setType("image/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true),
            REQ_MEDIA
        )
        return
    } catch (e: Exception) {
        // 精简 ROM/平板无图库组件: 退回文件选择器
    }
    startPickMixedMime(REQ_MEDIA)
}

/** 低版本混合 MIME 选择: OPEN_DOCUMENT 同时放行 image 与 video */
internal fun MainActivity.startPickMixedMime(code: Int) {
    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    try {
        startActivityForResult(i, code)
    } catch (e: Exception) {
        Toast.makeText(this, getString(R.string.toast_picker_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}

/** 是否有可用摄像头: 只看 FEATURE_CAMERA_ANY 不够, 拆掉摄像头模块的机器 ROM 仍会保留该特性,
 *  真正可信的是 CameraManager 里的相机 id 列表。
 *  注意: 相机服务暂时不可用时 cameraIdList 会抛异常(部分模拟器/虚拟机), 这种情况不能当成"没有相机",
 *  交回给实际拉起相机的结果判断。 */
internal fun MainActivity.hasUsableCamera(): Boolean {
    // 部分精简 ROM/模拟器只报 legacy 的 android.hardware.camera, 没有 camera.any
    val hasFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)
    if (!hasFeature) return false
    val mgr = getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
        ?: return true
    val ids = try { mgr.cameraIdList } catch (e: Exception) { null }
    return ids == null || ids.isNotEmpty()
}

/** 抽屉"拍照": 优先让相机写 MediaStore(各厂商相机对 content://media 输出兼容性最好,
 *  Android 10 上部分 ROM 相机不认自定义 provider 的 URI, 会直接不开/拍了不落盘),
 *  MediaStore 插入失败才退回 LocalFileProvider 的 cacheDir 暂存。 */
internal fun MainActivity.launchCamera() {
    // 无可用摄像头(硬件被拆/无摄像头设备): 系统相机只会闪一下就退或干脆没反应, 提前给出明确提示
    if (!hasUsableCamera()) {
        Toast.makeText(this, getString(R.string.toast_no_camera), Toast.LENGTH_SHORT).show()
        return
    }
    // 已声明 CAMERA: 未授权时系统会直接拒绝启动相机, 所以先弹系统授权框
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA_PERM)
        return
    }
    try {
        val name = "IMG_" + System.currentTimeMillis() + ".jpg"
        val msUri = runCatching {
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nyral")
            })
        }.getOrNull()
        val uri: Uri
        if (msUri != null) {
            pendingCameraUri = msUri
            pendingCameraFile = null
            uri = msUri
        } else {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            // 清掉上次遗留(取消拍摄或已消费的残留), 暂存区只留本次文件
            dir.listFiles()?.forEach { it.delete() }
            pendingCameraUri = null
            pendingCameraFile = File(dir, name)
            uri = Uri.Builder().scheme("content").authority(packageName + ".files")
                .path("/camera/").appendPath(name).build()
        }
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
        // 显式 ClipData: 旧系统(API 29)上 EXTRA_OUTPUT 的读写授权才随 Intent 一起下发
        i.clipData = ClipData.newRawUri("camera_output", uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        startActivityForResult(i, REQ_CAMERA)
    } catch (e: Exception) {
        pendingCameraFile = null
        pendingCameraUri?.let { u -> runCatching { contentResolver.delete(u, null, null) } }
        pendingCameraUri = null
        Toast.makeText(this, getString(R.string.toast_picker_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}

/** 拍照结果大小: MediaStore 行的 SIZE 列, 读不到再退回文件描述符长度(部分 ROM 拍照后 SIZE 未及时更新) */
internal fun MainActivity.cameraMediaSize(uri: Uri): Long {
    val fromDb = runCatching {
        contentResolver.query(uri, arrayOf(MediaStore.Images.Media.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)
    if (fromDb > 0) return fromDb
    return runCatching {
        contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
    }.getOrDefault(0L)
}

internal fun MainActivity.startPick(action: String, type: String, code: Int) {
    val i = Intent(action).setType(type).addCategory(Intent.CATEGORY_OPENABLE)
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    try {
        startActivityForResult(i, code)
    } catch (e: Exception) {
        Toast.makeText(this, getString(R.string.toast_picker_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}
