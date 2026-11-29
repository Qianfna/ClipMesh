package com.clipmesh.android

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import rikka.shizuku.Shizuku

class SettingsActivity : MobileActivity() {
    private val prefs by lazy { SecurePrefs.get(this) }
    private lateinit var required: LinearLayout
    private lateinit var connection: TextView
    private lateinit var capture: TextView
    private var lastCheck = false
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if(key in setOf("sync_status","auto_status","capture_enhanced")) runOnUiThread { refresh(false) }
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, grant -> runOnUiThread {
        if(isDestroyed) return@runOnUiThread
        if(grant == PackageManager.PERMISSION_GRANTED) connect()
        else toast("未启用增强捕获；仍可使用系统分享和首页前台发送")
        refresh(true)
    } }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val content = ui.column()
        ui.heading(content,"设置","连接、发送方式与此手机的后台状态")
        val account=ui.disclosure(content,"账号与设备","登录与身份批准","mesh")
        account.addView(ui.button("管理账号与设备"){startActivity(Intent(this,CloudActivity::class.java))})
        account.addView(ui.button("设备安全与身份校验"){startActivity(Intent(this,DeviceSecurityActivity::class.java))})
        val background=ui.disclosure(content,"启动与后台","返回应用自动复查","settings")
        required=ui.column();background.addView(required)
        val auth=ui.disclosure(content,"剪贴板发送方式","普通模式可用 · 增强授权可选","shield")
        capture=ui.caption(auth,"").apply{id=R.id.authorization_status}
        ui.caption(auth,"普通手机无需 root、Shizuku 或电脑 ADB。在其他应用选择“分享 → ClipMesh”；或复制后回到首页，点“发送当前剪贴板”。锁屏后本应用暂停同步，解锁后恢复。")
        val extra=ui.disclosure(auth,"可选：增强后台捕获","仅适用于自行安装并启动 Shizuku 的用户","shield")
        ui.caption(extra,"增强权限允许部分设备在后台捕获。授权、系统版本与机型均会影响结果；电池豁免不等于剪贴板权限，也不能保证永久运行。无线调试启动的 Shizuku 在重启后需重新启动。")
        extra.addView(ui.button("启用或恢复 Shizuku 捕获"){
            val access=BackgroundClipboard.authorization(this)
            when {
                access.canBind -> connect()
                !runCatching{Shizuku.pingBinder()}.getOrDefault(false) -> {
                    val launch=packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if(launch!=null) openSystem(launch) else toast("未安装 Shizuku，可继续使用系统分享和前台发送；此项可跳过")
                }
                else -> android.app.AlertDialog.Builder(this).setTitle("可选增强授权")
                    .setMessage("只在你希望后台捕获时继续。授权有效期受 Shizuku 和系统限制；拒绝不会影响分享或前台发送。")
                    .setNegativeButton("继续普通模式",null).setPositiveButton("继续授权"){_,_->Shizuku.requestPermission(26)}.show()
            }
        }.apply{id=R.id.authorize_background})
        ui.caption(extra,"电脑 ADB 是另一条可选临时方案，仅供已经具备电脑调试环境的用户使用，不是普通发送的前置步骤。")
        val status=ui.disclosure(content,"设备连接","真实连接、队列与回执","wifi")
        connection=ui.caption(status,"").apply{id=R.id.connection_status;accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE}
        status.addView(ui.button("重新连接"){connect()})
        status.addView(ui.button("返回首页查找电脑"){startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));finish()})
        status.addView(ui.button("复制脱敏诊断"){
            val report=DeviceEnvironment.diagnostic(this)
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("ClipMesh",report))
            toast("已复制诊断：仅状态和数量，不含剪贴板、账号、地址或凭据")
        })
        status.addView(ui.button("停止同步"){
            prefs.edit().putBoolean("sync_enabled",false).putBoolean("auto_connect",false).apply()
            stopService(Intent(this,SyncService::class.java));refresh(true)
        })
        val about=ui.disclosure(content,"关于 ClipMesh","版本与隐私","mesh")
        ui.caption(about,"ClipMesh "+packageManager.getPackageInfo(packageName,0).versionName+" · 作者 Qianfan")
        about.addView(ui.button("隐私政策"){LegalGate.show(this,"PRIVACY.md","ClipMesh 隐私政策")})
        about.addView(ui.button("个人非商业使用许可证"){LegalGate.show(this,"LICENSE","ClipMesh 使用许可")})
        about.addView(ui.button("撤回同意并停止同步"){LegalGate.withdraw(this)})
        showPage("settings",content)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refresh(true)
    }
    private fun refresh(rebuild: Boolean) {
        if(isDestroyed || !::required.isInitialized) return
        connection.text=if(SyncService.isRunning) prefs.getString("sync_status","正在检查连接") else SyncExperience.summary(DeviceEnvironment.facts(this))
        capture.text=DeviceEnvironment.captureHelp(this)
        if(!rebuild) return
        required.removeAllViews()
        ui.caption(required,if(lastCheck) "已返回并重新检查以下实际状态。" else "只对 ClipMesh 检查；无需修改系统全局设置。")
        val notified=DeviceEnvironment.notifications(this)
        ui.caption(required,if(notified) "通知：已允许显示同步状态。" else "通知：未允许，通知栏可能看不到连接和待发送提示；不代表剪贴板权限失效。")
        if(!notified) required.addView(ui.button("允许状态通知"){
            lastCheck=true
            if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("notification_requested",false)) {
                prefs.edit().putBoolean("notification_requested",true).apply()
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),7)
            } else openSystem(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
        })
        val exempt=DeviceEnvironment.batteryExempt(this)
        val restricted=getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
        ui.caption(required,when {
            !SyncService.isRunning -> "后台服务：当前未运行。需要时在首页重新连接；原配对和队列保留。"
            DeviceEnvironment.foregroundService(this)==true -> "后台服务：系统确认正以前台服务运行。具体连接与送达状态请看“设备连接”。"
            DeviceEnvironment.foregroundService(this)==false -> "后台服务：已失去前台服务身份，系统可能停止它。请检查本应用后台限制，再重新连接。"
            else -> "后台服务：系统暂未提供可核实的前台身份，不能据此判断已保活。"
        })
        ui.caption(required,when {
            restricted -> "电池：系统当前限制此应用后台运行。连接可能被暂停，未确认内容留在队列。"
            exempt -> "电池：已获优化豁免；系统仍可能停止应用，不能保证永久运行。"
            else -> "电池：使用系统默认优化。只有遇到后台连接经常中断时才需要调整；分享与前台发送可照常使用。"
        })
        if(!exempt || restricted) required.addView(ui.button("检查本应用电池设置"){
            lastCheck=true
            openSystem(if(restricted) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName"))
                else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName")))
        }.apply{id=R.id.system_background_settings})
        required.addView(Switch(this).apply {
            id=R.id.start_on_boot;text="系统允许时，开机恢复连接";textSize=15f;minimumHeight=ui.dp(56)
            isChecked=prefs.getBoolean(SyncStartup.START_ON_BOOT,false)
            setOnCheckedChangeListener{_,checked->prefs.edit().putBoolean(SyncStartup.START_ON_BOOT,checked).apply()}
        })
        ui.caption(required,"默认关闭。开启后，仅对已经连接且未停止同步的配置申请开机恢复；首次解锁后才能读取受保护数据。")
        required.addView(Switch(this).apply {
            id=R.id.recover_after_kill;text="被系统回收后恢复连接";textSize=15f;minimumHeight=ui.dp(56)
            isChecked=prefs.getBoolean(BackgroundRecovery.RECOVER,false)
            setOnCheckedChangeListener { _,checked ->
                prefs.edit().putBoolean(BackgroundRecovery.RECOVER,checked).apply()
                if(SyncService.isRunning)runCatching { startService(Intent(this@SettingsActivity,SyncService::class.java).setAction(SyncService.ACTION_RECOVERY_SETTINGS)) }
            }
        })
        ui.caption(required,"默认关闭。开启后，划掉任务仍继续连接，被系统回收时申请恢复；恢复时间由系统决定。关闭后，划掉任务会停止后台，不再申请进程重启。")
        required.addView(Switch(this).apply {
            id=R.id.hide_recents;text="在最近任务中隐藏";textSize=15f;minimumHeight=ui.dp(56)
            isChecked=prefs.getBoolean(BackgroundRecovery.HIDE_RECENTS,false)
            setOnCheckedChangeListener { _,checked ->
                prefs.edit().putBoolean(BackgroundRecovery.HIDE_RECENTS,checked).apply()
                val applied=BackgroundRecovery.applyRecents(this@SettingsActivity)
                toast(if(applied==true)if(checked)"已隐藏任务卡片；可从桌面图标或通知返回" else "已恢复显示任务卡片" else "已保存选择，但系统未确认任务显示状态；可返回应用再次检查")
            }
        })
        ui.caption(required,"只控制任务卡片，不授予后台权限，也不隐藏桌面图标或同步通知。需要时可随时关闭。")
        val recentsApplied=BackgroundRecovery.applyRecents(this)
        ui.caption(required,if(recentsApplied==true) "任务卡片：当前选择已生效。" else "任务卡片：系统尚未确认当前选择。")
        if(prefs.getBoolean("recovery_start_blocked",false))ui.caption(required,
            if(prefs.getString("recovery_last_request","")=="USER_STOP_RESPECTED") "系统记录上次为用户停止，本次未申请自动恢复。原配对和队列保留；请主动回到首页重新连接。"
            else "最近一次自动恢复被系统拒绝。原配对和队列保留；请回到首页点“重新连接”。")
        ui.caption(required,"以上选项可分别决定。点击“停止同步”后不再自动恢复；系统设置中的“强行停止”或系统任务管理器的“停止”也应由你重新打开应用。重启不会自动恢复无线调试的增强授权。")
        val manufacturer=Build.MANUFACTURER.lowercase(java.util.Locale.ROOT)
        if(manufacturer in setOf("xiaomi","redmi","poco","oppo","vivo","huawei","honor","realme","oneplus")) {
            ui.caption(required,"此品牌还可能有“自启动”或后台活动限制。Android 未提供可靠查询接口，当前无法确认该开关是否生效；仅遇到中断时检查，不会显示为已通过。")
            required.addView(ui.button("查看本应用系统信息"){lastCheck=true;openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))})
        }
    }
    private fun connect() {
        runCatching { ConnectionSettings.connect(this) }.onSuccess { if(!it) toast("先在首页查找电脑并配对；原配置保留") }
            .onFailure { toast("系统暂未允许启动；原配置和队列保留，返回首页重试") }
        refresh(true)
    }
    private fun openSystem(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { toast("系统未提供直达入口，请在系统设置 → 应用 → ClipMesh 中查看") }
    }
    private fun toast(value: String) { android.widget.Toast.makeText(this,value,android.widget.Toast.LENGTH_LONG).show() }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);refresh(true)
    }
    override fun onResume(){super.onResume();prefs.registerOnSharedPreferenceChangeListener(changes);refresh(true)}
    override fun onPause(){prefs.unregisterOnSharedPreferenceChangeListener(changes);super.onPause()}
    override fun onDestroy(){Shizuku.removeRequestPermissionResultListener(permissionResult);super.onDestroy()}
}
