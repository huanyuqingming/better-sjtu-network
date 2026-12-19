package edu.sjtu.nightdns

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

object Prefs {
    private const val FILE_NAME = "sjtu_night_dns_prefs"

    private const val KEY_AUTO_ENABLED = "auto_enabled"
    private const val KEY_START_MINUTES = "start_minutes"
    private const val KEY_END_MINUTES = "end_minutes"
    private const val KEY_NIGHT_HOST = "night_host"

    private const val KEY_NIGHT_APPLIED = "night_applied"
    private const val KEY_ORIG_MODE = "orig_mode"
    private const val KEY_ORIG_SPECIFIER = "orig_specifier"
    private const val KEY_HAS_ORIG_SPECIFIER = "has_orig_specifier"

    const val DEFAULT_START_MINUTES = 0       // 00:00
    const val DEFAULT_END_MINUTES = 8 * 60    // 08:00
    const val DEFAULT_NIGHT_HOST = "dns.alidns.com"

    private fun sp(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun isAutoEnabled(context: Context): Boolean =
        sp(context).getBoolean(KEY_AUTO_ENABLED, false)

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply()
    }

    fun getStartMinutes(context: Context): Int =
        sp(context).getInt(KEY_START_MINUTES, DEFAULT_START_MINUTES)

    fun setStartMinutes(context: Context, minutes: Int) {
        sp(context).edit().putInt(KEY_START_MINUTES, minutes).apply()
    }

    fun getEndMinutes(context: Context): Int =
        sp(context).getInt(KEY_END_MINUTES, DEFAULT_END_MINUTES)

    fun setEndMinutes(context: Context, minutes: Int) {
        sp(context).edit().putInt(KEY_END_MINUTES, minutes).apply()
    }

    fun getNightHost(context: Context): String =
        sp(context).getString(KEY_NIGHT_HOST, DEFAULT_NIGHT_HOST)?.trim().orEmpty()
            .ifEmpty { DEFAULT_NIGHT_HOST }

    fun setNightHost(context: Context, host: String) {
        sp(context).edit().putString(KEY_NIGHT_HOST, host.trim()).apply()
    }

    fun isNightApplied(context: Context): Boolean =
        sp(context).getBoolean(KEY_NIGHT_APPLIED, false)

    fun saveOriginalDns(context: Context, mode: String?, specifier: String?) {
        sp(context).edit()
            .putBoolean(KEY_NIGHT_APPLIED, true)
            .putString(KEY_ORIG_MODE, mode ?: "opportunistic")
            .putBoolean(KEY_HAS_ORIG_SPECIFIER, specifier != null)
            .putString(KEY_ORIG_SPECIFIER, specifier)
            .apply()
    }

    fun getOriginalMode(context: Context): String =
        sp(context).getString(KEY_ORIG_MODE, "opportunistic") ?: "opportunistic"

    fun getOriginalSpecifier(context: Context): String? {
        val prefs = sp(context)
        return if (prefs.getBoolean(KEY_HAS_ORIG_SPECIFIER, false)) {
            prefs.getString(KEY_ORIG_SPECIFIER, null)
        } else {
            null
        }
    }

    fun clearNightApplied(context: Context) {
        sp(context).edit()
            .putBoolean(KEY_NIGHT_APPLIED, false)
            .remove(KEY_ORIG_MODE)
            .remove(KEY_ORIG_SPECIFIER)
            .remove(KEY_HAS_ORIG_SPECIFIER)
            .apply()
    }

    fun formatMinutes(totalMinutes: Int): String {
        val h = (totalMinutes / 60).coerceIn(0, 23)
        val m = (totalMinutes % 60).coerceIn(0, 59)
        return String.format(Locale.US, "%02d:%02d", h, m)
    }
}
