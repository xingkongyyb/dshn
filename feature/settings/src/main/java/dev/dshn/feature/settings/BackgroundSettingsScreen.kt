package dev.dshn.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.bridge.RootAuthStatus
import dev.dshn.core.ui.CopyableCodeBox
import dev.dshn.core.ui.DshnHeroCard
import dev.dshn.core.ui.DshnIconWell
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.SwitchRow
import dev.dshn.core.ui.hasNotificationPermission
import dev.dshn.core.ui.isIgnoringBatteryOptimizations
import dev.dshn.core.ui.openNotificationSettings
import dev.dshn.core.ui.rememberResumeTick
import dev.dshn.core.ui.requestIgnoreBatteryOptimizations
import dev.dshn.core.ui.tr

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackgroundSettingsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val semantic = LocalDshnColors.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val rootAuth by vm.rootAuthState.collectAsStateWithLifecycle()
    val tick = rememberResumeTick()
    val notifOk = remember(tick) { hasNotificationPermission(ctx) }
    val batteryOk = remember(tick) { isIgnoringBatteryOptimizations(ctx) }
    var asked by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true }
    val phantomCmd = "adb shell \"/system/bin/device_config put activity_manager max_phantom_processes 2147483647\""

    SecondaryScaffold(
        title = tr("后台运行", "Background"),
        subtitle = tr("保活策略 · 通知与电池优化", "Keep-alive · Notifications & battery"),
        onBack = onBack
    ) { inner ->
        SettingsList(inner) {
            item {
                val allOk = notifOk && batteryOk
                DshnHeroCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DshnIconWell(
                            icon = Icons.Rounded.BatteryChargingFull,
                            tint = if (allOk) semantic.success else semantic.warning,
                            size = 42.dp,
                            cornerRadius = 13.dp,
                            iconSize = 21.dp
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                if (allOk) tr("后台保活已就绪", "Background ready") else tr("建议完善系统后台权限", "Recommended permissions pending"),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                tr("避免长任务切到后台或息屏时被系统中断", "Keeps long-running agent tasks alive off-screen"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            text = if (notifOk) tr("通知: 已允许", "Notifications: On") else tr("通知: 未开启", "Notifications: Off"),
                            tone = if (notifOk) PillTone.SUCCESS else PillTone.WARNING,
                            showDot = true
                        )
                        StatusPill(
                            text = if (batteryOk) tr("电池: 不受限制", "Battery: Unrestricted") else tr("电池: 受系统优化", "Battery: Optimized"),
                            tone = if (batteryOk) PillTone.SUCCESS else PillTone.WARNING,
                            showDot = true
                        )
                    }
                }
            }
            item {
                SettingsGroup(tr("运行策略", "Behaviour")) {
                    SwitchRow(
                        title = tr("任务进行时保持唤醒", "Stay awake during tasks"),
                        subtitle = tr("只在 DSH 回复期间持有唤醒锁", "Holds a wake lock only while DSH is responding"),
                        icon = Icons.Rounded.Bolt,
                        iconTint = semantic.warning,
                        checked = settings.wakeLockDuringTurn,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(wakeLockDuringTurn = v) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("崩溃后自动重启", "Auto-restart after crashes"),
                        subtitle = tr("60 秒内最多自动重启 3 次", "Up to 3 restarts within 60 seconds"),
                        icon = Icons.Rounded.Autorenew,
                        iconTint = MaterialTheme.colorScheme.primary,
                        checked = settings.autoRestartRuntime,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(autoRestartRuntime = v) } }
                    )
                }
            }
            item {
                SettingsGroup(tr("系统权限", "System permissions")) {
                    SettingsRow(
                        title = tr("通知权限", "Notifications"),
                        subtitle = tr("显示运行状态和授权提醒", "Runtime status and approval alerts"),
                        icon = Icons.Rounded.Notifications,
                        iconTint = MaterialTheme.colorScheme.primary,
                        showChevron = false,
                        trailing = {
                            if (notifOk) StatusPill(tr("已允许", "Allowed"), PillTone.SUCCESS, showDot = true)
                            else FilledTonalButton(
                                shape = RoundedCornerShape(12.dp),
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !asked) {
                                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else openNotificationSettings(ctx)
                                }
                            ) { Text(tr("允许", "Allow")) }
                        }
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("电池不受限制", "Unrestricted battery"),
                        subtitle = tr("防止系统在后台杀掉运行环境", "Keeps the system from killing the runtime"),
                        icon = Icons.Rounded.BatteryChargingFull,
                        iconTint = semantic.success,
                        showChevron = false,
                        trailing = {
                            if (batteryOk) StatusPill(tr("已设置", "Done"), PillTone.SUCCESS, showDot = true)
                            else FilledTonalButton(
                                shape = RoundedCornerShape(12.dp),
                                onClick = { requestIgnoreBatteryOptimizations(ctx) }
                            ) { Text(tr("设置", "Set")) }
                        }
                    )
                }
            }
            item {
                SettingsGroup(
                    tr("幽灵进程限制（Android 12+）", "Phantom process limit (Android 12+)"),
                    footer = tr(
                        "Android 12 起系统会限制应用的子进程数量，可能导致长任务被杀。可以用电脑执行上面的命令解除，或在已授权 Root 时一键解除。",
                        "Android 12+ caps child processes, which can kill long tasks. Run the command above from a computer, or use Root if authorized."
                    )
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CopyableCodeBox(text = phantomCmd, onCopy = { vm.copyToClipboard("command", phantomCmd) })
                        if (rootAuth.status == RootAuthStatus.AUTHORIZED) {
                            Button(
                                onClick = { vm.applyPhantomProcessFixViaRoot() },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_phantom_root_fix_button")
                            ) { Text(tr("用 Root 一键解除", "Fix with Root")) }
                        }
                    }
                }
            }
        }
    }
}
