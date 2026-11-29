package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

class ClipQueueTest {
    @org.junit.Before fun protectFixtures() { ProtectedFiles.install(temporary.root,StorageCipher(ByteArray(32){it.toByte()})) }

    @get:Rule val temporary = TemporaryFolder()

    @Test fun countBudgetRetainsNewestAndRemovesPayloads() {
        val directory = temporary.newFolder()
        val queue = ClipQueue(directory, maxCount = 3)
        repeat(5) { queue.enqueue(ByteArrayInputStream("text-$it".toByteArray()), "text", "text/plain") }
        assertEquals(3, queue.pending().size)
        assertEquals("text-2", String(queue.read(queue.pending().first())))
        assertEquals(3, File(directory, "payloads").listFiles()!!.size)
    }

    @Test fun byteBudgetAndRestartPreserveOnlyBoundedItems() {
        val directory = temporary.newFolder()
        val queue = ClipQueue(directory, maxBytes = 15)
        repeat(4) { queue.enqueue(ByteArrayInputStream(ByteArray(7) { it.toByte() }), "image", "image/png") }
        val restarted = ClipQueue(directory, maxBytes = 15)
        assertEquals(2, restarted.pending().size)
        assertEquals(14L, restarted.pending().sumOf { it.bytes })
        assertEquals(2, File(directory, "payloads").listFiles()!!.size)
    }

    @Test fun rejectedOversizeInputLeavesNoPartialPayload() {
        val directory = temporary.newFolder()
        val queue = ClipQueue(directory, maxBytes = 10)
        try {
            queue.enqueue(ByteArrayInputStream(ByteArray(11)), "image", "image/png")
            fail("Oversize input was accepted")
        } catch (_: PayloadTooLarge) { }
        assertTrue(queue.pending().isEmpty())
        assertEquals(0, File(directory, "payloads").listFiles()!!.size)
    }

    @Test fun stableIdIsIdempotentAndRemovingDeletesPayload() {
        val directory = temporary.newFolder()
        val queue = ClipQueue(directory)
        val id = UUID.randomUUID().toString()
        repeat(2) { queue.enqueue(ByteArrayInputStream("one".toByteArray()), "text", "text/plain", id) }
        assertEquals(1, queue.pending().size)
        queue.remove(id)
        assertTrue(ClipQueue(directory).pending().isEmpty())
        assertEquals(0, File(directory, "payloads").listFiles()!!.size)
    }

    @Test fun corruptedIndexIsPreservedAndReported() {
        val directory = temporary.newFolder()
        File(directory, "index.json").writeText("{broken}")
        try { ClipQueue(directory); fail("Corrupt index was hidden") } catch (_: SecurityException) { }
        assertEquals("{broken}", File(directory, "index.json").readText())
    }

    @Test fun metadataContainsNoPayloadAndOrphansAreReclaimed() {
        val directory = temporary.newFolder()
        val queue = ClipQueue(directory)
        queue.enqueue(ByteArrayInputStream(ByteArray(64 * 1024)), "image", "image/png")
        assertTrue(File(directory, "index.json").length() < 1024)
        File(directory, "payloads/${UUID.randomUUID()}.tmp").writeBytes(ByteArray(10))
        ClipQueue(directory)
        assertEquals(1, File(directory, "payloads").listFiles()!!.size)
    }
}
