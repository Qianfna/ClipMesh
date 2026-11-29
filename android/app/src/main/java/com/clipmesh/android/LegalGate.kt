package com.clipmesh.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal object LegalGate {
    const val VERSION="2026-11-29-security-v2"
    private fun flags(context: Context)=context.getSharedPreferences("clipmesh-privacy",Context.MODE_PRIVATE)
    fun hasLocal(context: Context)=flags(context).getString("local",null)==VERSION
    fun hasCloud(context: Context,endpoint: String=CloudApi.DEFAULT_ENDPOINT)=hasLocal(context)&&flags(context).getString("cloud",null)==VERSION+"|"+endpoint
    fun acceptLocal(context: Context)=check(flags(context).edit().putString("local",VERSION).commit())
    fun redirect(activity: Activity): Boolean {
        if(hasLocal(activity))return false
        activity.startActivity(Intent(activity,PrivacyConsentActivity::class.java).putExtra("original",activity.intent));activity.finish();return true
    }
    fun show(activity: Activity,name: String,title: String){
        val content=TextView(activity).apply{text=activity.assets.open("legal/$name").bufferedReader().use{it.readText()};textSize=14f;setPadding(28,24,28,24);setTextIsSelectable(true)}
        AlertDialog.Builder(activity).setTitle(title).setView(ScrollView(activity).apply{addView(content)}).setPositiveButton("关闭",null).show()
    }
    fun requestCloud(activity: Activity,done: (Boolean)->Unit): AlertDialog {
        val panel=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(32,20,32,8)}
        panel.addView(TextView(activity).apply{text="接收方：Qianfna 维护的 ClipMesh 云端；托管方：Instabox；处理地点：美国。\n\n用于注册、登录、设备管理和在线密文转发。账号验证信息、设备及连接信息、消息元数据和同步密文会发送至美国；正文加密不涵盖账号与元数据。\n\n权利及隐私联系：qianfan_work@outlook.com。拒绝仍可使用本机历史与局域网。\n\n服务地址：${CloudApi.DEFAULT_ENDPOINT}";textSize=14f})
        val read=android.widget.Button(activity).apply{text="阅读完整隐私政策";setOnClickListener{show(activity,"PRIVACY.md","ClipMesh 隐私政策")}};panel.addView(read)
        val choice=CheckBox(activity).apply{text="我单独同意上述美国云端处理与数据出境"};panel.addView(choice)
        val dialog=AlertDialog.Builder(activity).setTitle("可选云端 · 美国数据处理告知").setView(ScrollView(activity).apply{addView(panel)})
            .setNegativeButton("暂不使用云端"){_,_->done(false)}.setPositiveButton("同意并使用云端"){_,_->check(flags(activity).edit().putString("cloud",VERSION+"|"+CloudApi.DEFAULT_ENDPOINT).commit());done(true)}
            .setOnCancelListener{done(false)}.create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=false
        choice.setOnCheckedChangeListener{_,checked->dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=checked}
        return dialog
    }
    fun withdraw(activity: Activity){
        AlertDialog.Builder(activity).setTitle("撤回同意并停止同步").setMessage("停止本机新处理与连接；已有记录、系统剪贴板及其他设备副本不会自动删除。下次启用前需重新选择。")
            .setNegativeButton("取消",null).setPositiveButton("撤回并退出"){_,_->
                SecurePrefs.get(activity).edit().putBoolean("sync_enabled",false).putBoolean("auto_connect",false).commit()
                check(flags(activity).edit().clear().commit());activity.stopService(Intent(activity,SyncService::class.java));SecureStorage.forget(activity);activity.finishAffinity()
            }.show()
    }
}

class PrivacyConsentActivity: Activity(){
    override fun onCreate(state: Bundle?){
        super.onCreate(state)
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(36,48,36,28)}
        panel.addView(TextView(this).apply{text="启用 ClipMesh 前";textSize=24f})
        panel.addView(TextView(this).apply{text="\n启用后会记录可读取的文本与图片，在本机加密保存，并按你的配置同步至已配对或批准的设备。旧记录和身份材料会迁移为本机密文。\n\n本机保护不能抵御系统或应用进程已失陷的情形。不能保证识别全部密码、验证码等敏感信息，复制前请暂停或退出。\n\n局域网无需云端账号；美国云端另行征求单独同意。锁屏暂停解密和同步，确认系统解锁后自动重新握手，不另设软件密码。\n";textSize=15f})
        panel.addView(android.widget.Button(this).apply{text="阅读完整隐私政策";setOnClickListener{LegalGate.show(this@PrivacyConsentActivity,"PRIVACY.md","ClipMesh 隐私政策")}})
        val choice=CheckBox(this).apply{text="我已阅读隐私政策，同意上述必要数据处理"};panel.addView(choice)
        val agree=android.widget.Button(this).apply{text="同意并启用";isEnabled=false;setOnClickListener{
            LegalGate.acceptLocal(this@PrivacyConsentActivity)
            @Suppress("DEPRECATION") val original=intent.getParcelableExtra<Intent>("original")
            val next=(original?:Intent()).setClass(this@PrivacyConsentActivity,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(next);finish()
        }};choice.setOnCheckedChangeListener{_,checked->agree.isEnabled=checked};panel.addView(agree)
        panel.addView(android.widget.Button(this).apply{text="不同意并退出";setOnClickListener{finishAffinity()}})
        setContentView(ScrollView(this).apply{addView(panel)})
    }
}
