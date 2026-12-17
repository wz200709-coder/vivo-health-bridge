package dev.akari.pulse.bridge

import android.app.Application
import android.util.Log
import dev.akari.pulse.bridge.sync.SyncScheduler

/**
 * Registers the periodic sync job.
 *
 * `WorkManager` is initialised by its own `androidx.startup` provider, which runs before
 * `Application.onCreate`, so calling [SyncScheduler.ensurePeriodic] here is safe.
 */
class BridgeApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        SyncScheduler.ensurePeriodic(this)
        Log.i(LOG_TAG, "periodic sync registered")
    }

    companion object {
        const val LOG_TAG = "AkariBridge"
    }
}
