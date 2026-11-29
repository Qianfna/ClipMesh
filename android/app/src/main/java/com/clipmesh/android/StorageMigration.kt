package com.clipmesh.android

import android.content.Context
import java.io.File

internal object StorageMigration {
    fun run(context: Context){
        DeviceSecurity.requireUnlocked(context)
        val prefs=SecurePrefs.get(context)
        for(key in SecureStorage.strings)if(prefs.contains(key))prefs.getString(key,null)
        if(prefs.contains("cloud_since"))prefs.getLong("cloud_since",0L)
        for(file in knownFiles(context)){DeviceSecurity.requireUnlocked(context);val bytes=ProtectedFiles.read(file);bytes.fill(0)}
    }
    fun knownFiles(context: Context): List<File> {
        val files=context.filesDir
        val targets=mutableListOf<File>()
        for(name in listOf("pending.jsonl","received-index.json","received-index.json.tmp"))File(files,name).takeIf{it.isFile}?.let{targets.add(it)}
        files.listFiles()?.filter{it.isFile&&it.name.startsWith("pending-")&&it.extension=="bin"}?.let{targets.addAll(it)}
        for(folder in listOf(File(files,"history-v1"),File(files,"pending-v2"))){
            if(folder.isDirectory)folder.walkTopDown().filter{it.isFile&&it.extension in setOf("json","bin","blob","tmp")}.forEach{targets.add(it)}
        }
        File(context.cacheDir,"received").listFiles()?.filter{it.isFile&&it.name.startsWith("clipmesh-")&&it.extension in setOf("png","jpg","webp","gif","bmp")}?.let{targets.addAll(it)}
        return targets.distinctBy{it.canonicalPath}
    }
}
