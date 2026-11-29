package com.clipmesh.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class SettingsActivity : MobileActivity() {
    private val prefs by lazy { SecurePrefs.get(this) }
    private lateinit var startup: Switch
    private lateinit var protection: Switch
    private lateinit var protectionStatus: TextView
    private lateinit var authorizationStatus: TextView
    private lateinit var backgroundStatus: TextView
    private lateinit var connectionStatus: TextView
    private lateinit var connectionResult: TextView
    private var refreshing = false
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> runOnUiThread { refresh() } }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, granted -> runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        if (granted == PackageManager.PERMISSION_GRANTED) {
            toast(BackgroundClipboard.authorization(this).description)
            if (!prefs.getString("endpoint", "").isNullOrBlank()) connect()
        } else toast("后台授权未允许；可稍后在 Shizuku 中修改")
        refresh()
    } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val content = ui.column()
        ui.heading(content, "设置", "管理连接、授权与后台运行")
        val account = ui.disclosure(content, "账号与设备", "登录与设备管理", "mesh")
        account.addView(button("管理账号与设备") { startActivity(Intent(this, CloudActivity::class.java)) })
        account.addView(button("设备安全与身份校验") { startActivity(Intent(this, DeviceSecurityActivity::class.java)) })
        val startupGroup = ui.disclosure(content, "启动与后台", "开机启动 · 电池策略", "settings")
        startup = Switch(this).apply {
            id = R.id.start_on_boot; text = "开机自动启动"; textSize = 15f
            setTextColor(MobileUi.ink); minimumHeight = ui.dp(56)
            buttonTintList = android.content.res.ColorStateList.valueOf(MobileUi.accent)
            setOnCheckedChangeListener { _, checked ->
                if (!refreshing) prefs.edit().putBoolean(SyncStartup.START_ON_BOOT, checked).apply()
            }
        }
        startupGroup.addView(startup)
        protection = Switch(this).apply {
            id = R.id.background_protection; text = "减少后台限制"; textSize = 15f
            setTextColor(MobileUi.ink); minimumHeight = ui.dp(56)
            setOnCheckedChangeListener { _, checked ->
                if (!refreshing) {
                    val actual = ignoringBatteryOptimizations()
                    refreshing = true; isChecked = actual; refreshing = false
                    if (checked != actual) {
                        if (checked) openSystem(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                        else openSystem(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }
        }
        startupGroup.addView(protection)
        protectionStatus = ui.caption(startupGroup, "")
        startupGroup.addView(button("系统后台设置") {
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }.apply { id = R.id.system_background_settings })
        val auth = ui.disclosure(content, "剪贴板授权", "后台监听与 Shizuku", "shield")
        authorizationStatus = ui.caption(auth, "").apply { id = R.id.authorization_status }
        backgroundStatus = ui.caption(auth, "").apply { id = R.id.background_state }
        auth.addView(button("启用授权 / 恢复监听") { enableBackground() }.apply { id = R.id.authorize_background })
        auth.addView(button("打开 Shizuku") { openShizuku() })
        auth.addView(button("授权帮助") {
            android.app.AlertDialog.Builder(this).setTitle("后台剪贴板授权")
                .setMessage("在 Shizuku 中选择“始终允许”。无线调试启动的 Shizuku 在重启后需重新启动。也可在电脑运行“启用手机自动发送.cmd”，取得临时授权。")
                .setPositiveButton("知道了", null).show()
        })
        val connection = ui.disclosure(content, "设备连接", "连接状态 · 手动地址", "wifi")
        connectionStatus = ui.caption(connection, "").apply { id = R.id.connection_status; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        connectionResult = ui.caption(connection, "").apply { id = R.id.connection_result; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        connection.addView(button("重新连接") { connect() })
        connection.addView(button("找不到电脑") {
            val address = field("电脑 IP（可选）").apply { setText(prefs.getString("computer_address", "")) }
            android.app.AlertDialog.Builder(this).setTitle("手动填写电脑地址")
                .setMessage("确认同一 Wi-Fi，且电脑已开启配对。")
                .setView(address).setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
                    prefs.edit().putString("computer_address", address.text.toString().trim()).apply()
                    toast("已保存，请在首页连接电脑")
                }.show()
        })
        connection.addView(button("停止同步") {
            prefs.edit().putBoolean("sync_enabled", false).putBoolean("auto_connect", false).putString("sync_status", "已停止同步").apply()
            stopService(Intent(this, SyncService::class.java)); refresh()
        })
        val about = ui.disclosure(content, "关于 ClipMesh", "版本与本地记录", "mesh")
        ui.caption(about, "ClipMesh " + packageManager.getPackageInfo(packageName, 0).versionName)
        ui.caption(about,"作者：Qianfna · qianfan_work@outlook.com")
        about.addView(button("隐私政策"){LegalGate.show(this,"PRIVACY.md","ClipMesh 隐私政策")})
        about.addView(button("个人非商业使用许可证"){LegalGate.show(this,"LICENSE","ClipMesh 使用许可")})
        about.addView(button("撤回同意并停止同步"){LegalGate.withdraw(this)})
        showPage("settings", content)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refresh()
    }

    private fun enableBackground() {
        val access = BackgroundClipboard.authorization(this)
        when {
            access.canBind -> { if (access == BackgroundAuthorization.SESSION) openShizuku() else connect() }
            !Shizuku.pingBinder() -> { toast(access.description); openShizuku() }
            else -> android.app.AlertDialog.Builder(this).setTitle("一次授权，长期保留")
                .setMessage("接下来的 Shizuku 授权窗口中，请选择“始终允许”。")
                .setPositiveButton("继续授权") { _, _ -> Shizuku.requestPermission(26) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }
    private fun connect() {
        try {
            if (!ConnectionSettings.connect(this)) {
                connectionResult.text = "请先完成设备配对"
                toast("请先完成配对，在首页重新连接")
                return
            }
        } catch (_: Exception) {
            connectionResult.text = "系统未允许启动同步，请返回首页重试"
            toast(connectionResult.text.toString())
            return
        }
        connectionResult.text = "已请求连接，正在更新状态…"
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        refresh()
    }
    private fun ignoringBatteryOptimizations() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun refresh() {
        if (isDestroyed || !::startup.isInitialized) return
        refreshing = true
        startup.isChecked = prefs.getBoolean(SyncStartup.START_ON_BOOT, false)
        protection.isChecked = ignoringBatteryOptimizations()
        refreshing = false
        protectionStatus.text = if (protection.isChecked) "已获系统电池优化豁免" else "尚未获系统电池优化豁免"
        authorizationStatus.text = BackgroundClipboard.authorization(this).description
        backgroundStatus.text = if (SyncService.isRunning) prefs.getString("auto_status", "正在准备后台监听") else "同步已停止；已有长期授权保留"
        connectionStatus.text = getString(R.string.connection_state,
            if (SyncService.isRunning) prefs.getString("sync_status", "正在准备连接")
            else "同步服务未运行，请点击连接")
    }
    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (launch != null) openSystem(launch) else toast("请先安装并启动 Shizuku，或使用电脑临时授权")
    }
    private fun openSystem(intent: Intent) { runCatching { startActivity(intent) }.onFailure { toast("系统未提供此入口，请在系统设置的 ClipMesh 应用信息中调整") } }
    private fun button(value: String, action: () -> Unit) = ui.button(value, false, action)
    private fun field(value: String, secret: Boolean = false) = ui.field(value, secret)
    private fun toast(value: String) { Toast.makeText(this, value, Toast.LENGTH_LONG).show() }
    override fun onResume() { super.onResume(); prefs.registerOnSharedPreferenceChangeListener(changes); refresh() }
    override fun onPause() { prefs.unregisterOnSharedPreferenceChangeListener(changes); super.onPause() }
    override fun onDestroy() { Shizuku.removeRequestPermissionResultListener(permissionResult); super.onDestroy() }
}
