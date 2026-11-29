package com.clipmesh.android

import android.content.ClipData
import android.os.IBinder
import android.os.Looper
import android.os.Process

/** Explicit, single synthetic clipboard write for an authorized ADB test. No app UI/export. */
object ClipboardProbeMain {
    @JvmStatic fun main(args: Array<String>) {
        try {
            // This is diagnostic code launched only by the user's ADB identity, never
            // an application-side way to acquire permission or execute arbitrary input.
            check(Process.myUid() % 100000 == 2000 || Process.myUid() == 0)
            require(args.size == 2)
            val user = args[0].toInt().also { require(it >= 0) }
            val synthetic = args[1].also { require(it.matches(Regex("CMTEST-[a-f0-9]{16}"))) }
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
            val activityThread = Class.forName("android.app.ActivityThread")
            activityThread.getMethod("systemMain").invoke(null)
            val manager = Class.forName("android.os.ServiceManager")
            val service = manager.getMethod("getService", String::class.java).invoke(null, "clipboard") as IBinder
            val clipboard = Class.forName("android.content.IClipboard\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, service)
            val method = Class.forName("android.content.IClipboard").methods.single { it.name == "setPrimaryClip" }
            var strings = 0; var integers = 0
            val params = method.parameterTypes.map { type -> when {
                type == ClipData::class.java -> ClipData.newPlainText("ClipMesh verification", synthetic)
                type == String::class.java -> if (strings++ == 0) "com.android.shell" else null
                type == Int::class.javaPrimitiveType -> if (integers++ == 0) user else 0
                else -> throw UnsupportedOperationException("Unsupported clipboard write parameter")
            } }.toTypedArray()
            method.invoke(clipboard, *params)
            println("CLIPMESH_SYNTHETIC_WRITE_OK")
            kotlin.system.exitProcess(0)
        } catch (error: Throwable) {
            var cause = error
            repeat(4) { cause = cause.cause ?: cause }
            System.err.println("CLIPMESH_SYNTHETIC_WRITE_FAILED type=" + cause.javaClass.name)
            kotlin.system.exitProcess(1)
        }
    }
}
