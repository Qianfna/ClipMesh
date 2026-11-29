package com.clipmesh.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalRecordsTest {
    @org.junit.Before fun protectFixtures() { ProtectedFiles.install(temporary.root,StorageCipher(ByteArray(32){it.toByte()})) }

    @get:Rule val temporary = TemporaryFolder()

    @Test fun clearDeletesRecordsAndPayloadsButPreservesPairingAndOtherFiles() {
        val files = temporary.newFolder("files"); val cache = temporary.newFolder("cache")
        val queue = ClipQueue(File(files, "pending-v2"))
        queue.enqueue("test-pending".byteInputStream(), "text", "text/plain")
        val records = LocalRecords(files, cache)
        records.appendReceived(JSONObject().put("id", "test-id").put("createdAt", 1).put("kind", "text"), 3)
        File(files, "pending.jsonl").writeText("legacy-test-record")
        File(files, "pending-old.bin").writeText("legacy-test-image")
        File(files, "identity.keep").writeText("test-key-placeholder")
        File(files, "pairing.keep").writeText("test-pairing")
        val images = File(cache, "received").apply { mkdirs() }
        File(images, "clipmesh-test.png").writeBytes(byteArrayOf(1))
        File(images, "unrelated.keep").writeText("keep")
        records.clear(queue)
        assertTrue(queue.pending().isEmpty())
        assertEquals(0, ClipQueue(File(files, "pending-v2")).pending().size)
        assertEquals(0, File(files, "pending-v2/payloads").listFiles()!!.size)
        assertEquals(0, ProtectedFiles.array(File(files,"received-index.json")).length())
        assertFalse(File(files, "pending.jsonl").exists()); assertFalse(File(files, "pending-old.bin").exists())
        assertFalse(File(images, "clipmesh-test.png").exists())
        assertEquals("keep", File(images, "unrelated.keep").readText())
        assertEquals("test-key-placeholder", File(files, "identity.keep").readText())
        assertEquals("test-pairing", File(files, "pairing.keep").readText())
        assertTrue(File(files, "pending-v2-imported").exists())
        assertFalse(File(files, LocalRecords.CLEAR_MARKER).exists())
    }

    @Test fun clearIsIdempotentAndAllowsNewRecords() {
        val files = temporary.newFolder(); val cache = temporary.newFolder()
        val queue = ClipQueue(File(files, "pending-v2")); val records = LocalRecords(files, cache)
        records.clear(queue); records.clear(queue)
        queue.enqueue("new-record".byteInputStream(), "text", "text/plain")
        assertEquals(1, queue.pending().size)
        records.appendReceived(JSONObject().put("id", "new").put("createdAt", 2).put("kind", "image"), 1)
        assertEquals(1, ProtectedFiles.array(File(files,"received-index.json")).length())
    }

    @Test fun interruptedClearBlocksOldQueueUntilRetried() {
        val files = temporary.newFolder(); val cache = temporary.newFolder()
        val marker = File(files, LocalRecords.CLEAR_MARKER)
        val queue = ClipQueue(File(files, "pending-v2"), clearMarker = marker)
        val old = queue.enqueue("old".byteInputStream(), "text", "text/plain")
        marker.writeText("clear-local-records-v1")
        try { queue.read(old); fail("Old payload was readable during clear") } catch (_: java.io.IOException) { }
        try { queue.enqueue("new".byteInputStream(), "text", "text/plain"); fail("Capture raced clear") } catch (_: java.io.IOException) { }
        LocalRecords(files, cache).clear(queue)
        assertTrue(queue.pending().isEmpty()); assertFalse(marker.exists())
    }
}
