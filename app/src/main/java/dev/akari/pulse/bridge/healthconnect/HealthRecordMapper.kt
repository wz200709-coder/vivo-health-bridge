package dev.akari.pulse.bridge.healthconnect

import dev.akari.pulse.bridge.phonehealth.PhoneHealthStatus
import dev.akari.pulse.bridge.phonehealth.SleepStageInterval
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivity
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityOutcome
import dev.akari.pulse.bridge.phonehealth.VivoLatestVital
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthCapability
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthSnapshot
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure Kotlin translation between a vivo snapshot and the Health Connect record shapes:
 * sleep / heart rate / SpO2 plus the current day's activity summary (steps / distance /
 * active calories).
 *
 * Nothing in this file touches Android, the Health Connect client, or the clock, which is what
 * makes the whole mapping testable on a plain JVM (see `HealthRecordMapperTest`). Turning these
 * specs into real `Record` objects happens in [HealthRecordFactory].
 *
 * Identifier rules (stable across runs and app reinstalls, which is what makes the ledger in
 * `dev.akari.pulse.bridge.sync.SyncLedger` able to deduplicate):
 *  - sleep: `vivo-sleep-<provider DATE column>` (one padded session per vivo sleep day)
 *  - heart rate: `vivo-hr-<sample epoch ms>`
 *  - SpO2: `vivo-spo2-<sample epoch ms>`
 *  - steps / distance / active calories: `vivo-steps-<day>` / `vivo-distance-<day>` /
 *    `vivo-active-calories-<day>` (one cumulative record per local day; the worker rewrites it
 *    only when the numbers change)
 */
enum class SleepStageKind {
    AWAKE,
    LIGHT,
    DEEP,
    REM,
}

data class SleepStageSpec(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val stage: SleepStageKind,
)

data class SleepSessionSpec(
    val clientRecordId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val title: String,
    val notes: String,
    val stages: List<SleepStageSpec>,
)

data class HeartRateSampleSpec(
    val clientRecordId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sampleEpochMs: Long,
    val beatsPerMinute: Long,
)

data class OxygenSaturationSpec(
    val clientRecordId: String,
    val timeEpochMs: Long,
    val percent: Double,
)

/**
 * The provider's current local-day cumulative summary. Health Connect's interval records need a
 * span, so it is modelled as the local day's midnight → observation time.
 */
data class DailyActivitySpec(
    val day: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val steps: Long,
    val distanceMeters: Double,
    val caloriesKilocalories: Double,
) {
    val stepsRecordId: String get() = HealthRecordMapper.STEPS_ID_PREFIX + day
    val distanceRecordId: String get() = HealthRecordMapper.DISTANCE_ID_PREFIX + day
    val activeCaloriesRecordId: String get() = HealthRecordMapper.ACTIVE_CALORIES_ID_PREFIX + day
    val recordIds: List<String> get() = listOf(stepsRecordId, distanceRecordId, activeCaloriesRecordId)
}

enum class ExerciseKind {
    RUNNING,
    OTHER,
}

/**
 * The care JSON carries one latest exercise summary (`exerciseType=2` is 户外跑步 on the
 * verified phone; `exerciseTimeStamp` is the displayed start time and `exerciseCostTime` the
 * duration in ms). It has no segments/laps/route, so the record is a plain session.
 */
data class ExerciseSessionSpec(
    val clientRecordId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val kind: ExerciseKind,
    val title: String,
    val notes: String,
)

data class MappedHealthData(
    val sleep: SleepSessionSpec? = null,
    val heartRate: HeartRateSampleSpec? = null,
    val oxygenSaturation: OxygenSaturationSpec? = null,
    val dailyActivity: DailyActivitySpec? = null,
    val exerciseSession: ExerciseSessionSpec? = null,
    /** Machine-readable reasons for everything that was not mapped; surfaced in the UI/audit. */
    val skipped: List<String> = emptyList(),
) {
    val recordIds: List<String>
        get() = listOfNotNull(
            sleep?.clientRecordId,
            heartRate?.clientRecordId,
            oxygenSaturation?.clientRecordId,
        ) + dailyActivity?.recordIds.orEmpty() + listOfNotNull(exerciseSession?.clientRecordId)

    val totalCandidates: Int
        get() = if (recordIds.isEmpty()) 0 else recordIds.size
}

