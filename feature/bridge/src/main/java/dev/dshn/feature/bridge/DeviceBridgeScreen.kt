package dev.dshn.feature.bridge

import android.Manifest
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.ScreenSearchDesktop
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.bridge.AdbPairingStage
import dev.dshn.app.bridge.RootAuthStatus
import dev.dshn.app.bridge.WirelessAdbClient
import dev.dshn.app.data.VirtualDisplayResolutionPreset
import dev.dshn.app.security.RootPolicyMode
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.DshnHeroCard
import dev.dshn.core.ui.DshnIconWell
import dev.dshn.core.ui.DshnSectionCard
import dev.dshn.core.ui.DshnSegmentedControl
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SegmentedOption
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.SwitchRow
import dev.dshn.core.ui.hasNotificationPermission
import dev.dshn.core.ui.openAccessibilitySettings
import dev.dshn.core.ui.openAppDetails
import dev.dshn.core.ui.openDeveloperOptions
import dev.dshn.core.ui.tr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceBridgeScreen(
    vm: DeviceBridgeViewModel,
    onBack: () -> Unit,
    onOpenLab: () -> Unit
) {
    val ctx = LocalContext.current
    val semantic = LocalDshnColors.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val accConnected by vm.accessibilityConnected.collectAsStateWithLifecycle()
    val endpoints by vm.discoveredAdbEndpoints.collectAsStateWithLifecycle()
    val scanning by vm.adbScanning.collectAsStateWithLifecycle()
    val pairing by vm.adbPairingState.collectAsStateWithLifecycle()
    val probe by vm.adbProbeState.collectAsStateWithLifecycle()
    val rootAuth by vm.rootAuthState.collectAsStateWithLifecycle()
    val rootAuthorizing by vm.rootAuthorizing.collectAsStateWithLifecycle()
    val vdState by vm.virtualDisplayState.collectAsStateWithLifecycle()
    val vdFrame by vm.virtualDisplayFrame.collectAsStateWithLifecycle()
    val bridgeSessionApprovals by vm.bridgeSessionApprovals.collectAsStateWithLifecycle()
    val audit by vm.auditEntries.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        vm.onEntered()
    }
    LaunchedEffect(vdState.active) {
        while (vdState.active) {
            vm.pollVirtualDisplayFrameOnce()
            delay(450)
        }
    }

    var confirmDisableConfirm by remember { mutableStateOf(false) }
    var confirmCustomRoot by remember { mutableStateOf(false) }
    var confirmClearAudit by remember { mutableStateOf(false) }
    var endpointDraft by remember(settings.lastAdbEndpoint) { mutableStateOf(settings.lastAdbEndpoint ?: "127.0.0.1:5555") }
    var pairingEndpointDraft by remember { mutableStateOf("") }
    var pairingCodeDraft by remember { mutableStateOf("") }
    var showManualPairing by remember { mutableStateOf(false) }
    var suDraft by remember(settings.customSuBinaryPath) { mutableStateOf(settings.customSuBinaryPath.orEmpty()) }
    var vdPkgDraft by remember { mutableStateOf("com.android.settings") }
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.startAdbPairingNotificationListener(ctx)
        }
    }

    LaunchedEffect(pairing.pairingHost, pairing.pairingPort) {
        val host = pairing.pairingHost
        if (!host.isNullOrBlank() && pairing.pairingPort in 1..65535) {
            pairingEndpointDraft = "$host:${pairing.pairingPort}"
        }
    }
    LaunchedEffect(pairing.connectedEndpoint) {
        val ep = pairing.connectedEndpoint
        if (!ep.isNullOrBlank()) {
            endpointDraft = ep
        }
    }

    val master = settings.bridgeEnabled
    val anyOn = master || settings.allowAccessibilityRead || settings.allowAccessibilityControl ||
        settings.allowAdbBridge || settings.allowRootBridge || settings.allowVirtualDisplay
    val rootAuthorized = rootAuth.status == RootAuthStatus.AUTHORIZED
    val adbReady = probe.authorized || pairing.stage == AdbPairingStage.PAIRED_AND_CONNECTED
    val vdSupported = Build.VERSION.SDK_INT >= 34

    SecondaryScaffold(
        title = tr("设备桥与 Root", "Device bridge & Root"),
        subtitle = tr("虚拟副屏与受控设备自动化", "Virtual display & controlled automation"),
        onBack = onBack,
        actions = {
            TextButton(
                onClick = onOpenLab,
                modifier = Modifier.testTag("bridge_open_lab_action")
            ) { Text(tr("调试台", "Lab")) }
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. Master Control Hero Card (Stitch device-bridge.html)
            item {
                DshnHeroCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DshnIconWell(
                            icon = Icons.Rounded.Shield,
                            tint = if (master) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                            size = 40.dp,
                            cornerRadius = 12.dp,
                            iconSize = 20.dp
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = tr("启用设备桥", "Enable device bridge"),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = tr(
                                    "允许智能体在明确授权后读取屏幕、控制虚拟副屏或执行受控 ADB / Root 命令，全程记录审计日志。",
                                    "Lets the agent inspect the screen, run virtual displays, or invoke allow-listed ADB/Root commands with full audit logs."
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = master,
                            onCheckedChange = { v -> vm.setBridgeEnabled(v) }
                        )
                    }

                    HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            text = if (rootAuthorized) tr("Root: 已就绪", "Root: Ready") else tr("Root: 未授权", "Root: Off"),
                            tone = if (rootAuthorized) PillTone.SUCCESS else PillTone.NEUTRAL,
                            showDot = true
                        )
                        StatusPill(
                            text = if (adbReady) tr("无线 ADB: 已连接", "ADB: Ready") else tr("无线 ADB: 待连接", "ADB: Standby"),
                            tone = if (adbReady) PillTone.SUCCESS else PillTone.NEUTRAL,
                            showDot = true
                        )
                        StatusPill(
                            text = if (accConnected) tr("无障碍: 已连接", "Acc: On") else tr("无障碍: 未开启", "Acc: Off"),
                            tone = if (accConnected) PillTone.SUCCESS else PillTone.NEUTRAL,
                            showDot = true
                        )
                    }

                    if (anyOn) {
                        OutlinedButton(
                            onClick = { vm.lockAllDeviceBridgeSwitches() },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bridge_lock_all_button")
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("一键全部关闭并撤销 Root", "Turn everything off & revoke Root"))
                        }
                    }
                }
            }

            if (bridgeSessionApprovals.hasAnyGrant) {
                item {
                    val summaryText = if (bridgeSessionApprovals.trustAllNonMandatory) {
                        tr(
                            "本次运行已记住：全部常规设备操作免弹窗确认（高危强制 Root 仍需确认）。",
                            "Remembered for this session: all standard device actions auto-approved (mandatory Root still prompts)."
                        )
                    } else {
                        val groups = bridgeSessionApprovals.trustedGroups
                            .map { bridgeCapabilityGroupLabel(it) }
                            .joinToString("、")
                        tr(
                            "本次运行已记住免确认：$groups",
                            "Remembered auto-allow groups: $groups"
                        )
                    }
                    InfoBanner(
                        text = summaryText,
                        tone = PillTone.SUCCESS,
                        actionLabel = tr("重置", "Reset"),
                        onAction = { vm.clearBridgeSessionApprovals() }
                    )
                }
            }

            // 2. Featured Background Virtual Display Card (Stitch device-bridge.html)
            if (vdSupported) {
                item {
                    val vdTone = when {
                        vdState.active -> PillTone.SUCCESS
                        vdState.starting -> PillTone.INFO
                        !vdState.lastError.isNullOrBlank() -> PillTone.ERROR
                        else -> PillTone.NEUTRAL
                    }
                    val vdLabel = when {
                        vdState.active -> "Display #${vdState.displayId} · ${vdState.driver}"
                        vdState.starting -> tr("启动中…", "Starting…")
                        else -> tr("待机", "Standby")
                    }
                    val preset = settings.virtualDisplayPreset

                    DshnSectionCard(
                        title = tr("后台虚拟副屏", "Background virtual display"),
                        subtitle = tr("Android 14+ 独立虚拟屏 · Rust JPEG 帧编码", "Android 14+ off-screen display · Rust JPEG"),
                        icon = Icons.Rounded.Monitor,
                        iconTint = if (vdState.active) semantic.success else MaterialTheme.colorScheme.primary,
                        trailing = { StatusPill(vdLabel, vdTone, showDot = true) }
                    ) {
                        // Miniature dark screen preview / live interactive preview
                        if (!vdState.active) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = semantic.terminalBg,
                                border = BorderStroke(1.dp, semantic.cardBorder.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${preset.width} × ${preset.height} · ${preset.dpi} dpi",
                                        color = semantic.terminalFg,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = vdState.lastError?.takeIf { it.isNotBlank() }
                                            ?: tr("独立后台屏幕不打扰主屏，需开启 Root 或无线 ADB 通道", "Runs off-screen without disturbing main display · requires Root or Wireless ADB"),
                                        color = if (!vdState.lastError.isNullOrBlank()) MaterialTheme.colorScheme.error else semantic.terminalFg.copy(alpha = 0.65f),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = buildString {
                                        append("${vdState.width}×${vdState.height} @${vdState.dpi}dpi")
                                        append(if (vdState.rustEncoder) " · Rust JPEG" else " · Android JPEG")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (vdState.topComponent.isNotBlank()) {
                                    Text(
                                        text = vdState.topComponent.substringAfterLast('/'),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Pill segmented resolution preset bar (Stitch device-bridge.html)
                        DshnSegmentedControl(
                            options = VirtualDisplayResolutionPreset.entries.map { p ->
                                SegmentedOption(
                                    value = p,
                                    label = shortPresetLabel(p),
                                    enabled = !vdState.starting,
                                    testTag = "vd_preset_${p.name}"
                                )
                            },
                            selected = settings.virtualDisplayPreset,
                            onSelect = { vm.setVirtualDisplayPreset(it) }
                        )

                        // Primary + Secondary action row
                        if (!vdState.active) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    enabled = !vdState.starting && (settings.allowRootBridge || settings.allowAdbBridge),
                                    onClick = { vm.openVirtualDisplay() },
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(vertical = 12.dp),
                                    modifier = Modifier.weight(1.3f)
                                ) {
                                    if (vdState.starting) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                        Spacer(Modifier.width(6.dp))
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(tr("启动虚拟副屏", "Start display"), maxLines = 1)
                                }
                                FilledTonalButton(
                                    onClick = onOpenLab,
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(vertical = 12.dp),
                                    modifier = Modifier.weight(0.9f)
                                ) {
                                    Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("调试台", "Lab"), maxLines = 1)
                                }
                            }
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { vm.closeVirtualDisplay() },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) { Text(tr("关闭虚拟屏", "Stop")) }
                                FilledTonalButton(
                                    onClick = { vm.sendVirtualDisplayKey("back") },
                                    shape = RoundedCornerShape(12.dp)
                                ) { Text(tr("返回", "Back")) }
                                FilledTonalButton(
                                    onClick = { vm.refreshVirtualDisplayFrame(skipUnchanged = false) },
                                    shape = RoundedCornerShape(12.dp)
                                ) { Text(tr("刷新", "Refresh")) }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = vdPkgDraft,
                                    onValueChange = { vdPkgDraft = it },
                                    singleLine = true,
                                    label = { Text(tr("应用包名", "Package name")) },
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    enabled = vdPkgDraft.contains('.'),
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = { vm.launchAppOnVirtualDisplay(vdPkgDraft.trim()) }
                                ) { Text(tr("打开", "Launch")) }
                            }
                            val previewBmp = remember(vdFrame?.timestampMs) {
                                vdFrame?.jpegBytes?.let { bytes ->
                                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(vdState.width.toFloat() / vdState.height.toFloat())
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(semantic.terminalBg)
                                    .pointerInput(vdState.width, vdState.height) {
                                        detectTapGestures { offset ->
                                            if (size.width > 0 && size.height > 0) {
                                                val vx = (offset.x / size.width) * vdState.width
                                                val vy = (offset.y / size.height) * vdState.height
                                                vm.tapOnVirtualDisplay(vx, vy)
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (previewBmp != null) {
                                    Image(
                                        bitmap = previewBmp,
                                        contentDescription = tr("后台虚拟屏实时预览（点击可操控）", "Live virtual display preview (tap to interact)"),
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        tr("等待虚拟屏渲染首帧，点击上方「打开」启动一个应用试试", "Waiting for first frame; launch an app above to render"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.terminalFg.copy(alpha = 0.72f),
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Controllable Capabilities Card
            item {
                SettingsGroup(tr("可控设备能力", "Capabilities")) {
                    SwitchRow(
                        title = tr("读取屏幕与传感器", "Read screen & sensors"),
                        subtitle = tr("界面结构、截图、设备信息", "UI tree, screenshots, device info"),
                        icon = Icons.Rounded.ScreenSearchDesktop,
                        iconTint = MaterialTheme.colorScheme.primary,
                        checked = settings.allowAccessibilityRead,
                        enabled = master,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(allowAccessibilityRead = v) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("操控屏幕", "Control the screen"),
                        subtitle = tr("点按、滑动、输入文字、返回/主页", "Tap, swipe, type, back/home"),
                        icon = Icons.Rounded.TouchApp,
                        iconTint = MaterialTheme.colorScheme.tertiary,
                        checked = settings.allowAccessibilityControl,
                        enabled = master,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(allowAccessibilityControl = v) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("ADB 命令", "ADB commands"),
                        subtitle = tr("仅限白名单内的结构化命令", "Allow-listed, structured commands only"),
                        icon = Icons.Rounded.Cable,
                        iconTint = MaterialTheme.colorScheme.primary,
                        checked = settings.allowAdbBridge,
                        enabled = master,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(allowAdbBridge = v) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("Root 命令", "Root commands"),
                        subtitle = if (rootAuthorized) tr("通过已授权的 su 执行", "Runs through authorized su") else tr("需要先在下方授权 Root", "Authorize Root below first"),
                        icon = Icons.Rounded.AdminPanelSettings,
                        iconTint = MaterialTheme.colorScheme.error,
                        checked = settings.allowRootBridge,
                        enabled = master,
                        onCheckedChange = { v -> vm.updateSettings { it.copy(allowRootBridge = v) } }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("后台虚拟屏（Android 14+）", "Background virtual display (Android 14+)"),
                        subtitle = if (vdSupported) {
                            tr("经 Root 或无线 ADB 独立建屏，不打扰主屏（含 Rust 帧编码）", "Off-screen virtual display via Root or Wireless ADB (Rust JPEG)")
                        } else {
                            tr("当前系统低于 Android 14，暂不支持", "Requires Android 14+ (API 34+)")
                        },
                        icon = Icons.Rounded.Monitor,
                        iconTint = semantic.success,
                        checked = settings.allowVirtualDisplay,
                        enabled = master && vdSupported,
                        onCheckedChange = { v ->
                            vm.updateSettings { it.copy(allowVirtualDisplay = v) }
                            if (!v && vdState.active) vm.closeVirtualDisplay()
                        }
                    )
                    SettingsDivider()
                    SwitchRow(
                        title = tr("高危操作逐次确认", "Confirm risky actions"),
                        subtitle = tr("强烈建议保持开启", "Strongly recommended"),
                        icon = Icons.Rounded.Shield,
                        iconTint = semantic.warning,
                        checked = settings.requirePerCallConfirmation,
                        onCheckedChange = { v ->
                            if (!v) confirmDisableConfirm = true
                            else vm.updateSettings { it.copy(requirePerCallConfirmation = true) }
                        }
                    )
                }
            }

            // 4. Accessibility Service
            item {
                SettingsGroup(
                    tr("无障碍服务", "Accessibility service"),
                    footer = tr(
                        "安卓 13 起，非应用商店安装的应用需要先在「应用信息 › 右上角菜单」中允许受限设置，然后再到无障碍里开启「DSHN Device Bridge」。",
                        "On Android 13+, sideloaded apps must first allow restricted settings (App info › top-right menu), then enable \"DSHN Device Bridge\" in Accessibility."
                    )
                ) {
                    SettingsRow(
                        title = "DSHN Device Bridge",
                        subtitle = if (accConnected) tr("服务已连接", "Service connected") else tr("服务未开启", "Service not enabled"),
                        icon = Icons.Rounded.TouchApp,
                        iconTint = if (accConnected) semantic.success else MaterialTheme.colorScheme.primary,
                        showChevron = false,
                        trailing = {
                            StatusPill(
                                if (accConnected) tr("已连接", "Connected") else tr("未连接", "Off"),
                                if (accConnected) PillTone.SUCCESS else PillTone.NEUTRAL,
                                showDot = true
                            )
                        }
                    )
                    Row(
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { openAccessibilitySettings(ctx) },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(tr("打开无障碍设置", "Accessibility settings")) }
                        OutlinedButton(
                            onClick = { openAppDetails(ctx) },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(tr("应用信息", "App info")) }
                    }
                }
            }

            // 5. Wireless ADB (PC-free pairing)
            item {
                val pairingEndpoints = endpoints.filter { it.serviceType == WirelessAdbClient.SERVICE_PAIRING }
                val connectEndpoints = endpoints.filter { it.serviceType != WirelessAdbClient.SERVICE_PAIRING }
                val pairingBusy = pairing.stage == AdbPairingStage.PAIRING || pairing.stage == AdbPairingStage.CONNECTING
                val pairingTone = when (pairing.stage) {
                    AdbPairingStage.PAIRED_AND_CONNECTED -> PillTone.SUCCESS
                    AdbPairingStage.PAIRED_ONLY,
                    AdbPairingStage.SEARCHING,
                    AdbPairingStage.PAIRING_SERVICE_FOUND,
                    AdbPairingStage.PAIRING,
                    AdbPairingStage.CONNECTING -> PillTone.INFO
                    AdbPairingStage.ERROR -> PillTone.ERROR
                    AdbPairingStage.IDLE -> if (probe.authorized) PillTone.SUCCESS else PillTone.NEUTRAL
                }
                val pairingBadge = when (pairing.stage) {
                    AdbPairingStage.SEARCHING -> tr("监听中", "Listening")
                    AdbPairingStage.PAIRING_SERVICE_FOUND -> tr("已发现配对端口", "Port found")
                    AdbPairingStage.PAIRING -> tr("配对中…", "Pairing…")
                    AdbPairingStage.CONNECTING -> tr("自动连接中…", "Connecting…")
                    AdbPairingStage.PAIRED_AND_CONNECTED -> tr("已配对并连接", "Paired & Ready")
                    AdbPairingStage.PAIRED_ONLY -> tr("已配对", "Paired")
                    AdbPairingStage.ERROR -> tr("配对失败", "Failed")
                    AdbPairingStage.IDLE -> if (probe.authorized) tr("已连接", "Connected") else tr("未配对", "Ready")
                }

                SettingsGroup(
                    tr("无线 ADB（免电脑自主配对）", "Wireless ADB (PC-free pairing)"),
                    footer = tr(
                        "无电脑方案：点「开启配对通知监听」→ 打开「开发者选项 › 无线调试 › 使用配对码配对设备」→ 保持弹窗不关闭，下拉通知栏输入 6 位配对码即可自动配对并连接。也可继续使用电脑 adb tcpip 5555 连接 127.0.0.1:5555。",
                        "PC-free: tap \"Start pairing listener\" → open Developer options › Wireless debugging › Pair with pairing code → pull down the notification shade and enter the 6-digit code. PC `adb tcpip 5555` also remains supported."
                    )
                ) {
                    SettingsRow(
                        title = when {
                            probe.authorized || pairing.stage == AdbPairingStage.PAIRED_AND_CONNECTED ->
                                tr("已配对并连接", "Paired & connected")
                            !settings.lastAdbEndpoint.isNullOrBlank() ->
                                tr("上次连接：", "Last: ") + settings.lastAdbEndpoint
                            else -> tr("尚未连接无线 ADB", "Wireless ADB not connected")
                        },
                        subtitle = pairing.message.takeIf { it.isNotBlank() }
                            ?: probe.summary.takeIf { it.isNotBlank() }
                            ?: tr("支持 Android 11+ 本机自主无线调试配对，无需连接电脑", "Supports on-device Android 11+ Wireless debugging pairing without a PC"),
                        icon = Icons.Rounded.Cable,
                        iconTint = if (probe.isError || pairing.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        showChevron = false,
                        trailing = {
                            if (probe.probing || pairingBusy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                StatusPill(pairingBadge, pairingTone, showDot = true)
                            }
                        }
                    )
                    Column(
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (pairing.serviceRunning) {
                                OutlinedButton(
                                    onClick = { vm.stopAdbPairingNotificationListener(ctx) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.testTag("bridge_adb_stop_pairing_listener")
                                ) { Text(tr("停止配对监听", "Stop listener")) }
                            } else {
                                Button(
                                    onClick = {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission(ctx)) {
                                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            vm.startAdbPairingNotificationListener(ctx)
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.testTag("bridge_adb_start_pairing_listener")
                                ) { Text(tr("开启配对通知监听", "Start pairing listener")) }
                            }
                            FilledTonalButton(
                                onClick = { openDeveloperOptions(ctx) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("bridge_open_dev_options")
                            ) { Text(tr("打开开发者选项", "Developer options")) }
                            TextButton(onClick = { showManualPairing = !showManualPairing }) {
                                Text(if (showManualPairing) tr("收起手动配对", "Hide manual") else tr("分屏手动配对", "Manual pair"))
                            }
                        }

                        if (showManualPairing || pairingEndpoints.isNotEmpty()) {
                            HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))
                            Text(
                                tr("分屏 / 手动配对（输入配对端口与 6 位配对码）", "Split-screen / manual pairing"),
                                style = MaterialTheme.typography.labelLarge
                            )
                            if (pairingEndpoints.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    for (ep in pairingEndpoints) {
                                        FilterChip(
                                            selected = pairingEndpointDraft == "${ep.host}:${ep.port}",
                                            onClick = { pairingEndpointDraft = "${ep.host}:${ep.port}" },
                                            label = { Text(tr("配对端口 ", "Pair ") + "${ep.host}:${ep.port}") }
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = pairingEndpointDraft,
                                    onValueChange = { pairingEndpointDraft = it },
                                    singleLine = true,
                                    label = { Text(tr("IP:配对端口", "IP:pairing port")) },
                                    placeholder = { Text("192.168.1.x:37xxx") },
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .testTag("bridge_adb_pair_endpoint_input")
                                )
                                OutlinedTextField(
                                    value = pairingCodeDraft,
                                    onValueChange = { s -> pairingCodeDraft = s.filter { it.isDigit() }.take(8) },
                                    singleLine = true,
                                    label = { Text(tr("6位配对码", "6-digit code")) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(0.9f)
                                        .testTag("bridge_adb_pair_code_input")
                                )
                            }
                            Button(
                                enabled = !pairingBusy && pairingEndpointDraft.contains(':') && pairingCodeDraft.length >= 6,
                                shape = RoundedCornerShape(12.dp),
                                onClick = {
                                    val (h, p) = parseHostPort(pairingEndpointDraft)
                                    vm.pairWirelessAdb(h, p, pairingCodeDraft)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("bridge_adb_pair_submit_button")
                            ) {
                                if (pairingBusy) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                    Spacer(Modifier.width(8.dp))
                                    Text(tr("配对并自动连接中…", "Pairing & connecting…"))
                                } else {
                                    Text(tr("配对并自动连接", "Pair & auto-connect"))
                                }
                            }
                        }

                        HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = endpointDraft,
                                onValueChange = { endpointDraft = it },
                                singleLine = true,
                                label = { Text(tr("调试端口 地址:端口", "Connect host:port")) },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("bridge_adb_endpoint_input")
                            )
                            Button(
                                enabled = endpointDraft.contains(':') && !probe.probing,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("bridge_adb_connect_button"),
                                onClick = {
                                    val (host, port) = parseHostPort(endpointDraft)
                                    vm.testAdbConnection(host, port, settings.adbTransportMode)
                                }
                            ) { Text(tr("连接", "Connect")) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                tr("已发现无线调试端口（${connectEndpoints.size}）", "Discovered debug ports (${connectEndpoints.size})"),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { vm.toggleAdbDiscovery() }) {
                                if (scanning) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (scanning) tr("停止扫描", "Stop") else tr("扫描", "Scan"))
                            }
                        }
                        for (ep in connectEndpoints) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        endpointDraft = "${ep.host}:${ep.port}"
                                        vm.testAdbConnection(ep.host, ep.port, settings.adbTransportMode)
                                    }
                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Wifi, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(ep.serviceName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${ep.host}:${ep.port}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(tr("连接", "Connect"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            // 6. Root Authorization
            item {
                val (rootText, rootTone) = when (rootAuth.status) {
                    RootAuthStatus.AUTHORIZED -> tr("已授权", "Authorized") to PillTone.SUCCESS
                    RootAuthStatus.NO_SU_BINARY -> tr("未检测到 su", "No su") to PillTone.NEUTRAL
                    RootAuthStatus.DENIED -> tr("被拒绝", "Denied") to PillTone.ERROR
                    RootAuthStatus.REVOKED -> tr("已撤销", "Revoked") to PillTone.WARNING
                    RootAuthStatus.ERROR -> tr("出错", "Error") to PillTone.ERROR
                    RootAuthStatus.NOT_AUTHORIZED -> tr("未授权", "Not authorized") to PillTone.WARNING
                    RootAuthStatus.UNKNOWN -> tr("未检测", "Unknown") to PillTone.NEUTRAL
                }
                SettingsGroup(
                    tr("Root 授权（可选）", "Root authorization (optional)"),
                    footer = tr(
                        "仅支持 Magisk / KernelSU / SukiSU / APatch 等标准 su 授权。任何模式下都禁止访问 DSHN 自身的密钥与审计目录。",
                        "Only standard su managers (Magisk / KernelSU / SukiSU / APatch) are supported. DSHN's own secrets and audit folder are always off-limits."
                    )
                ) {
                    SettingsRow(
                        title = tr("超级用户", "Superuser"),
                        subtitle = buildString {
                            append(rootAuth.suBinaryPath ?: tr("未检测到 su", "su not found"))
                            if (rootAuth.suManagerHint.isNotBlank()) append(" · ").append(rootAuth.suManagerHint)
                            if (rootAuth.selinuxMode.isNotBlank()) append(" · SELinux ").append(rootAuth.selinuxMode)
                        },
                        icon = Icons.Rounded.AdminPanelSettings,
                        iconTint = MaterialTheme.colorScheme.error,
                        showChevron = false,
                        trailing = { StatusPill(rootText, rootTone, showDot = true) }
                    )
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (rootAuthorized) {
                                OutlinedButton(
                                    onClick = { vm.revokeRootAuthorization() },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.testTag("bridge_root_revoke_button"),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) { Text(tr("撤销授权", "Revoke")) }
                            } else {
                                Button(
                                    onClick = { vm.requestRootAuthorization() },
                                    enabled = !rootAuthorizing,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.testTag("bridge_root_request_button")
                                ) {
                                    if (rootAuthorizing) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                        Spacer(Modifier.width(8.dp))
                                        Text(tr("等待授权弹窗…", "Waiting for prompt…"))
                                    } else Text(tr("申请 Root 授权", "Request Root"))
                                }
                            }
                            TextButton(onClick = { vm.probeRootEnvironment() }) { Text(tr("重新检测", "Detect")) }
                        }
                        Text(tr("命令策略", "Command policy"), style = MaterialTheme.typography.labelLarge)
                        PolicyOption(
                            selected = settings.rootPolicyMode == RootPolicyMode.ALLOWLIST_ONLY,
                            title = tr("仅白名单（推荐）", "Allow-list only (recommended)"),
                            subtitle = tr("只能执行预设的安全命令", "Only predefined safe commands")
                        ) { vm.setRootPolicyMode(RootPolicyMode.ALLOWLIST_ONLY) }
                        PolicyOption(
                            selected = settings.rootPolicyMode == RootPolicyMode.CUSTOM_WITH_CONFIRM,
                            title = tr("自定义命令 + 强制逐次确认", "Custom commands + mandatory confirmation"),
                            subtitle = tr("每条命令都必须由你手动批准", "You must approve every command")
                        ) {
                            if (settings.rootPolicyMode != RootPolicyMode.CUSTOM_WITH_CONFIRM) confirmCustomRoot = true
                        }
                        Text(tr("授权有效期", "Authorization lifetime"), style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                15 to tr("15 分钟", "15 min"),
                                30 to tr("30 分钟", "30 min"),
                                60 to tr("1 小时", "1 hour"),
                                0 to tr("手动撤销", "Until revoked")
                            ).forEach { (mins, label) ->
                                FilterChip(
                                    selected = settings.rootSessionTtlMinutes == mins,
                                    onClick = { vm.setRootSessionTtl(mins) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = suDraft,
                                onValueChange = { suDraft = it },
                                singleLine = true,
                                label = { Text(tr("自定义 su 路径（留空自动检测）", "Custom su path (blank = auto)")) },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                vm.updateSettings { it.copy(customSuBinaryPath = suDraft.trim().ifEmpty { null }) }
                                vm.probeRootEnvironment()
                            }) { Text(tr("保存", "Save")) }
                        }
                    }
                }
            }

            // 7. Recent Device Activity Audit Log
            item {
                SettingsGroup(tr("最近审计记录", "Recent device activity")) {
                    if (audit.isEmpty()) {
                        Text(
                            tr("暂无记录", "Nothing yet"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    audit.take(6).forEachIndexed { i, e ->
                        if (i > 0) SettingsDivider(indent = 16.dp)
                        val d = e.decision.lowercase()
                        val tone = when {
                            "block" in d || "denied" in d || "error" in d || "unauthorized" in d -> PillTone.ERROR
                            "allow" in d -> PillTone.SUCCESS
                            else -> PillTone.NEUTRAL
                        }
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "${e.tool} · ${e.summary}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    timeFmt.format(Date(e.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            StatusPill(e.decision, tone)
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (audit.isNotEmpty()) TextButton(onClick = { confirmClearAudit = true }) { Text(tr("清空", "Clear")) }
                        TextButton(onClick = onOpenLab) {
                            Icon(Icons.Rounded.Science, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("打开调试台", "Open lab"))
                        }
                    }
                }
            }
        }
    }

    if (confirmDisableConfirm) {
        ConfirmDialog(
            title = tr("关闭逐次确认？", "Turn off confirmations?"),
            text = tr(
                "关闭后，DSH 执行点按、输入、ADB 和 Root 等操作时将不再询问你。屏幕上的内容可能诱导智能体做出危险操作。",
                "DSH will tap, type and run ADB/Root commands without asking. On-screen content could trick the agent into harmful actions."
            ),
            confirmLabel = tr("仍然关闭", "Turn off"),
            destructive = true,
            onConfirm = { vm.updateSettings { it.copy(requirePerCallConfirmation = false) } },
            onDismiss = { confirmDisableConfirm = false }
        )
    }
    if (confirmClearAudit) {
        ConfirmDialog(
            title = tr("清空设备操作记录？", "Clear device activity log?"),
            text = tr(
                "所有设备桥与 Root 操作的审计记录将被永久删除，无法恢复。",
                "All device bridge and Root audit entries will be permanently deleted."
            ),
            confirmLabel = tr("清空", "Clear"),
            destructive = true,
            onConfirm = { vm.clearAuditEntries() },
            onDismiss = { confirmClearAudit = false }
        )
    }
    if (confirmCustomRoot) {
        ConfirmDialog(
            title = tr("允许自定义 Root 命令？", "Allow custom Root commands?"),
            text = tr(
                "DSH 将可以请求执行任意 Root 命令（危险的分区/系统命令仍会被拦截），每条都需要你手动确认。",
                "DSH may request arbitrary Root commands (destructive partition/system commands stay blocked). Each one needs your approval."
            ),
            confirmLabel = tr("允许", "Allow"),
            destructive = true,
            onConfirm = { vm.setRootPolicyMode(RootPolicyMode.CUSTOM_WITH_CONFIRM) },
            onDismiss = { confirmCustomRoot = false }
        )
    }
}

@Composable
private fun shortPresetLabel(preset: VirtualDisplayResolutionPreset): String = when (preset) {
    VirtualDisplayResolutionPreset.COMPACT_540P -> "540p"
    VirtualDisplayResolutionPreset.STANDARD_720P -> "720p"
    VirtualDisplayResolutionPreset.HD_900P -> "900p"
    VirtualDisplayResolutionPreset.FHD_1080P -> "1080p"
    VirtualDisplayResolutionPreset.LANDSCAPE_720P -> tr("横屏", "Wide")
}

@Composable
private fun PolicyOption(selected: Boolean, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
