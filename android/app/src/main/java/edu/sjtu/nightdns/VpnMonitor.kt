package edu.sjtu.nightdns

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest

object VpnMonitor {
    const val ACTION_VPN_DETECTED = "edu.sjtu.nightdns.ACTION_VPN_DETECTED"
    private const val REQUEST_CODE_VPN = 1002

    fun buildVpnNetworkRequest(): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

    fun reconcileNightMonitors(context: Context) {
        val appCtx = context.applicationContext
        if (!Prefs.isAutoEnabled(appCtx) || !ScheduleManager.isInNightWindow(appCtx)) {
            disarmAll(appCtx)
            return
        }

        if (PrivateDnsManager.isVpnActive(appCtx)) {
            // VPN 已开启：先撤掉接入触发器，改为按需监听 VPN 断开
            unregisterConnectTrigger(appCtx)
            startDisconnectWatch(appCtx)
        } else {
            // VPN 未开启：停止离线监听器，仅留系统内核托管的 PendingIntent（零进程常驻）
            stopDisconnectWatch(appCtx)
            armConnectTrigger(appCtx)
        }
    }

    fun disarmAll(context: Context) {
        val appCtx = context.applicationContext
        unregisterConnectTrigger(appCtx)
        stopDisconnectWatch(appCtx)
    }

    private fun armConnectTrigger(context: Context) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            cm.registerNetworkCallback(buildVpnNetworkRequest(), vpnPendingIntent(context))
        }
    }

    private fun unregisterConnectTrigger(context: Context) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            cm.unregisterNetworkCallback(vpnPendingIntent(context))
        }
    }

    private fun startDisconnectWatch(context: Context) {
        val started = runCatching {
            context.startForegroundService(Intent(context, VpnWatchService::class.java))
            true
        }.getOrDefault(false)

        if (!started) {
            // 若设备未放行电池无限制导致后台拉起前台服务受限，静默降级为 JobScheduler 监听，绝不崩溃
            VpnDisconnectJobService.schedule(context)
        }
    }

    private fun stopDisconnectWatch(context: Context) {
        runCatching {
            context.stopService(Intent(context, VpnWatchService::class.java))
        }
        VpnDisconnectJobService.cancel(context)
    }

    private fun vpnPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_VPN_DETECTED
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_VPN,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
