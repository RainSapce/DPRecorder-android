package com.daogemm.dpr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daogemm.dpr.engine.EngineHost

/**
 * 命令行冷启动时的引擎宿主前台服务（R01）。
 *
 * 在没有存活 Activity 的情况下，`am broadcast` 拉起这个服务而不是 Activity：
 * 后台 Activity 启动限制（BAL / MIUI 后台弹窗）会拦截 `startActivity`，但前台服务
 * 可以承载离屏渲染，不需要界面。服务 attach [EngineHost] 后，CLI 与之后打开的
 * MainActivity 共用同一条 [com.daogemm.dpr.engine.ExportQueue]。
 *
 * 服务在空闲约 3 秒后自行 stopSelf；导出进行中会保持前台，避免进程被回收。
 * `onEngineMessage` / `onExportFrame` / `onExportDone` 的方法名是 Rust 侧 JNI 的硬约定。
 */
class CliRenderService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val idleCheck = Runnable {
        if (!EngineHost.isBusy()) {
            stopSelf()
        } else {
            scheduleIdle()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        EngineHost.attach(this)
        startForeground(NOTIFY_ID, buildNotification())
        scheduleIdle()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EngineHost.attach(this)
        startForeground(NOTIFY_ID, buildNotification())
        scheduleIdle()
        return START_NOT_STICKY
    }

    private fun scheduleIdle() {
        handler.removeCallbacks(idleCheck)
        handler.postDelayed(idleCheck, IDLE_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleCheck)
        EngineHost.detach(this)
        super.onDestroy()
    }

    fun onEngineMessage(json: String) = EngineHost.onEngineMessage(json)

    fun onExportFrame(yuv: ByteArray, frame: Int, total: Int) = EngineHost.onExportFrame(yuv, frame, total)

    fun onExportDone(reason: String) = EngineHost.onExportDone(reason)

    private fun buildNotification(): Notification {
        ensureChannel()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("DPRecorder 命令行渲染")
            .setContentText("引擎后台就绪，等待 / 执行导出任务")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "渲染进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "导出视频时的进度与取消"
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val CHANNEL_ID = "dpr-render"
        private const val NOTIFY_ID = 2002
        private const val IDLE_MS = 3_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, CliRenderService::class.java))
        }
    }
}
