package com.clipmesh.android

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.EditText
import java.util.concurrent.Executors

/** Home login uses the existing account protocol and never keeps passwords in view state. */
internal class HomeAccount(private val host: Activity, parent: LinearLayout) {
    private val ui = MobileUi(host)
    private val prefs = SecurePrefs.get(host)
    private val api = CloudApi(host)
    private val worker = Executors.newSingleThreadExecutor()
    private var passwordInput: EditText? = null
    private val card = ui.disclosure(parent, "账号登录", "登录后连接你的设备", "mesh", onCollapse = { clearPassword() })
    private var registering = false
    private var username = prefs.getString("cloud_username", "") ?: ""
    private var loggedIn = api.token != null
    private var busy = false
    private var closed = false
    private lateinit var status: TextView
    init { draw() }
    fun refresh() { if (!closed && loggedIn != (api.token != null)) draw() }
    private fun draw() {
        loggedIn = api.token != null
        card.removeAllViews()
        if (loggedIn) {
            card.addView(ui.text(prefs.getString("cloud_username", "") ?: "", 23f, MobileUi.ink, true))
            ui.caption(card, "已登录 · 云端账号")
            card.addView(ui.button("管理账号与设备") { host.startActivity(Intent(host, CloudActivity::class.java)) })
        } else {
            if (registering) {
                card.addView(ui.text("创建账号", 23f, MobileUi.ink, true))
                ui.caption(card, "使用管理员提供的邀请码")
            }
            val name = ui.addField(card, "账号", viewId = R.id.cloud_username).apply { setText(username); id = R.id.cloud_username }
            val password = ui.addField(card, if (registering) "密码 · 至少 12 位" else "密码", true, R.id.cloud_password).apply { id = R.id.cloud_password; passwordInput = this }
            val invitation = if (registering) ui.addField(card, "邀请码") else null
            val submit = ui.button(if (registering) "创建账号" else "登录", true) {
                if (busy) return@button
                username = name.text.toString().trim()
                val secret = password.text.toString()
                val code = invitation?.text?.toString()?.trim() ?: ""
                when {
                    username.length < 3 || secret.isEmpty() -> { status.text = "请输入用户名和密码"; return@button }
                    registering && secret.length < 12 -> { status.text = "密码至少需要 12 位"; return@button }
                    registering && code.isBlank() -> { status.text = "请输入邀请码"; return@button }
                    !registering && prefs.getString("encryption_key", "").isNullOrBlank() -> {
                        status.text = "请先通过上方局域网入口配对电脑，再登录"; return@button
                    }
                }
                if (!LegalGate.hasCloud(host)) {
                    LegalGate.requestCloud(host) { accepted ->
                        if (closed || host.isDestroyed) return@requestCloud
                        if (accepted) card.findViewById<Button>(R.id.cloud_login)?.performClick()
                        else { password.text.clear(); status.text = "云端未启用，仍可使用局域网" }
                    }
                    return@button
                }
                password.text.clear(); busy = true
                card.findViewById<Button>(R.id.cloud_login).apply { isEnabled = false; text = "请稍候…" }
                val creating = registering
                worker.execute {
                    val result = runCatching {
                        if (creating) api.register(CloudApi.DEFAULT_ENDPOINT, username, secret, code)
                        else api.login(CloudApi.DEFAULT_ENDPOINT, username, secret)
                    }
                    host.runOnUiThread {
                        if (closed || host.isDestroyed) return@runOnUiThread
                        busy = false
                        if (result.isSuccess) {
                            registering = false; draw()
                            status.text = if (creating) "注册成功，请登录" else "已登录"
                            if (!creating && prefs.getBoolean("sync_enabled", false))
                                host.startForegroundService(Intent(host, SyncService::class.java).setAction(SyncService.ACTION_CONNECT))
                        } else {
                            status.text = result.exceptionOrNull().let { if (it is CloudRequestException) it.message else "暂时无法连接，请稍后重试" }
                            card.findViewById<Button>(R.id.cloud_login).apply { isEnabled = true; text = if (registering) "创建账号" else "登录" }
                        }
                    }
                }
            }.apply { id = R.id.cloud_login }
            card.addView(submit)
            card.addView(ui.button(if (registering) "已有账号，返回登录" else "使用邀请码注册") {
                if (!busy) { username = name.text.toString(); registering = !registering; draw() }
            })
        }
        status = ui.caption(card, "").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    }
    fun clearPassword() { passwordInput?.text?.clear() }
    fun close() { clearPassword(); closed = true; worker.shutdown(); api.close() }
}
