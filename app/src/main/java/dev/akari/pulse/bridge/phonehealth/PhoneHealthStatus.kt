package dev.akari.pulse.bridge.phonehealth

import kotlinx.serialization.Serializable

/**
 * Whether a phone-health read returned usable values. This is the only piece of the upstream
 * phone-activity model the simplified bridge needs; step/distance/calorie models and their
 * provider were removed with the `com.vivo.assistant.StepProvider` permission.
 */
@Serializable
enum class PhoneHealthStatus {
    PASS,
    NO_DATA,
    ERROR,
}
