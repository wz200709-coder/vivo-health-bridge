package dev.akari.pulse.bridge

import dev.akari.pulse.bridge.healthconnect.HealthRecordMapper
import dev.akari.pulse.bridge.healthconnect.ExerciseKind
import dev.akari.pulse.bridge.healthconnect.SleepStageKind
import dev.akari.pulse.bridge.phonehealth.PhoneHealthStatus
import dev.akari.pulse.bridge.phonehealth.SleepStageInterval
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivity
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityCapability
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityOutcome
import dev.akari.pulse.bridge.phonehealth.VivoLatestVital
import dev.akari.pulse.bridge.phonehealth.VivoLatestVitals
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthCapability
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthSnapshot
import dev.akari.pulse.bridge.phonehealth.VivoPrivateOutcome
import dev.akari.pulse.bridge.phonehealth.VivoSleepDay
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HealthRecordMapperTest {

    @Test
    fun `sleep session becomes one padded record keyed by provider day`() {
        val snapshot = snapshot(
            sleep = sleepDay(
                light = listOf(SleepStageInterval(START, START + HOUR)),
                deep = listOf(SleepStageInterval(START + HOUR, START + 2 * HOUR)),
            ),
        )

        val mapped = HealthRecordMapper.map(snapshot)
        val sleep = assertNotNull(mapped.sleep)

        assertEquals("vivo-sleep-2026-12-16", sleep.clientRecordId)
        assertEquals(START, sleep.startEpochMs)
        assertEquals(END, sleep.endEpochMs)
        assertEquals(2, sleep.stages.size)
        assertTrue(sleep.notes.contains("source=vivo_phone"))
        assertTrue(sleep.notes.contains("provider_day=2026-12-16"))
    }

    @Test
    fun `stages are clipped to the session and made sequential`() {
        val snapshot = snapshot(
            sleep = sleepDay(
                // starts before the session, ends after it
                light = listOf(SleepStageInterval(START - HOUR, START + HOUR)),
                // overlaps the previous stage by 30 minutes
                deep = listOf(SleepStageInterval(START + 30 * MINUTE, START + 90 * MINUTE)),
                // entirely outside the session
                rem = listOf(SleepStageInterval(END + HOUR, END + 2 * HOUR)),
            ),
        )

        val sleep = assertNotNull(HealthRecordMapper.map(snapshot).sleep)
        val stages = sleep.stages

        assertEquals(2, stages.size)
        assertEquals(START, stages[0].startEpochMs)
        assertEquals(SleepStageKind.LIGHT, stages[0].stage)
        // the deep stage starts where the clipped light stage ended, so no overlap survives
        assertEquals(stages[0].endEpochMs, stages[1].startEpochMs)
        assertTrue(stages.all { it.startEpochMs >= START && it.endEpochMs <= END })
        assertTrue(stages.all { it.endEpochMs > it.startEpochMs })
    }

    @Test
    fun `sleep session keeps an empty stage list`() {
        val sleep = assertNotNull(HealthRecordMapper.map(snapshot(sleep = sleepDay())).sleep)

        assertTrue(sleep.stages.isEmpty())
        assertEquals(START, sleep.startEpochMs)
    }

    @Test
    fun `implausible sleep spans and inverted spans are dropped`() {
        val tooLong = sleepDay(
            start = START,
            end = START + 40 * HOUR,
        )
        val inverted = sleepDay(start = END, end = START)

        assertNull(HealthRecordMapper.map(snapshot(sleep = tooLong)).sleep)
        assertNull(HealthRecordMapper.map(snapshot(sleep = inverted)).sleep)
    }

    @Test
    fun `sleep without PASS status is dropped`() {
        val mapped = HealthRecordMapper.map(
            snapshot(sleep = sleepDay(status = PhoneHealthStatus.NO_DATA)),
        )

        assertNull(mapped.sleep)
        assertTrue(mapped.skipped.any { it.startsWith("sleep_status_") })
    }

    @Test
    fun `vitals map to single point records with stable ids`() {
        val first = HealthRecordMapper.map(snapshot())
        val second = HealthRecordMapper.map(snapshot())

        val hr = assertNotNull(first.heartRate)
        val spo2 = assertNotNull(first.oxygenSaturation)

        assertEquals("vivo-hr-$VITAL_AT", hr.clientRecordId)
        assertEquals(72L, hr.beatsPerMinute)
        assertEquals(hr.clientRecordId, assertNotNull(second.heartRate).clientRecordId)
        assertEquals("vivo-spo2-$VITAL_AT", spo2.clientRecordId)
        assertEquals(97.0, spo2.percent, 0.0001)
        assertEquals(spo2.clientRecordId, assertNotNull(second.oxygenSaturation).clientRecordId)
        assertEquals(
            listOf("vivo-sleep-2026-12-16", hr.clientRecordId, spo2.clientRecordId),
            first.recordIds,
        )
    }

    @Test
    fun `zero values and missing timestamps are rejected`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    heartRate = vital(value = 0.0, at = VITAL_AT),
                    spo2 = vital(value = 97.0, at = 0L, unit = "%"),
                ),
            ),
        )

        assertNull(mapped.heartRate)
        assertNull(mapped.oxygenSaturation)
        assertTrue(mapped.skipped.contains("heart_rate_no_value"))
        assertTrue(mapped.skipped.contains("spo2_no_timestamp"))
    }

    @Test
    fun `implausible vitals are rejected`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    heartRate = vital(value = 512.0, at = VITAL_AT),
                    spo2 = vital(value = 120.0, at = VITAL_AT, unit = "%"),
                ),
            ),
        )

        assertNull(mapped.heartRate)
        assertNull(mapped.oxygenSaturation)
        assertTrue(mapped.skipped.contains("heart_rate_implausible"))
        assertTrue(mapped.skipped.contains("spo2_implausible"))
    }

    @Test
    fun `non granted capability maps nothing`() {
        val mapped = HealthRecordMapper.map(
            snapshot(capability = VivoPrivateHealthCapability.NOT_GRANTED),
        )

        assertNull(mapped.sleep)
        assertNull(mapped.heartRate)
        assertNull(mapped.oxygenSaturation)
        assertTrue(mapped.recordIds.isEmpty())
        assertEquals(listOf("capability_not_granted"), mapped.skipped)
    }

    @Test
    fun `sleep id falls back to the local date of the end time`() {
        val sleep = assertNotNull(
            HealthRecordMapper.map(snapshot(sleep = sleepDay(sourceDay = null))).sleep,
        )

        assertEquals(
            "vivo-sleep-" + Instant.ofEpochMilli(END)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate(),
            sleep.clientRecordId,
        )
    }

    @Test
    fun `daily activity maps to three per-day routes from local midnight to observation time`() {
        val mapped = HealthRecordMapper.map(snapshot(), activity())

        val daily = assertNotNull(mapped.dailyActivity)
        assertEquals("2026-12-17", daily.day)
        assertEquals(ACTIVITY_DAY_START, daily.startEpochMs)
        assertEquals(ACTIVITY_AT, daily.endEpochMs)
        assertEquals(1234L, daily.steps)
        assertEquals(987.6, daily.distanceMeters, 0.0001)
        assertEquals(45.6, daily.caloriesKilocalories, 0.0001)
        assertEquals(
            listOf("vivo-steps-2026-12-17", "vivo-distance-2026-12-17", "vivo-active-calories-2026-12-17"),
            daily.recordIds,
        )
        assertEquals(
            listOf("vivo-sleep-2026-12-16", "vivo-hr-$VITAL_AT", "vivo-spo2-$VITAL_AT") + daily.recordIds,
            mapped.recordIds,
        )
    }

    @Test
    fun `daily activity is independent of the private provider capability`() {
        val mapped = HealthRecordMapper.map(
            snapshot(capability = VivoPrivateHealthCapability.NOT_GRANTED),
            activity(),
        )

        assertNotNull(mapped.dailyActivity)
        assertTrue(mapped.skipped.contains("capability_not_granted"))
        assertEquals(3, mapped.recordIds.size)
    }

    @Test
    fun `daily activity without PASS is skipped with a reason`() {
        val mapped = HealthRecordMapper.map(
            snapshot(),
            activity(
                status = PhoneHealthStatus.NO_DATA,
                outcome = VivoDailyActivityOutcome.PROVIDER_NO_DATA,
                steps = null,
                distance = null,
                calories = null,
            ),
        )

        assertNull(mapped.dailyActivity)
        assertTrue(mapped.skipped.contains("daily_activity_provider_no_data"))
    }

    @Test
    fun `negative or implausible daily activity is rejected`() {
        assertNull(HealthRecordMapper.map(snapshot(), activity(steps = -1L)).dailyActivity)
        assertNull(HealthRecordMapper.map(snapshot(), activity(steps = HealthRecordMapper.MAX_PLAUSIBLE_STEPS + 1)).dailyActivity)
        assertNull(HealthRecordMapper.map(snapshot(), activity(distance = 1.0e9)).dailyActivity)
        assertNull(HealthRecordMapper.map(snapshot(), activity(calories = 1.0e9)).dailyActivity)
        assertTrue(
            HealthRecordMapper.map(snapshot(), activity(calories = -1.0))
                .skipped.contains("daily_activity_implausible"),
        )
    }

    @Test
    fun `daily activity needs a valid date and a timestamp after local midnight`() {
        assertNull(HealthRecordMapper.map(snapshot(), activity(day = "2026-12-32")).dailyActivity)
        assertNull(HealthRecordMapper.map(snapshot(), activity(sampledAt = ACTIVITY_DAY_START)).dailyActivity)
        assertTrue(
            HealthRecordMapper.map(snapshot(), activity(sampledAt = ACTIVITY_DAY_START))
                .skipped.contains("daily_activity_span_invalid"),
        )
    }

    @Test
    fun `sleep provider NO_DATA falls back to the care sleep summary`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                sleep = sleepDay(status = PhoneHealthStatus.NO_DATA),
                vitals = vitals(careSleepValueMs = 6 * HOUR, careSleepExitEpochMs = END),
            ),
        )

        val sleep = assertNotNull(mapped.sleep)
        assertEquals(END - 6 * HOUR, sleep.startEpochMs)
        assertEquals(END, sleep.endEpochMs)
        assertEquals("vivo-sleep-2026-12-17", sleep.clientRecordId)
        assertTrue(sleep.stages.isEmpty())
        assertTrue(sleep.notes.contains("provider=care_sleep_summary"))
        assertTrue(mapped.skipped.none { it.startsWith("sleep_status_") })
    }

    @Test
    fun `care sleep fallback rejects an implausible duration`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                sleep = sleepDay(status = PhoneHealthStatus.NO_DATA),
                vitals = vitals(careSleepValueMs = 40 * HOUR, careSleepExitEpochMs = END),
            ),
        )

        assertNull(mapped.sleep)
        assertTrue(mapped.skipped.contains("sleep_care_span_implausible"))
    }

    @Test
    fun `the provider sleep record wins over the care fallback when both exist`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                sleep = sleepDay(light = listOf(SleepStageInterval(START, START + HOUR))),
                vitals = vitals(careSleepValueMs = 1 * HOUR, careSleepExitEpochMs = END),
            ),
        )

        val sleep = assertNotNull(mapped.sleep)
        assertEquals(START, sleep.startEpochMs)
        assertEquals(1, sleep.stages.size)
    }

    @Test
    fun `the latest care exercise summary becomes an exercise session`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    careExerciseType = 2,
                    careExerciseTimeStamp = EXERCISE_AT,
                    careExerciseCostTimeMs = 60_400L,
                    careExerciseValue = 138.42,
                    careExerciseCaloriesKcal = 10.325,
                    careSportRecordMainUnit = 5,
                ),
            ),
        )

        val exercise = assertNotNull(mapped.exerciseSession)
        assertEquals("vivo-exercise-$EXERCISE_AT", exercise.clientRecordId)
        assertEquals(EXERCISE_AT, exercise.startEpochMs)
        assertEquals(EXERCISE_AT + 60_400L, exercise.endEpochMs)
        assertEquals(ExerciseKind.RUNNING, exercise.kind)
        assertTrue(exercise.notes.contains("provider=care_exercise_summary"))
        assertTrue(exercise.notes.contains("exercise_type=2"))
        assertTrue(mapped.recordIds.contains(exercise.clientRecordId))
    }

    @Test
    fun `unknown exercise type falls back to the generic workout type`() {
        val mapped = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    careExerciseType = 99,
                    careExerciseTimeStamp = EXERCISE_AT,
                    careExerciseCostTimeMs = 60_000L,
                ),
            ),
        )

        assertEquals(ExerciseKind.OTHER, assertNotNull(mapped.exerciseSession).kind)
    }

    @Test
    fun `incomplete or implausible exercise summary is skipped`() {
        val incomplete = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    careExerciseType = 2,
                    careExerciseTimeStamp = EXERCISE_AT,
                    careExerciseCostTimeMs = null,
                ),
            ),
        )
        assertNull(incomplete.exerciseSession)
        assertTrue(incomplete.skipped.contains("exercise_fields_incomplete"))

        val tooLong = HealthRecordMapper.map(
            snapshot(
                vitals = vitals(
                    careExerciseType = 2,
                    careExerciseTimeStamp = EXERCISE_AT,
                    careExerciseCostTimeMs = HealthRecordMapper.MAX_EXERCISE_SPAN_MS + 1,
                ),
            ),
        )
        assertNull(tooLong.exerciseSession)
        assertTrue(tooLong.skipped.contains("exercise_span_implausible"))
    }

    private fun snapshot(
        capability: VivoPrivateHealthCapability = VivoPrivateHealthCapability.GRANTED,
        sleep: VivoSleepDay = sleepDay(),
        vitals: VivoLatestVitals = vitals(),
    ) = VivoPrivateHealthSnapshot(
        capability = capability,
        readAtEpochMs = FAILED_AT,
        readAt = "2026-12-17T00:00:00+08:00",
        timezone = "Asia/Shanghai",
        permissionGranted = capability == VivoPrivateHealthCapability.GRANTED,
        providersResolved = capability == VivoPrivateHealthCapability.GRANTED,
        sleep = sleep,
        vitals = vitals,
    )

    private fun sleepDay(
        status: PhoneHealthStatus = PhoneHealthStatus.PASS,
        sourceDay: String? = "2026-12-16",
        start: Long = START,
        end: Long = END,
        light: List<SleepStageInterval>? = null,
        deep: List<SleepStageInterval>? = null,
        rem: List<SleepStageInterval>? = null,
        awake: List<SleepStageInterval>? = null,
    ) = VivoSleepDay(
        status = status,
        outcome = VivoPrivateOutcome.PROVIDER_CALL_SUCCEEDED,
        sourceDay = sourceDay,
        sourceDayStartEpochMs = start,
        sleepStartEpochMs = start,
        sleepEndEpochMs = end,
        lightSleepIntervals = light,
        deepSleepIntervals = deep,
        remSleepIntervals = rem,
        awakeIntervals = awake,
        score = 82,
    )

    private fun vitals(
        heartRate: VivoLatestVital = vital(value = 72.0, at = VITAL_AT),
        spo2: VivoLatestVital = vital(value = 97.0, at = VITAL_AT, unit = "%"),
        stress: VivoLatestVital = vital(value = 30.0, at = VITAL_AT, unit = "score"),
        careSleepValueMs: Long? = null,
        careSleepExitEpochMs: Long? = null,
        careExerciseType: Int? = null,
        careExerciseValue: Double? = null,
        careExerciseCaloriesKcal: Double? = null,
        careExerciseCostTimeMs: Long? = null,
        careExerciseTimeStamp: Long? = null,
        careSportRecordMainUnit: Int? = null,
    ) = VivoLatestVitals(
        status = PhoneHealthStatus.PASS,
        outcome = VivoPrivateOutcome.PROVIDER_CALL_SUCCEEDED,
        heartRate = heartRate,
        spo2 = spo2,
        stress = stress,
        providerSourceFrom = "VIVO_WATCH",
        careSleepValueMs = careSleepValueMs,
        careSleepExitEpochMs = careSleepExitEpochMs,
        careExerciseType = careExerciseType,
        careExerciseValue = careExerciseValue,
        careExerciseCaloriesKcal = careExerciseCaloriesKcal,
        careExerciseCostTimeMs = careExerciseCostTimeMs,
        careExerciseTimeStamp = careExerciseTimeStamp,
        careSportRecordMainUnit = careSportRecordMainUnit,
    )

    private fun vital(
        value: Double?,
        at: Long?,
        unit: String = "bpm",
        status: PhoneHealthStatus = PhoneHealthStatus.PASS,
    ) = VivoLatestVital(
        status = status,
        outcome = VivoPrivateOutcome.PROVIDER_CALL_SUCCEEDED,
        value = value,
        unit = unit,
        sourceEpochMs = at,
        sourceTime = at?.let { "2026-12-16T08:10:00+08:00" },
    )

    private fun activity(
        status: PhoneHealthStatus = PhoneHealthStatus.PASS,
        outcome: VivoDailyActivityOutcome = VivoDailyActivityOutcome.PROVIDER_CALL_SUCCEEDED,
        day: String? = "2026-12-17",
        sampledAt: Long? = ACTIVITY_AT,
        steps: Long? = 1234L,
        distance: Double? = 987.6,
        calories: Double? = 45.6,
    ) = VivoDailyActivity(
        capability = VivoDailyActivityCapability.GRANTED,
        status = status,
        outcome = outcome,
        sourceDay = day,
        timezone = "Asia/Shanghai",
        sampledAtEpochMs = sampledAt,
        steps = steps,
        distanceMeters = distance,
        caloriesKilocalories = calories,
    )

    private companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE

        /** 2026-12-16 22:00 Asia/Shanghai. */
        private val START = Instant.parse("2026-12-16T14:00:00Z").toEpochMilli()

        /** 2026-12-17 06:00 Asia/Shanghai. */
        private val END = START + 8 * HOUR

        /** 2026-12-17 00:10 Asia/Shanghai, inside the session. */
        private val FAILED_AT = START + 2 * HOUR + 10 * MINUTE
        private val VITAL_AT = START + 2 * HOUR + 10 * MINUTE

        /** 2026-12-17 10:00 Asia/Shanghai. */
        private val ACTIVITY_AT = Instant.parse("2026-12-17T02:00:00Z").toEpochMilli()

        /** 2026-12-17 00:00 Asia/Shanghai. */
        private val ACTIVITY_DAY_START = Instant.parse("2026-12-16T16:00:00Z").toEpochMilli()

        /** 2026-12-08 16:43 Asia/Shanghai (the 户外跑步 record's displayed start time). */
        private val EXERCISE_AT = Instant.parse("2026-12-08T08:43:00Z").toEpochMilli()
    }
}
