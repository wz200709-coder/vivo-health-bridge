package dev.akari.pulse.bridge.phonehealth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Read model for vivo's daily activity summary
 * (`content://com.vivo.assistant.step.provider`).
 *
 * This provider is independent of the private sleep/vitals providers: it is guarded by the
 * normal install-time permission `com.vivo.assistant.StepProvider`, NOT by
 * `com.vivo.health.widget.permission`. The provider returns the current local-calendar-day
 * cumulative summary and exposes no source timestamp, so [sampledAtEpochMs] is observation time.
 */
@Serializable
enum class VivoDailyActivityCapability {
    GRANTED,
    NOT_GRANTED,
    UNSUPPORTED,
    ERROR,
}

@Serializable
enum class VivoDailyActivityOutcome {
    PROVIDER_CALL_SUCCEEDED,
    PROVIDER_NO_DATA,
    PROVIDER_CALL_FAILED,
    PARSE_FAILED,
    PERMISSION_NOT_GRANTED,
    PROVIDER_UNSUPPORTED,
}

@Serializable
data class VivoDailyActivity(
    val capability: VivoDailyActivityCapability,
    val status: PhoneHealthStatus,
    val outcome: VivoDailyActivityOutcome,
    @SerialName("source_day")
    val sourceDay: String? = null,
    val timezone: String? = null,
    @SerialName("sampled_at_epoch_ms")
    val sampledAtEpochMs: Long? = null,
    val steps: Long? = null,
    @SerialName("distance_m")
    val distanceMeters: Double? = null,
    @SerialName("calories_kcal")
    val caloriesKilocalories: Double? = null,
    @SerialName("failure_stage")
    val failureStage: String? = null,
    @SerialName("exception_type")
    val exceptionType: String? = null,
    @SerialName("exception_message")
    val exceptionMessage: String? = null,
) {
    companion object {
        const val PERMISSION = "com.vivo.assistant.StepProvider"
        const val PROVIDER_URI = "content://com.vivo.assistant.step.provider"
        const val METHOD_CAN_STEP = "canJoviStep"
        const val METHOD_TODAY_ACTIVITY = "updateTodaySportAIDLBean"
        const val KEY_IGNORE = "ignore"
        const val KEY_CAN_STEP = "can_step"
        const val KEY_STEP = "step"
        const val KEY_DISTANCE = "distance"
        const val KEY_CALORIE = "calorie"
    }
}
