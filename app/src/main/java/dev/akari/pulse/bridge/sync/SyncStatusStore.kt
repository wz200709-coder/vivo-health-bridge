package dev.akari.pulse.bridge.sync

import android.content.Context
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class SyncOutcome {
    NEVER_RUN,
    SUCCESS,
    NOTHING_TO_SYNC,
    HEALTH_CONNECT_UNAVAILABLE,
    HEALTH_CONNECT_PERMISSION_MISSING,
    VIVO_PERMISSION_MISSING,
    VIVO_UNSUPPORTED,
    VIVO_READ_FAILED,
    MAPPING_EMPTY,
    WRITE_FAILED,
}

data class SyncStatus(
    val outcome: SyncOutcome = SyncOutcome.NEVER_RUN,
    val attemptedAtEpochMs: Long = 0L,
    val succeededAtEpochMs: Long = 0L,
    val writtenRecords: Int = 0,
    val totalWrittenRecords: Long = 0L,
    val message: String = "",
    val skipped: List<String> = emptyList(),
) {
    val attemptedAtLabel: String
        get() = format(attemptedAtEpochMs)

    val succeededAtLabel: String
        get() = format(succeededAtEpochMs)

    companion object {
        private val FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

        fun format(epochMs: Long): String {
            if (epochMs <= 0L) return "—"
            return Instant.ofEpochMilli(epochMs)
                .atZone(ZoneId.systemDefault())
                .format(FORMATTER)
        }
    }
}

/**
 * Last sync result, kept in `SharedPreferences` because the UI, the worker and the scheduler all
 * live in different components and a file-backed ledger is the wrong shape for a single status.
 *
 * Nothing here is health data: only counts, timestamps, outcomes and skip reasons.
 */
class SyncStatusStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): SyncStatus = SyncStatus(
        outcome = runCatching {
            SyncOutcome.valueOf(prefs.getString(KEY_OUTCOME, SyncOutcome.NEVER_RUN.name)!!)
        }.getOrDefault(SyncOutcome.NEVER_RUN),
        attemptedAtEpochMs = prefs.getLong(KEY_ATTEMPTED_AT, 0L),
        succeededAtEpochMs = prefs.getLong(KEY_SUCCEEDED_AT, 0L),
        writtenRecords = prefs.getInt(KEY_WRITTEN, 0),
        totalWrittenRecords = prefs.getLong(KEY_TOTAL_WRITTEN, 0L),
        message = prefs.getString(KEY_MESSAGE, "").orEmpty(),
        skipped = prefs.getString(KEY_SKIPPED, "").orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() },
    )

    fun record(
        outcome: SyncOutcome,
        attemptedAtEpochMs: Long,
        writtenRecords: Int = 0,
        message: String = "",
        skipped: List<String> = emptyList(),
    ) {
        val previous = read()
        val total = previous.totalWrittenRecords + writtenRecords
        val succeededAt = if (outcome == SyncOutcome.SUCCESS || outcome == SyncOutcome.NOTHING_TO_SYNC) {
            attemptedAtEpochMs
        } else {
            previous.succeededAtEpochMs
        }
        prefs.edit()
            .putString(KEY_OUTCOME, outcome.name)
            .putLong(KEY_ATTEMPTED_AT, attemptedAtEpochMs)
            .putLong(KEY_SUCCEEDED_AT, succeededAt)
            .putInt(KEY_WRITTEN, writtenRecords)
            .putLong(KEY_TOTAL_WRITTEN, total)
            .putString(KEY_MESSAGE, message)
            .putString(KEY_SKIPPED, skipped.joinToString(","))
            .apply()
    }

    companion object {
        const val PREFS_NAME = "sync-status"
        private const val KEY_OUTCOME = "outcome"
        private const val KEY_ATTEMPTED_AT = "attempted_at"
        private const val KEY_SUCCEEDED_AT = "succeeded_at"
        private const val KEY_WRITTEN = "written"
        private const val KEY_TOTAL_WRITTEN = "total_written"
        private const val KEY_MESSAGE = "message"
        private const val KEY_SKIPPED = "skipped"
    }
}