object HealthRecordMapper {
    const val SLEEP_ID_PREFIX = "vivo-sleep-"
    const val HEART_RATE_ID_PREFIX = "vivo-hr-"
    const val SPO2_ID_PREFIX = "vivo-spo2-"
    const val STEPS_ID_PREFIX = "vivo-steps-"
    const val DISTANCE_ID_PREFIX = "vivo-distance-"
    const val ACTIVE_CALORIES_ID_PREFIX = "vivo-active-calories-"
    const val EXERCISE_ID_PREFIX = "vivo-exercise-"

    /** A sleep span longer than this is a provider glitch, not a night. */
    const val MAX_SLEEP_SPAN_MS = 36L * 60L * 60L * 1000L

    const val MIN_PLAUSIBLE_BPM = 1L
    const val MAX_PLAUSIBLE_BPM = 300L

    const val MIN_PLAUSIBLE_SPO2 = 0.0
    const val MAX_PLAUSIBLE_SPO2 = 100.0

    /** Generous ceilings for a single day's activity; a value above them is a provider glitch. */
    const val MAX_PLAUSIBLE_STEPS = 200_000L
    const val MAX_PLAUSIBLE_DISTANCE_M = 500_000.0
    const val MAX_PLAUSIBLE_ACTIVE_KCAL = 20_000.0
    const val MAX_EXERCISE_SPAN_MS = 24L * 60L * 60L * 1000L

    /** Health Connect rejects a zero-length session, so every sample spans at least this long. */
    const val SINGLE_SAMPLE_WINDOW_MS = 1_000L

    fun map(
        snapshot: VivoPrivateHealthSnapshot,
        activity: VivoDailyActivity? = null,
    ): MappedHealthData {
        val skipped = mutableListOf<String>()
        var sleep: SleepSessionSpec? = null
        var heartRate: HeartRateSampleSpec? = null
        var oxygen: OxygenSaturationSpec? = null
        var exercise: ExerciseSessionSpec? = null
        if (snapshot.capability != VivoPrivateHealthCapability.GRANTED) {
            skipped += "capability_${snapshot.capability.name.lowercase()}"
        } else {
            sleep = mapSleep(snapshot, skipped)
            heartRate = mapHeartRate(snapshot, skipped)
            oxygen = mapOxygenSaturation(snapshot, skipped)
            exercise = mapExercise(snapshot, skipped)
        }

        return MappedHealthData(
            sleep = sleep,
            heartRate = heartRate,
            oxygenSaturation = oxygen,
            dailyActivity = mapDailyActivity(activity, skipped),
            exerciseSession = exercise,
            skipped = skipped,
        )
    }

    private fun mapExercise(
        snapshot: VivoPrivateHealthSnapshot,
        skipped: MutableList<String>,
    ): ExerciseSessionSpec? {
        val v = snapshot.vitals
        val start = v.careExerciseTimeStamp
        val cost = v.careExerciseCostTimeMs
        val type = v.careExerciseType
        if (start == null && cost == null && type == null) return null
        if (start == null || start <= 0L || cost == null || cost <= 0L || type == null) {
            skipped += "exercise_fields_incomplete"
            return null
        }
        if (cost > MAX_EXERCISE_SPAN_MS || start > Long.MAX_VALUE - cost) {
            skipped += "exercise_span_implausible"
            return null
        }
        val kind = when (type) {
            2 -> ExerciseKind.RUNNING
            else -> ExerciseKind.OTHER
        }
        val notes = buildString {
            append("source=vivo_phone; provider=care_exercise_summary; exercise_type=$type")
            v.careExerciseValue?.let { append("; exercise_value=$it") }
            v.careSportRecordMainUnit?.let { append("; sport_record_main_unit=$it") }
            v.careExerciseCaloriesKcal?.let { append("; calories_kcal=$it") }
        }
        return ExerciseSessionSpec(
            clientRecordId = EXERCISE_ID_PREFIX + start,
            startEpochMs = start,
            endEpochMs = start + cost,
            kind = kind,
            title = if (kind == ExerciseKind.RUNNING) "vivo 户外跑步" else "vivo exercise",
            notes = notes,
        )
    }

