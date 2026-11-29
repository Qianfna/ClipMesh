package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ClipboardHistoryTest {
    @org.junit.Before fun protectFixtures() { ProtectedFiles.install(temporary.root,StorageCipher(ByteArray(32){it.toByte()})) }

    @get:Rule val temporary = TemporaryFolder()
    private fun add(history: ClipboardHistory, id: String, time: Long, value: String = "完整文本 $id") =
        history.append(id, time, "text", "text/plain;charset=utf-8", "sent", value.toByteArray())

    @Test fun textRemainsCopyableAfterRestartAndOutboxAcknowledgement() {
        val files = temporary.newFolder()
        val queue = ClipQueue(File(files, "pending-v2"))
        val original = "中文与换行\n" + "完整内容".repeat(1000)
        val item = queue.enqueue(original.byteInputStream(), "text", "text/plain")
        ClipboardHistory(files).append(item.id, item.createdAt, item.kind, item.mimeType, "sent", queue.read(item))
        queue.remove(item.id)
        val reopened = ClipboardHistory(files)
        assertEquals(original, String(reopened.read(reopened.list().single()), Charsets.UTF_8))
        assertTrue(reopened.list().single().preview.length <= 180)
    }
    @Test fun newestHundredAreRetainedWithBoundedPayloadFiles() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files)
        for (i in 0..104) add(history, "entry-$i", i.toLong())
        val rows = ClipboardHistory(files).list()
        assertEquals(100, rows.size); assertEquals("entry-104", rows.first().id); assertEquals("entry-5", rows.last().id)
        assertEquals(100, File(files, "history-v1").listFiles()!!.count { it.extension == "blob" })
    }
    @Test fun byteBudgetTrimsOldestAndRejectsOversizeWithoutLosingPrevious() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files, maxBytes = 10)
        add(history, "one", 1, "123456"); add(history, "two", 2, "abcdef")
        assertEquals("two", history.list().single().id)
        try { add(history, "large", 3, "x".repeat(11)); fail("Accepted oversized history") } catch (_: PayloadTooLarge) { }
        assertEquals("abcdef", String(history.read(history.list().single())))
    }
    @Test fun imageBytesAndMimeSurviveReopenAndDuplicateDelivery() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files)
        val bytes = byteArrayOf(1, 2, 3, 4)
        history.append("image-id", 2, "image", "image/webp", "received", bytes)
        history.append("image-id", 2, "image", "image/webp", "received", bytes)
        val row = ClipboardHistory(files).list().single()
        assertEquals("received", row.direction); assertEquals("image/webp", row.mime)
        assertArrayEquals(bytes, ClipboardHistory(files).read(row))
    }
    @Test fun staleRecordCannotReadAfterClearOrEviction() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files, maxCount = 1)
        add(history, "old", 1); val old = history.list().single(); add(history, "new", 2)
        try { history.read(old); fail("Read evicted payload") } catch (_: IOException) { }
        val newest = history.list().single(); history.clear()
        try { history.read(newest); fail("Read cleared payload") } catch (_: IOException) { }
        assertTrue(history.list().isEmpty())
    }
    @Test fun recordClearRemovesHistoryAndPreservesIdentity() {
        val files = temporary.newFolder(); val cache = temporary.newFolder()
        val history = ClipboardHistory(files); add(history, "sent", 1)
        File(files, "identity.keep").writeText("fixture-only")
        LocalRecords(files, cache).clear(ClipQueue(File(files, "pending-v2")))
        assertTrue(history.list().isEmpty())
        assertEquals("fixture-only", File(files, "identity.keep").readText())
        assertEquals(0, File(files, "history-v1").listFiles()!!.count { it.extension == "blob" })
    }
    @Test fun interruptedClearBlocksReadingAndWritingUntilRecovered() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files); add(history, "old", 1)
        File(files, LocalRecords.CLEAR_MARKER).writeText("pending")
        try { history.list(); fail("Read while clearing") } catch (_: IOException) { }
        try { add(history, "new", 2); fail("Wrote while clearing") } catch (_: IOException) { }
        LocalRecords(files, temporary.newFolder()).clear(ClipQueue(File(files, "pending-v2")))
        assertTrue(history.list().isEmpty()); add(history, "after-clear", 3)
        assertEquals("after-clear", history.list().single().id)
    }
    @Test fun concurrentInstancesDoNotLoseRecords() {
        val files = temporary.newFolder()
        val threads = (0..3).map { group -> Thread { for (i in 0..19) add(ClipboardHistory(files), "$group-$i", (group * 20 + i).toLong()) }.apply { start() } }
        threads.forEach { it.join() }
        assertEquals(80, ClipboardHistory(files).list().size)
    }
    @Test fun incomingIdentifiersCannotEscapeHistoryDirectory() {
        val files = temporary.newFolder(); val history = ClipboardHistory(files)
        add(history, "../../outside", 1)
        assertFalse(File(files.parentFile, "outside.blob").exists())
        assertTrue(File(files, "history-v1").listFiles()!!.filter { it.extension == "blob" }.all { it.name.matches(Regex("[0-9a-f]{64}\\.blob")) })
        assertEquals("完整文本 ../../outside", String(history.read(history.list().single()), Charsets.UTF_8))
    }
}
