package com.clipmesh.android

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Record-only file operations; pairing credentials and identity files are never touched. */
internal class LocalRecords(private val files: File, private val cache: File) {
    companion object { const val CLEAR_MARKER = "clear-records.pending" }
    fun appendReceived(envelope: JSONObject, bytes: Int) {
        val file = File(files, "received-index.json")
        val rows = if (file.exists()) JSONArray(file.readText()) else JSONArray()
        val row = JSONObject().put("id", envelope.getString("id")).put("createdAt", envelope.getLong("createdAt"))
            .put("kind", envelope.getString("kind")).put("bytes", bytes)
        val result = JSONArray()
        for (i in maxOf(0, rows.length() - 99) until rows.length()) result.put(rows.getJSONObject(i))
        result.put(row)
        writeReceived(result)
    }

    fun clear(queue: ClipQueue) {
        File(files, CLEAR_MARKER).writeText("clear-local-records-v1")
        queue.clear()
        ClipboardHistory(files).clear()
        File(files, "pending-v2-imported").writeText("Local records explicitly cleared.")
        writeReceived(JSONArray())
        delete(File(files, "pending.jsonl"))
        files.listFiles()?.filter { it.name.startsWith("pending-") && it.name.endsWith(".bin") && it.isFile }
            ?.forEach { delete(it) }
        File(cache, "received").listFiles()?.filter {
            it.isFile && it.name.startsWith("clipmesh-") && it.extension in listOf("png", "jpg", "webp", "gif", "bmp")
        }?.forEach { delete(it) }
        delete(File(files, CLEAR_MARKER))
    }

    private fun writeReceived(rows: JSONArray) {
        val temporary = File(files, "received-index.json.tmp")
        temporary.writeText(rows.toString())
        Files.move(temporary.toPath(), File(files, "received-index.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun delete(file: File) {
        if (file.exists() && !file.delete()) throw IOException("Unable to remove local record file")
    }
}
