package com.clipmesh.android

import android.app.Instrumentation
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Runs only on a disposable, explicitly selected emulator. Never reads or writes its real system clipboard. */
class SecurityInstrumentation : Instrumentation(){
    private var historyImages = false
    private var experience = false
    private var lifecycle: Bundle? = null
    override fun onCreate(arguments: Bundle?){super.onCreate(arguments);historyImages=arguments?.getString("scenario")=="history-images";experience=arguments?.getString("scenario")=="experience";if(arguments?.getString("scenario")=="lifecycle-config")lifecycle=arguments;start()}
    override fun onStart(){
        if(historyImages){HistoryImageChecks(this).run();return}
        if(experience){ExperienceChecks(this).run();return}
        lifecycle?.let{LifecycleChecks(this,it).run();return}
        val app=targetContext;val state=File(app.filesDir,"qa-state.json");val control=File(app.filesDir,"qa-control.json")
        val received=java.util.Collections.synchronizedList(mutableListOf<String>())
        try{
            check(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0)
            check(android.os.Build.FINGERPRINT.contains("generic")||android.os.Build.MODEL.contains("sdk")){"Disposable emulator required"}
            check(!LegalGate.hasLocal(app))
            val monitor=addMonitor(PrivacyConsentActivity::class.java.name,null,false)
            app.startActivity(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val consent=monitor.waitForActivityWithTimeout(8000)?:error("Privacy choice activity was not shown")
            fun views(root: android.view.View): List<android.view.View> = listOf(root)+if(root is android.view.ViewGroup)(0 until root.childCount).flatMap{views(root.getChildAt(it))}else emptyList()
            runOnMainSync {
                val nodes=views(consent.window.decorView)
                check(!nodes.filterIsInstance<android.widget.CheckBox>().single().isChecked)
                check(!nodes.filterIsInstance<android.widget.Button>().single{it.text.toString()=="同意并启用"}.isEnabled)
                nodes.filterIsInstance<android.widget.Button>().single{it.text.toString()=="不同意并退出"}.performClick()
            }
            removeMonitor(monitor)
            check(!LegalGate.hasLocal(app)&&!File(app.filesDir,"storage-key.sealed").exists())
            LegalGate.acceptLocal(app)
            SecureStorage.initialize(app);DeviceSecurity.requireUnlocked(app)
            val fixture=File(app.filesDir,"qa-fixture.json");val json=JSONObject(fixture.readText());fixture.delete()
            val prefs=SecurePrefs.get(app)
            check(prefs.edit().putString("endpoint",json.getString("endpoint")).putString("device_id","bob")
                .putString("token",json.getString("token")).putString("encryption_key",json.getString("key"))
                .putString("peer_signing_public",json.getString("desktopPublic"))
                .putBoolean("sync_enabled",true).putBoolean("auto_connect",false).remove("cloud_token_sealed").commit())
            SyncService.installFixtureSink(app){clip->received.add(MessageDigest.getInstance("SHA-256").digest(clip.payload).joinToString(""){"%02x".format(it.toInt() and 255)})}
            val main=startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            runOnMainSync {
                val cloud=LegalGate.requestCloud(main){}
                check(!cloud.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled)
                cloud.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            check(!LegalGate.hasCloud(app))
            val blockedApi=CloudApi(app)
            try {blockedApi.call("register",JSONObject());error("Cloud API ran without its separate consent")}
            catch(expected: IllegalStateException){check(expected.message?.contains("单独同意")==true)}finally{blockedApi.close()}
            val image=ByteArray(512*1024){(it*13).toByte()}
            val imageFile=LocalInbox.imageFile(app,image,"image/png")
            check(!imageFile.readBytes().contentEquals(image))
            val imageUri=androidx.core.content.FileProvider.getUriForFile(app,app.packageName+".fileprovider",imageFile)
            app.contentResolver.openInputStream(imageUri)!!.use{check(it.readBytes().contentEquals(image))}
            var heldImage: java.io.InputStream?=app.contentResolver.openInputStream(imageUri)
            var imagePipeStopped=false
            app.startForegroundService(Intent(app,SyncService::class.java).setAction(SyncService.ACTION_CONNECT))
            val deadline=System.currentTimeMillis()+240_000
            var commandId="";var stop=false;var credentialTamperChecked=false
            while(!stop&&System.currentTimeMillis()<deadline){
                val locked=DeviceSecurity.locked(app)
                var blocked=false
                if(locked){blocked=runCatching{SecureStorage.get(app);false}.getOrElse{it is SecurityException}
                    heldImage?.let{stream->val bytes=stream.use{it.readBytes()};imagePipeStopped=bytes.size<image.size;heldImage=null;check(imagePipeStopped)}
                }
                if(control.exists()){
                    val command=runCatching{JSONObject(control.readText())}.getOrNull()
                    if(command!=null&&command.optString("id")!=commandId){commandId=command.getString("id")
                        when(command.getString("action")){
                            "send"->{check(!locked);val bytes=Base64.getDecoder().decode(command.getString("payload"));val q=LocalInbox.open(app);val item=bytes.inputStream().use{q.enqueue(it,"text","text/plain")};LocalInbox.rememberSent(app,q,item);bytes.fill(0);app.startForegroundService(Intent(app,SyncService::class.java).setAction(SyncService.ACTION_CONNECT))}
                            "verifyTamper"->{
                                check(!locked)
                                val raw=app.getSharedPreferences("clipmesh",android.content.Context.MODE_PRIVATE)
                                val seedValue=raw.getString("signing_seed_v2",null)?:error("No protected fixture identity")
                                val before=AndroidIdentity.publicKeyValue(app)
                                check(raw.edit().putString("signing_seed_v2","chosen plaintext seed").commit())
                                try{AndroidIdentity.keyPair(app);error("Plaintext replaced a protected identity") }catch(_: SecurityException){}
                                check(raw.edit().remove("signing_seed_v2").commit())
                                try{AndroidIdentity.keyPair(app);error("Missing protected identity silently regenerated") }catch(_: SecurityException){}
                                check(raw.edit().putString("signing_seed_v2",seedValue).commit())
                                check(AndroidIdentity.publicKeyValue(app)==before)
                                credentialTamperChecked=true
                            }
                            "stop"->stop=true
                        }
                    }
                }
                val stats=JSONObject().put("running",true).put("locked",locked).put("storageBlocked",blocked).put("serviceRunning",SyncService.isRunning)
                    .put("syncStatus",prefs.getString("sync_status","")).put("received",org.json.JSONArray(received.toList())).put("commandId",commandId).put("credentialTamperChecked",credentialTamperChecked).put("privacyChecks",true).put("encryptedImagePipeChecked",true).put("imagePipeStoppedOnLock",imagePipeStopped).put("fixture",SyncService.fixtureSnapshot(app)).put("rawDeviceLocked",app.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked).put("keyguardShowing",app.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked).put("interactive",app.getSystemService(android.os.PowerManager::class.java).isInteractive).put("screenSuspended",DeviceSecurity.screenSuspended)
                val temporary=File(state.path+".tmp");temporary.writeText(stats.toString());java.nio.file.Files.move(temporary.toPath(),state.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                Thread.sleep(150)
            }
            check(stop){"Host verification did not finish before timeout"}
            finish(Activity.RESULT_OK,Bundle().apply{putString("stream","PASS real Android Keystore, service lock and unlock fixture completed; system clipboard untouched.\\n")})
        }catch(error: Throwable){
            state.writeText(JSONObject().put("error",error.javaClass.simpleName+": "+(error.message?:"")).toString())
            finish(Activity.RESULT_CANCELED,Bundle().apply{putString("stream","FAIL "+error.javaClass.simpleName+": "+error.message)})
        }finally{
            SecurePrefs.get(app).edit().putBoolean("sync_enabled",false).commit()
            app.stopService(Intent(app,SyncService::class.java))
            runOnMainSync {app.stopService(Intent(app,SyncService::class.java))}
        }
    }
}
