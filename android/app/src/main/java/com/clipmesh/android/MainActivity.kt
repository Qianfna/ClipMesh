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
    private var discoverOnResume = false
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "sync_status" || key == "auto_status" || key == "cloud_status" || key == "capture_enhanced") runOnUiThread { refreshStatus() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if(LegalGate.redirect(this))return
        try {
        importPairing(intent?.data)
        val content = ui.column()
        ui.heading(content, "连接设备", "选择一种连接方式")
        pairingWorker.execute {runCatching {LocalInbox.open(this)}.onFailure {runOnUiThread {if(!isFinishing&&::status.isInitialized)status.text="旧记录保护未全部完成，原数据保留；请检查存储后重试"}}}
        val lan = ui.disclosure(content, "局域网连接", "同一 Wi-Fi · 无需登录", "wifi", onExpand = { discoverOnResume = true; searchComputers() })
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
        lan.addView(ui.button("发现失败 / 换了网络") { showPairingHelp() })
        lan.addView(ui.button("连接已配对电脑") {
            if (prefs.getString("endpoint", "").isNullOrBlank()) toast("请先输入电脑上的配对码")
            else saveAndConnect()
        })
        account = HomeAccount(this, content)
        val sync = ui.card(content)
        sync.addView(ui.text("同步状态", 16f, MobileUi.ink, true))
        status = ui.caption(sync, "").apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        backgroundStatus = ui.caption(sync, "")
        sync.addView(ui.button("发送当前剪贴板") { sendClipboard() }.apply { id = R.id.manual_sync })
        sync.addView(ui.button("重新连接") { saveAndConnect() })
        sync.addView(ui.button("检查身份批准") { startActivity(Intent(this, DeviceSecurityActivity::class.java)) })
        sync.addView(ui.button("后台与通知设置") { startActivity(Intent(this, SettingsActivity::class.java)) })
        showPage("home", content)
        refreshStatus(); handleShare(intent)
        prepareAdbBridge(intent)
        }catch(error: Exception){showProtectedDataError(error)}
    }

    private fun button(label: String, action: () -> Unit) = ui.button(label, false, action)

    private fun searchComputers() {
        pairingDiscovery?.stop(); selectedComputer = null; foundComputers.removeAllViews()
        if (!DeviceEnvironment.wifi(this)) {
            quickStatus.text = if(DeviceEnvironment.network(this)) "当前未检测到 Wi-Fi 或有线局域网。连接电脑所在网络后点“查找电脑”；云端需另行登录和批准。" else "网络不可用。连接电脑所在 Wi-Fi 后点“查找电脑”；原配对保留。"
            return
        }
        quickStatus.text = "已接入局域网，正在查找电脑（最多 15 秒）。尚不能确认与电脑同网；请在电脑点击“连接手机”。"
        val seen = mutableSetOf<String>()
        pairingDiscovery = PairingDiscovery(this, { name, address ->
            if (seen.add(address)) {
                if (selectedComputer == null) selectedComputer = address
                foundComputers.addView(button(name) { selectedComputer = address; quickStatus.text = getString(R.string.pair_selected_computer, name) })
                quickStatus.setText(R.string.pairing_found)
                if (prefs.getString("endpoint", "").isNullOrBlank() && !pairingBusy &&
                    !preferManualPairing && pairingCode.text.isBlank()) beginAutomaticPairing(address)
            }
        }, { found -> if(!isDestroyed && !pairingBusy && !found) quickStatus.text =
            "15 秒内未找到电脑。请在电脑开启“连接手机”；确认同一网络，检查访客网络隔离或防火墙，再点“查找电脑”。原配对保留。" }).also { it.start() }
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
                    if(savePairing(result)) { quickStatus.text = "配对资料已保存，正在连接。是否可同步请看下方实际状态；电脑可能还需要核对本机身份。"; saveAndConnect() }
                }
            } catch (error: Exception) { runOnUiThread { if (!isDestroyed) quickStatus.text = PairingFeedback.failure(error) } }
            finally { runOnUiThread { if (!isDestroyed) { pairingBusy = false; pairButton.isEnabled = true } } }
        }
    }

    private fun savePairing(result: QuickPairingData): Boolean {
        val ownId = AndroidIdentity.deviceId(this)
        if (ownId == result.deviceId || !ConnectionSettings.valid(result.endpoint,ownId,result.token,result.encryptionKey) ||
            runCatching { java.util.Base64.getDecoder().decode(result.signingPublicKey).size == 32 }.getOrDefault(false).not()) {
            quickStatus.text = "配对资料无效。原配置和本机身份保留；请在电脑重新开启配对。"; return false
        }
        prefs.edit().putString("endpoint", result.endpoint).putString("token", result.token)
            .putString(SyncService.EXTRA_ENCRYPTION_KEY, result.encryptionKey)
            .putString("peer_signing_public", result.signingPublicKey ?: "")
            .putString("device_id", ownId)
            .putBoolean("auto_connect", true).apply()
        pairingDiscovery?.stop()
        return true
    }

    private fun beginQuickPairing() {
        preferManualPairing = true
        if (pairingBusy) { quickStatus.setText(R.string.pairing_wait_confirmation); return }
        val code = pairingCode.text.toString()
        if (code.length != 6 || code.any { it !in '0'..'9' }) { toast("请输入电脑显示的 6 位配对码"); return }
        val manual = prefs.getString("computer_address", "")?.trim() ?: ""
        val address = selectedComputer ?: manual.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http://")) it else getString(R.string.pair_computer_address, it) }
        if (address == null) { toast("未发现电脑，请在电脑点击“连接手机”；确认同一 Wi-Fi，或在设置中选择“找不到电脑”"); return }
        pairingBusy = true; pairButton.isEnabled = false; quickStatus.text = "正在配对，请稍候…"
        pairingWorker.execute {
            try {
                val result = QuickPairing.pair(address, code)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if(!savePairing(result)) return@runOnUiThread
                    pairingCode.text.clear(); pairingDiscovery?.stop()
                    quickStatus.text = "配对完成，正在连接；以后点击“连接已配对电脑”即可"
                    saveAndConnect()
                }
            } catch (error: Exception) {
                runOnUiThread { if (!isDestroyed) quickStatus.text = PairingFeedback.failure(error) }
            } finally {
                runOnUiThread { if (!isDestroyed) { pairingBusy = false; pairButton.isEnabled = true } }
            }
        }
    }

    private fun saveAndConnect() {
        try { if (!ConnectionSettings.connect(this)) { toast("请先展开“局域网连接”，查找电脑并完成配对"); return } }
        catch (_: Exception) { toast("系统未允许启动连接；原配置和队列保留，请回到首页重试") }
    }

    private fun importPairing(uri: Uri?): Boolean {
        return ConnectionSettings.importPairing(this, uri)
    }

    private fun sendClipboard() {
        if(DeviceSecurity.locked(this) || !hasWindowFocus()) { toast("请先解锁并回到 ClipMesh 首页，再发送剪贴板"); return }
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        if (clip == null || clip.itemCount == 0) { toast("剪贴板没有可发送内容"); return }
        val item = clip.getItemAt(0)
        val service = Intent(this, SyncService::class.java).setAction(SyncService.ACTION_SHARE)
        if (item.uri != null) attachUri(service, item.uri)
        else service.putExtra(Intent.EXTRA_TEXT, item.coerceToText(this).toString())
        runCatching { startForegroundService(service) }.onFailure { toast("未能启动发送；请在首页重新连接后重试") }
    }

    private fun handleShare(value: Intent?) {
        if (value?.action != Intent.ACTION_SEND) return
        val service = Intent(this, SyncService::class.java).setAction(SyncService.ACTION_SHARE)
        val uri = if (Build.VERSION.SDK_INT >= 33) value.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") value.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri != null) attachUri(service, uri)
        else value.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { service.putExtra(Intent.EXTRA_TEXT, it.toString()) }
        runCatching { startForegroundService(service) }.onFailure { toast("分享未保存；请回到来源应用重新分享") }
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun attachUri(service: Intent, uri: Uri) {
        service.putExtra(Intent.EXTRA_STREAM, uri)
        service.clipData = ClipData.newRawUri("ClipMesh share", uri)
        service.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun refreshStatus() {
        if (::status.isInitialized) status.text = if(SyncService.isRunning) prefs.getString("sync_status", "正在检查连接") else SyncExperience.summary(DeviceEnvironment.facts(this))
        if (::backgroundStatus.isInitialized) backgroundStatus.text = DeviceEnvironment.captureHelp(this)
        if (::account.isInitialized) account.refresh()
    }
    private fun toast(value: String) { Toast.makeText(this, value, Toast.LENGTH_LONG).show() }
    private fun showPairingHelp() {
        val address = ui.field("电脑 IP（仅发现失败时填写）").apply { setText(prefs.getString("computer_address", "")) }
        android.app.AlertDialog.Builder(this).setTitle("重新查找电脑")
            .setMessage("1. 电脑点击“连接手机”。\n2. 手机连接电脑所在 Wi-Fi；同名网络也可能隔离设备，不能仅凭手机判断两端同网。\n3. 换网后先重新查找。若只有地址改变，填写电脑当前 IP 后输入电脑的新配对码。原配对仅在新配对校验成功后替换，无需填写令牌或密钥。")
            .setView(address).setNegativeButton("保留配置",null).setNeutralButton("重新查找") { _,_-> searchComputers() }
            .setPositiveButton("使用此地址") { _,_->
                val value=address.text.toString().trim()
                if(value.isNotEmpty() && (!value.matches(Regex("[a-zA-Z0-9.:-]+")) || value.length>253)) {toast("请输入电脑 IP 或主机名，不包含路径或密码");return@setPositiveButton}
                prefs.edit().putString("computer_address",value).apply();toast("地址已记录；请输入电脑显示的 6 位配对码")
            }.show()
    }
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
    private fun showProtectedDataError(error: Throwable? = null){
        error?.let {
            val frames = it.stackTrace.filter { frame -> frame.className.startsWith("com.clipmesh.android") }.take(3)
            android.util.Log.w("ClipMeshStorage", "profile-unavailable type=" + it.javaClass.name + " frames=" + frames.joinToString(";"))
        }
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
        try {prefs.registerOnSharedPreferenceChangeListener(changes);refreshStatus()}catch(error: Exception){showProtectedDataError(error);return}
        try{if (prefs.getBoolean("auto_connect", true) && !prefs.getString("endpoint", "").isNullOrBlank() && !SyncService.isRunning) saveAndConnect()}catch(error: Exception){showProtectedDataError(error)}
        if(discoverOnResume && !pairingBusy) searchComputers()

    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && protectedDataReady && LegalGate.hasLocal(this) && SyncService.isRunning && prefs.getBoolean("sync_enabled", false))
            startService(Intent(this, SyncService::class.java).setAction("com.clipmesh.android.CAPTURE"))
    }
    override fun onPause() { if (::account.isInitialized) account.clearPassword(); if(LegalGate.hasLocal(this)&&protectedDataReady)prefs.unregisterOnSharedPreferenceChangeListener(changes); pairingDiscovery?.stop(); super.onPause() }
    override fun onNewIntent(value: Intent) {
        super.onNewIntent(value); setIntent(value)
        if (importPairing(value.data)) saveAndConnect()
        prepareAdbBridge(value)
        handleShare(value)
    }
    override fun onDestroy() { pairingDiscovery?.stop(); pairingWorker.shutdownNow(); if (::account.isInitialized) account.close(); super.onDestroy() }
}
