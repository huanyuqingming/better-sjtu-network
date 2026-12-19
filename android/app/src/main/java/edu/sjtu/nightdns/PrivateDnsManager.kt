package edu.sjtu.nightdns

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

data class PrivateDnsState(
    val mode: String,
    val specifier: String?
)

object PrivateDnsManager {
    private const val SETTING_MODE = "private_dns_mode"
    private const val SETTING_SPECIFIER = "private_dns_specifier"

    const val MODE_OFF = "off"
    const val MODE_OPPORTUNISTIC = "opportunistic"
    const val MODE_HOSTNAME = "hostname"

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun readCurrent(context: Context): PrivateDnsState {
        val cr = context.contentResolver
        val mode = Settings.Global.getString(cr, SETTING_MODE) ?: MODE_OPPORTUNISTIC
        val spec = Settings.Global.getString(cr, SETTING_SPECIFIER)
        return PrivateDnsState(mode, spec)
    }

    fun enableNightMode(context: Context): Result<String> {
        if (!hasPermission(context)) {
            return Result.failure(SecurityException("缺少 WRITE_SECURE_SETTINGS 权限，请先通过 ADB 授权"))
        }
        return runCatching {
            val cr = context.contentResolver
            val host = Prefs.getNightHost(context)

            // 仅在首次切入夜间模式时备份用户原有设置，避免覆盖原始快照
            if (!Prefs.isNightApplied(context)) {
                val cur = readCurrent(context)
                Prefs.saveOriginalDns(context, cur.mode, cur.specifier)
            }

            Settings.Global.putString(cr, SETTING_SPECIFIER, host)
            Settings.Global.putString(cr, SETTING_MODE, MODE_HOSTNAME)
            "已切换至夜间私人 DNS: $host"
        }
    }

    fun restoreOriginal(context: Context): Result<String> {
        if (!hasPermission(context)) {
            return Result.failure(SecurityException("缺少 WRITE_SECURE_SETTINGS 权限，请先通过 ADB 授权"))
        }
        if (!Prefs.isNightApplied(context)) {
            return Result.success("当前已是原有设置，无需恢复")
        }
        return runCatching {
            val cr = context.contentResolver
            val origMode = Prefs.getOriginalMode(context)
            val origSpec = Prefs.getOriginalSpecifier(context)

            Settings.Global.putString(cr, SETTING_SPECIFIER, origSpec)
            Settings.Global.putString(cr, SETTING_MODE, origMode)
            Prefs.clearNightApplied(context)
            "已恢复原有私人 DNS (${modeLabel(origMode, origSpec)})"
        }
    }

    fun syncForCurrentTime(context: Context): Result<String> {
        return if (ScheduleManager.isInNightWindow(context)) {
            enableNightMode(context)
        } else {
            restoreOriginal(context)
        }
    }

    fun modeLabel(mode: String, specifier: String?): String = when (mode) {
        MODE_OFF -> "关闭 (off)"
        MODE_OPPORTUNISTIC -> "自动 (opportunistic)"
        MODE_HOSTNAME -> "指定主机: ${specifier ?: "(未设置)"}"
        else -> mode
    }
}
