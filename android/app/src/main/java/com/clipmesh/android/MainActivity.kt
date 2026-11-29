package com.clipmesh.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : MobileActivity() {
    private val prefs by lazy { SecurePrefs.get(this) }
    private lateinit var status: TextView
    private lateinit var backgroundStatus: TextView
    private lateinit var quickStatus: TextView
    private lateinit var pairingCode: EditText
    private lateinit var pairButton: Button
    private lateinit var foundComputers: LinearLayout
    private var pairingDiscovery: PairingDiscovery? = null
    private val pairingWorker = Executors.newSingleThreadExecutor()
    private lateinit var account: HomeAccount
    private var selectedComputer: String? = null
    private var pairingBusy = false
    private var protectedDataReady=true
    private var preferManualPairing = false
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "sync_status" || key == "auto_status") runOnUiThread { refreshStatus() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if(LegalGate.redirect(this))return
        try {
        importPairing(intent?.data)
        val content = ui.column()
        ui.heading(content, "设备连接", "在手机与电脑之间，接续复制")
        account = HomeAccount(this, content)
        pairingWorker.execute {runCatching {LocalInbox.open(this)}.onFailure {runOnUiThread {if(!isFinishing&&::status.isInitialized)status.text="旧记录保护未全部完成，原数据保留；请检查存储后重试"}}}
        val lan = ui.disclosure(content, "局域网连接", "同一 Wi-Fi · 无需登录", "wifi", onExpand = { searchComputers() })
        lan.addView(ui.text("连接你的电脑", 18f, MobileUi.ink, true))
        pairingCode = ui.addField(lan, "电脑上的 6 位配对码", viewId = R.id.pairing_code).apply {
            id = R.id.pairing_code
            contentDescription = "电脑上的 6 位配对码"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            setOnFocusChangeListener { _, focused -> if (focused) preferManualPairing = true }
        }
        pairButton = button("配对并连接") { beginQuickPairing() }.apply { id = R.id.pairing_connect }
        lan.addView(pairButton)
        quickStatus = ui.caption(lan, "")
        foundComputers = ui.column(); lan.addView(foundComputers)
        lan.addView(ui.button("查找电脑") { searchComputers() })
        lan.addView(ui.button("连接已配对电脑") {
            if (prefs.getString("endpoint", "").isNullOrBlank()) toast("请先输入电脑上的配对码")
            else saveAndConnect()
        })
        val sync = ui.card(content)
        sync.addView(ui.text("同步状态", 16f, MobileUi.ink, true))
        status = ui.caption(sync, "").apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        backgroundStatus = ui.caption(sync, "")
        sync.addView(ui.button("发送当前剪贴板") { sendClipboard() }.apply { id = R.id.manual_sync })
        showPage("home", content)
        refreshStatus(); handleShare(intent)
        prepareAdbBridge(intent)
        }catch(_: Exception){showProtectedDataError()}
    }

    private fun button(label: String, action: () -> Unit) = ui.button(label, false, action)

    private fun searchComputers() {
        pairingDiscovery?.stop(); selectedComputer = null; foundComputers.removeAllViews()
        quickStatus.text = "正在查找已开启配对的电脑…"
        val seen = mutableSetOf<String>()
        pairingDiscovery = PairingDiscovery(this) { name, address ->
            if (seen.add(address)) {
                if (selectedComputer == null) selectedComputer = address
                foundComputers.addView(button(name) { selectedComputer = address; quickStatus.text = getString(R.string.pair_selected_computer, name) })
                quickStatus.setText(R.string.pairing_found)
                if (prefs.getString("endpoint", "").isNullOrBlank() && !pairingBusy &&
                    !preferManualPairing && pairingCode.text.isBlank()) beginAutomaticPairing(address)
            }
        }.also { it.start() }
    }

    private fun beginAutomaticPairing(address: String) {
        if (pairingBusy) { quickStatus.setText(R.string.pairing_wait_confirmation); return }
        pairingBusy = true; pairButton.isEnabled = false
        quickStatus.text = "正在自动配对…"
        pairingWorker.execute {
            try {
                val result = AutomaticPairing.pair(address, Build.MODEL ?: "Android") { code ->
                    runOnUiThread { if (!isDestroyed) quickStatus.text = getString(R.string.auto_pair_confirm, code) }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    savePairing(result); quickStatus.text = "配对完成，已自动连接"; saveAndConnect()
                }
            } catch (_: Exception) { runOnUiThread { if (!isDestroyed) quickStatus.setText(R.string.pair_failed) } }
            finally { runOnUiThread { if (!isDestroyed) { pairingBusy = false; pairButton.isEnabled = true } } }
        }
    }

    private fun savePairing(result: QuickPairingData) {
        val ownId = AndroidIdentity.deviceId(this)
        prefs.edit().putString("endpoint", result.endpoint).putString("token", result.token)
            .putString(SyncService.EXTRA_ENCRYPTION_KEY, result.encryptionKey)
            .putString("peer_signing_public", result.signingPublicKey ?: "")
            .putString("device_id", if (ownId == result.deviceId) UUID.randomUUID().toString() else ownId)
            .putBoolean("auto_connect", true).apply()
        pairingDiscovery?.stop()
    }

    private fun beginQuickPairing() {
        preferManualPairing = true
        if (pairingBusy) { quickStatus.setText(R.string.pairing_wait_confirmation); return }
        val code = pairingCode.text.toString()
        if (code.length != 6 || code.any { it !in '0'..'9' }) { toast("请输入电脑显示的 6 位配对码"); return }
        val manual = prefs.getString("computer_address", "")?.trim() ?: ""
        val address = manual.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http://")) it else getString(R.string.pair_computer_address, it) } ?: selectedComputer
        if (address == null) { toast("未发现电脑，请在电脑点击“连接手机”；确认同一 Wi-Fi，或在设置中选择“找不到电脑”"); return }
        pairingBusy = true; pairButton.isEnabled = false; quickStatus.text = "正在配对，请稍候…"
        pairingWorker.execute {
            try {
                val result = QuickPairing.pair(address, code)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val ownId = AndroidIdentity.deviceId(this)
                    prefs.edit().putString("endpoint", result.endpoint).putString("token", result.token)
                        .putString(SyncService.EXTRA_ENCRYPTION_KEY, result.encryptionKey)
                        .putString("peer_signing_public", result.signingPublicKey ?: "")
                        .putString("device_id", if (ownId == result.deviceId) UUID.randomUUID().toString() else ownId).apply()
                    pairingCode.text.clear(); pairingDiscovery?.stop()
                    quickStatus.text = "配对完成，正在连接；以后点击“连接已配对电脑”即可"
                    saveAndConnect()
                }
            } catch (_: Exception) {
                runOnUiThread { if (!isDestroyed) quickStatus.setText(R.string.pair_failed) }
            } finally {
                runOnUiThread { if (!isDestroyed) { pairingBusy = false; pairButton.isEnabled = true } }
            }
        }
    }

    private fun saveAndConnect() {
        if (!ConnectionSettings.connect(this)) { toast("请先配对，或在设置中填写有效连接配置"); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    private fun importPairing(uri: Uri?): Boolean {
        return ConnectionSettings.importPairing(this, uri)
    }

    private fun sendClipboard() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        if (clip == null || clip.itemCount == 0) { toast("剪贴板没有可发送内容"); return }
        val item = clip.getItemAt(0)
        val service = Intent(this, SyncService::class.java).setAction(SyncService.ACTION_SHARE)
        if (item.uri != null) attachUri(service, item.uri)
        else service.putExtra(Intent.EXTRA_TEXT, item.coerceToText(this).toString())
        startForegroundService(service)
    }

    private fun handleShare(value: Intent?) {
        if (value?.action != Intent.ACTION_SEND) return
        val service = Intent(this, SyncService::class.java).setAction(SyncService.ACTION_SHARE)
        val uri = if (Build.VERSION.SDK_INT >= 33) value.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") value.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri != null) attachUri(service, uri)
        else value.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { service.putExtra(Intent.EXTRA_TEXT, it.toString()) }
        startForegroundService(service)
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun attachUri(service: Intent, uri: Uri) {
        service.putExtra(Intent.EXTRA_STREAM, uri)
        service.clipData = ClipData.newRawUri("ClipMesh share", uri)
        service.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun refreshStatus() {
        if (::status.isInitialized) status.text = if (SyncService.isRunning)
            prefs.getString("sync_status", "正在连接…") else "尚未连接"
        if (::backgroundStatus.isInitialized) backgroundStatus.text = if (SyncService.isRunning)
            prefs.getString("auto_status", "后台监听正在准备") else "连接电脑后即可开始同步"
        if (::account.isInitialized) account.refresh()
    }
    private fun toast(value: String) { Toast.makeText(this, value, Toast.LENGTH_LONG).show() }
    private fun prepareAdbBridge(value: Intent) {
        if (value.component?.className != "$packageName.AdbPrepareActivity") return
        if (!value.getBooleanExtra("clipmesh_adb_prepare", false)) return
        val port = value.getIntExtra(SyncService.EXTRA_ADB_PORT, 0)
        val nonce = value.getStringExtra(SyncService.EXTRA_ADB_NONCE) ?: ""
        value.removeExtra(SyncService.EXTRA_ADB_NONCE)
        if (port !in 49152..65535 || !nonce.matches(Regex("[a-f0-9]{64}"))) {
            toast("请使用新版电脑授权脚本")
            return
        }
        if (prefs.getString("endpoint", "").isNullOrBlank()) {
            toast("请先与电脑完成配对")
            return
        }
        saveAndConnect()
        androidx.core.content.ContextCompat.startForegroundService(this,
            Intent(this, SyncService::class.java).setAction(SyncService.ACTION_PREPARE_ADB)
                .putExtra(SyncService.EXTRA_ADB_PORT, port).putExtra(SyncService.EXTRA_ADB_NONCE, nonce))
    }
    private fun showProtectedDataError(){
        protectedDataReady=false
        stopService(Intent(this,SyncService::class.java))
        val panel=ui.column();panel.setPadding(ui.dp(24),ui.dp(36),ui.dp(24),ui.dp(24))
        panel.addView(ui.text("受保护数据暂时无法读取",22f,MobileUi.ink,true))
        ui.caption(panel,"原数据已保留，没有清空或重建身份。请保留数据目录和系统密钥，不要直接降级或卸载。隐私联系：qianfan_work@outlook.com")
        panel.addView(ui.button("重试，不清空数据"){recreate()})
        panel.addView(ui.button("退出"){finishAffinity()})
        setContentView(android.widget.ScrollView(this).apply{addView(panel)})
    }
    override fun onResume() {
        super.onResume(); if(!LegalGate.hasLocal(this)||!protectedDataReady)return;
        try {prefs.registerOnSharedPreferenceChangeListener(changes);refreshStatus()}catch(_: Exception){showProtectedDataError();return}
        try{if (prefs.getBoolean("auto_connect", true) && !prefs.getString("endpoint", "").isNullOrBlank() && !SyncService.isRunning) saveAndConnect()}catch(_: Exception){showProtectedDataError()}

    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && protectedDataReady && LegalGate.hasLocal(this) && SyncService.isRunning && prefs.getBoolean("sync_enabled", false))
            startService(Intent(this, SyncService::class.java).setAction("com.clipmesh.android.CAPTURE"))
    }
    override fun onPause() { if(LegalGate.hasLocal(this)&&protectedDataReady)prefs.unregisterOnSharedPreferenceChangeListener(changes); pairingDiscovery?.stop(); super.onPause() }
    override fun onNewIntent(value: Intent) {
        super.onNewIntent(value); setIntent(value)
        if (importPairing(value.data)) saveAndConnect()
        prepareAdbBridge(value)
        handleShare(value)
    }
    override fun onDestroy() { pairingDiscovery?.stop(); pairingWorker.shutdownNow(); if (::account.isInitialized) account.close(); super.onDestroy() }
}
