package com.daogemm.dpr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * 渲染时的前台服务。
 *
 * 导出是一分钟到十几分钟的长任务，中间用户很可能切出去。没有前台服务的话：
 *  * 进程会被当成普通后台应用，随时可能被系统回收（渲到一半直接没了）；
 *  * 应用切出去之后没有任何可见的进度，用户不知道还在不在跑。
 *
 * 这里只做两件事：把进程提成前台、把进度画进通知（带「取消」）。
 * 真正的渲染仍在引擎的 GL 线程里跑（见 `export.rs`），服务不碰帧数据。
 *
 * `targetSdk = 28` 的好处之一：通知不需要 `POST_NOTIFICATIONS` 运行时授权，
 * 也不要求在 `startForeground` 时声明 `foregroundServiceType`（那是 29 / 34 起的规矩）。
 */
class RenderService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            // 通知栏的「取消」：交给导出队列去收尾（它会释放编码器、清任务状态）
            onCancel?.invoke()
            return START_NOT_STICKY
        }
        // 进程被杀后若系统重建服务，intent 为 null 且导出队列/编码器状态已经丢失：
        // 不再显示一条点不掉、没有真实进度的「假渲染」通知。
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "正在渲染"
        startForeground(NOTIFY_ID, build(this, title, "准备中…", 0, 0, cancelable = false))
        running = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "dpr-render"
        private const val NOTIFY_ID = 2001
        private const val ACTION_CANCEL = "com.daogemm.dpr.action.CANCEL_RENDER"
        private const val EXTRA_TITLE = "title"

        /** 通知里的「取消」回调；由 App 挂到 `ExportQueue.cancelActive()`。 */
        var onCancel: (() -> Unit)? = null

        /** 服务是否已在前台（避免重复 startForegroundService）。 */
        private var running = false

        /** 开始渲染：拉起前台服务并显示初始通知。 */
        fun begin(context: Context, title: String) {
            val intent = Intent(context, RenderService::class.java).putExtra(EXTRA_TITLE, title)
            if (running) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        /** 更新进度。服务已在前台，直接改同一个 id 的通知即可。 */
        fun progress(context: Context, title: String, frame: Int, total: Int) {
            val text = if (total > 0) "$frame / $total 帧" else "准备中…"
            val max = if (total > 0) total else 0
            notify(context, build(context, title, text, frame, max, cancelable = false))
        }

        /** 换一句文案，进度条改成不确定态（收尾混音频时用：帧早就出完了，进度条没意义）。 */
        fun message(context: Context, title: String, text: String) {
            notify(context, build(context, title, text, 0, 0, cancelable = false))
        }

        /** 结束：换成一条「完成/失败」的通知，然后撤掉前台。 */
        fun end(context: Context, title: String, text: String) {
            runCatching {
                notify(context, build(context, title, text, 0, 0, cancelable = true))
                context.stopService(Intent(context, RenderService::class.java))
            }
            running = false
        }

        private fun notify(context: Context, notification: Notification) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFY_ID, notification)
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "渲染进度", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "导出视频时的进度与取消"
                    setShowBadge(false)
                },
            )
        }

        private fun build(
            context: Context,
            title: String,
            text: String,
            progress: Int,
            max: Int,
            cancelable: Boolean,
        ): Notification {
            ensureChannel(context)
            // 点通知回到应用（任务页能看到进度）
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(!cancelable)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setPriority(NotificationCompat.PRIORITY_LOW)

            if (max > 0) {
                builder.setProgress(max, progress.coerceIn(0, max), false)
            } else {
                builder.setProgress(0, 0, !cancelable)
            }

            if (!cancelable) {
                val cancel = PendingIntent.getService(
                    context, 1,
                    Intent(context, RenderService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                builder.addAction(0, "取消", cancel)
            } else {
                builder.setAutoCancel(true)
            }
            return builder.build()
        }
    }
}
