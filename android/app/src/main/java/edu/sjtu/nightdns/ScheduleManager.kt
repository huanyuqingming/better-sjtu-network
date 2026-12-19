package edu.sjtu.nightdns

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object ScheduleManager {
    const val ACTION_SYNC = "edu.sjtu.nightdns.ACTION_SYNC"
    private const val REQUEST_CODE_SYNC = 1001

    fun isInNightWindow(context: Context, now: Calendar = Calendar.getInstance()): Boolean {
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startMin = Prefs.getStartMinutes(context)
        val endMin = Prefs.getEndMinutes(context)

        return when {
            startMin < endMin -> nowMin in startMin until endMin
            startMin > endMin -> nowMin >= startMin || nowMin < endMin
            else -> false
        }
    }

    fun computeNextTriggerMillis(context: Context, now: Calendar = Calendar.getInstance()): Long {
        val targetMinutes = if (isInNightWindow(context, now)) {
            Prefs.getEndMinutes(context)
        } else {
            Prefs.getStartMinutes(context)
        }

        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, targetMinutes / 60)
            set(Calendar.MINUTE, targetMinutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (!next.after(now)) {
            next.add(Calendar.DAY_OF_YEAR, 1)
        }
        return next.timeInMillis
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun scheduleNext(context: Context): Long {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = computeNextTriggerMillis(context)
        val pi = syncPendingIntent(context)

        if (canScheduleExactAlarms(context)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
        return triggerAt
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(syncPendingIntent(context))
    }

    private fun syncPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, ScheduleReceiver::class.java).apply {
            action = ACTION_SYNC
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE_SYNC,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
