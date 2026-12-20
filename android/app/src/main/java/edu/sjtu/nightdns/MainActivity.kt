package edu.sjtu.nightdns

import android.app.Activity
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var tvStatus: TextView
    private lateinit var layoutPermissionWarning: LinearLayout
    private lateinit var tvAdbCmd: TextView
    private lateinit var layoutExactAlarmWarning: LinearLayout
    private lateinit var layoutBatteryWarning: LinearLayout
    private lateinit var switchAuto: Switch
    private lateinit var btnStartTime: Button
    private lateinit var btnEndTime: Button
    private lateinit var etDnsHost: EditText

    private var updatingSwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        layoutPermissionWarning = findViewById(R.id.layoutPermissionWarning)
        tvAdbCmd = findViewById(R.id.tvAdbCmd)
        layoutExactAlarmWarning = findViewById(R.id.layoutExactAlarmWarning)
        layoutBatteryWarning = findViewById(R.id.layoutBatteryWarning)
        switchAuto = findViewById(R.id.switchAuto)
        btnStartTime = findViewById(R.id.btnStartTime)
        btnEndTime = findViewById(R.id.btnEndTime)
        etDnsHost = findViewById(R.id.etDnsHost)
        etDnsHost.setText(Prefs.getNightHost(this))

        val adbCmd = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
        tvAdbCmd.text = adbCmd

        findViewById<Button>(R.id.btnCopyAdb).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("adb_grant", adbCmd))
            toast("已复制 ADB 授权命令")
        }

        findViewById<Button>(R.id.btnExactAlarm).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        findViewById<Button>(R.id.btnBatteryOptimization).setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(details)
            }
        }

        switchAuto.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitch) return@setOnCheckedChangeListener
            if (isChecked && !PrivateDnsManager.hasPermission(this)) {
                toast("请先执行 ADB 授权命令后再开启自动切换")
                updatingSwitch = true
                switchAuto.isChecked = false
                updatingSwitch = false
                refreshUi()
                return@setOnCheckedChangeListener
            }

            Prefs.setAutoEnabled(this, isChecked)
            if (isChecked) {
                val res = PrivateDnsManager.syncForCurrentTime(this)
                VpnMonitor.reconcileNightMonitors(this)
                ScheduleManager.scheduleNext(this)
                toast(res.getOrElse { it.message ?: "同步失败" })
            } else {
                ScheduleManager.cancel(this)
                VpnMonitor.disarmAll(this)
                val res = PrivateDnsManager.restoreOriginal(this)
                toast("已关闭自动切换；${res.getOrElse { it.message ?: "" }}")
            }
            refreshUi()
        }

        btnStartTime.setOnClickListener {
            pickTime(Prefs.getStartMinutes(this)) { mins ->
                Prefs.setStartMinutes(this, mins)
                resyncIfAutoEnabled()
                refreshUi()
            }
        }

        btnEndTime.setOnClickListener {
            pickTime(Prefs.getEndMinutes(this)) { mins ->
                Prefs.setEndMinutes(this, mins)
                resyncIfAutoEnabled()
                refreshUi()
            }
        }

        findViewById<Button>(R.id.btnSaveHost).setOnClickListener {
            val host = etDnsHost.text.toString().trim()
            if (host.isEmpty() || host.contains("://") || host.contains("/")) {
                toast("请输入纯域名主机名，例如 dns.alidns.com（不要带 https://）")
                return@setOnClickListener
            }
            Prefs.setNightHost(this, host)
            if (Prefs.isNightApplied(this) && PrivateDnsManager.hasPermission(this)) {
                PrivateDnsManager.enableNightMode(this)
            }
            toast("已保存主机名: $host")
            refreshUi()
        }

        findViewById<Button>(R.id.btnPresetAli).setOnClickListener {
            applyPresetHost("dns.alidns.com")
        }

        findViewById<Button>(R.id.btnPresetTencent).setOnClickListener {
            applyPresetHost("dot.pub")
        }

        findViewById<Button>(R.id.btnEnableNow).setOnClickListener {
            val res = PrivateDnsManager.enableNightMode(this)
            toast(res.getOrElse { it.message ?: "操作失败" })
            refreshUi()
        }

        findViewById<Button>(R.id.btnRestoreNow).setOnClickListener {
            val res = PrivateDnsManager.restoreOriginal(this)
            toast(res.getOrElse { it.message ?: "操作失败" })
            refreshUi()
        }

        findViewById<Button>(R.id.btnSyncNow).setOnClickListener {
            val res = PrivateDnsManager.syncForCurrentTime(this)
            if (Prefs.isAutoEnabled(this)) {
                VpnMonitor.reconcileNightMonitors(this)
                ScheduleManager.scheduleNext(this)
            }
            toast(res.getOrElse { it.message ?: "操作失败" })
            refreshUi()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.isAutoEnabled(this) && PrivateDnsManager.hasPermission(this)) {
            VpnMonitor.reconcileNightMonitors(this)
        }
        refreshUi()
    }

    private fun applyPresetHost(host: String) {
        etDnsHost.setText(host)
        Prefs.setNightHost(this, host)
        if (Prefs.isNightApplied(this) && PrivateDnsManager.hasPermission(this)) {
            PrivateDnsManager.enableNightMode(this)
        }
        toast("已切换预设主机名: $host")
        refreshUi()
    }

    private fun pickTime(currentMinutes: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(
            this,
            { _, hour, minute -> onPicked(hour * 60 + minute) },
            currentMinutes / 60,
            currentMinutes % 60,
            true
        ).show()
    }

    private fun resyncIfAutoEnabled() {
        if (Prefs.isAutoEnabled(this) && PrivateDnsManager.hasPermission(this)) {
            PrivateDnsManager.syncForCurrentTime(this)
            VpnMonitor.reconcileNightMonitors(this)
            ScheduleManager.scheduleNext(this)
        }
    }

    private fun refreshUi() {
        val hasPerm = PrivateDnsManager.hasPermission(this)
        val autoEnabled = Prefs.isAutoEnabled(this)
        val curDns = PrivateDnsManager.readCurrent(this)
        val inNight = ScheduleManager.isInNightWindow(this)
        val nightApplied = Prefs.isNightApplied(this)

        layoutPermissionWarning.visibility = if (hasPerm) View.GONE else View.VISIBLE
        layoutExactAlarmWarning.visibility =
            if (!ScheduleManager.canScheduleExactAlarms(this)) View.VISIBLE else View.GONE
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(packageName) == true
        layoutBatteryWarning.visibility = if (ignoringBattery) View.GONE else View.VISIBLE

        updatingSwitch = true
        switchAuto.isChecked = autoEnabled
        updatingSwitch = false

        val startStr = Prefs.formatMinutes(Prefs.getStartMinutes(this))
        val endStr = Prefs.formatMinutes(Prefs.getEndMinutes(this))
        btnStartTime.text = "开始: $startStr"
        btnEndTime.text = "结束: $endStr"

        val nextLine = if (autoEnabled) {
            val nextMs = ScheduleManager.computeNextTriggerMillis(this)
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val nextAction = if (inNight) "恢复原有设置" else "开启夜间 DNS"
            "下次自动触发: ${fmt.format(Date(nextMs))} ($nextAction)"
        } else {
            "下次自动触发: 未开启自动调度"
        }

        val permText = if (hasPerm) "已授权" else "未授权（需先执行下方 ADB 命令）"
        val windowText = if (inNight) "夜间时段 ($startStr - $endStr)" else "常规时段"
        val appliedText = if (nightApplied) "已接管（已备份原有设置）" else "未接管（保持原有设置）"
        val vpnActive = PrivateDnsManager.isVpnActive(this)

        tvStatus.text = buildString {
            appendLine("权限状态: $permText")
            appendLine("当前时段: $windowText")
            appendLine("当前系统私人 DNS: ${PrivateDnsManager.modeLabel(curDns.mode, curDns.specifier)}")
            if (vpnActive) {
                appendLine("VPN 状态: 运行中（夜间自动跳过严格私人 DNS）")
            }
            appendLine("工具状态: $appliedText")
            append(nextLine)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
