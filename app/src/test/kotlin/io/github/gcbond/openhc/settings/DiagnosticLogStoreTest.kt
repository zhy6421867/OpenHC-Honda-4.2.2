package io.github.gcbond.openhc.settings

import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiagnosticLogStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun bothSegmentsCanBeReadAfterProcessRestartAndClearedTogether() {
        val log = File(temp.root, "diag.log")
        val first = DiagnosticLogStore(segmentBytes = 10)
        first.init(log)
        for (line in listOf("1111", "2222", "3333", "4444", "5555")) first.append("$line\n")

        val restarted = DiagnosticLogStore(segmentBytes = 10)
        restarted.init(log)
        assertEquals(DiagnosticLogStore.Snapshot("3333\n4444\n5555\n", null), restarted.snapshot())
        assertEquals(DiagnosticLogStore.ClearResult.Cleared(true), restarted.clear())
        assertEquals(DiagnosticLogStore.Snapshot("", null), restarted.snapshot())
    }

    @Test
    fun missingDirectoryReportsFailureAndKeepsEventsUntilDiskRecovers() {
        val directory = File(temp.root, "not-yet-created")
        val log = File(directory, "diag.log")
        val store = DiagnosticLogStore()
        store.init(log)
        assertNotNull(store.snapshot().problem)
        store.append("USB connected\n")
        store.append("Phone refused reconnect\n")
        val degraded = store.snapshot()
        assertEquals("USB connected\nPhone refused reconnect\n", degraded.content)
        assertContains(assertNotNull(degraded.problem), "写入日志失败")

        assertTrue(directory.mkdir())
        store.append("Disk recovered\n")
        val restarted = DiagnosticLogStore()
        restarted.init(log)
        assertEquals(degraded.content + "Disk recovered\n", restarted.snapshot().content)
        assertNull(restarted.snapshot().problem)
    }

    @Test
    fun healthyDiskDoesNotDropQueuedBatchLargerThanMemoryBudget() {
        val log = File(temp.root, "diag.log")
        val store = DiagnosticLogStore(pendingLimit = 8)
        store.init(log)
        store.appendBatch(listOf("one\n", "two\n", "three\n", "end\n"))
        assertEquals(DiagnosticLogStore.Snapshot("one\ntwo\nthree\nend\n", null), store.snapshot())
    }

    @Test
    fun unreadableActiveLogStillExportsPreviousSegment() {
        val directory = temp.newFolder("diag.log")
        File(temp.root, "diag.log.previous").writeText("Previous session\n")
        val store = DiagnosticLogStore()
        store.init(directory)
        val snapshot = store.snapshot()
        assertEquals("Previous session\n", snapshot.content)
        assertContains(assertNotNull(snapshot.problem), "读取日志失败")
    }

    @Test
    fun bufferIsBoundedAndDisclosesLostEntries() {
        val store = DiagnosticLogStore(pendingLimit = 8)
        store.init(null)
        store.append("old\n")
        store.append("new\n")
        store.append("end\n")
        val log = File(temp.root, "diag.log")
        store.init(log)
        val snapshot = store.snapshot()
        assertNull(snapshot.problem)
        assertContains(snapshot.content, "有 1 条日志")
        assertTrue(snapshot.content.endsWith("new\nend\n"))
    }
}
