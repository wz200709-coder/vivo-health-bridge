package dev.akari.pulse.bridge.healthconnect

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Turns the pure [MappedHealthData] specs into real Health Connect records.
 *
 * Every record carries a stable `clientRecordId`, which is the contract Health Connect uses for
 * idempotent inserts: re-inserting the same id updates the existing record instead of creating a
 * duplicate. The bridge still keeps its own ledger, because "idempotent" is only useful once the
 * insert actually happened and the worker may be killed between insert and bookkeeping.
 */
object HealthRecordFactory {

    fun build(data: MappedHealthData): List<Record> = buildList {
        data.sleep?.let { add(sleepSession(it)) }
        data.heartRate?.let { add(heartRate(it)) }
        data.oxygenSaturation?.let { add(oxygenSaturation(it)) }
        data.dailyActivity?.let { addAll(dailyActivity(it)) }
        data.exerciseSession?.let { add(exerciseSession(it)) }
    }

    fun sleepSession(spec: SleepSessionSpec): SleepSessionRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        val stages = spec.stages.map { stage ->
            SleepSessionRecord.Stage(
                Instant.ofEpochMilli(stage.startEpochMs),
                Instant.ofEpochMilli(stage.endEpochMs),
                stageType(stage.stage),
            )
        }
        return SleepSessionRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            metadata(spec.clientRecordId),
            spec.title,
            spec.notes,
            stages,
        )
    }

    fun heartRate(spec: HeartRateSampleSpec): HeartRateRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        return HeartRateRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            listOf(
                HeartRateRecord.Sample(
                    Instant.ofEpochMilli(spec.sampleEpochMs),
                    spec.beatsPerMinute,
                ),
            ),
            metadata(spec.clientRecordId),
        )
    }

    fun oxygenSaturation(spec: OxygenSaturationSpec): OxygenSaturationRecord {
        val at = Instant.ofEpochMilli(spec.timeEpochMs)
        return OxygenSaturationRecord(
            at,
            offsetAt(at),
            Percentage(spec.percent),
            metadata(spec.clientRecordId),
        )
    }

    /**
     * One cumulative day summary as three interval records with the same [start, end) window
     * (local midnight → observation time). `vivo`'s `calorie` comes from the step provider's
     * activity summary, so it is mapped to `ActiveCaloriesBurnedRecord` (not total energy,
     * which would include basal metabolism). This semantic is an assumption, documented in the
     * audit report.
     */
    fun dailyActivity(spec: DailyActivitySpec): List<Record> = listOf(
        steps(spec),
        distance(spec),
        activeCalories(spec),
    )

    fun steps(spec: DailyActivitySpec): StepsRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        return StepsRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            spec.steps,
            metadata(spec.stepsRecordId),
        )
    }

    fun distance(spec: DailyActivitySpec): DistanceRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        return DistanceRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            Length.meters(spec.distanceMeters),
            metadata(spec.distanceRecordId),
        )
    }

    fun activeCalories(spec: DailyActivitySpec): ActiveCaloriesBurnedRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        return ActiveCaloriesBurnedRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            Energy.kilocalories(spec.caloriesKilocalories),
            metadata(spec.activeCaloriesRecordId),
        )
    }

    fun exerciseSession(spec: ExerciseSessionSpec): ExerciseSessionRecord {
        val start = Instant.ofEpochMilli(spec.startEpochMs)
        val end = Instant.ofEpochMilli(spec.endEpochMs)
        val type = when (spec.kind) {
            ExerciseKind.RUNNING -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            ExerciseKind.OTHER -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
        return ExerciseSessionRecord(
            start,
            offsetAt(start),
            end,
            offsetAt(end),
            metadata(spec.clientRecordId),
            type,
            spec.title,
            spec.notes,
            emptyList(),
        )
    }

    /**
     * `automaticallyRecorded` is the honest method: the sample was produced by the watch's own
     * sensors and is only forwarded by this app.
     */
    private fun metadata(clientRecordId: String): Metadata = Metadata.autoRecorded(
        // The provider does not tell us which device measured the sample, so the device is left
        // unasserted rather than guessed.
        device = Device(type = Device.TYPE_UNKNOWN),
        clientRecordId = clientRecordId,
    )

    private fun stageType(stage: SleepStageKind): Int = when (stage) {
        SleepStageKind.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
        SleepStageKind.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
        SleepStageKind.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        SleepStageKind.REM -> SleepSessionRecord.STAGE_TYPE_REM
    }

    private fun offsetAt(instant: Instant): ZoneOffset =
        ZoneId.systemDefault().rules.getOffset(instant)
}
