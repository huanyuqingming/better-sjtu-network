package edu.sjtu.nightdns

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * 降级兜底监听：若系统未开启电池无限制、阻止从后台启动 VpnWatchService，
 * 则由 JobScheduler 绑定 VPN 网络条件，在 VPN 断开触发 onStopJob 时自动切回夜间 DNS。
 */
class VpnDisconnectJobService : JobService() {
    companion object {
        const val JOB_ID = 2002

        fun schedule(context: Context) {
            runCatching {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                    ?: return
                val info = JobInfo.Builder(
                    JOB_ID,
                    ComponentName(context, VpnDisconnectJobService::class.java)
                )
                    .setRequiredNetwork(VpnMonitor.buildVpnNetworkRequest())
                    .setBackoffCriteria(10_000L, JobInfo.BACKOFF_POLICY_LINEAR)
                    .build()
                js.schedule(info)
            }
        }

        fun cancel(context: Context) {
            runCatching {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                js?.cancel(JOB_ID)
            }
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!Prefs.isAutoEnabled(this) || !ScheduleManager.isInNightWindow(this)) {
            VpnMonitor.disarmAll(this)
            return false
        }
        if (!PrivateDnsManager.isVpnActive(this)) {
            PrivateDnsManager.syncForCurrentTime(this)
            VpnMonitor.reconcileNightMonitors(this)
            return false
        }
        // VPN 仍在运行，保持挂起直到 VPN 断开触发 onStopJob
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        if (!Prefs.isAutoEnabled(this) || !ScheduleManager.isInNightWindow(this)) {
            VpnMonitor.disarmAll(this)
            return false
        }
        if (!PrivateDnsManager.isVpnActive(this)) {
            PrivateDnsManager.syncForCurrentTime(this)
            VpnMonitor.reconcileNightMonitors(this)
            return false
        }
        // VPN 仍活跃但任务超时，交由系统重新调度继续等待断开
        return true
    }
}
