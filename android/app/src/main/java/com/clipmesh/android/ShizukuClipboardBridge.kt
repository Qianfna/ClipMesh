package com.clipmesh.android

import android.content.ClipData
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Proxy

/** Official Shizuku binder forwarding avoids the OEM UserService process bootstrap.
 * It remains subject to live Shizuku authorization; this compatibility path is text-only.
 */
internal class ShizukuClipboardBridge(private val context: Context) : IClipboardBridge.Stub() {
    private val clipboardType = Class.forName("android.content.IClipboard")
    private val listenerType = Class.forName("android.content.IOnPrimaryClipChangedListener")
    private var clipboard: Any? = null
    private var listener: Any? = null
    private var callback: IClipboardCallback? = null
    private var userId = 0
    private val changedBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == FIRST_CALL_TRANSACTION) {
                data.enforceInterface("android.content.IOnPrimaryClipChangedListener")
                runCatching { callback?.onChanged() }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    override fun startShell(value: IClipboardCallback, requestedUserId: Int, port: Int, secret: String) {
        throw UnsupportedOperationException("Delegation requires the owned user service")
    }

    override fun start(value: IClipboardCallback, requestedUserId: Int) {
        requireOwner()
        require(requestedUserId == Process.myUid() / 100000)
        stop(); userId = requestedUserId
        check(hiddenAccess)
        val service = checkNotNull(SystemServiceHelper.getSystemService("clipboard"))
        clipboard = Class.forName("android.content.IClipboard\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(service))
        callback = value
        listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { _, method, _ ->
            when (method.name) {
                "asBinder" -> changedBinder
                "toString" -> "ClipMesh Shizuku clipboard listener"
                "hashCode" -> System.identityHashCode(changedBinder)
                "equals" -> false
                else -> null
            }
        }
        changedBinder.attachInterface(listener as IInterface, "android.content.IOnPrimaryClipChangedListener")
        try { call("addPrimaryClipChangedListener") } catch (error: Exception) { stop(); throw error }
    }

    override fun getClip(): ClipData? {
        requireOwner()
        val clip = call("getPrimaryClip") as? ClipData ?: return null
        // URI access from a shell service cannot be transferred to this app by guessing
        // permissions. Keep this fallback within the requested text synchronization scope.
        return clip.takeIf { it.itemCount == 0 || it.getItemAt(0).uri == null }
    }
    override fun openImage(uri: Uri): ParcelFileDescriptor? { requireOwner(); return null }
    override fun getMime(uri: Uri): String? { requireOwner(); return null }
    override fun stop() {
        check(Binder.getCallingUid() == Process.myUid())
        if (clipboard != null && listener != null) runCatching { call("removePrimaryClipChangedListener") }
        clipboard = null; listener = null; callback = null
    }
    override fun destroy() { stop() }
    private fun requireOwner() {
        check(Binder.getCallingUid() == Process.myUid())
        check(BackgroundClipboard.authorization(context).canBind)
    }
    private fun call(name: String): Any? {
        requireOwner()
        val method = clipboardType.methods.singleOrNull { it.name == name }
            ?: throw UnsupportedOperationException("Unsupported clipboard API")
        var strings = 0; var integers = 0
        val args = method.parameterTypes.map { type -> when {
            type == listenerType -> listener
            type == String::class.java -> if (strings++ == 0) "com.android.shell" else null
            type == Int::class.javaPrimitiveType -> if (integers++ == 0) userId else 0
            else -> throw UnsupportedOperationException("Unsupported clipboard parameter")
        } }.toTypedArray()
        return method.invoke(clipboard, *args)
    }
    companion object {
        // One narrow exemption update per process; no global Android setting changes.
        private val hiddenAccess by lazy { HiddenApiBypass.addHiddenApiExemptions("Landroid/content/IClipboard;",
            "Landroid/content/IClipboard\$Stub;", "Landroid/content/IOnPrimaryClipChangedListener;",
            "Landroid/os/ServiceManager;") }
    }
}