    /**
     * Daily activity is independent of the private provider capability: it has its own normal
     * permission. `activity == null` simply means the caller did not read it.
     */
    private fun mapDailyActivity(
        activity: VivoDailyActivity?,
        skipped: MutableList<String>,
    ): DailyActivitySpec? {
        if (activity == null) return null
        if (activity.status != PhoneHealthStatus.PASS ||
            activity.outcome != VivoDailyActivityOutcome.PROVIDER_CALL_SUCCEEDED
        ) {
            skipped += "daily_activity_${activity.outcome.name.lowercase()}"
            return null
        }
        val day = activity.sourceDay?.takeIf { DAY_PATTERN.matches(it) }
        if (day == null) {
            skipped += "daily_activity_day_invalid"
            return null
        }
        val steps = activity.steps
        val distance = activity.distanceMeters
        val kcal = activity.caloriesKilocalories
        val sampledAt = activity.sampledAtEpochMs
        if (steps == null || distance == null || kcal == null) {
            skipped += "daily_activity_missing_value"
            return null
        }
        if (steps < 0L || distance < 0.0 || kcal < 0.0 || !distance.isFinite() || !kcal.isFinite()) {
            skipped += "daily_activity_implausible"
            return null
        }
        if (steps > MAX_PLAUSIBLE_STEPS || distance > MAX_PLAUSIBLE_DISTANCE_M ||
            kcal > MAX_PLAUSIBLE_ACTIVE_KCAL
        ) {
            skipped += "daily_activity_implausible"
            return null
        }
        if (sampledAt == null || sampledAt <= 0L) {
            skipped += "daily_activity_no_timestamp"
            return null
        }
        val zone = try {
            ZoneId.of(activity.timezone ?: ZoneId.systemDefault().id)
        } catch (e: Exception) {
            ZoneId.systemDefault()
        }
        val dayStart = try {
            LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli()
        } catch (e: Exception) {
            skipped += "daily_activity_day_invalid"
            return null
        }
        if (sampledAt <= dayStart) {
            skipped += "daily_activity_span_invalid"
            return null
        }
        return DailyActivitySpec(
            day = day,
            startEpochMs = dayStart,
            endEpochMs = sampledAt,
            steps = steps,
            distanceMeters = distance,
            caloriesKilocalories = kcal,
        )
    }

    private fun mapSleep(
        snapshot: VivoPrivateHealthSnapshot,
        skipped: MutableList<String>,
    ): SleepSessionSpec? {
        val sleep = snapshot.sleep
        if (sleep.status != PhoneHealthStatus.PASS) {
            // The sleep provider can be empty while the care JSON still carries a last-sleep
            // summary (`sleepValue` ms + `sleepTimeStamp` exit). Use it only as a fallback.
            val fallback = mapSleepFromCare(snapshot, skipped)
            if (fallback != null) return fallback
            skipped += "sleep_status_${sleep.status.name.lowercase()}"
            return null
        }
        val start = sleep.sleepStartEpochMs
        val end = sleep.sleepEndEpochMs
        if (start == null || end == null || start <= 0L || end <= start) {
            skipped += "sleep_span_invalid"
            return null
        }
        val span = end - start
        if (span > MAX_SLEEP_SPAN_MS) {
            skipped += "sleep_span_implausible"
            return null
        }
        val day = sleep.sourceDay?.takeIf { DAY_PATTERN.matches(it) }
            ?: java.time.Instant.ofEpochMilli(end)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate()
                .toString()

        return SleepSessionSpec(
            clientRecordId = SLEEP_ID_PREFIX + day,
            startEpochMs = start,
            endEpochMs = end,
            title = "vivo sleep $day",
            notes = buildNotes(snapshot, day, span),
            stages = mapStages(sleep, start, end),
        )
    }

    private fun mapSleepFromCare(
        snapshot: VivoPrivateHealthSnapshot,
        skipped: MutableList<String>,
    ): SleepSessionSpec? {
        val duration = snapshot.vitals.careSleepValueMs ?: return null
        val exit = snapshot.vitals.careSleepExitEpochMs ?: return null
        if (duration <= 0L || exit <= 0L) {
            skipped += "sleep_care_invalid"
            return null
        }
        if (duration > MAX_SLEEP_SPAN_MS) {
            skipped += "sleep_care_span_implausible"
            return null
        }
        val start = exit - duration
        if (start <= 0L) {
            skipped += "sleep_care_span_implausible"
            return null
        }
        val day = java.time.Instant.ofEpochMilli(exit)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .toString()
        return SleepSessionSpec(
            clientRecordId = SLEEP_ID_PREFIX + day,
            startEpochMs = start,
            endEpochMs = exit,
            title = "vivo sleep $day",
            notes = "source=vivo_phone; provider=care_sleep_summary; duration_ms=$duration",
            stages = emptyList(),
        )
    }

