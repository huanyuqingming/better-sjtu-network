package edu.sjtu.nightdns

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

    fun isVpnActive(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                return true
            }
            @Suppress("DEPRECATION")
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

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

            // 仅在首次切入夜间模式时备份用户原有设置，避免覆盖原始快照；
            // 若当前已是目标夜间主机（例如卸载重装残留），兜底记为系统默认「自动」防止自污染。
            if (!Prefs.isNightApplied(context)) {
                val cur = readCurrent(context)
                if (isSameNightHost(cur, host)) {
                    Prefs.saveOriginalDns(context, MODE_OPPORTUNISTIC, null)
                } else {
                    Prefs.saveOriginalDns(context, cur.mode, cur.specifier)
                }
            }

            Settings.Global.putString(cr, SETTING_SPECIFIER, host)
            Settings.Global.putString(cr, SETTING_MODE, MODE_HOSTNAME)
            if (isVpnActive(context)) {
                "已切换至夜间私人 DNS: $host（提示：当前检测到 VPN 运行，可能绕过代理分流）"
            } else {
                "已切换至夜间私人 DNS: $host"
            }
        }
    }

    fun restoreOriginal(context: Context): Result<String> {
        if (!hasPermission(context)) {
            return Result.failure(SecurityException("缺少 WRITE_SECURE_SETTINGS 权限，请先通过 ADB 授权"))
        }

        val host = Prefs.getNightHost(context)
        if (!Prefs.isNightApplied(context)) {
            // 兜底自愈：即使重装后未记录接管状态，只要当前仍残留夜间主机也恢复为系统默认「自动」
            val cur = readCurrent(context)
            if (isSameNightHost(cur, host)) {
                return runCatching {
                    val cr = context.contentResolver
                    Settings.Global.putString(cr, SETTING_SPECIFIER, null)
                    Settings.Global.putString(cr, SETTING_MODE, MODE_OPPORTUNISTIC)
                    "检测到残留夜间 DNS，已恢复为系统默认「自动」"
                }
            }
            return Result.success("当前已是原有设置，无需恢复")
        }

        return runCatching {
            val cr = context.contentResolver
            var origMode = Prefs.getOriginalMode(context)
            var origSpec = Prefs.getOriginalSpecifier(context)

            // 防御旧版本可能已写入的自污染快照
            if (origMode == MODE_HOSTNAME && origSpec.equals(host, ignoreCase = true)) {
                origMode = MODE_OPPORTUNISTIC
                origSpec = null
            }

            Settings.Global.putString(cr, SETTING_SPECIFIER, origSpec)
            Settings.Global.putString(cr, SETTING_MODE, origMode)
            Prefs.clearNightApplied(context)
            "已恢复原有私人 DNS (${modeLabel(origMode, origSpec)})"
        }
    }

    fun syncForCurrentTime(context: Context): Result<String> {
        return if (ScheduleManager.isInNightWindow(context)) {
            if (isVpnActive(context)) {
                if (Prefs.isNightApplied(context)) {
                    restoreOriginal(context)
                } else {
                    Result.success("检测到 VPN 正在运行，跳过严格私人 DNS 以避免冲突")
                }
            } else {
                enableNightMode(context)
            }
        } else {
            restoreOriginal(context)
        }
    }

    private fun isSameNightHost(state: PrivateDnsState, nightHost: String): Boolean =
        state.mode == MODE_HOSTNAME && state.specifier.equals(nightHost, ignoreCase = true)

    fun modeLabel(mode: String, specifier: String?): String = when (mode) {
        MODE_OFF -> "关闭 (off)"
        MODE_OPPORTUNISTIC -> "自动 (opportunistic)"
        MODE_HOSTNAME -> "指定主机: ${specifier ?: "(未设置)"}"
        else -> mode
    }
}
