package edu.sjtu.nightdns

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val handled = action == ScheduleManager.ACTION_SYNC ||
            action == VpnMonitor.ACTION_VPN_DETECTED ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED

        if (!handled) return

        if (Prefs.isAutoEnabled(context)) {
            PrivateDnsManager.syncForCurrentTime(context)
            VpnMonitor.reconcileNightMonitors(context)
            ScheduleManager.scheduleNext(context)
        } else {
            VpnMonitor.disarmAll(context)
        }
    }
}
