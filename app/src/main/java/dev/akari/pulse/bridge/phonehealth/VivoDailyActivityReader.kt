package dev.akari.pulse.bridge.phonehealth

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.time.Instant
import java.time.ZoneId

/**
 * Reads vivo's current-day activity summary (steps, distance, calories) through the community
 * verified (upstream) `com.vivo.assistant.step.provider` contract.
 *
 * The `ignore=true` extra is invariant: it keeps any caller-supplied values out of vivo's explicit
 * setter branch. The provider returns today's cumulative summary; it is never summed again here.
 * Every failure is returned as an explicit status — nothing is invented or carried over.
 */
class VivoDailyActivityReader(context: Context) {

    private val appContext: Context = context.applicationContext

    fun read(): VivoDailyActivity {
        val sampledAt = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(sampledAt).atZone(zone).toLocalDate().toString()

        fun failed(
            capability: VivoDailyActivityCapability,
            status: PhoneHealthStatus,
            outcome: VivoDailyActivityOutcome,
            stage: String,
            error: Throwable? = null,
        ): VivoDailyActivity {
            Log.w(LOG_TAG, "activity read capability=$capability outcome=$outcome stage=$stage")
            return VivoDailyActivity(
                capability = capability,
                status = status,
                outcome = outcome,
                sourceDay = day,
                timezone = zone.id,
                sampledAtEpochMs = sampledAt,
                failureStage = stage,
                exceptionType = error?.javaClass?.name,
                exceptionMessage = error?.message?.take(MAX_DIAGNOSTIC_LENGTH),
            )
        }

        if (appContext.checkSelfPermission(VivoDailyActivity.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return failed(
                VivoDailyActivityCapability.NOT_GRANTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PERMISSION_NOT_GRANTED,
                "permission",
            )
        }

        val resolver = appContext.contentResolver
        val providerUri = Uri.parse(VivoDailyActivity.PROVIDER_URI)

        val capability: Bundle? = try {
            resolver.call(providerUri, VivoDailyActivity.METHOD_CAN_STEP, null, null)
        } catch (e: SecurityException) {
            return failed(
                VivoDailyActivityCapability.NOT_GRANTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PERMISSION_NOT_GRANTED,
                "capability_call",
                e,
            )
        } catch (e: Exception) {
            return failed(
                VivoDailyActivityCapability.ERROR,
                PhoneHealthStatus.ERROR,
                VivoDailyActivityOutcome.PROVIDER_CALL_FAILED,
                "capability_call",
                e,
            )
        }

        if (capability == null) {
            return failed(
                VivoDailyActivityCapability.UNSUPPORTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PROVIDER_UNSUPPORTED,
                "capability_call",
            )
        }

        val canStep = capability.get(VivoDailyActivity.KEY_CAN_STEP).asIntegral()
        if (canStep != 1L) {
            return failed(
                VivoDailyActivityCapability.GRANTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PROVIDER_NO_DATA,
                "capability_can_step",
            )
        }

        val extras = Bundle().apply { putBoolean(VivoDailyActivity.KEY_IGNORE, true) }
        val bundle: Bundle? = try {
            resolver.call(providerUri, VivoDailyActivity.METHOD_TODAY_ACTIVITY, null, extras)
        } catch (e: SecurityException) {
            return failed(
                VivoDailyActivityCapability.NOT_GRANTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PERMISSION_NOT_GRANTED,
                "provider_call",
                e,
            )
        } catch (e: Exception) {
            return failed(
                VivoDailyActivityCapability.ERROR,
                PhoneHealthStatus.ERROR,
                VivoDailyActivityOutcome.PROVIDER_CALL_FAILED,
                "provider_call",
                e,
            )
        }

        if (bundle == null) {
            return failed(
                VivoDailyActivityCapability.GRANTED,
                PhoneHealthStatus.NO_DATA,
                VivoDailyActivityOutcome.PROVIDER_NO_DATA,
                "provider_call",
            )
        }

        val steps = bundle.get(VivoDailyActivity.KEY_STEP).asIntegral()
        val distance = bundle.get(VivoDailyActivity.KEY_DISTANCE).asFiniteDouble()
        val calories = bundle.get(VivoDailyActivity.KEY_CALORIE).asFiniteDouble()
        if (steps == null || steps < 0L || distance == null || distance < 0.0 ||
            calories == null || calories < 0.0
        ) {
            return failed(
                VivoDailyActivityCapability.GRANTED,
                PhoneHealthStatus.ERROR,
                VivoDailyActivityOutcome.PARSE_FAILED,
                "provider_bundle",
            )
        }

        Log.i(LOG_TAG, "activity read capability=GRANTED outcome=PROVIDER_CALL_SUCCEEDED")
        return VivoDailyActivity(
            capability = VivoDailyActivityCapability.GRANTED,
            status = PhoneHealthStatus.PASS,
            outcome = VivoDailyActivityOutcome.PROVIDER_CALL_SUCCEEDED,
            sourceDay = day,
            timezone = zone.id,
            sampledAtEpochMs = sampledAt,
            steps = steps,
            distanceMeters = distance,
            caloriesKilocalories = calories,
        )
    }

    /** Accepts any numeric bundle value that is an exact integer in Long range. */
    private fun Any?.asIntegral(): Long? {
        val number = this as? Number ?: return null
        val value = number.toDouble()
        if (!value.isFinite() || value % 1.0 != 0.0) return null
        if (value < Long.MIN_VALUE.toDouble() || value > Long.MAX_VALUE.toDouble()) return null
        return value.toLong()
    }

    private fun Any?.asFiniteDouble(): Double? {
        val number = this as? Number ?: return null
        val value = number.toDouble()
        return if (value.isFinite()) value else null
    }

    companion object {
        const val LOG_TAG = "AkariVivoActivity"
        private const val MAX_DIAGNOSTIC_LENGTH = 2048
    }
}
