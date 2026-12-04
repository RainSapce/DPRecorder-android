package com.daogemm.dpr

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.daogemm.dpr.ui.AppTheme
import com.daogemm.dpr.ui.EditorScreen

/**
 * 编辑器 Activity（DPE「编辑窗口」打开草稿之后的那个窗口）。
 *
 * 它是 [MainActivity] 的 secondary：由 `SplitLayout` 里那条 `SplitPairRule` 安排成
 * **右边 3/4**，左 1/4 留给主界面（草稿列表）。嵌入不可用（系统/机型不支持）时会退化成
 * 整屏打开 —— 功能一样，只是看不到左边的草稿列表。
 *
 * 这里**不碰引擎**：`QuadNative` 的 GL 上下文和渲染线程绑在 MainActivity 上，编辑器要
 * 用引擎画预览得另开一条通道（下一步），所以在这里调 `initializeContext` 会把主界面那套
 * 直接拆掉。编辑器目前只用 Compose + 系统解码器。
 */
class EditorActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        hideSystemBars()

        val draftId = intent.getStringExtra(EXTRA_DRAFT).orEmpty()
        Log.i(TAG, "open draft=$draftId")

        setContent {
            AppTheme {
                EditorScreen(draftId = draftId, onClose = { finish() })
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val TAG = "DPRecorder"
        private const val EXTRA_DRAFT = "draft_id"

        /** 打开一份草稿。同一个草稿重复点开由 `setClearTop(true)` 收成一次。 */
        fun start(context: Context, draftId: String) {
            if (draftId.isBlank()) return
            val intent = Intent(context, EditorActivity::class.java).putExtra(EXTRA_DRAFT, draftId)
            context.startActivity(intent)
        }
    }
}
