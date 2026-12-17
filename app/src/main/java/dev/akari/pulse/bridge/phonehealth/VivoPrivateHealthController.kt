package dev.akari.pulse.bridge.phonehealth

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Reads the vivo private providers and keeps the last snapshot in memory.
 *
 * The upstream Akari Pulse controller also persisted every snapshot into the Room repository.
 * The bridge has no database: the snapshot is used once per sync run and then dropped, so the
 * only thing that survives a run is the record identifier ledger in [dev.akari.pulse.bridge.sync].
 */
class VivoPrivateHealthController(
    private val reader: VivoPrivateHealthReader,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(VivoPrivateHealthReader(context))

    private val _state = MutableStateFlow<VivoPrivateHealthSnapshot?>(null)

    /** Last snapshot, or `null` before the first [refresh]. Never leaves this process. */
    val state: StateFlow<VivoPrivateHealthSnapshot?> = _state.asStateFlow()

    suspend fun refresh(): VivoPrivateHealthSnapshot = withContext(dispatcher) {
        val snapshot = reader.read()
        _state.value = snapshot
        Log.i(
            LOG_TAG,
            "read capability=${snapshot.capability} outcome=${snapshot.sleep.outcome} " +
                "sleep=${snapshot.sleep.status} vitals=${snapshot.vitals.status}",
        )
        snapshot
    }

    companion object {
        const val LOG_TAG = "AkariVivoPrivate"
    }
}
