package com.clipmesh.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.util.concurrent.Executors

class CloudActivity : MobileActivity() {
    private lateinit var api: CloudApi
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private var registering = false
    private var draftUsername = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if(LegalGate.redirect(this))return
        if(!LegalGate.hasCloud(this)){LegalGate.requestCloud(this){if(it)recreate()else finish()};return}
        api = CloudApi(this)
        val content = ui.column()
        ui.heading(content, "账号与设备", "管理已登录的设备")
        panel = ui.card(content)
        showPage("home", content)
        draw()
        if (api.token != null) perform { refresh(); "" }
    }
    private fun label(value: String, size: Float = 16f, parent: LinearLayout = panel) {
        parent.addView(ui.text(value, size, if (size >= 20f) MobileUi.ink else MobileUi.muted, size >= 20f),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
    }
    private fun field(hint: String, secret: Boolean = false): EditText = ui.field(hint, secret).also { panel.addView(it) }
    private fun button(value: String, parent: LinearLayout = panel, clicked: () -> Unit) {
        parent.addView(ui.button(value, false, clicked))
    }
    private fun draw() {
        panel.removeAllViews()
        if (api.token == null) {
            label(if (registering) "创建账号" else "登录", 24f)
            val username = field("用户名").apply { setText(draftUsername.ifEmpty { SecurePrefs.get(this@CloudActivity).getString("cloud_username", "")!! }) }
            val password = field(if (registering) "密码（至少12位）" else "密码", true)
            val invitation = if (registering) field("管理员提供的邀请码") else null
            button(if (registering) "注册" else "登录") {
                val name = username.text.toString().trim()
                draftUsername = name
                val secret = password.text.toString()
                val code = invitation?.text?.toString()?.trim() ?: ""
                password.text.clear()
                if (name.length < 3 || secret.isEmpty()) status.text = "请输入用户名和密码。"
                else if (registering) perform {
                    api.register(CloudApi.DEFAULT_ENDPOINT, name, secret, code)
                    runOnUiThread { registering = false; draw() }
                    "注册成功，请登录。"
                } else perform {
                    api.login(CloudApi.DEFAULT_ENDPOINT, name, secret)
                    runOnUiThread { draw(); reconnect() }
                    refresh(); "已登录。"
                }
            }
            button(if (registering) "返回登录" else "使用邀请码注册") { draftUsername = username.text.toString(); registering = !registering; draw() }
        } else {
            label("设备管理", 24f)
            label("已登录：" + SecurePrefs.get(this@CloudActivity).getString("cloud_username", ""))
            button("刷新") { perform { refresh(); "" } }
            button("退出登录") { perform { api.logout(); runOnUiThread { draw() }; "已退出云端，局域网配对保留。" } }
        }
        status = ui.caption(panel, "")
    }
    private fun refresh() {
        val devices = api.devices()
        val canManage = (0 until devices.length()).any { devices.getJSONObject(it).let { d -> d.getString("deviceId") == api.deviceId && d.getBoolean("approved") } }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            draw()
            for (i in 0 until devices.length()) {
                val d = devices.getJSONObject(i); val self = d.getString("deviceId") == api.deviceId
                val approved = d.getBoolean("approved")
                if (self && !approved) {
                    label("请在已登录的设备上核对代码并批准本机。")
                    label("本机核对码：" + api.fingerprint(), 20f)
                }
                val card = ui.card(panel, MobileUi.background)
                label(d.getString("name") + if (self) "（此设备）" else "", parent = card)
                label(if (!approved) "等待批准" else if (d.getBoolean("online")) "在线" else "离线", 14f, card)
                if (!self && canManage) {
                    if (approved) button("退出此设备", card) { kick(d.getString("deviceId")) }
                    else button("批准此设备", card) {
                        AlertDialog.Builder(this).setTitle("确认设备")
                            .setMessage("请核对另一台设备显示的代码：\n" + api.fingerprint(d.getString("publicKey")) + "\n一致才允许连接。")
                            .setNegativeButton("取消", null).setPositiveButton("一致，批准") { _, _ ->
                                perform { api.call("approve", JSONObject().put("deviceId", d.getString("deviceId")).put("publicKey", d.getString("publicKey"))); refresh(); "已批准。" }
                            }.show()
                    }
                }
            }
        }
    }
    private fun kick(id: String) {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; hint = "账号密码"; isSaveEnabled = false }
        AlertDialog.Builder(this).setTitle("验证密码").setMessage("输入账号密码以退出此设备。").setView(input).setNegativeButton("取消", null)
            .setPositiveButton("确认退出") { _, _ -> val value = input.text.toString(); input.text.clear()
                perform { api.call("revoke", JSONObject().put("deviceId", id).put("password", value)); refresh(); "该设备已退出云端，局域网配对保留。" }
            }.show()
    }
    private fun perform(action: () -> String) {
        worker.execute {
            val result = runCatching(action)
            runOnUiThread { if (!isDestroyed) {
                if (api.token == null && !registering) draw()
                status.text = result.getOrElse { if (it is CloudRequestException) it.message ?: "操作失败，请重试。" else "暂时无法完成操作，请检查网络后重试。" }
            } }
        }
    }
    private fun reconnect() { if (SecurePrefs.get(this@CloudActivity).getBoolean("sync_enabled", false)) startForegroundService(Intent(this, SyncService::class.java).setAction(SyncService.ACTION_CONNECT)) }
    override fun onDestroy() { worker.shutdown(); if(::api.isInitialized)api.close(); super.onDestroy() }
}

