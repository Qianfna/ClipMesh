package com.clipmesh.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import org.json.JSONObject
import java.io.File

/** Configures only the project-owned synthetic AVD. Never included in the release APK. */
internal class LifecycleChecks(private val runner: Instrumentation,private val args: Bundle) {
    private fun views(root: View): List<View> = listOf(root)+if(root is ViewGroup)(0 until root.childCount).flatMap{views(root.getChildAt(it))}else emptyList()
    fun run()=with(runner) {
        val app=targetContext;val results=JSONObject();var activity: Activity?=null
        try {
            check(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)
            check(android.os.Build.FINGERPRINT.contains("generic")||android.os.Build.MODEL.contains("sdk"))
            check(!BackgroundClipboard.authorization(app).canBind)
            LegalGate.acceptLocal(app);SecureStorage.initialize(app)
            val p=SecurePrefs.get(app)
            p.edit().putBoolean("sync_enabled",false).putBoolean("auto_connect",false).commit()
            runOnMainSync{app.stopService(Intent(app,SyncService::class.java))}
            if(args.getString("seed")=="true") {
                val fixture=JSONObject(File(app.filesDir,"qa-lifecycle-fixture.json").readText())
                p.edit().putString("endpoint",fixture.getString("endpoint")).putString("token",fixture.getString("token"))
                    .putString("encryption_key",fixture.getString("key")).putString("peer_signing_public",fixture.getString("desktopPublic")).commit()
                AndroidIdentity.deviceId(app);AndroidIdentity.keyPair(app)
                val q=LocalInbox.open(app)
                LocalInbox.append(app,q,fixture.getString("payload"),null)
                check(!p.getBoolean(SyncStartup.START_ON_BOOT,false) && !p.getBoolean(BackgroundRecovery.RECOVER,false) && !p.getBoolean(BackgroundRecovery.HIDE_RECENTS,false))
                results.put("new_install_all_recovery_choices_default_off",true)
            }
            activity=startActivitySync(Intent(app,SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            runOnMainSync {
                views(activity!!.window.decorView).first{it.contentDescription?.toString()=="启动与后台，已折叠"}.performClick()
                for((id,key) in listOf(R.id.start_on_boot to "boot",R.id.recover_after_kill to "recover",R.id.hide_recents to "hide")) {
                    val switch=activity!!.findViewById<Switch>(id)
                    val desired=args.getString(key)=="true"
                    if(switch.isChecked!=desired)switch.performClick()
                    check(switch.isChecked==desired)
                }
                check(BackgroundRecovery.applyRecents(app)==true)
            }
            results.put("native_user_switches_persist_requested_choices",true)
            results.put("actual_task_exclusion_matches_user_choice",true)
            p.edit().putBoolean("sync_enabled",true).putBoolean("auto_connect",true).commit()
            SyncStartup.markActive(app)
            finish(Activity.RESULT_OK,Bundle().apply{putString("lifecycle_results",results.toString())})
        }catch(error: Throwable) {
            finish(Activity.RESULT_CANCELED,Bundle().apply{putString("lifecycle_error",error.javaClass.simpleName+":"+error.stackTrace.filter{it.className.startsWith("com.clipmesh.android")}.take(2).joinToString{"${it.methodName}:${it.lineNumber}"})})
        }finally {runOnMainSync{activity?.finish()}}
    }
}
