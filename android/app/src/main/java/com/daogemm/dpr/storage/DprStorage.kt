package com.daogemm.dpr.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * DPR 所有工具产物的统一落点：`/sdcard/DPRecorder/out`。
 *
 * 以前转谱 / 分数计算器 / 噪域播放器 / 编辑器导出写到 `getExternalFilesDir()/dpe/...`
 * （`Android/data/com.daogemm.dpr/files/...`），文件管理器看不到，用户只看到按钮没反应；
 * 谱面修改 / Riztime 合并又各写一套 `Downloads/DPRecorder/...`。现在全部统一到 [outDir]。
 *
 * targetSdk 保持 28（ffmpeg 在私有目录 exec 需要它），因此 Android 11+ 上的「所有文件访问权限」
 * 就是运行时授予 `WRITE_EXTERNAL_STORAGE` —— 系统弹窗文案为「允许访问所有文件」。
 * 另外声明 `MANAGE_EXTERNAL_STORAGE` 并兼容 `isExternalStorageManager()`，为将来抬 targetSdk 留口子。
 */
object DprPaths {
    const val OUT_RELATIVE = "DPRecorder/out"
    const val DISPLAY_OUT = "/sdcard/$OUT_RELATIVE"

    /** `/sdcard/DPRecorder/out`。 */
    val outDir: File
        get() = File(Environment.getExternalStorageDirectory(), OUT_RELATIVE)

    /** 确保目录存在且可写；失败时抛出带明确原因的异常，交给界面显示。 */
    fun ensureOutDir(): File {
        val dir = outDir
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建输出目录 $DISPLAY_OUT，请授予所有文件访问权限")
        }
        if (!dir.isDirectory || !dir.canWrite()) {
            throw IllegalStateException("输出目录 $DISPLAY_OUT 不可写，请授予所有文件访问权限")
        }
        return dir
    }

    /** 给界面展示的友好路径（`/storage/emulated/0/...` → `/sdcard/...`）。 */
    fun displayPath(file: File): String =
        file.absolutePath.replace(Regex("^/storage/emulated/\\d+"), "/sdcard")

    fun safeName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|\r\n]"""), "_").trim('.', ' ').ifBlank { "DPRecorder" }

    /** 同名产物不覆盖：追加 `_1`、`_2`…… */
    fun uniqueFile(name: String, ext: String): File {
        val dir = ensureOutDir()
        val stem = safeName(name.substringBeforeLast('.'))
        val suffix = if (ext.startsWith(".")) ext else ".$ext"
        var candidate = File(dir, stem + suffix)
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_${i++}$suffix")
        }
        return candidate
    }

    /** 通知媒体库，返回可直接用于 ACTION_VIEW / contentResolver.delete 的 content Uri。 */
    fun scan(context: Context, file: File, mime: String? = null): Uri? {
        val latch = CountDownLatch(1)
        var result: Uri? = null
        runCatching {
            MediaScannerConnection.scanFile(
                context, arrayOf(file.absolutePath), mime?.let { arrayOf(it) },
            ) { _, uri ->
                result = uri
                latch.countDown()
            }
            latch.await(3, TimeUnit.SECONDS)
        }
        return result
    }
}

/**
 * 全应用共用的存储权限闸门。
 *
 * [run] 会先检查权限：已授予就直接把 [DprPaths.outDir] 交给回调；没有就申请一次，
 * 通过后自动续跑回调，拒绝则通过 [onDenied] 给出明确提示。所有写公共目录的功能都走它。
 */
class StorageGate(
    private val context: Context,
    private val requester: (String, (Boolean) -> Unit) -> Unit,
) {
    private var pending: ((File) -> Unit)? = null
    var onDenied: ((String) -> Unit)? = null

    fun hasAccess(): Boolean {
        val legacy = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        val manager = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        return legacy || manager
    }

    fun run(action: (File) -> Unit) {
        if (hasAccess()) {
            execute(action)
            return
        }
        pending = action
        requester(Manifest.permission.WRITE_EXTERNAL_STORAGE) { granted ->
            val cb = pending
            pending = null
            if (granted && hasAccess()) execute(cb)
            else onDenied?.invoke("需要授予「所有文件访问权限」，才能把结果写到 ${DprPaths.DISPLAY_OUT}")
        }
    }

    private fun execute(action: ((File) -> Unit)?) {
        if (action == null) return
        runCatching { action(DprPaths.ensureOutDir()) }.onFailure { err ->
            onDenied?.invoke(err.message ?: "写入 ${DprPaths.DISPLAY_OUT} 失败")
        }
    }

    /** 系统设置里的「所有文件访问权限」开关（targetSdk 28 下通常已由 WRITE_EXTERNAL_STORAGE 覆盖）。 */
    fun openAllFilesSettings() {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** 在 Composable 里拿到 [StorageGate]；权限对话框由各页面共享的 launcher 拉起。 */
@Composable
fun rememberStorageGate(): StorageGate {
    val context = LocalContext.current
    val callback = remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        callback.value?.invoke(ok)
        callback.value = null
    }
    return remember(context, launcher) {
        StorageGate(context) { _, cb ->
            callback.value = cb
            launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
}
