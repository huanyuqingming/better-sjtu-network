package edu.sjtu.nightdns

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 按需极轻量 VPN 断开监听服务：
 * - 白天及夜间未开启 VPN 时完全不运行（0 内存、0 通知）；
 * - 仅在夜间（00:00-08:00）检测到 VPN（如 FlClash）启动后拉起；
 * - 一旦检测到 VPN 断开，立即自动切回夜间私人 DNS，重新挂回系统 PendingIntent 后立刻 stopSelf() 退出。
 */
class VpnWatchService : Service() {
    companion object {
        private const val CHANNEL_ID = "night_vpn_watch"
        private const val NOTIFICATION_ID = 2001
        private const val DISCONNECT_DEBOUNCE_MS = 500L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val checkAfterLostRunnable = Runnable {
        if (!Prefs.isAutoEnabled(this) || !ScheduleManager.isInNightWindow(this)) {
            VpnMonitor.disarmAll(this)
            stopSelf()
            return@Runnable
        }
        if (!PrivateDnsManager.isVpnActive(this)) {
            PrivateDnsManager.syncForCurrentTime(this)
            VpnMonitor.reconcileNightMonitors(this)
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()

        // 若进入时已不在夜间时段、自动开关已关或 VPN 已断开，立刻同步并自毁退出
        if (!Prefs.isAutoEnabled(this) || !ScheduleManager.isInNightWindow(this) || !PrivateDnsManager.isVpnActive(this)) {
            if (Prefs.isAutoEnabled(this)) {
                PrivateDnsManager.syncForCurrentTime(this)
            }
            VpnMonitor.reconcileNightMonitors(this)
            stopSelf()
            return START_NOT_STICKY
        }

        registerCallbackIfNeeded()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkAfterLostRunnable)
        unregisterCallback()
        super.onDestroy()
    }

    private fun ensureForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "夜间 VPN 联动同步",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "仅在夜间开启代理期间短暂运行，代理关闭后自动恢复夜间 DNS 并立即退出"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_dns)
            .setContentTitle("已临时恢复原 DNS（VPN 运行中）")
            .setContentText("关闭代理后将自动切回夜间加密 DNS 并退出")
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun registerCallbackIfNeeded() {
        if (networkCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                handler.removeCallbacks(checkAfterLostRunnable)
                handler.postDelayed(checkAfterLostRunnable, DISCONNECT_DEBOUNCE_MS)
            }
        }
        runCatching {
            cm.registerNetworkCallback(VpnMonitor.buildVpnNetworkRequest(), cb)
            networkCallback = cb
        }
    }

    private fun unregisterCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }
}
