package cn.adgry.maling.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import cn.adgry.maling.MainActivity
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.DebugLog

/**
 * W4-2 后台智能体保活前台服务与可交互通知桥（Android 16 / HarmonyOS 7.0 卓易通安全兼容）：
 * - 使用 `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC`（API 34+ 显式声明，外层 `runCatching` 兜底，
 *   避免切后台或容器受限时抛出 `ForegroundServiceStartNotAllowedException` / `SecurityException`）；
 * - 通过伴生单例回调 [onStopRequested] 与 [onApprovalAction] 与 `AppViewModel` 解耦对接；
 * - 提供静默运行态进度通知（含点击回前台与「停止」按钮）、高优工具审批通知（内联「允许一次 / 拒绝」）
 *   及任务完成通知（点击直达 `MainActivity`）。
 */
class AgentForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_INTERNAL_STOP) {
            isServiceRunning = false
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val statusText = intent?.getStringExtra(EXTRA_STATUS_TEXT).orEmpty()
        val stepCount = intent?.getIntExtra(EXTRA_STEP_COUNT, 0) ?: 0
        val elapsedSec = intent?.getIntExtra(EXTRA_ELAPSED_SEC, 0) ?: 0

        ensureChannels(this)
        val notification = buildKeepaliveNotification(this, statusText, stepCount, elapsedSec)
        val promoted = startForegroundSafe(notification)
        isServiceRunning = promoted
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        DebugLog.w(TAG, "dataSync foreground service timeout reached (fgsType=$fgsType); stopping cleanly")
        isServiceRunning = false
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        isServiceRunning = false
        super.onDestroy()
    }

    private fun startForegroundSafe(notification: Notification): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_ID_FOREGROUND,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID_FOREGROUND, notification)
        }
        true
    }.getOrElse { err ->
        DebugLog.w(TAG, "startForeground failed (fallback stopSelf): ${err.message}", err)
        runCatching { stopSelf() }
        false
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    companion object {
        private const val TAG = "AgentFGS"

        const val CHANNEL_KEEPALIVE = "agent_keepalive"
        const val CHANNEL_APPROVAL = "agent_approval"
        const val CHANNEL_RESULT = "agent_result"

        const val NOTIF_ID_FOREGROUND = 2101
        const val NOTIF_ID_APPROVAL = 2102
        const val NOTIF_ID_COMPLETION = 2103

        const val ACTION_STOP = "cn.adgry.maling.action.AGENT_STOP"
        const val ACTION_APPROVE_ONCE = "cn.adgry.maling.action.AGENT_APPROVE_ONCE"
        const val ACTION_DENY = "cn.adgry.maling.action.AGENT_DENY"
        private const val ACTION_INTERNAL_STOP = "cn.adgry.maling.action.AGENT_INTERNAL_STOP"

        private const val EXTRA_STATUS_TEXT = "extra_status_text"
        private const val EXTRA_STEP_COUNT = "extra_step_count"
        private const val EXTRA_ELAPSED_SEC = "extra_elapsed_sec"

        private const val REQ_OPEN_MAIN = 21010
        private const val REQ_OPEN_COMPLETION = 21011
        private const val REQ_OPEN_APPROVAL = 21012
        private const val REQ_ACTION_STOP = 21020
        private const val REQ_ACTION_APPROVE = 21021
        private const val REQ_ACTION_DENY = 21022

        /** 由 AppViewModel 在初始化时挂载：通知栏点击「停止」时触发 */
        @Volatile
        var onStopRequested: (() -> Unit)? = null

        /** 由 AppViewModel 在初始化时挂载：通知栏点击「允许一次 / 拒绝」时触发 */
        @Volatile
        var onApprovalAction: ((approve: Boolean) -> Unit)? = null

        @Volatile
        private var isServiceRunning: Boolean = false

        /**
         * 启动或更新后台保活前台服务通知。
         * - 若服务已在运行，直接原位刷新通知以节省 Binder 开销并避开后台重复拉起限制；
         * - 若尚未运行，安全调用 `ContextCompat.startForegroundService`，在受限环境下失败时静默降级不崩溃。
         */
        fun startOrUpdate(
            context: Context,
            statusText: String,
            stepCount: Int = 0,
            elapsedSec: Int = 0,
        ) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)

            if (isServiceRunning) {
                if (canPostNotifications(appCtx)) {
                    runCatching {
                        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(
                            NOTIF_ID_FOREGROUND,
                            buildKeepaliveNotification(appCtx, statusText, stepCount, elapsedSec),
                        )
                    }.onFailure { err ->
                        DebugLog.w(TAG, "update foreground notification failed: ${err.message}")
                    }
                }
                return
            }

            val intent = Intent(appCtx, AgentForegroundService::class.java).apply {
                putExtra(EXTRA_STATUS_TEXT, statusText)
                putExtra(EXTRA_STEP_COUNT, stepCount)
                putExtra(EXTRA_ELAPSED_SEC, elapsedSec)
            }
            val started = runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrElse { err ->
                DebugLog.w(TAG, "startForegroundService rejected by OS (graceful fallback): ${err.message}")
                false
            }
            if (!started && canPostNotifications(appCtx)) {
                // 系统拒绝后台拉起 FGS 时降级为普通静默状态通知，避免任何异常外泄
                runCatching {
                    NotificationManagerCompat.from(appCtx).notify(
                        NOTIF_ID_FOREGROUND,
                        buildKeepaliveNotification(appCtx, statusText, stepCount, elapsedSec),
                    )
                }
            }
        }

        /** 停止保活前台服务并清理运行态/待审批通知（保留已完成的结果通知） */
        fun stop(context: Context) {
            val appCtx = context.applicationContext
            isServiceRunning = false
            runCatching {
                appCtx.stopService(Intent(appCtx, AgentForegroundService::class.java))
            }.onFailure { err ->
                DebugLog.w(TAG, "stopService failed: ${err.message}")
            }
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIF_ID_FOREGROUND)
                nm.cancel(NOTIF_ID_APPROVAL)
            }
        }

        /** 推送任务完成/结果通知（点击可直达 MainActivity） */
        fun notifyCompletion(context: Context, title: String, snippet: String) {
            val appCtx = context.applicationContext
            if (!canPostNotifications(appCtx)) return
            ensureChannels(appCtx)
            val cleanTitle = title.trim().ifBlank { "${AppConfig.APP_NAME} · 任务已完成" }
            val cleanSnippet = snippet.trim().ifBlank { "点击返回查看详情" }.take(240)
            val notification = NotificationCompat.Builder(appCtx, CHANNEL_RESULT)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(cleanTitle)
                .setContentText(cleanSnippet)
                .setStyle(NotificationCompat.BigTextStyle().bigText(cleanSnippet))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setContentIntent(mainActivityPendingIntent(appCtx, REQ_OPEN_COMPLETION))
                .build()
            runCatching {
                NotificationManagerCompat.from(appCtx).notify(NOTIF_ID_COMPLETION, notification)
            }.onFailure { err ->
                DebugLog.w(TAG, "notifyCompletion failed: ${err.message}")
            }
        }

        /** 推送高优先级工具审批通知（带内联「允许一次」与「拒绝」快捷按钮） */
        fun notifyApprovalNeeded(context: Context, toolName: String, reason: String) {
            val appCtx = context.applicationContext
            if (!canPostNotifications(appCtx)) return
            ensureChannels(appCtx)
            val safeTool = toolName.trim().ifBlank { "工具调用" }
            val safeReason = reason.trim().ifBlank { "智能体请求执行敏感操作，请确认是否放行。" }.take(240)

            val approvePi = actionBroadcastPendingIntent(appCtx, ACTION_APPROVE_ONCE, REQ_ACTION_APPROVE)
            val denyPi = actionBroadcastPendingIntent(appCtx, ACTION_DENY, REQ_ACTION_DENY)

            val notification = NotificationCompat.Builder(appCtx, CHANNEL_APPROVAL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("需要审批：$safeTool")
                .setContentText(safeReason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(safeReason))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(mainActivityPendingIntent(appCtx, REQ_OPEN_APPROVAL))
                .addAction(android.R.drawable.ic_input_add, "允许一次", approvePi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "拒绝", denyPi)
                .build()
            runCatching {
                NotificationManagerCompat.from(appCtx).notify(NOTIF_ID_APPROVAL, notification)
            }.onFailure { err ->
                DebugLog.w(TAG, "notifyApprovalNeeded failed: ${err.message}")
            }
        }

        /** 取消尚未处理的审批通知（例如用户已回到应用内点击了审批卡片） */
        fun cancelApprovalNotification(context: Context) {
            runCatching {
                val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIF_ID_APPROVAL)
            }
        }

        internal fun formatKeepaliveContent(statusText: String, stepCount: Int, elapsedSec: Int): String {
            val parts = buildList {
                if (stepCount > 0) add("步骤 $stepCount")
                statusText.trim().takeIf { it.isNotEmpty() }?.let { add(it.take(80)) }
                if (elapsedSec > 0) add(formatElapsed(elapsedSec))
            }
            return if (parts.isEmpty()) "智能体任务执行中…" else parts.joinToString(" · ")
        }

        private fun formatElapsed(elapsedSec: Int): String {
            val sec = elapsedSec.coerceAtLeast(0)
            val m = sec / 60
            val s = sec % 60
            return if (m > 0) "${m}分${s}秒" else "${s}秒"
        }

        private fun buildKeepaliveNotification(
            context: Context,
            statusText: String,
            stepCount: Int,
            elapsedSec: Int,
        ): Notification {
            val content = formatKeepaliveContent(statusText, stepCount, elapsedSec)
            val stopPi = actionBroadcastPendingIntent(context, ACTION_STOP, REQ_ACTION_STOP)
            return NotificationCompat.Builder(context, CHANNEL_KEEPALIVE)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("${AppConfig.APP_NAME} · 后台运行中")
                .setContentText(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(mainActivityPendingIntent(context, REQ_OPEN_MAIN))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi)
                .build()
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_KEEPALIVE,
                        "后台运行状态",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "智能体在后台执行长任务时的静默保活通知"
                        setShowBadge(false)
                    },
                )
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_APPROVAL,
                        "权限审批提醒",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "智能体在后台等待工具权限审批时的提醒"
                    },
                )
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_RESULT,
                        "任务完成通知",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "后台智能体任务完成或中断时的结果通知"
                    },
                )
            }
        }

        private fun canPostNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
            return runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }
                .getOrDefault(false)
        }

        private fun mainActivityPendingIntent(context: Context, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun actionBroadcastPendingIntent(
            context: Context,
            action: String,
            requestCode: Int,
        ): PendingIntent {
            val intent = Intent(context, AgentNotificationActionReceiver::class.java).apply {
                this.action = action
                setPackage(context.packageName)
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

/**
 * 接收来自通知栏内联操作按钮的显式包内广播（`android:exported="false"`）：
 * - [AgentForegroundService.ACTION_STOP]：回调 `onStopRequested` 并停止保活服务；
 * - [AgentForegroundService.ACTION_APPROVE_ONCE]：取消审批通知并回调 `onApprovalAction(true)`；
 * - [AgentForegroundService.ACTION_DENY]：取消审批通知并回调 `onApprovalAction(false)`。
 */
class AgentNotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            AgentForegroundService.ACTION_STOP -> {
                runCatching { AgentForegroundService.onStopRequested?.invoke() }
                    .onFailure { DebugLog.w("AgentActionRx", "onStopRequested callback failed: ${it.message}") }
                AgentForegroundService.stop(context)
            }
            AgentForegroundService.ACTION_APPROVE_ONCE -> {
                AgentForegroundService.cancelApprovalNotification(context)
                runCatching { AgentForegroundService.onApprovalAction?.invoke(true) }
                    .onFailure { DebugLog.w("AgentActionRx", "onApprovalAction(true) failed: ${it.message}") }
            }
            AgentForegroundService.ACTION_DENY -> {
                AgentForegroundService.cancelApprovalNotification(context)
                runCatching { AgentForegroundService.onApprovalAction?.invoke(false) }
                    .onFailure { DebugLog.w("AgentActionRx", "onApprovalAction(false) failed: ${it.message}") }
            }
        }
    }
}
