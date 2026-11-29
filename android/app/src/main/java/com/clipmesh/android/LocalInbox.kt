package com.clipmesh.android

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal object LocalInbox {
    private var sharedQueue: ClipQueue? = null
    private var sharedRoot: String? = null
    @Synchronized fun release(){sharedQueue=null;sharedRoot=null}
    @Synchronized fun open(context: Context): ClipQueue {
        DeviceSecurity.requireUnlocked(context)
        val root = context.filesDir.canonicalPath
        val clearMarker = File(context.filesDir, LocalRecords.CLEAR_MARKER)
        if (sharedRoot == root) sharedQueue?.let {
            if (clearMarker.exists()) LocalRecords(context.filesDir, context.cacheDir).clear(it)
            return it
        }
        StorageMigration.run(context)
        val queue = ClipQueue(File(context.filesDir, "pending-v2"), clearMarker = clearMarker)
        if (clearMarker.exists()) LocalRecords(context.filesDir, context.cacheDir).clear(queue)
        val marker = File(context.filesDir, "pending-v2-imported")
        if (!marker.exists()) {
            val legacy = File(context.filesDir, "pending.jsonl")
            if (legacy.exists()) ProtectedFiles.text(legacy).lineSequence().let { lines -> lines.filter { it.isNotBlank() }.forEach { line ->
                val row = JSONObject(line)
                val kind = row.getString("kind")
                val value = row.getString("payload")
                val id = UUID.nameUUIDFromBytes(line.toByteArray()).toString()
                val createdAt = row.optLong("createdAt", System.currentTimeMillis())
                if (kind == "text") value.byteInputStream().use { queue.enqueue(it, kind, "text/plain;charset=utf-8", id, createdAt) }
                else {
                    val file = File(value).canonicalFile
                    if (file.parentFile != context.filesDir.canonicalFile || !file.name.startsWith("pending-") || !file.name.endsWith(".bin"))
                        throw IOException("Invalid legacy payload location")
                    if (file.exists()) ProtectedFiles.read(file).inputStream().use { queue.enqueue(it, kind, "image/png", id, createdAt) }
                }
            } }
            marker.writeText("Legacy sources retained for recovery.")
        }
        val historyMarker = File(context.filesDir, "history-v1-imported")
        if (!historyMarker.exists()) {
            val migrated = runCatching {
                val history = ClipboardHistory(context.filesDir)
                queue.pending().takeLast(100).forEach { item ->
                    history.append(item.id, item.createdAt, item.kind, item.mimeType, "sent", queue.read(item))
                }
                historyMarker.writeText("Existing outbox imported; received metadata has no recoverable payload.")
            }
            if (migrated.isSuccess) notifyHistory(context)
        }
        sharedRoot = root; sharedQueue = queue
        return queue
    }

    @Synchronized fun append(context: Context, queue: ClipQueue, text: String?, uri: Uri?): PendingClip? = (when {
        uri != null -> {
            val mime = context.contentResolver.getType(uri) ?: "image/png"
            if (!mime.startsWith("image/")) throw IOException("Only text and images can be shared")
            context.contentResolver.openInputStream(uri)?.use { queue.enqueue(it, "image", mime) }
                ?: throw IOException("Unable to read shared image")
        }
        text != null -> text.byteInputStream().use { queue.enqueue(it, "text", "text/plain;charset=utf-8") }
        else -> null
    }).also { item -> if (item != null) rememberSent(context, queue, item) }

    fun rememberSent(context: Context, queue: ClipQueue, item: PendingClip) {
        // A history-disk failure must not turn an accepted queue item into a failed send.
        runCatching { ClipboardHistory(context.filesDir).append(item.id, item.createdAt, item.kind,
            item.mimeType, "sent", queue.read(item)) }
        notifyHistory(context)
    }

    fun notifyHistory(context: Context) {
        SecurePrefs.get(context).edit()
            .putLong("history_revision", System.nanoTime()).apply()
    }

    @Synchronized fun appendRemote(context: Context, envelope: JSONObject, plain: ByteArray, mime: String) {
        if (File(context.filesDir, LocalRecords.CLEAR_MARKER).exists()) open(context)
        LocalRecords(context.filesDir, context.cacheDir).appendReceived(envelope, plain.size)
        runCatching { ClipboardHistory(context.filesDir).append(envelope.getString("id"),
            envelope.getLong("createdAt"), envelope.getString("kind"), mime, "received", plain) }
        notifyHistory(context)
    }

    @Synchronized fun clearRecords(context: Context) {
        LocalRecords(context.filesDir, context.cacheDir).clear(open(context))
        notifyHistory(context)
    }

    @Synchronized fun imageFile(context: Context, plain: ByteArray, mime: String): File {
        val directory = File(context.cacheDir, "received").apply { mkdirs() }
        val extension = when (mime.substringBefore(';')) {
            "image/jpeg" -> ".jpg"; "image/webp" -> ".webp"; "image/gif" -> ".gif"; "image/bmp" -> ".bmp"; else -> ".png"
        }
        val file = File.createTempFile("clipmesh-", extension, directory)
        ProtectedFiles.write(file,plain)
        val files = directory.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        var total = file.length()
        var count = 1
        files.filter { it != file }.forEach {
            if (count >= 20 || total + it.length() > MobileLimits.QUEUE_BYTES) it.delete()
            else { total += it.length(); count++ }
        }
        return file
    }
}
