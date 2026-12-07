package dev.dshn.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.data.AppLocaleMode
import dev.dshn.app.data.AppThemeMode
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.core.ui.BrandMark
import dev.dshn.core.ui.ChoiceDialog
import dev.dshn.core.ui.DshnHeroCard
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.acpApprovalPolicyLabel
import dev.dshn.core.ui.appVersionName
import dev.dshn.core.ui.tierLabel
import dev.dshn.core.ui.tr

@Composable
internal fun SettingsList(inner: PaddingValues, content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(inner),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content
    )
}

@Composable
internal fun runtimeStateText(state: RuntimeLifecycleState): Pair<String, PillTone> = when (state) {
    RuntimeLifecycleState.HEALTHY -> tr("运行中", "Running") to PillTone.SUCCESS
    RuntimeLifecycleState.STARTING -> tr("正在启动", "Starting") to PillTone.WARNING
    RuntimeLifecycleState.DEGRADED -> tr("运行不稳定", "Degraded") to PillTone.WARNING
    RuntimeLifecycleState.STOPPING -> tr("正在停止", "Stopping") to PillTone.NEUTRAL
    RuntimeLifecycleState.STOPPED -> tr("未启动", "Stopped") to PillTone.NEUTRAL
    RuntimeLifecycleState.ERROR -> tr("出错", "Error") to PillTone.ERROR
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsHomeScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    onOpenModel: () -> Unit,
    onOpenPermission: () -> Unit,
    onOpenPlugins: () -> Unit,
    onOpenDeviceBridge: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBackground: () -> Unit,
    onOpenEnvironment: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onReopenSetup: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val ctx = LocalContext.current
    val semantic = LocalDshnColors.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasApiKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val hasDeepSeekAccount by vm.hasDeepSeekAccount.collectAsStateWithLifecycle()
    val hasThirdParty by vm.hasConfiguredThirdPartyProvider.collectAsStateWithLifecycle()
    val hasAnyCredential by vm.hasAnyModelCredential.collectAsStateWithLifecycle()
    val manifest by vm.envManifest.collectAsStateWithLifecycle()
    val envInstall by vm.envInstallProgress.collectAsStateWithLifecycle()
    val runtime by vm.runtimeStatus.collectAsStateWithLifecycle()
    val pluginsSnapshot by vm.pluginsSnapshot.collectAsStateWithLifecycle()
    var showTheme by remember { mutableStateOf(false) }
    var showLang by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.onSettingsHomeEntered()
    }

    val themeName = when (settings.themeMode) {
        AppThemeMode.LIGHT -> tr("浅色", "Light")
        AppThemeMode.DARK -> tr("深色", "Dark")
        AppThemeMode.SYSTEM -> tr("跟随系统", "System")
    }
    val langName = when (settings.localeMode) {
        AppLocaleMode.ZH -> "简体中文"
        AppLocaleMode.EN -> "English"
        AppLocaleMode.SYSTEM -> tr("跟随系统", "System")
    }
    val runtimeUp = runtime.state == RuntimeLifecycleState.HEALTHY || runtime.state == RuntimeLifecycleState.DEGRADED
    val (rtText, rtTone) = when {
        envInstall.inProgress -> tr(
            "正在初始化 ${(envInstall.fraction * 100).toInt()}%",
            "Unpacking ${(envInstall.fraction * 100).toInt()}%"
        ) to PillTone.INFO
        !manifest.rootfsReady && !runtimeUp -> tr("环境未就绪", "Env not ready") to PillTone.WARNING
        else -> runtimeStateText(runtime.state)
    }

    SecondaryScaffold(title = tr("设置", "Settings"), onBack = onBack) { inner ->
        SettingsList(inner) {
            // Hero identity & live health card (Stitch settings-home.html)
            item {
                DshnHeroCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(size = 50.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "DeepSeek Harness Native",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = semantic.subtleBg,
                                    border = BorderStroke(1.dp, semantic.cardBorder)
                                ) {
                                    Text(
                                        text = "v${appVersionName(ctx)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                                if (manifest.dshVersion.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                    ) {
                                        Text(
                                            text = "DSH ${manifest.dshVersion}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            text = if (manifest.rootfsReady && runtimeUp) "$rtText · Ubuntu 24.04" else rtText,
                            tone = rtTone,
                            showDot = true
                        )
                        val credPillLabel = when {
                            hasDeepSeekAccount && hasApiKey -> tr("官方账号 + Key", "Account + Key")
                            hasDeepSeekAccount -> tr("DeepSeek 账号已登录", "DeepSeek signed in")
                            hasApiKey -> tr("官方 API Key 已设置", "API key set")
                            hasThirdParty -> tr("第三方 OpenAI 已配置", "Third-party ready")
                            else -> tr("未配置模型凭证", "No model key")
                        }
                        StatusPill(
                            text = credPillLabel,
                            tone = if (hasAnyCredential) PillTone.SUCCESS else PillTone.WARNING,
                            showDot = true
                        )
                    }
                }
            }

            // Group 1: Model & Capabilities
            item {
                val modelSummary = buildList {
                    if (hasDeepSeekAccount) add(tr("官方账号", "Account"))
                    if (hasApiKey) add(tr("官方 Key", "Official key"))
                    if (hasThirdParty) add(tr("第三方 OpenAI", "3rd-party"))
                }.joinToString(" · ").ifEmpty { tr("点击登录或填写 API Key", "Sign in or add API key") }
                val enabledPluginsCount = pluginsSnapshot?.bundles?.count { it.enabled }
                val pluginsSubtitle = when {
                    enabledPluginsCount != null -> tr(
                        "内置 pnpm ${pluginsSnapshot?.pnpmVersion ?: "10.34.9"} · 已启用 $enabledPluginsCount 个",
                        "Bundled pnpm ${pluginsSnapshot?.pnpmVersion ?: "10.34.9"} · $enabledPluginsCount enabled"
                    )
                    else -> tr("内置 pnpm 10.34.9 · 管理内置与本地插件", "Bundled pnpm 10.34.9 · Manage bundles")
                }

                SettingsGroup(tr("模型与能力", "Agent & capabilities")) {
                    SettingsRow(
                        title = tr("模型与 API Key", "Model & API key"),
                        icon = Icons.Rounded.Key,
                        iconTint = MaterialTheme.colorScheme.primary,
                        subtitle = modelSummary,
                        onClick = onOpenModel
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("执行权限与工作目录", "Permissions & workspace"),
                        icon = Icons.Rounded.Security,
                        iconTint = semantic.warning,
                        subtitle = tierLabel(settings.permissionMode) + " · " + acpApprovalPolicyLabel(settings.acpApprovalPolicy),
                        onClick = onOpenPermission
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("插件管理", "Plugins"),
                        icon = Icons.Rounded.Extension,
                        iconTint = MaterialTheme.colorScheme.tertiary,
                        subtitle = pluginsSubtitle,
                        onClick = onOpenPlugins
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("设备桥与 Root", "Device bridge & Root"),
                        icon = Icons.Rounded.DeveloperBoard,
                        iconTint = if (settings.bridgeEnabled) semantic.success else MaterialTheme.colorScheme.secondary,
                        subtitle = tr("虚拟副屏 · ADB 与受控 Root 自动化", "Virtual display · ADB & Root automation"),
                        trailing = {
                            StatusPill(
                                text = if (settings.bridgeEnabled) tr("已开启", "On") else tr("待机", "Off"),
                                tone = if (settings.bridgeEnabled) PillTone.SUCCESS else PillTone.NEUTRAL
                            )
                        },
                        onClick = onOpenDeviceBridge
                    )
                }
            }

            // Group 2: Runtime & System
            item {
                SettingsGroup(tr("运行与系统", "Runtime & system")) {
                    SettingsRow(
                        title = tr("运行环境", "Runtime environment"),
                        icon = Icons.Rounded.Storage,
                        iconTint = MaterialTheme.colorScheme.tertiary,
                        subtitle = if (manifest.rootfsReady) {
                            buildString {
                                append("Ubuntu 24.04")
                                if (manifest.nodeVersion.isNotBlank()) append(" · Node ").append(manifest.nodeVersion.removePrefix("v"))
                                if (manifest.dshVersion.isNotBlank()) append(" · DSH ").append(manifest.dshVersion)
                            }
                        } else {
                            tr("内置离线环境尚未初始化", "Bundled runtime not initialized")
                        },
                        trailing = { StatusPill(rtText, rtTone, showDot = true) },
                        onClick = onOpenEnvironment
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("终端", "Terminal"),
                        icon = Icons.Rounded.Terminal,
                        iconTint = MaterialTheme.colorScheme.primary,
                        subtitle = tr("Rust PTY 原生交互终端（容器 / Root）", "Native Rust PTY shell (Ubuntu / Host Root)"),
                        onClick = onOpenTerminal
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("后台运行", "Background"),
                        icon = Icons.Rounded.BatteryChargingFull,
                        iconTint = semantic.success,
                        subtitle = tr("保活、通知提醒与电池优化", "Keep-alive, notifications & battery"),
                        onClick = onOpenBackground
                    )
                }
            }

            // Group 3: Preferences
            item {
                SettingsGroup(tr("常规偏好", "Preferences")) {
                    SettingsRow(
                        title = tr("外观", "Appearance"),
                        icon = Icons.Rounded.Palette,
                        iconTint = MaterialTheme.colorScheme.primary,
                        subtitle = themeName,
                        onClick = { showTheme = true }
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("语言", "Language"),
                        icon = Icons.Rounded.Language,
                        iconTint = MaterialTheme.colorScheme.secondary,
                        subtitle = langName,
                        onClick = { showLang = true }
                    )
                }
            }

            // Group 4: Maintenance & About
            item {
                SettingsGroup(tr("维护与关于", "Maintenance & about")) {
                    SettingsRow(
                        title = tr("日志与诊断", "Logs & diagnostics"),
                        icon = Icons.Rounded.BugReport,
                        iconTint = semantic.warning,
                        subtitle = tr("查看实时运行日志与脱敏排障信息", "Inspect runtime logs & copy diagnostics"),
                        onClick = onOpenDiagnostics
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("重新运行设置向导", "Run setup again"),
                        icon = Icons.Rounded.RocketLaunch,
                        iconTint = MaterialTheme.colorScheme.primary,
                        subtitle = tr("重新核对环境、模型凭证与权限配置", "Re-check runtime, credentials & permissions"),
                        onClick = onReopenSetup
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("关于 DSHN", "About DSHN"),
                        icon = Icons.Rounded.Info,
                        iconTint = MaterialTheme.colorScheme.secondary,
                        subtitle = tr("版本 ${appVersionName(ctx)} · 组件信息与开源致谢", "v${appVersionName(ctx)} · Components & credits"),
                        onClick = onOpenAbout
                    )
                }
            }
        }
    }

    if (showTheme) {
        ChoiceDialog(
            title = tr("外观", "Appearance"),
            options = listOf(
                AppThemeMode.LIGHT to tr("浅色", "Light"),
                AppThemeMode.DARK to tr("深色", "Dark"),
                AppThemeMode.SYSTEM to tr("跟随系统", "System")
            ),
            selected = settings.themeMode,
            onSelect = { vm.setThemeMode(it) },
            onDismiss = { showTheme = false }
        )
    }
    if (showLang) {
        ChoiceDialog(
            title = tr("语言", "Language"),
            options = listOf(
                AppLocaleMode.ZH to "简体中文",
                AppLocaleMode.EN to "English",
                AppLocaleMode.SYSTEM to tr("跟随系统", "System")
            ),
            selected = settings.localeMode,
            onSelect = { vm.setLocaleMode(it) },
            onDismiss = { showLang = false }
        )
    }
}