    private fun mapStages(
        sleep: dev.akari.pulse.bridge.phonehealth.VivoSleepDay,
        sessionStart: Long,
        sessionEnd: Long,
    ): List<SleepStageSpec> {
        val raw = mutableListOf<Pair<SleepStageInterval, SleepStageKind>>()
        sleep.lightSleepIntervals?.forEach { raw += it to SleepStageKind.LIGHT }
        sleep.deepSleepIntervals?.forEach { raw += it to SleepStageKind.DEEP }
        sleep.remSleepIntervals?.forEach { raw += it to SleepStageKind.REM }
        sleep.awakeIntervals?.forEach { raw += it to SleepStageKind.AWAKE }

        val clipped = raw.mapNotNull { (interval, kind) ->
            val s = maxOf(interval.startEpochMs, sessionStart)
            val e = minOf(interval.endEpochMs, sessionEnd)
            if (e - s <= 0L) null else SleepStageSpec(s, e, kind)
        }.sortedBy { it.startEpochMs }

        // Health Connect requires stages inside the session and strictly sequential.
        var cursor = sessionStart
        return clipped.mapNotNull { stage ->
            val s = maxOf(stage.startEpochMs, cursor)
            if (stage.endEpochMs - s <= 0L) {
                null
            } else {
                cursor = stage.endEpochMs
                stage.copy(startEpochMs = s)
            }
        }
    }

    private fun buildNotes(
        snapshot: VivoPrivateHealthSnapshot,
        day: String,
        span: Long,
    ): String {
        val sleep = snapshot.sleep
        val parts = mutableListOf(
            "source=vivo_phone",
            "provider_day=$day",
            "span_ms=$span",
        )
        sleep.score?.let { parts += "score=$it" }
        sleep.lowAccuracy?.let { parts += "low_accuracy=$it" }
        sleep.recorderGeneration?.let { parts += "recorder_generation=$it" }
        sleep.awakeEpisodeCount?.let { parts += "awake_episodes=$it" }
        sleep.totalDurationMs?.let { parts += "provider_total_ms=$it" }
        sleep.failureStage?.let { parts += "failure_stage=$it" }
        snapshot.vitals.providerSourceFrom?.let { parts += "vitals_source=$it" }
        return parts.joinToString("; ")
    }

    private fun mapHeartRate(
        snapshot: VivoPrivateHealthSnapshot,
        skipped: MutableList<String>,
    ): HeartRateSampleSpec? {
        val vital = snapshot.vitals.heartRate
        val reason = rejectVital(snapshot, vital, "heart_rate")
        if (reason != null) {
            skipped += reason
            return null
        }
        val bpm = vital.value!!.toLong()
        if (bpm !in MIN_PLAUSIBLE_BPM..MAX_PLAUSIBLE_BPM) {
            skipped += "heart_rate_implausible"
            return null
        }
        val at = vital.sourceEpochMs!!
        return HeartRateSampleSpec(
            clientRecordId = HEART_RATE_ID_PREFIX + at,
            startEpochMs = at,
            endEpochMs = at + SINGLE_SAMPLE_WINDOW_MS,
            sampleEpochMs = at,
            beatsPerMinute = bpm,
        )
    }

    private fun mapOxygenSaturation(
        snapshot: VivoPrivateHealthSnapshot,
        skipped: MutableList<String>,
    ): OxygenSaturationSpec? {
        val vital = snapshot.vitals.spo2
        val reason = rejectVital(snapshot, vital, "spo2")
        if (reason != null) {
            skipped += reason
            return null
        }
        val percent = vital.value!!
        if (percent <= MIN_PLAUSIBLE_SPO2 || percent > MAX_PLAUSIBLE_SPO2) {
            skipped += "spo2_implausible"
            return null
        }
        val at = vital.sourceEpochMs!!
        return OxygenSaturationSpec(
            clientRecordId = SPO2_ID_PREFIX + at,
            timeEpochMs = at,
            percent = percent,
        )
    }

    /** `null` when the vital is usable, otherwise a skip reason. */
    private fun rejectVital(
        snapshot: VivoPrivateHealthSnapshot,
        vital: VivoLatestVital,
        metric: String,
    ): String? {
        if (snapshot.vitals.status != PhoneHealthStatus.PASS) {
            return "${metric}_vitals_${snapshot.vitals.status.name.lowercase()}"
        }
        if (vital.status != PhoneHealthStatus.PASS) {
            return "${metric}_status_${vital.status.name.lowercase()}"
        }
        val value = vital.value
        val at = vital.sourceEpochMs
        if (value == null || value <= 0.0) return "${metric}_no_value"
        if (at == null || at <= 0L) return "${metric}_no_timestamp"
        return null
    }

    private val DAY_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}$")
}
