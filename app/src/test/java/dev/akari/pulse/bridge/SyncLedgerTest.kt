package dev.akari.pulse.bridge

import dev.akari.pulse.bridge.sync.SyncLedger
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncLedgerTest {

    private val dir: File = Files.createTempDirectory("sync-ledger-test").toFile()
    private val file = File(dir, SyncLedger.LEDGER_FILE_NAME)

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    @Test
    fun `pending skips ids already marked and keeps the rest`() {
        val ledger = SyncLedger(file) { 1_000L }

        assertEquals(listOf("a", "b"), ledger.pending(listOf("a", "b")))
        ledger.markSynced(listOf("a"))

        assertTrue(ledger.isSynced("a"))
        assertFalse(ledger.isSynced("b"))
        assertEquals(listOf("b", "c"), ledger.pending(listOf("a", "b", "c")))
    }

    @Test
    fun `marked ids survive a new instance and keep the id-tab-time format`() {
        SyncLedger(file) { 42L }.markSynced(listOf("vivo-sleep-2026-12-17", "vivo-hr-1"))

        val reopened = SyncLedger(file) { 99L }
        assertEquals(
            setOf("vivo-sleep-2026-12-17", "vivo-hr-1"),
            reopened.load().keys,
        )
        assertEquals(42L, reopened.load()["vivo-hr-1"]!!.insertedAtEpochMs)
        assertNull(reopened.load()["vivo-hr-1"]!!.fingerprint)
        assertEquals(
            "vivo-sleep-2026-12-17\t42\nvivo-hr-1\t42\n",
            file.readText(),
        )
    }

    @Test
    fun `malformed lines are ignored instead of blocking pending ids`() {
        file.writeText("good\t123\nbroken-line\nother\tnotanumber\n\n")

        val ledger = SyncLedger(file) { 1_000L }

        assertEquals(setOf("good"), ledger.load().keys)
        assertEquals(listOf("broken-line", "other"), ledger.pending(listOf("good", "broken-line", "other")))
    }

    @Test
    fun `entries older than the retention window are pruned`() {
        var now = 1_000L
        val ledger = SyncLedger(file) { now }
        ledger.markSynced(listOf("old"))

        now = 1_000L + SyncLedger.MAX_AGE_MS + 1L
        ledger.markSynced(listOf("new"))

        assertEquals(setOf("new"), ledger.load().keys)
    }

    @Test
    fun `an empty mark does nothing and leaves no temp file behind`() {
        val ledger = SyncLedger(file) { 1_000L }

        ledger.markSynced(emptyList())

        assertFalse(file.exists())
        ledger.markSynced(listOf("x"))
        assertTrue(file.exists())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `fingerprints distinguish an unchanged summary from a changed one`() {
        val ledger = SyncLedger(file) { 1_000L }
        val id = "vivo-steps-2026-12-17"

        assertTrue(ledger.needsUpdate(id, "aaa"))
        ledger.markSynced(listOf(id), fingerprint = "aaa")

        assertFalse(ledger.needsUpdate(id, "aaa"))
        assertTrue(ledger.needsUpdate(id, "bbb"))
        assertTrue(ledger.isSynced(id))
        assertEquals("aaa", ledger.load()[id]!!.fingerprint)
        assertTrue(file.readText().contains("\t1000\taaa"))
    }

    @Test
    fun `two-column legacy lines load with a null fingerprint and are re-offered once`() {
        file.writeText("vivo-hr-1\t42\n")

        val ledger = SyncLedger(file) { 1_000L }

        assertEquals(42L, ledger.load()["vivo-hr-1"]!!.insertedAtEpochMs)
        assertNull(ledger.load()["vivo-hr-1"]!!.fingerprint)
        assertTrue(ledger.needsUpdate("vivo-hr-1", "fp"))
    }
}
