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
        val isInternalStop = intent?.action == ACTION_INTERNAL_STOP
        val decision = synchronized(lifecycleLock) {
            lifecycle.onStartCommandEnter(isInternalStop)
        }
        val statusText = intent?.getStringExtra(EXTRA_STATUS_TEXT)?.takeIf { it.isNotBlank() }
            ?: latestStatusText
        val stepCount = intent?.getIntExtra(EXTRA_STEP_COUNT, latestStepCount) ?: latestStepCount
        val elapsedSec = intent?.getIntExtra(EXTRA_ELAPSED_SEC, latestElapsedSec) ?: latestElapsedSec

        // Android 12-16 契约：凡通过 startForegroundService 触发的 onStartCommand，即使已挂起停止或收到内部停止，
        // 也必须先调用 startForeground() 再立即 stopForeground + stopSelf，彻底避免 ForegroundServiceDidNotStartInTimeException
        ensureChannels(this)
        val notification = buildKeepaliveNotification(this, statusText, stepCount, elapsedSec)
        val promoted = startForegroundSafe(notification)

        if (decision.shouldStopImmediatelyAfter) {
            synchronized(lifecycleLock) {
                lifecycle.onStartCommandHandled(promoted = promoted, stoppedImmediately = true)
            }
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        synchronized(lifecycleLock) {
            lifecycle.onStartCommandHandled(promoted = promoted, stoppedImmediately = false)
        }
        if (!promoted) {
            runCatching { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        DebugLog.w(TAG, "dataSync foreground service timeout reached (fgsType=$fgsType); stopping cleanly")
        synchronized(lifecycleLock) {
            lifecycle.onTimeout()
        }
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        synchronized(lifecycleLock) {
            lifecycle.onDestroy()
        }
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
        false
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    /** FGS 生命周期状态机（可独立在 JVM 单测中验证快速停止、拒绝抑制与超时退避） */
    internal class FgsLifecycleState(
        private val clock: () -> Long = { System.currentTimeMillis() },
        private val inFlightStaleMs: Long = 10_000L,
    ) {
        enum class StartAction { UPDATE_IN_PLACE, START_FGS, FALLBACK_NOTIFY, SKIP_IN_FLIGHT }
        enum class StopAction { DEFER_UNTIL_ON_START, STOP_SERVICE, NONE }
        data class StartCommandDecision(
            val mustCallStartForegroundFirst: Boolean,
            val shouldStopImmediatelyAfter: Boolean,
        )

        var isServiceRunning: Boolean = false
            private set
        var startRequested: Boolean = false
            private set
        var pendingStop: Boolean = false
            private set
        var fgsSuppressedForRun: Boolean = false
            private set
        private var startRequestedAtMs: Long = 0L

        fun resetForNewRun() {
            fgsSuppressedForRun = false
            pendingStop = false
        }

        fun decideStartOrUpdate(isNewRun: Boolean = false): StartAction {
            if (isNewRun) {
                fgsSuppressedForRun = false
                pendingStop = false
            }
            if (isServiceRunning) {
                pendingStop = false
                return StartAction.UPDATE_IN_PLACE
            }
            if (startRequested) {
                val elapsed = clock() - startRequestedAtMs
                if (elapsed < inFlightStaleMs) {
                    // 启动仍在投递队列中：不再重复调用 startForegroundService；若 isNewRun 已清除 pendingStop
                    return StartAction.SKIP_IN_FLIGHT
                }
                // 超过 10s 未回调 onStartCommand，视为异常过期并允许重新判定
                startRequested = false
                pendingStop = false
            }
            if (fgsSuppressedForRun) {
                return StartAction.FALLBACK_NOTIFY
            }
            startRequested = true
            startRequestedAtMs = clock()
            pendingStop = false
            return StartAction.START_FGS
        }

        fun onStartServiceFailed() {
            startRequested = false
            isServiceRunning = false
            pendingStop = false
            fgsSuppressedForRun = true
        }

        fun decideStop(): StopAction {
            if (startRequested && !isServiceRunning) {
                // startForegroundService 仍在途：挂起停止标记，交由 onStartCommand 先 startForeground 再 stopSelf
                pendingStop = true
                return StopAction.DEFER_UNTIL_ON_START
            }
            if (isServiceRunning) {
                isServiceRunning = false
                startRequested = false
                pendingStop = false
                return StopAction.STOP_SERVICE
            }
            pendingStop = false
            return StopAction.NONE
        }

        fun onStartCommandEnter(isInternalStopAction: Boolean): StartCommandDecision {
            val shouldStop = isInternalStopAction || pendingStop
            return StartCommandDecision(
                mustCallStartForegroundFirst = true,
                shouldStopImmediatelyAfter = shouldStop,
            )
        }

        fun onStartCommandHandled(promoted: Boolean, stoppedImmediately: Boolean) {
            startRequested = false
            when {
                stoppedImmediately -> {
                    isServiceRunning = false
                    pendingStop = false
                }
                promoted -> {
                    isServiceRunning = true
                    pendingStop = false
                }
                else -> {
                    isServiceRunning = false
                    pendingStop = false
                    fgsSuppressedForRun = true
                }
            }
        }

        fun onTimeout() {
            isServiceRunning = false
            startRequested = false
            pendingStop = false
            fgsSuppressedForRun = true
        }

        fun onDestroy() {
            isServiceRunning = false
            if (!startRequested) {
                pendingStop = false
            }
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
        const val EXTRA_TOOL_CALL_ID = "extra_tool_call_id"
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

        /** 由 AppViewModel 在初始化时挂载：通知栏点击「允许一次 / 拒绝」时触发（携带 toolCallId 防过期按钮误操作） */
        @Volatile
        var onApprovalAction: ((toolCallId: String?, approve: Boolean) -> Unit)? = null

        private val lifecycleLock = Any()
        private val lifecycle = FgsLifecycleState()

        @Volatile
        private var latestStatusText: String = ""

        @Volatile
        private var latestStepCount: Int = 0

        @Volatile
        private var latestElapsedSec: Int = 0

        /** 校验审批动作携带的 toolCallId 与当前待审批请求是否一致（expectedToolCallId 为空表示应用内卡片直接响应） */
        internal fun matchesPendingApproval(expectedToolCallId: String?, activeToolCallId: String?): Boolean {
            if (activeToolCallId.isNullOrBlank()) return false
            if (expectedToolCallId.isNullOrBlank()) return true
            return expectedToolCallId == activeToolCallId
        }

        /** 新一轮智能体任务开始前重置 FGS 抑制标记 */
        fun resetForNewRun() {
            synchronized(lifecycleLock) {
                lifecycle.resetForNewRun()
            }
        }

        /**
         * 启动或更新后台保活前台服务通知。
         * - 若服务已在运行，直接原位刷新通知以节省 Binder 开销并避开后台重复拉起限制；
         * - 若尚未运行且本轮未被 OS 拒绝/超时抑制，安全调用 `ContextCompat.startForegroundService`；
         * - 若 OS 拒绝拉起或已触发 `onTimeout`，本轮剩余期间不再重复调用 `startForegroundService`，仅在有权限时静默刷新通知。
         */
        fun startOrUpdate(
            context: Context,
            statusText: String,
            stepCount: Int = 0,
            elapsedSec: Int = 0,
            isNewRun: Boolean = false,
        ) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            latestStatusText = statusText
            latestStepCount = stepCount
            latestElapsedSec = elapsedSec

            val action = synchronized(lifecycleLock) {
                lifecycle.decideStartOrUpdate(isNewRun = isNewRun)
            }
            when (action) {
                FgsLifecycleState.StartAction.UPDATE_IN_PLACE -> {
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
                }
                FgsLifecycleState.StartAction.SKIP_IN_FLIGHT -> Unit
                FgsLifecycleState.StartAction.FALLBACK_NOTIFY -> {
                    if (canPostNotifications(appCtx)) {
                        runCatching {
                            NotificationManagerCompat.from(appCtx).notify(
                                NOTIF_ID_FOREGROUND,
                                buildKeepaliveNotification(appCtx, statusText, stepCount, elapsedSec),
                            )
                        }
                    }
                }
                FgsLifecycleState.StartAction.START_FGS -> {
                    val intent = Intent(appCtx, AgentForegroundService::class.java).apply {
                        putExtra(EXTRA_STATUS_TEXT, statusText)
                        putExtra(EXTRA_STEP_COUNT, stepCount)
                        putExtra(EXTRA_ELAPSED_SEC, elapsedSec)
                    }
                    val started = runCatching {
                        ContextCompat.startForegroundService(appCtx, intent)
                        true
                    }.getOrElse { err ->
                        DebugLog.w(TAG, "startForegroundService rejected by OS (suppressing for run): ${err.message}")
                        synchronized(lifecycleLock) {
                            lifecycle.onStartServiceFailed()
                        }
                        false
                    }
                    if (!started && canPostNotifications(appCtx)) {
                        runCatching {
                            NotificationManagerCompat.from(appCtx).notify(
                                NOTIF_ID_FOREGROUND,
                                buildKeepaliveNotification(appCtx, statusText, stepCount, elapsedSec),
                            )
                        }
                    }
                }
            }
        }

        /** 停止保活前台服务并清理运行态/待审批通知（若启动在途则交由 onStartCommand 先 startForeground 后自停） */
        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val action = synchronized(lifecycleLock) {
                lifecycle.decideStop()
            }
            if (action == FgsLifecycleState.StopAction.STOP_SERVICE) {
                runCatching {
                    appCtx.stopService(Intent(appCtx, AgentForegroundService::class.java))
                }.onFailure { err ->
                    DebugLog.w(TAG, "stopService failed: ${err.message}")
                }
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

        /** 推送高优先级工具审批通知（带内联「允许一次」与「拒绝」快捷按钮，并绑定 toolCallId 防过期误批） */
        fun notifyApprovalNeeded(
            context: Context,
            toolName: String,
            reason: String,
            toolCallId: String? = null,
        ) {
            val appCtx = context.applicationContext
            if (!canPostNotifications(appCtx)) return
            ensureChannels(appCtx)
            val safeTool = toolName.trim().ifBlank { "工具调用" }
            val safeReason = reason.trim().ifBlank { "智能体请求执行敏感操作，请确认是否放行。" }.take(240)

            val approvePi = actionBroadcastPendingIntent(appCtx, ACTION_APPROVE_ONCE, REQ_ACTION_APPROVE, toolCallId)
            val denyPi = actionBroadcastPendingIntent(appCtx, ACTION_DENY, REQ_ACTION_DENY, toolCallId)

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
            toolCallId: String? = null,
        ): PendingIntent {
            val intent = Intent(context, AgentNotificationActionReceiver::class.java).apply {
                this.action = action
                setPackage(context.packageName)
                if (!toolCallId.isNullOrBlank()) {
                    putExtra(EXTRA_TOOL_CALL_ID, toolCallId)
                }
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
 * - [AgentForegroundService.ACTION_APPROVE_ONCE]：透传 `toolCallId` 回调 `onApprovalAction(toolCallId, true)`；
 * - [AgentForegroundService.ACTION_DENY]：透传 `toolCallId` 回调 `onApprovalAction(toolCallId, false)`。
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
                val toolCallId = intent.getStringExtra(AgentForegroundService.EXTRA_TOOL_CALL_ID)
                AgentForegroundService.cancelApprovalNotification(context)
                runCatching { AgentForegroundService.onApprovalAction?.invoke(toolCallId, true) }
                    .onFailure { DebugLog.w("AgentActionRx", "onApprovalAction(true) failed: ${it.message}") }
            }
            AgentForegroundService.ACTION_DENY -> {
                val toolCallId = intent.getStringExtra(AgentForegroundService.EXTRA_TOOL_CALL_ID)
                AgentForegroundService.cancelApprovalNotification(context)
                runCatching { AgentForegroundService.onApprovalAction?.invoke(toolCallId, false) }
                    .onFailure { DebugLog.w("AgentActionRx", "onApprovalAction(false) failed: ${it.message}") }
            }
        }
    }
}
