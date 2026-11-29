package com.clipmesh.android

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/** Keeps received image cache encrypted. Granted recipients get a read-only decrypted pipe only while unlocked. */
class SecureFileProvider : FileProvider() {
    override fun openFile(uri: Uri,mode: String): ParcelFileDescriptor {
        val app=context?:throw FileNotFoundException();if(!LegalGate.hasLocal(app))throw FileNotFoundException("请先阅读并选择隐私政策");DeviceSecurity.requireUnlocked(app)
        if(mode!="r")throw FileNotFoundException("Read-only clipboard content")
        val name=uri.lastPathSegment?:throw FileNotFoundException()
        if(!name.matches(Regex("clipmesh-[A-Za-z0-9_-]+\\.(png|jpg|webp|gif|bmp)")))throw FileNotFoundException()
        val directory=File(app.cacheDir,"received").canonicalFile;val file=File(directory,name).canonicalFile
        if(file.parentFile!=directory)throw FileNotFoundException()
        val data=ProtectedFiles.read(file);val pipe=ParcelFileDescriptor.createPipe()
        Thread({try{ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use {output->
            var position=0;while(position<data.size){DeviceSecurity.requireUnlocked(app);if(!LegalGate.hasLocal(app))throw SecurityException("隐私同意已撤回");val count=minOf(16384,data.size-position);output.write(data,position,count);position+=count}
        }}catch(_: java.io.IOException){}catch(_: SecurityException){}finally{data.fill(0)}},"ClipMesh-Image").apply{isDaemon=true;start()}
        return pipe[0]
    }
}
