package dev.akari.pulse.bridge.sync

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One written record: when it was written, plus an optional opaque change fingerprint. */
data class LedgerEntry(
    val insertedAtEpochMs: Long,
    val fingerprint: String? = null,
)

/**
 * Append-only record of which Health Connect records were already written successfully.
 *
 * One tab-separated `id<TAB>insertedAtEpochMs[<TAB>fingerprint]` line per record, stored in the
 * app's private `filesDir`. Immediately queued records (sleep, heart rate, SpO2) need only the
 * id. The current day's cumulative activity records also store a SHA-256 fingerprint of their
 * numbers, so a later sync can tell "unchanged" from "the day's count grew and the same
 * clientRecordId must be written again".
 *
 * The fingerprint is a digest, not the values: the ledger carries no health data. Writes go
 * through a temp file plus an atomic move, so a crash mid-write leaves either the old or the new
 * ledger, never a truncated one. (`File.renameTo` cannot replace an existing file on Windows,
 * which matters for the JVM unit tests even though Android/Linux would allow it.)
 */
class SyncLedger(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    constructor(context: Context, clock: () -> Long = System::currentTimeMillis) :
        this(File(context.filesDir, LEDGER_FILE_NAME), clock)

    @Synchronized
    fun load(): Map<String, LedgerEntry> {
        if (!file.exists()) return emptyMap()
        val entries = LinkedHashMap<String, LedgerEntry>()
        file.forEachLine { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachLine
            val columns = line.split('\t')
            if (columns.size < 2) return@forEachLine
            val id = columns[0]
            if (id.isEmpty()) return@forEachLine
            val at = columns[1].toLongOrNull() ?: return@forEachLine
            val fingerprint = columns.getOrNull(2)?.takeIf { it.isNotEmpty() }
            entries[id] = LedgerEntry(at, fingerprint)
        }
        return entries
    }

    @Synchronized
    fun isSynced(recordId: String): Boolean = load().containsKey(recordId)

    @Synchronized
    fun pending(recordIds: List<String>): List<String> {
        val known = load().keys
        return recordIds.filterNot { it in known }
    }

    /**
     * `true` when [recordId] has no ledger entry yet, or when its stored fingerprint differs
     * from [fingerprint]. `null` fingerprints (records written before this format existed, or
     * immutable records) never match, so the record is re-offered once.
     */
    @Synchronized
    fun needsUpdate(recordId: String, fingerprint: String): Boolean {
        val entry = load()[recordId] ?: return true
        return entry.fingerprint != fingerprint
    }

    /** Records [recordIds] as written and prunes entries older than [MAX_AGE_MS]. */
    @Synchronized
    fun markSynced(recordIds: Collection<String>, fingerprint: String? = null) {
        if (recordIds.isEmpty()) return
        val now = clock()
        val entries = load().toMutableMap()
        recordIds.forEach { entries[it] = LedgerEntry(now, fingerprint) }
        val cutoff = now - MAX_AGE_MS
        entries.entries.removeAll { (_, entry) -> entry.insertedAtEpochMs < cutoff }
        writeAtomically(entries)
    }

    private fun writeAtomically(entries: Map<String, LedgerEntry>) {
        val temp = File(file.parentFile, "$LEDGER_FILE_NAME.tmp")
        try {
            temp.writeText(
                entries.entries.joinToString(separator = "\n", postfix = "\n") { (id, entry) ->
                    val fingerprintColumn = entry.fingerprint?.let { "\t$it" }.orEmpty()
                    "$id\t${entry.insertedAtEpochMs}$fingerprintColumn"
                },
            )
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            Log.w(LOG_TAG, "ledger write failed, keeping previous file: ${e.javaClass.simpleName}")
            temp.delete()
        }
    }

    companion object {
        const val LEDGER_FILE_NAME = "sync-ledger.tsv"
        const val LOG_TAG = "AkariSyncLedger"

        /** Eight months of identifiers: long past any Health Connect dedupe horizon. */
        const val MAX_AGE_MS = 240L * 24L * 60L * 60L * 1000L
    }
}
