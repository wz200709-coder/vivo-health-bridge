package dev.akari.pulse.bridge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.akari.pulse.bridge.healthconnect.HealthConnectAvailability
import dev.akari.pulse.bridge.phonehealth.PhoneHealthStatus
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivity
import dev.akari.pulse.bridge.phonehealth.VivoDailyActivityCapability
import dev.akari.pulse.bridge.phonehealth.VivoPrivateHealthCapability
import dev.akari.pulse.bridge.sync.SyncOutcome
import dev.akari.pulse.bridge.sync.SyncStatus
import androidx.activity.compose.rememberLauncherForActivityResult

@Composable
fun HealthBridgeScreen(viewModel: BridgeViewModel = viewModel()) {
    val state by viewModel.uiState.collectAsState()
    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted -> viewModel.onHealthPermissionsResult(granted) }
    // A periodic sync can finish while the app is in the background: re-read state whenever
    // the screen comes back to the foreground so the cards never show a stale result.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("vivo 健康小桥", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "把手机本地的 vivo 健康数据写进 Health Connect。应用没有联网权限，数据不出本机。",
                style = MaterialTheme.typography.bodyMedium,
            )

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Health Connect")
                    MoneyRow("可用性", availabilityLabel(state.availability))
                    MoneyRow(
                        "写权限",
                        if (state.missingPermissions.isEmpty()) {
                            "${state.required.size - state.missingPermissions.size}/${state.required.size} 已授予"
                        } else {
                            "缺 ${state.missingPermissions.size} 项：" + state.missingPermissions.joinToString(", ") { it.substringAfterLast('.') }
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { permissionLauncher.launch(state.required) },
                            enabled = state.availability == HealthConnectAvailability.AVAILABLE,
                        ) { Text("授权写权限") }
                        OutlinedButton(
                            onClick = { viewModel.syncNow() },
                            enabled = state.healthConnectReady && !state.loading,
                        ) { Text("立即同步") }
                    }
                    if (state.availability == HealthConnectAvailability.PROVIDER_UPDATE_REQUIRED) {
                        Hint("系统里的 Health Connect 需要更新后才能写入。")
                    } else if (state.availability == HealthConnectAvailability.NOT_SUPPORTED) {
                        Hint("这台设备没有 Health Connect。Android 14 起随系统提供。")
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("vivo 私有数据源")
                    MoneyRow("读取权限", capabilityLabel(state.capability))
                    MoneyRow("睡眠状态", state.sleepStatus?.name ?: "—")
                    MoneyRow("睡眠日期", state.sleepDay ?: "—")
                    MoneyRow(
                        "睡眠区间",
                        if (state.sleepStartEpochMs != null && state.sleepEndEpochMs != null) {
                            "${SyncStatus.format(state.sleepStartEpochMs!!)} → ${SyncStatus.format(state.sleepEndEpochMs!!)}"
                        } else {
                            "—"
                        },
                    )
                    MoneyRow("睡眠阶段段数", state.sleepStageCount.toString())
                    MoneyRow("心率（最新）", state.heartRate ?: "—")
                    MoneyRow("血氧（最新）", state.spo2 ?: "—")
                    if (state.capability == VivoPrivateHealthCapability.NOT_GRANTED) {
                        Hint(
                            "vivo 的读取权限是 signature 级，界面上无法授予。请连接电脑执行：\n" +
                                "adb shell pm grant dev.akari.pulse.bridge com.vivo.health.widget.permission",
                        )
                    } else if (state.capability == VivoPrivateHealthCapability.UNSUPPORTED) {
                        Hint("没有找到 vivo 健康 provider，这台机型可能不支持。")
                    } else if (state.capability == VivoPrivateHealthCapability.ERROR) {
                        Hint("读取 vivo provider 时出错，详见 logcat 中 AkariVivoPrivate 的输出。")
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val activity = state.activity
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("今日活动（vivo 计步）")
                    MoneyRow("读取权限", activityCapabilityLabel(activity?.capability))
                    MoneyRow("数据日期", activity?.sourceDay ?: "—")
                    MoneyRow("步数", activityStepsText(activity))
                    MoneyRow("距离", activityDistanceText(activity))
                    MoneyRow("活动热量", activityCaloriesText(activity))
                    val hint = when {
                        activity == null -> "尚未读取今日活动。"
                        activity.status == PhoneHealthStatus.PASS -> null
                        activity.capability == VivoDailyActivityCapability.NOT_GRANTED ->
                            "缺少 ${VivoDailyActivity.PERMISSION}（普通权限，安装时授予）。"
                        activity.capability == VivoDailyActivityCapability.UNSUPPORTED ->
                            "这台手机没有 vivo 计步 provider。"
                        activity.capability == VivoDailyActivityCapability.ERROR ->
                            "读取今日活动失败（${activity.failureStage ?: activity.outcome.name}）。"
                        else -> "没有可用的今日活动数据（${activity.outcome.name}）。"
                    }
                    hint?.let { Hint(it) }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("最近一次同步")
                    MoneyRow("结果", outcomeLabel(state.syncStatus))
                    MoneyRow("尝试时间", state.syncStatus.attemptedAtLabel)
                    MoneyRow("成功时间", state.syncStatus.succeededAtLabel)
                    MoneyRow("本次写入", "${state.syncStatus.writtenRecords} 条")
                    MoneyRow("累计写入", "${state.syncStatus.totalWrittenRecords} 条")
                    if (state.syncStatus.message.isNotBlank()) {
                        Hint(state.syncStatus.message)
                    }
                    if (state.syncStatus.skipped.isNotEmpty()) {
                        Hint("跳过原因：" + state.syncStatus.skipped.joinToString(", "))
                    }
                    HorizontalDivider()
                    Hint("后台每 1 小时同步一次（WorkManager 周期任务，无网络约束）。")
                }
            }

            state.message?.let { Hint(it) }

            Text(
                "说明：写入睡眠、心率、血氧、步数、距离、活动热量、锻炼。" +
                    "今日活动按天同一 id 更新，数值不变不重写；重复数据靠 clientRecordId 与本地账本去重。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun MoneyRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            modifier = Modifier.padding(end = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun availabilityLabel(availability: HealthConnectAvailability?): String = when (availability) {
    null -> "检查中…"
    HealthConnectAvailability.AVAILABLE -> "可用"
    HealthConnectAvailability.PROVIDER_UPDATE_REQUIRED -> "需要更新 provider"
    HealthConnectAvailability.NOT_SUPPORTED -> "不支持"
}

