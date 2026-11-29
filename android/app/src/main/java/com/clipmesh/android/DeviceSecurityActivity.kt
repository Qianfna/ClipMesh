package com.clipmesh.android

import android.os.Bundle
import android.app.AlertDialog
import android.widget.TextView

class DeviceSecurityActivity : MobileActivity(){
    override fun onCreate(state: Bundle?){super.onCreate(state);draw()}
    override fun onResume(){super.onResume();draw()}
    private fun button(title: String,action: ()->Unit)=ui.button(title,false,action)
    private fun draw(){
        val content=ui.column();ui.heading(content,"设备安全","本机加密 · 独立安全会话 · 锁屏暂停")
        if(DeviceSecurity.locked(this)){content.addView(TextView(this).apply{text="请先解锁手机。锁屏期间 ClipMesh 不进行解密和同步。"});showPage("settings",content);return}
        val trust=PeerTrust.get(filesDir)
        val own=java.util.Base64.getEncoder().encodeToString(AndroidIdentity.keyPair(this).publicKey.encoded)
        ui.caption(content,"本机身份校验码："+PeerTrust.fingerprint(own))
        ui.caption(content,"首次连接时，在电脑上逐字核对此码。手机锁屏后断开同步，解锁后重新握手；不额外设置软件密码。")
        trust.pending?.let{(id,key)->
            ui.caption(content,"待核对设备：$id\n对端身份校验码：${PeerTrust.fingerprint(key)}")
            content.addView(button("核对一致，允许此设备"){
                AlertDialog.Builder(this).setTitle("确认设备身份").setMessage("另一台设备上显示的本机校验码必须是：\n${PeerTrust.fingerprint(key)}")
                    .setNegativeButton("取消",null).setPositiveButton("一致并允许"){_,_->trust.pin(id,key);ConnectionSettings.connect(this);draw()}.show()
            })
        }
        trust.all().forEach{(id,pin)->
            ui.caption(content,"$id · ${PeerTrust.fingerprint(pin.key)}"+if(pin.blocked)" · 已禁止" else " · 已固定身份")
            if(!pin.blocked)content.addView(button("禁止此设备并重新建立会话"){trust.block(id);ConnectionSettings.connect(this);draw()})
        }
        content.addView(button("返回"){finish()});showPage("settings",content)
    }
}
