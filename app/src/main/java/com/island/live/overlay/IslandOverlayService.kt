package com.island.live.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.island.live.R
import com.island.live.core.OverlayPermission
import com.island.live.core.Prefs
import com.island.live.core.ServiceLocator
import com.island.live.domain.IslandRepository
import com.island.live.domain.SyncStatus
import com.island.live.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 灵动岛前台悬浮窗服务（View 层宿主）。
 *
 * 生命周期约定（与参考项目的差异 / 取长补短）：
 * - onCreate：启动前台通知 → 校验悬浮窗权限 → 挂载 IslandWindowController → **连接 WebSocket** → 订阅仓库状态；
 * - onDestroy：取消协程作用域 → **断开 WebSocket 并停止重连** → 移除悬浮窗 → 复位服务运行标记；
 *   连接的生命周期与 Service 严格绑定，Activity 不持有 socket，杜绝「页面销毁连接还在 / 服务销毁连接泄漏」；
 * - onStartCommand 返回 START_STICKY；若系统重建服务（intent == null）同样能完整恢复；
 * - 通知栏带「收起」动作；点击通知回到设置页。
 */
class IslandOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefs: Prefs
    private lateinit var repository: IslandRepository
    private var controller: IslandWindowController? = null

    override fun onCreate() {
        super.onCreate()
        prefs = ServiceLocator.prefs(this)
        repository = ServiceLocator.repository(this)
        repository.setServiceRunning(true)

        // 5 秒内必须进入前台，放在最前面
        startInForeground()

        if (!OverlayPermission.canDrawOverlays(this)) {
            Log.w(TAG, "overlay permission not granted, stopping service")
            stopSelf()
            return
        }

        val windowController = IslandWindowController(this, repository, prefs)
        if (!windowController.attach()) {
            Log.e(TAG, "failed to attach overlay window, stopping service")
            stopSelf()
            return
        }
        controller = windowController

        // 同步链路与 Service 生命周期绑定
        repository.connectSync(prefs.wsUrl)

        // 唯一渲染入口：本地点击与远端同步都只改仓库状态，这里统一渲染
        serviceScope.launch {
            repository.state.collect { state ->
                controller?.render(state)
            }
        }
        // 连接状态 → 通知栏文案
        serviceScope.launch {
            repository.syncStatus.collect { status ->
                updateNotification(status)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 重复启动 / 系统重建：按最新配置地址重连（同地址且在线时为幂等操作）
        if (::repository.isInitialized && ::prefs.isInitialized) {
            repository.connectSync(prefs.wsUrl)
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onConfigurationChanged()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        // 断开同步：停止心跳与指数退避重连任务
        repository.disconnectSync()
        controller?.detach()
        controller = null
        repository.setServiceRunning(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.i(TAG, "service destroyed, sync disconnected")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ 前台通知

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "灵动岛同步服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持灵动岛悬浮窗与双端实时同步连接"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)

        val notification = buildNotification("正在连接同步服务…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(status: SyncStatus) {
        val text = when (status) {
            SyncStatus.Idle -> "同步已断开"
            SyncStatus.Connecting -> "正在连接 ${prefs.wsUrl} …"
            SyncStatus.Connected -> "已连接 · ${prefs.wsUrl}"
            is SyncStatus.Reconnecting -> "重连中（第 ${status.attempt} 次，${status.delayMs} ms 后）"
        }
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, IslandOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("灵动岛正在运行")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "收起", stopIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "IslandService"
        private const val CHANNEL_ID = "island_sync"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.island.live.action.STOP"

        fun start(context: Context) {
            val intent = Intent(context, IslandOverlayService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, IslandOverlayService::class.java))
        }
    }
}
