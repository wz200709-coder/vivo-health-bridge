package dev.akari.pulse.bridge.sync

import android.content.Context
import android.util.Log
import androidx.health.connect.client.records.Record
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.akari.pulse.bridge.healthconnect.DailyActivitySpec
import dev.akari.pulse.bridge.healthconnect.HealthConnectAvailability
import dev.akari.pulse.bridge.healthconnect.HealthConnectGateway
import dev.akari.pulse.bridge.healthconnect.HealthRecordFactory
import dev.akari.pulse.bridge.healthconnect.HealthRecordMapper
import dev.akari.pulse.bridge.healthconnect.REQUIRED_WRITE_PERMISSIONS
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityReader
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthCapability
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthController
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthSnapshot
import java.io.IOException
import java.security.MessageDigest

/**
 * One sync pass: vivo private provider -> mapper -> Health Connect, no network anywhere.
 *
 * Failure policy, deliberately explicit:
 *  - Health Connect missing or outdated -> record and stop. Retrying cannot install a provider.
 *  - Health Connect write permissions missing -> record and stop. Only the user can grant them.
 *  - vivo permission missing / provider unsupported -> record and stop. This is the "GT2 or
 *    iQOO13 does not expose the provider" case; the worker never fabricates or approximates data.
 *  - Transient I/O or provider errors -> `Result.retry()` with WorkManager backoff, but at most
 *    [MAX_RETRIES] attempts, so a permanently broken provider cannot spin forever.
 */
class HealthSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val statusStore = SyncStatusStore(applicationContext)
        val attemptedAt = System.currentTimeMillis()
        Log.i(LOG_TAG, "sync start attempt=$runAttemptCount")

        val gateway = HealthConnectGateway(applicationContext)
        val availability = gateway.availability()
        if (availability != HealthConnectAvailability.AVAILABLE) {
            statusStore.record(
                outcome = SyncOutcome.HEALTH_CONNECT_UNAVAILABLE,
                attemptedAtEpochMs = attemptedAt,
                message = "Health Connect $availability",
            )
            return Result.success()
        }

        val granted = try {
            gateway.grantedPermissions()
        } catch (e: Exception) {
            return fail(statusStore, attemptedAt, SyncOutcome.WRITE_FAILED, "grantedPermissions: ${e.describe()}")
        }
        val missing = REQUIRED_WRITE_PERMISSIONS - granted
        if (missing.isNotEmpty()) {
            statusStore.record(
                outcome = SyncOutcome.HEALTH_CONNECT_PERMISSION_MISSING,
                attemptedAtEpochMs = attemptedAt,
                message = missing.sorted().joinToString(", "),
            )
            return Result.success()
        }

        val snapshot = try {
            VivoPrivateHealthController(applicationContext).refresh()
        } catch (e: Exception) {
            return fail(statusStore, attemptedAt, SyncOutcome.VIVO_READ_FAILED, "read: ${e.describe()}")
        }

        when (snapshot.capability) {
            VivoPrivateHealthCapability.GRANTED -> Unit
            VivoPrivateHealthCapability.NOT_GRANTED -> {
                statusStore.record(
                    outcome = SyncOutcome.VIVO_PERMISSION_MISSING,
                    attemptedAtEpochMs = attemptedAt,
                    message = "adb shell pm grant ${applicationContext.packageName} " +
                        VivoPrivateHealthSnapshot.REQUIRED_PERMISSION,
                )
                return Result.success()
            }
            VivoPrivateHealthCapability.UNSUPPORTED -> {
                statusStore.record(
                    outcome = SyncOutcome.VIVO_UNSUPPORTED,
                    attemptedAtEpochMs = attemptedAt,
                    message = "vivo health providers not found on this device",
                )
                return Result.success()
            }
            VivoPrivateHealthCapability.ERROR -> {
                return fail(statusStore, attemptedAt, SyncOutcome.VIVO_READ_FAILED, "capability probe failed")
            }
        }

        // The daily activity provider has its own (normal) permission and is independent of the
        // private sleep/vitals capability; the reader returns explicit states, never throws.
        val activity = try {
            VivoDailyActivityReader(applicationContext).read()
        } catch (e: Exception) {
            return fail(statusStore, attemptedAt, SyncOutcome.VIVO_READ_FAILED, "activity read: ${e.describe()}")
        }

        val mapped = HealthRecordMapper.map(snapshot, activity)
        val ledger = SyncLedger(applicationContext)
        val synced = ledger.load()
        val pendingRecords = mutableListOf<Record>()
        val immutableIds = mutableListOf<String>()

        mapped.sleep?.takeIf { it.clientRecordId !in synced }?.let {
            pendingRecords += HealthRecordFactory.sleepSession(it)
            immutableIds += it.clientRecordId
        }
        mapped.heartRate?.takeIf { it.clientRecordId !in synced }?.let {
            pendingRecords += HealthRecordFactory.heartRate(it)
            immutableIds += it.clientRecordId
        }
        mapped.oxygenSaturation?.takeIf { it.clientRecordId !in synced }?.let {
            pendingRecords += HealthRecordFactory.oxygenSaturation(it)
            immutableIds += it.clientRecordId
        }
        mapped.exerciseSession?.takeIf { it.clientRecordId !in synced }?.let {
            pendingRecords += HealthRecordFactory.exerciseSession(it)
            immutableIds += it.clientRecordId
        }

        // The day's activity summary grows during the day: one stable clientRecordId per day, and
        // it is re-sent only when the numbers (not merely the observation time) actually change.
        val dailyToWrite: Pair<DailyActivitySpec, String>? = mapped.dailyActivity?.let { spec ->
            val aggregateFingerprint = fingerprintOf(spec)
            if (spec.recordIds.any { ledger.needsUpdate(it, aggregateFingerprint) }) {
                spec to aggregateFingerprint
            } else {
                null
            }
        }
        if (dailyToWrite != null) {
            pendingRecords += HealthRecordFactory.dailyActivity(dailyToWrite.first)
        }
        val pendingIds = immutableIds + (dailyToWrite?.first?.recordIds ?: emptyList())

        if (pendingRecords.isEmpty()) {
            val outcome = if (mapped.recordIds.isEmpty()) SyncOutcome.MAPPING_EMPTY else SyncOutcome.NOTHING_TO_SYNC
            statusStore.record(
                outcome = outcome,
                attemptedAtEpochMs = attemptedAt,
                message = if (mapped.recordIds.isEmpty()) "no writable data" else "already synced",
                skipped = mapped.skipped,
            )
            return Result.success()
        }

        try {
            gateway.insert(pendingRecords)
        } catch (e: SecurityException) {
            statusStore.record(
                outcome = SyncOutcome.HEALTH_CONNECT_PERMISSION_MISSING,
                attemptedAtEpochMs = attemptedAt,
                message = e.describe(),
            )
            return Result.success()
        } catch (e: IOException) {
            return fail(statusStore, attemptedAt, SyncOutcome.WRITE_FAILED, "insert: ${e.describe()}")
        } catch (e: Exception) {
            return fail(statusStore, attemptedAt, SyncOutcome.WRITE_FAILED, "insert: ${e.describe()}")
        }

        ledger.markSynced(immutableIds)
        if (dailyToWrite != null) {
            // Store only the digest of the numbers, never the numbers themselves.
            ledger.markSynced(dailyToWrite.first.recordIds, dailyToWrite.second)
        }
        statusStore.record(
            outcome = SyncOutcome.SUCCESS,
            attemptedAtEpochMs = attemptedAt,
            writtenRecords = pendingRecords.size,
            message = pendingIds.joinToString(", "),
            skipped = mapped.skipped,
        )
        Log.i(LOG_TAG, "sync ok records=${pendingRecords.size}")
        return Result.success()
    }

    private fun fail(
        statusStore: SyncStatusStore,
        attemptedAt: Long,
        outcome: SyncOutcome,
        message: String,
    ): Result {
        Log.w(LOG_TAG, "sync failed outcome=$outcome message=$message")
        statusStore.record(outcome = outcome, attemptedAtEpochMs = attemptedAt, message = message)
        return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    private fun Throwable.describe(): String =
        "${javaClass.simpleName}: ${message ?: "no message"}"

    private fun fingerprintOf(spec: DailyActivitySpec): String {
        val material = "${spec.day}|${spec.steps}|${spec.distanceMeters}|${spec.caloriesKilocalories}"
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    companion object {
        const val LOG_TAG = "AkariHealthSync"
        const val MAX_RETRIES = 3
    }
}
