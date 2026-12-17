package dev.akari.pulse.bridge.healthconnect

import android.content.Context
import android.content.pm.PackageManager
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord

enum class HealthConnectAvailability {
    AVAILABLE,
    PROVIDER_UPDATE_REQUIRED,
    NOT_SUPPORTED,
}

/**
 * The only Health Connect write permissions this app declares and requests.
 *
 * Spelled from the record classes so a typo cannot silently downgrade the contract: the AAR's
 * permission strings are `android.permission.health.WRITE_*`, and `HealthPermission` derives them.
 */
val REQUIRED_WRITE_PERMISSIONS: Set<String> = setOf(
    HealthPermission.getWritePermission(SleepSessionRecord::class),
    HealthPermission.getWritePermission(HeartRateRecord::class),
    HealthPermission.getWritePermission(OxygenSaturationRecord::class),
    HealthPermission.getWritePermission(StepsRecord::class),
    HealthPermission.getWritePermission(DistanceRecord::class),
    HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class),
    HealthPermission.getWritePermission(ExerciseSessionRecord::class),
)

/**
 * Thin, mockable wrapper over [HealthConnectClient].
 *
 * Deliberately narrow: availability probing, the granted-permission set, and insertion. Reading
 * or deleting Health Connect data is out of scope for the bridge.
 */
class HealthConnectGateway(private val context: Context) {

    fun availability(): HealthConnectAvailability =
        when (HealthConnectClient.getSdkStatus(context)) {
            HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                HealthConnectAvailability.PROVIDER_UPDATE_REQUIRED
            else -> HealthConnectAvailability.NOT_SUPPORTED
        }

    fun client(): HealthConnectClient = HealthConnectClient.getOrCreate(context)

    /**
     * Permissions the user has already granted.
     *
     * Read straight from the package manager: Health Connect write grants are ordinary runtime
     * permissions, so this answers the same question as the client's permission controller without
     * depending on it — and it still answers when the provider is momentarily unavailable.
     */
    fun grantedPermissions(): Set<String> =
        REQUIRED_WRITE_PERMISSIONS.filterTo(mutableSetOf()) {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

    suspend fun insert(records: List<Record>) {
        if (records.isEmpty()) return
        client().insertRecords(records)
    }
}
