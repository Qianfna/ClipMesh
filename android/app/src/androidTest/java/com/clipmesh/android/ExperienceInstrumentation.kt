package com.clipmesh.android

import android.app.Instrumentation
import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Never shipped. Refuses physical devices; operates only on a synthetic owned AVD. */
internal class ExperienceChecks(private val runner: Instrumentation) {
    private val checks=JSONObject()
    private fun checkResult(ok: Boolean,name: String){check(ok){name};checks.put(name,true)}
    private fun views(root: View): List<View> = listOf(root)+if(root is ViewGroup)(0 until root.childCount).flatMap{views(root.getChildAt(it))}else emptyList()
    fun run() = with(runner) {
        val app=targetContext;val state=File(app.filesDir,"qa-experience-state.json");var home: MainActivity?=null
        try {
            check(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)
            check(android.os.Build.FINGERPRINT.contains("generic")||android.os.Build.MODEL.contains("sdk"))
            check(!BackgroundClipboard.authorization(app).canBind){"Enhanced capture must not be authorized on this AVD"}
            LegalGate.acceptLocal(app);SecureStorage.initialize(app)
            val fixture=JSONObject(File(app.filesDir,"qa-experience-fixture.json").readText())
            val p=SecurePrefs.get(app)
            val id=AndroidIdentity.deviceId(app);val identity=AndroidIdentity.publicKeyValue(app)
            p.edit().putString("endpoint",fixture.getString("endpoint")).putString("token",fixture.getString("token"))
                .putString("encryption_key",fixture.getString("key")).putString("peer_signing_public",fixture.getString("desktopPublic"))
                .putBoolean("auto_connect",false).putBoolean("sync_enabled",false)
                .putString("computer_address",fixture.getString("invalidPairAddress")).commit()
            var verify=""
            val automatic=AutomaticPairing.pair(fixture.getString("autoPairAddress"),"Synthetic AVD"){verify=it}
            checkResult(verify.matches(Regex("[0-9]{6}")) && automatic.token==fixture.getString("token"),"automatic_pairing_with_approved_windows_fixture")
            fun startHome(): MainActivity = startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            home=startHome()
            fun nodes()=views(home!!.window.decorView)
            fun button(name: String){runOnMainSync{nodes().filterIsInstance<Button>().single{it.text.toString()==name}.performClick()};waitForIdleSync()}
            fun pairClick(address: String) {
                p.edit().putString("computer_address",address).commit()
                runOnMainSync {
                    home!!.findViewById<EditText>(R.id.pairing_code).setText("246810")
                    home!!.findViewById<Button>(R.id.pairing_connect).performClick()
                }
            }
            fun await(name: String,seconds: Int=35,test: ()->Boolean){val end=System.currentTimeMillis()+seconds*1000;while(System.currentTimeMillis()<end){if(test()){checkResult(true,name);return};Thread.sleep(100)};error(name)}
            // Expand the native disclosure without automating any system permission prompt.
            runOnMainSync{nodes().first{it.contentDescription?.toString()=="局域网连接，已折叠"}.performClick()}
            pairClick(fixture.getString("invalidPairAddress"))
            await("failed_pairing_reports_retained_configuration") {
                var ok=false;runOnMainSync{ok=nodes().filterIsInstance<TextView>().any{it.text.contains("原配对、账号和待发送内容均保留")}};ok
            }
            checkResult(p.getString("token","")==fixture.getString("token") && p.getString("endpoint","")==fixture.getString("endpoint") && AndroidIdentity.publicKeyValue(app)==identity,"failed_pairing_preserves_identity_and_existing_profile")
            pairClick(fixture.getString("pairAddress"))
            await("manual_six_digit_pairing_saves_and_starts_connection"){SyncService.isRunning && p.getBoolean("sync_enabled",false)}
            await("ordinary_app_establishes_lan_security_without_enhanced_permission"){p.getBoolean("state_secure_lan",false)}
            checkResult(!p.getBoolean("capture_enhanced",false) && !BackgroundClipboard.authorization(app).canBind,"ordinary_mode_does_not_claim_enhanced_capture")
            checkResult(AndroidIdentity.deviceId(app)==id && AndroidIdentity.publicKeyValue(app)==identity,"successful_pairing_preserves_local_identity")
            checkResult(DeviceEnvironment.captureHelp(app).contains("分享") && DeviceEnvironment.captureHelp(app).contains("后台无法"),"ordinary_capture_help_explains_system_limit_and_share")
            val manual="synthetic-foreground-"+UUID.randomUUID()
            runOnMainSync{app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Synthetic QA",manual))}
            button("发送当前剪贴板")
            await("foreground_send_receives_authenticated_delivery"){p.getLong("state_delivered",0)>0 && LocalInbox.open(app).pending().isEmpty()}
            val privateKeys=listOf("endpoint","token","encryption_key","device_id","signing_seed_v2")
            val before=privateKeys.associateWith{p.getString(it,null)}
            checkResult(privateKeys.all{key-> !DeviceEnvironment.diagnostic(app).contains(p.getString(key,null)?.takeIf{it.length>8}?:"unlikely-empty-marker")},"diagnostic_whitelist_omits_identity_pairing_and_credentials")
            val control=File(app.filesDir,"qa-experience-control.json");var last="";var done=false
            val end=System.currentTimeMillis()+360_000
            while(!done && System.currentTimeMillis()<end) {
                if(control.exists()) {
                    val c=runCatching{JSONObject(control.readText())}.getOrNull()
                    if(c!=null && c.optString("id")!=last){
                        when(c.getString("action")) {
                            "share" -> { app.startActivity(Intent(app,MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,c.getString("payload")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));Thread.sleep(250) }
                            "restart-service" -> {runOnMainSync{app.stopService(Intent(app,SyncService::class.java))};Thread.sleep(400);runOnMainSync{home?.finish()};home=startHome();ConnectionSettings.connect(app)}
                            "background" -> runOnMainSync{home?.moveTaskToBack(true)}
                            "foreground" -> {app.startActivity(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));Thread.sleep(300)}
                            "settings" -> {
                                val settings=startActivitySync(Intent(app,SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SettingsActivity
                                runOnMainSync{checkResult(views(settings.window.decorView).any{it is TextView && it.text.toString().contains("普通模式")},"settings_exposes_ordinary_mode_without_requiring_enhancement");settings.finish()}
                            }
                            "finish" -> done=true
                        }
                        last=c.getString("id")
                    }
                }
                val f=DeviceEnvironment.facts(app)
                val retained=privateKeys.all{p.getString(it,null)==before[it]}
                state.writeText(JSONObject().put("running",true).put("commandId",last).put("checks",checks).put("network",f.network)
                    .put("serviceRunning",SyncService.isRunning).put("secure",f.secureLan).put("pending",LocalInbox.open(app).pending().size)
                    .put("waitingReceipt",f.inFlight).put("status",p.getString("sync_status","")).put("profilePreserved",retained)
                    .put("enhanced",p.getBoolean("capture_enhanced",false)).put("notifications",DeviceEnvironment.notifications(app)).toString())
                Thread.sleep(150)
            }
            check(done){"host did not finish"}
            checkResult(privateKeys.all{p.getString(it,null)==before[it]},"recovery_paths_preserve_profile")
            finish(Activity.RESULT_OK,Bundle().apply{putString("experience_results",checks.toString())})
        } catch(error: Throwable) {
            state.writeText(JSONObject().put("error",error.javaClass.simpleName).put("failedCheck",error.message?.takeIf{it.matches(Regex("[a-z_]+"))}?:"native_run").put("checks",checks).toString())
            finish(Activity.RESULT_CANCELED,Bundle().apply{putString("experience_error",error.javaClass.simpleName)})
        } finally {
            runOnMainSync{app.stopService(Intent(app,SyncService::class.java));home?.finish()}
        }
    }
}
