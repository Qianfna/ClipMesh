package com.clipmesh.android

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal object MobileLimits {
    const val TEXT_BYTES = 5 * 1024 * 1024
    // OkHttp's outgoing WebSocket queue is 16 MiB; leave room for base64 and JSON.
    const val SHARE_IMAGE_BYTES = 10 * 1024 * 1024
    const val RECEIVED_IMAGE_BYTES = 20 * 1024 * 1024
    const val WIRE_BYTES = 28 * 1024 * 1024
    const val QUEUE_BYTES = 32L * 1024 * 1024
    const val QUEUE_COUNT = 128
    fun outgoingLimit(kind: String) = when (kind) {
        "text" -> TEXT_BYTES
        "image" -> SHARE_IMAGE_BYTES
        else -> throw IllegalArgumentException("Unsupported clipboard type")
    }
}

internal class PayloadTooLarge : IOException("Clipboard item exceeds the mobile size limit")

internal data class PendingClip(val id: String, val createdAt: Long, val kind: String,
    val mimeType: String, val bytes: Long)

// Pure file/metadata storage, shared by Android and JVM tests. Never retains payload byte arrays.
internal class ClipQueue(private val directory: File,
    private val maxCount: Int = MobileLimits.QUEUE_COUNT,
    private val maxBytes: Long = MobileLimits.QUEUE_BYTES,
    private val clearMarker: File? = null) {
    private val payloads = File(directory, "payloads")
    private val index = File(directory, "index.json")
    private var items: List<PendingClip>

    init {
        require(maxCount > 0 && maxBytes > 0)
        check(payloads.mkdirs() || payloads.isDirectory)
        items = load()
        val bounded = trim(items)
        if (bounded != items) { save(bounded); items = bounded }
        val referenced = items.map { it.id + ".bin" }.toSet()
        payloads.listFiles()?.forEach {
            if ((it.extension == "bin" || it.extension == "tmp") && it.name !in referenced) it.delete()
        }
    }

    @Synchronized fun pending(): List<PendingClip> = items.toList()

    @Synchronized fun enqueue(input: InputStream, kind: String, mime: String,
        id: String = UUID.randomUUID().toString(), createdAt: Long = System.currentTimeMillis()): PendingClip {
        requireReady()
        require(validId(id))
        items.firstOrNull { it.id == id }?.let { return it }
        val limit = minOf(MobileLimits.outgoingLimit(kind).toLong(), maxBytes)
        val temporary = File(payloads, "$id.tmp")
        val target = payload(id)
        try {
            var total = 0L
            temporary.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > limit) throw PayloadTooLarge()
                    output.write(buffer, 0, count)
                }
            }
            if (total == 0L) throw IOException("Empty clipboard item")
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            val row = PendingClip(id, createdAt, kind, mime, total)
            val updated = trim(items + row)
            save(updated)
            val removed = items.filter { old -> updated.none { it.id == old.id } }
            items = updated
            removed.forEach { payload(it.id).delete() }
            return row
        } catch (failure: Exception) {
            temporary.delete()
            if (items.none { it.id == id }) target.delete()
            throw failure
        }
    }

    @Synchronized fun read(item: PendingClip): ByteArray {
        requireReady()
        val file = payload(item.id)
        if (file.length() != item.bytes || item.bytes > MobileLimits.outgoingLimit(item.kind))
            throw IOException("Pending payload size changed")
        return file.readBytes()
    }

    @Synchronized fun remove(id: String) {
        requireReady()
        val updated = items.filterNot { it.id == id }
        if (updated.size == items.size) return
        save(updated)
        items = updated
        payload(id).delete()
    }

    @Synchronized fun clear() {
        // Commit an empty queue before deleting payloads, so interrupted cleanup
        // cannot resurrect old items or schedule them for sending after restart.
        save(emptyList())
        items = emptyList()
        payloads.listFiles()?.forEach { file ->
            if (file.extension in listOf("bin", "tmp") && validId(file.nameWithoutExtension) &&
                !file.delete() && file.exists()) throw IOException("Unable to remove pending payload")
        }
    }

    private fun requireReady() {
        if (clearMarker?.exists() == true) throw IOException("Record clearing must finish first")
    }

    private fun trim(rows: List<PendingClip>): List<PendingClip> {
        var total = rows.sumOf { it.bytes }
        var first = 0
        while (rows.size - first > maxCount || total > maxBytes) total -= rows[first++].bytes
        return rows.drop(first)
    }

    private fun load(): List<PendingClip> {
        if (!index.exists()) return emptyList()
        if (index.length() > 1024 * 1024) throw IOException("Queue index exceeds metadata budget")
        val array = JSONArray(index.readText())
        return (0 until array.length()).map { n ->
            val row = array.getJSONObject(n)
            PendingClip(row.getString("id"), row.getLong("createdAt"), row.getString("kind"),
                row.getString("mimeType"), row.getLong("bytes"))
        }.onEach {
            if (!validId(it.id) || it.bytes <= 0 || it.bytes > MobileLimits.outgoingLimit(it.kind))
                throw IOException("Invalid queue metadata")
        }.filter { payload(it.id).isFile && payload(it.id).length() == it.bytes }
    }

    private fun save(rows: List<PendingClip>) {
        val array = JSONArray()
        rows.forEach { array.put(JSONObject().put("id", it.id).put("createdAt", it.createdAt)
            .put("kind", it.kind).put("mimeType", it.mimeType).put("bytes", it.bytes)) }
        val temporary = File(directory, "index.json.tmp")
        temporary.writeText(array.toString())
        Files.move(temporary.toPath(), index.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun payload(id: String): File {
        require(validId(id))
        return File(payloads, "$id.bin")
    }

    private fun validId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
}
