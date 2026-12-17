package dev.akari.pulse.bridge.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.akari.pulse.bridge.healthconnect.HealthConnectAvailability
import dev.akari.pulse.bridge.healthconnect.HealthConnectGateway
import dev.akari.pulse.bridge.healthconnect.REQUIRED_WRITE_PERMISSIONS
import dev.akari.pulse.bridge.phonehealth.PhoneHealthStatus
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivity
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityReader
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthCapability
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthController
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthSnapshot
import dev.akari.pulse.bridge.sync.SyncScheduler
import dev.akari.pulse.bridge.sync.SyncStatus
import dev.akari.pulse.bridge.sync.SyncStatusStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BridgeUiState(
    val loading: Boolean = true,
    val availability: HealthConnectAvailability? = null,
    val granted: Set<String> = emptySet(),
    val required: Set<String> = REQUIRED_WRITE_PERMISSIONS,
    val capability: VivoPrivateHealthCapability? = null,
    val sleepStatus: PhoneHealthStatus? = null,
    val sleepDay: String? = null,
    val sleepStartEpochMs: Long? = null,
    val sleepEndEpochMs: Long? = null,
    val sleepStageCount: Int = 0,
    val heartRate: String? = null,
    val spo2: String? = null,
    val stress: String? = null,
    val activity: VivoDailyActivity? = null,
    val syncStatus: SyncStatus = SyncStatus(),
    val message: String? = null,
) {
    val missingPermissions: List<String>
        get() = (required - granted).sorted()

    val healthConnectReady: Boolean
        get() = availability == HealthConnectAvailability.AVAILABLE && missingPermissions.isEmpty()
}

private data class LoadedBridgeState(
    val availability: HealthConnectAvailability,
    val granted: Set<String>,
    val snapshot: VivoPrivateHealthSnapshot?,
    val activity: VivoDailyActivity?,
    val status: SyncStatus,
)

class BridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val gateway = HealthConnectGateway(application)
    private val controller = VivoPrivateHealthController(application)
    private val statusStore = SyncStatusStore(application)

    private val _uiState = MutableStateFlow(BridgeUiState())
    val uiState: StateFlow<BridgeUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) {
                val availability = runCatching { gateway.availability() }
                    .getOrDefault(HealthConnectAvailability.NOT_SUPPORTED)
                val granted = if (availability == HealthConnectAvailability.AVAILABLE) {
                    runCatching { gateway.grantedPermissions() }.getOrDefault(emptySet())
                } else {
                    emptySet()
                }
                val snapshot = runCatching { controller.refresh() }.getOrNull()
                val activity = runCatching { VivoDailyActivityReader(getApplication<Application>()).read() }.getOrNull()
                val status = statusStore.read()
                LoadedBridgeState(availability, granted, snapshot, activity, status)
            }
            val availability = state.availability
            val snapshot = state.snapshot
            _uiState.value = _uiState.value.copy(
                loading = false,
                availability = availability,
                granted = state.granted,
                capability = snapshot?.capability,
                sleepStatus = snapshot?.sleep?.status,
                sleepDay = snapshot?.sleep?.sourceDay,
                sleepStartEpochMs = snapshot?.sleep?.sleepStartEpochMs,
                sleepEndEpochMs = snapshot?.sleep?.sleepEndEpochMs,
                sleepStageCount = snapshot?.sleep?.let { sleep ->
                    listOf(
                        sleep.lightSleepIntervals,
                        sleep.deepSleepIntervals,
                        sleep.remSleepIntervals,
                        sleep.awakeIntervals,
                    ).sumOf { it?.size ?: 0 }
                } ?: 0,
                heartRate = snapshot?.vitals?.heartRate?.describe(),
                spo2 = snapshot?.vitals?.spo2?.describe(),
                stress = snapshot?.vitals?.stress?.describe(),
                activity = state.activity,
                syncStatus = state.status,
            )
        }
    }

    fun onHealthPermissionsResult(granted: Set<String>) {
        _uiState.value = _uiState.value.copy(
            granted = granted,
            message = if (granted.containsAll(REQUIRED_WRITE_PERMISSIONS)) {
                "Health Connect 写权限已授予"
            } else {
                "仍有未授予的写权限：${(REQUIRED_WRITE_PERMISSIONS - granted).size} 项"
            },
        )
        refresh()
    }

    fun syncNow() {
        val application = getApplication<Application>()
        SyncScheduler.syncNow(application)
        val before = statusStore.read().attemptedAtEpochMs
        _uiState.value = _uiState.value.copy(message = "已触发一次同步，正在等待结果…")
        viewModelScope.launch {
            // WorkManager does not guarantee an immediate start, so 2.5 s was a guess. Wait
            // until the worker actually records a newer attempt (or give up after a minute).
            val deadline = System.currentTimeMillis() + SYNC_WAIT_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                delay(1_000)
                if (statusStore.read().attemptedAtEpochMs != before) break
            }
            refresh()
            if (statusStore.read().attemptedAtEpochMs == before) {
                _uiState.value = _uiState.value.copy(
                    message = "同步仍在排队或执行，稍后回到本页会自动刷新结果。",
                )
            }
        }
    }

    companion object {
        private const val SYNC_WAIT_TIMEOUT_MS = 60_000L

        private fun dev.akari.pulse.bridge.phonehealth.VivoLatestVital.describe(): String {
            val value = value
            if (value == null) return "无数据（${status.name}）"
            val at = sourceEpochMs?.let { SyncStatus.format(it) } ?: "时间未知"
            return "$value $unit @ $at"
        }
    }
}