private fun capabilityLabel(capability: VivoPrivateHealthCapability?): String = when (capability) {
    null -> "—"
    VivoPrivateHealthCapability.GRANTED -> "已授予"
    VivoPrivateHealthCapability.NOT_GRANTED -> "未授予"
    VivoPrivateHealthCapability.UNSUPPORTED -> "机型不支持"
    VivoPrivateHealthCapability.ERROR -> "探测失败"
}

private fun outcomeLabel(status: SyncStatus): String = when (status.outcome) {
    SyncOutcome.NEVER_RUN -> "尚未运行"
    SyncOutcome.SUCCESS -> "成功"
    SyncOutcome.NOTHING_TO_SYNC -> "无新增数据"
    SyncOutcome.HEALTH_CONNECT_UNAVAILABLE -> "Health Connect 不可用"
    SyncOutcome.HEALTH_CONNECT_PERMISSION_MISSING -> "缺 Health Connect 写权限"
    SyncOutcome.VIVO_PERMISSION_MISSING -> "缺 vivo 读取权限"
    SyncOutcome.VIVO_UNSUPPORTED -> "机型不支持 vivo provider"
    SyncOutcome.VIVO_READ_FAILED -> "读取失败"
    SyncOutcome.MAPPING_EMPTY -> "没有可写入的数据"
    SyncOutcome.WRITE_FAILED -> "写入失败"
}

private fun activityCapabilityLabel(capability: VivoDailyActivityCapability?): String = when (capability) {
    null -> "—"
    VivoDailyActivityCapability.GRANTED -> "已授予"
    VivoDailyActivityCapability.NOT_GRANTED -> "未授予"
    VivoDailyActivityCapability.UNSUPPORTED -> "机型不支持"
    VivoDailyActivityCapability.ERROR -> "探测失败"
}

private fun activityStepsText(activity: VivoDailyActivity?): String {
    if (activity == null || activity.status != PhoneHealthStatus.PASS) return "—"
    return activity.steps?.toString() ?: "—"
}

private fun activityDistanceText(activity: VivoDailyActivity?): String {
    if (activity == null || activity.status != PhoneHealthStatus.PASS) return "—"
    val meters = activity.distanceMeters ?: return "—"
    return if (meters >= 1000.0) "%.2f km".format(meters / 1000.0) else "%.0f m".format(meters)
}

private fun activityCaloriesText(activity: VivoDailyActivity?): String {
    if (activity == null || activity.status != PhoneHealthStatus.PASS) return "—"
    val kcal = activity.caloriesKilocalories ?: return "—"
    return "%.1f kcal".format(kcal)
}
