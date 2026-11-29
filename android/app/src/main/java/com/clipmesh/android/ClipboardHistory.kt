package com.clipmesh.android

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class HistoryClip(val id: String, val createdAt: Long, val kind: String,
    val mime: String, val bytes: Long, val direction: String, val preview: String)

/** Separate from the outbox: acknowledging a send must not discard copyable history. */
internal class ClipboardHistory(private val files: File, private val maxCount: Int = 100,
    private val maxBytes: Long = MobileLimits.QUEUE_BYTES) {
    companion object { private val lock = Any() }
    private val directory = File(files, "history-v1")
    private val index = File(directory, "index.json")
    init { require(maxCount > 0 && maxBytes > 0) }
    private fun key(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun payload(item: HistoryClip) = File(directory, key(item.id) + ".blob")
    private fun ready() {
        if (File(files, LocalRecords.CLEAR_MARKER).exists()) throw IOException("Local records are being cleared")
        check(directory.mkdirs() || directory.isDirectory)
    }
    private fun load(): List<HistoryClip> {
        if (!index.exists()) return emptyList()
        val rows = JSONArray(index.readText())
        return (0 until rows.length()).map { i -> rows.getJSONObject(i).let {
            HistoryClip(it.getString("id"), it.getLong("createdAt"), it.getString("kind"),
                it.getString("mime"), it.getLong("bytes"), it.getString("direction"), it.getString("preview"))
        } }
    }
    private fun save(items: List<HistoryClip>) {
        val rows = JSONArray()
        items.forEach { rows.put(JSONObject().put("id", it.id).put("createdAt", it.createdAt)
            .put("kind", it.kind).put("mime", it.mime).put("bytes", it.bytes)
            .put("direction", it.direction).put("preview", it.preview)) }
        val temporary = File(directory, "index.tmp")
        temporary.writeText(rows.toString())
        Files.move(temporary.toPath(), index.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    fun append(id: String, createdAt: Long, kind: String, mime: String, direction: String, data: ByteArray) = synchronized(lock) {
        ready()
        require(kind in listOf("text", "image") && direction in listOf("sent", "received"))
        val limit = if (kind == "text") MobileLimits.TEXT_BYTES else MobileLimits.RECEIVED_IMAGE_BYTES
        if (data.isEmpty() || data.size > limit || data.size > maxBytes) throw PayloadTooLarge()
        val previous = load()
        if (previous.any { it.id == id }) return@synchronized
        val clip = HistoryClip(id, createdAt, kind, mime, data.size.toLong(), direction,
            if (kind == "text") String(data, 0, minOf(data.size, 768), Charsets.UTF_8).take(180) else "图片")
        val temporary = File(directory, key(id) + ".tmp")
        temporary.writeBytes(data)
        Files.move(temporary.toPath(), payload(clip).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        val retained = (previous + clip).sortedBy { it.createdAt }.toMutableList()
        var size = retained.sumOf { it.bytes }
        while (retained.size > maxCount || size > maxBytes) size -= retained.removeAt(0).bytes
        try { save(retained) } catch (error: Exception) { payload(clip).delete(); throw error }
        val keys = retained.map { payload(it).name }.toSet()
        directory.listFiles()?.filter { it.extension in listOf("blob", "tmp") && it.name !in keys }?.forEach { it.delete() }
    }
    fun list(): List<HistoryClip> = synchronized(lock) {
        ready(); load().sortedByDescending { it.createdAt }
    }
    fun read(item: HistoryClip): ByteArray = synchronized(lock) {
        ready()
        val current = load().firstOrNull { it.id == item.id } ?: throw IOException("History item expired")
        val file = payload(current)
        val limit = if (current.kind == "text") MobileLimits.TEXT_BYTES else MobileLimits.RECEIVED_IMAGE_BYTES
        if (!file.isFile || file.length() != current.bytes || current.bytes > limit) throw IOException("History payload unavailable")
        file.readBytes()
    }
    fun clear() = synchronized(lock) {
        if (!directory.exists()) return@synchronized
        save(emptyList())
        directory.listFiles()?.filter { it.extension in listOf("blob", "tmp") }?.forEach {
            if (!it.delete()) throw IOException("Unable to remove history payload")
        }
    }
}
