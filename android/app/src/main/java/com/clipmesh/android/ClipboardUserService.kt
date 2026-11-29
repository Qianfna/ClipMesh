package com.clipmesh.android

import android.content.ClipData
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.ParcelFileDescriptor
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Exists only inside the explicitly authorized Shizuku user-service process. */
class ClipboardUserService(private val context: Context) : IClipboardBridge.Stub() {
    private var ownerUid = -1
    private var userId = 0
    private var callback: IClipboardCallback? = null
    private var clipboard: Any? = null
    private var listener: Any? = null
    private var lastImage: Uri? = null
    private val listenerType by lazy { Class.forName("android.content.IOnPrimaryClipChangedListener") }
    private val clipboardType by lazy { Class.forName("android.content.IClipboard") }
    private val death = IBinder.DeathRecipient { destroy() }
    private val listenerBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == FIRST_CALL_TRANSACTION) {
                data.enforceInterface("android.content.IOnPrimaryClipChangedListener")
                runCatching { callback?.onChanged() }; return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    override fun start(value: IClipboardCallback, requestedUserId: Int) {
        val uid = Binder.getCallingUid()
        require(requestedUserId == uid / 100000 && (ownerUid == -1 || ownerUid == uid))
        ownerUid = uid; userId = requestedUserId
        privileged {
            stopInternal()
            val manager = Class.forName("android.os.ServiceManager")
            val service = manager.getMethod("getService", String::class.java).invoke(null, "clipboard") as IBinder
            clipboard = Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, service)
            callback = value; value.asBinder().linkToDeath(death, 0)
            listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> listenerBinder
                    "toString" -> "ClipMesh authorized clipboard listener"
                    "hashCode" -> System.identityHashCode(listenerBinder)
                    "equals" -> false
                    else -> null
                }
            }
            listenerBinder.attachInterface(listener as IInterface, "android.content.IOnPrimaryClipChangedListener")
            call("addPrimaryClipChangedListener")
        }
    }

    override fun getClip(): ClipData? {
        requireOwner()
        return privileged { (call("getPrimaryClip") as? ClipData)?.also { lastImage = if (it.itemCount > 0) it.getItemAt(0).uri else null } }
    }
    override fun openImage(uri: Uri): ParcelFileDescriptor? {
        requireOwner(); require(uri == lastImage && uri.scheme == "content")
        return privileged { context.createPackageContext("com.android.shell", 0).contentResolver.openFileDescriptor(uri, "r") }
    }
    override fun getMime(uri: Uri): String? {
        requireOwner(); require(uri == lastImage && uri.scheme == "content")
        return privileged { context.createPackageContext("com.android.shell", 0).contentResolver.getType(uri) }
    }
    private fun call(name: String): Any? {
        val method = clipboardType.methods.singleOrNull { it.name == name }
            ?: throw UnsupportedOperationException("Clipboard API signature is unsupported")
        return method.invoke(clipboard, *arguments(method))
    }
    private fun arguments(method: Method): Array<Any?> {
        var strings = 0; var integers = 0
        return method.parameterTypes.map { type -> when {
            type == listenerType -> listener
            type == String::class.java -> if (strings++ == 0) "com.android.shell" else null
            type == Int::class.javaPrimitiveType -> if (integers++ == 0) userId else 0
            else -> throw UnsupportedOperationException("Clipboard API parameter is unsupported")
        } }.toTypedArray()
    }
    override fun stop() { requireOwner(); privileged { stopInternal() } }
    private fun stopInternal() {
        if (clipboard != null && listener != null) runCatching { call("removePrimaryClipChangedListener") }
        callback?.asBinder()?.unlinkToDeath(death, 0)
        callback = null; listener = null; clipboard = null; lastImage = null
    }
    private fun requireOwner() { check(Binder.getCallingUid() == ownerUid) { "Clipboard bridge is not available to this caller" } }
    private inline fun <T> privileged(block: () -> T): T {
        val identity = Binder.clearCallingIdentity()
        return try { block() } finally { Binder.restoreCallingIdentity(identity) }
    }
    override fun destroy() {
        val caller = Binder.getCallingUid()
        check(caller == ownerUid || caller == 2000 || caller == 0)
        runCatching { privileged { stopInternal() } }; kotlin.system.exitProcess(0)
    }
}
