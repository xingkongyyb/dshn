package dev.dshn.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.runtime.LocalPluginImporter
import dev.dshn.app.runtime.PluginBundleInfo
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.DshnIconWell
import dev.dshn.core.ui.DshnSectionCard
import dev.dshn.core.ui.DshnSegmentedControl
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SegmentedOption
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.tr
import java.util.Locale

internal data class ParsedPluginSpecPreview(
    val packageName: String,
    val sourceZh: String,
    val sourceEn: String
)

internal object PluginInstallPreview {
    fun parseSpec(rawSpec: String): ParsedPluginSpecPreview {
        val spec = rawSpec.trim()
        return when {
            spec.startsWith("/") || spec.startsWith("./") || spec.startsWith("../") || spec.startsWith("file:") -> {
                val clean = spec.removePrefix("file:")
                val base = clean.trimEnd('/').substringAfterLast('/').ifBlank { clean }
                ParsedPluginSpecPreview(
                    packageName = base,
                    sourceZh = "容器本地路径：$clean",
                    sourceEn = "Container local path: $clean"
                )
            }
            spec.startsWith("github:") || spec.startsWith("git+") || spec.startsWith("https://") || spec.startsWith("http://") -> {
                val short = spec.removePrefix("github:").removePrefix("git+")
                    .substringAfter("://").trimEnd('/').removeSuffix(".git")
                val pkg = short.substringAfterLast('/').ifBlank { short }
                ParsedPluginSpecPreview(
                    packageName = pkg,
                    sourceZh = "Git / 远程源：$spec",
                    sourceEn = "Git / remote source: $spec"
                )
            }
            !spec.startsWith("@") && spec.contains("/") -> {
                val repo = spec.substringBefore('#')
                ParsedPluginSpecPreview(
                    packageName = repo.substringAfterLast('/').ifBlank { repo },
                    sourceZh = "GitHub 仓库：$spec",
                    sourceEn = "GitHub repository: $spec"
                )
            }
            else -> {
                val pkgName = if (spec.startsWith("@")) {
                    val secondAt = spec.indexOf('@', startIndex = 1)
                    if (secondAt > 1) spec.substring(0, secondAt) else spec
                } else {
                    spec.substringBefore('@')
                }.ifBlank { spec }
                ParsedPluginSpecPreview(
                    packageName = pkgName,
                    sourceZh = "npm 仓库：$spec",
                    sourceEn = "npm registry: $spec"
                )
            }
        }
    }
}

private enum class PluginFilterTab { ALL, INSTALLED, OPTIONAL, CORE }

private sealed interface PendingPluginInstall {
    data class Spec(val rawSpec: String, val preview: ParsedPluginSpecPreview) : PendingPluginInstall
    data class OnDemandBundle(val bundle: PluginBundleInfo) : PendingPluginInstall
    data class LocalArchive(val uri: Uri, val displayName: String, val sizeBytes: Long?) : PendingPluginInstall
}

@Composable
fun PluginsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit
) {
    val semantic = LocalDshnColors.current
    val runtime by vm.runtimeStatus.collectAsStateWithLifecycle()
    val snapshot by vm.pluginsSnapshot.collectAsStateWithLifecycle()
    val loading by vm.pluginsLoading.collectAsStateWithLifecycle()
    val busyName by vm.pluginsBusyName.collectAsStateWithLifecycle()
    val error by vm.pluginsError.collectAsStateWithLifecycle()
    val restartRequired by vm.pluginsRestartRequired.collectAsStateWithLifecycle()
    val localStagingBytes by vm.localPluginStagingBytes.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var installSpec by rememberSaveable { mutableStateOf("") }
    var activeFilter by rememberSaveable { mutableStateOf(PluginFilterTab.ALL) }
    var pendingInstall by remember { mutableStateOf<PendingPluginInstall?>(null) }
    var pendingRemove by remember { mutableStateOf<PluginBundleInfo?>(null) }
    var confirmClearStaging by remember { mutableStateOf(false) }

    val localPluginPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val displayName = LocalPluginImporter.resolveDisplayName(context, uri)
                ?: uri.lastPathSegment
                ?: "local-plugin"
            val sizeBytes = LocalPluginImporter.resolveFileSize(context, uri)
            pendingInstall = PendingPluginInstall.LocalArchive(uri, displayName, sizeBytes)
        }
    }

    val runtimeUsable = runtime.state == RuntimeLifecycleState.HEALTHY || runtime.state == RuntimeLifecycleState.DEGRADED

    LaunchedEffect(Unit) {
        vm.refreshLocalPluginStagingBytes()
    }

    LaunchedEffect(runtimeUsable) {
        if (runtimeUsable) {
            vm.refreshPlugins()
        }
    }

    val bundles = snapshot?.bundles.orEmpty()
    val installedExternal = remember(bundles) {
        bundles.filter { it.isProfileInstalled }.sortedBy { it.displayName.lowercase() }
    }
    val shippedOptional = remember(bundles) {
        bundles.filter { it.isShippedBuiltIn && !it.isProtected && it.optional && it.listedByDefault }
            .sortedWith(compareByDescending<PluginBundleInfo> { it.enabled }.thenBy { it.displayName.lowercase() })
    }
    val officialOnDemand = remember(bundles) {
        bundles.filter { it.isOnDemandMissing && it.official && it.listedByDefault }
            .sortedBy { it.displayName.lowercase() }
    }
    val coreBuiltIn = remember(bundles) {
        bundles.filter { it.isProtected || (it.isShippedBuiltIn && !it.optional) }
            .sortedBy { it.name.lowercase() }
    }
    val enabledCount = remember(bundles) { bundles.count { it.enabled } }

    SecondaryScaffold(
        title = tr("插件管理", "Plugins"),
        subtitle = snapshot?.let {
            tr("已启用 $enabledCount / 共 ${bundles.size} 个 · profile: ${it.profile}", "$enabledCount / ${bundles.size} enabled · profile: ${it.profile}")
        },
        onBack = onBack,
        actions = {
            IconButton(
                onClick = { vm.refreshPlugins() },
                enabled = runtimeUsable && !loading && busyName == null,
                modifier = Modifier.testTag("plugins_refresh_button")
            ) {
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = tr("刷新插件列表", "Refresh plugins"))
                }
            }
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.Top
        ) {
            // Runtime not ready banner
            if (!runtimeUsable) {
                item(key = "banner_runtime") {
                    InfoBanner(
                        title = tr("运行环境尚未就绪", "Runtime is not running"),
                        text = tr(
                            "DSH 插件由本地运行环境托管。启动运行环境后即可查看、启用或安装插件。",
                            "DSH plugins are managed by the local runtime. Start the runtime to browse, toggle, or install plugins."
                        ),
                        tone = PillTone.WARNING,
                        actionLabel = if (runtime.state == RuntimeLifecycleState.STARTING) null else tr("启动运行环境", "Start runtime"),
                        progress = runtime.state == RuntimeLifecycleState.STARTING,
                        onAction = { vm.startRuntimeAndAttach() }
                    )
                    Spacer(Modifier.height(14.dp))
                }
            }

            // Restart required banner
            if (restartRequired) {
                item(key = "banner_restart") {
                    InfoBanner(
                        title = tr("需要重启运行环境", "Restart required"),
                        text = tr(
                            "ACP 模式未启用热重载，插件的启用、停用、安装或卸载需要重启运行环境后才能生效。",
                            "HMR is disabled in ACP mode. Restart the runtime for plugin changes to take effect."
                        ),
                        tone = PillTone.WARNING,
                        actionLabel = tr("立即重启", "Restart now"),
                        onAction = { vm.restartRuntime() }
                    )
                    Spacer(Modifier.height(14.dp))
                }
            }

            // Compact bundled pnpm status banner card (Stitch plugins.html)
            if (runtimeUsable && snapshot != null && snapshot?.available == true) {
                if (snapshot?.pnpmAvailable == true) {
                    item(key = "banner_pnpm_ready") {
                        val ver = snapshot?.pnpmVersion?.takeIf { it.isNotBlank() } ?: "10.34.9"
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, semantic.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    StatusPill(
                                        text = tr("内置 pnpm $ver 已就绪", "Bundled pnpm $ver ready"),
                                        tone = PillTone.SUCCESS,
                                        showDot = true
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = semantic.subtleBg
                                    ) {
                                        Text(
                                            text = "profile: ${snapshot?.profile ?: "acp"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = tr(
                                        "新安装包已离线集成 pnpm，支持 npm 包、GitHub 仓库及本地 .tgz / .tar.gz / .zip 离线包一键导入。",
                                        "Bundled pnpm is ready offline — install npm packages, GitHub specs, or local .tgz / .tar.gz / .zip archives."
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                } else {
                    item(key = "banner_pnpm") {
                        val installingPnpm = busyName == "__pnpm__"
                        InfoBanner(
                            title = tr("内置 pnpm 尚未就绪", "Bundled pnpm not initialized yet"),
                            text = tr(
                                "新安装包已离线自带 pnpm 10.34.9。下方「内置可选插件」可直接离线开关；安装外部/本地插件时会自动离线释放内置 pnpm，也可点下方按钮立即恢复。",
                                "This release bundles pnpm 10.34.9 offline. Built-in optional bundles work offline right away; external/local installs automatically restore bundled pnpm, or tap below to prepare it now."
                            ),
                            tone = PillTone.INFO,
                            progress = installingPnpm,
                            actionLabel = if (installingPnpm) null else tr("释放内置 pnpm", "Restore bundled pnpm"),
                            onAction = { vm.installPnpm() }
                        )
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }

            // Error banner
            if (!error.isNullOrBlank()) {
                item(key = "banner_error") {
                    InfoBanner(
                        text = error.orEmpty(),
                        tone = PillTone.ERROR,
                        actionLabel = if (runtimeUsable) tr("重试", "Retry") else null,
                        onAction = { vm.refreshPlugins() }
                    )
                    Spacer(Modifier.height(14.dp))
                }
            }

            // Install & import plugin card (Stitch plugins.html: full-width input + 2-column CTA row + staging bar)
            if (runtimeUsable) {
                item(key = "card_install") {
                    val installing = busyName == "__install__"
                    DshnSectionCard(
                        title = tr("安装与导入插件", "Install or import plugin"),
                        subtitle = tr(
                            "支持 npm 包名、GitHub 仓库、容器路径或手机本地 .tgz / .tar.gz / .zip 插件包",
                            "Supports npm specs, GitHub repos, container paths, or local .tgz / .tar.gz / .zip bundles"
                        ),
                        icon = Icons.Rounded.Extension
                    ) {
                        OutlinedTextField(
                            value = installSpec,
                            onValueChange = { installSpec = it },
                            singleLine = true,
                            enabled = !installing && busyName == null,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            placeholder = {
                                Text(
                                    "@scope/plugin / dsh-cost-meter",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("plugins_install_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    val trimmed = installSpec.trim()
                                    if (trimmed.isNotEmpty()) {
                                        pendingInstall = PendingPluginInstall.Spec(
                                            rawSpec = trimmed,
                                            preview = PluginInstallPreview.parseSpec(trimmed)
                                        )
                                    }
                                },
                                enabled = installSpec.isNotBlank() && busyName == null,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("plugins_install_button")
                            ) {
                                if (installing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr("安装中…", "Installing…"), maxLines = 1)
                                } else {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr("安装插件", "Install"), maxLines = 1)
                                }
                            }
                            FilledTonalButton(
                                onClick = {
                                    // Use "*/*" so OEM document pickers (e.g. OriginOS) never gray out .tgz / .tar.gz archives;
                                    // LocalPluginImporter strictly validates gzip/zip magic bytes and package.json manifest.
                                    localPluginPicker.launch(arrayOf("*/*"))
                                },
                                enabled = busyName == null,
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("plugins_import_local_button")
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("导入本地包", "Import local"), maxLines = 1)
                            }
                        }

                        if (localStagingBytes > 0L) {
                            val mb = String.format(Locale.US, "%.1f", localStagingBytes / (1024.0 * 1024.0))
                            HorizontalDivider(color = semantic.cardBorder.copy(alpha = 0.7f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Inventory2,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = tr("本地暂存区：$mb MB", "Local staging: $mb MB"),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    onClick = { confirmClearStaging = true },
                                    enabled = busyName == null,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("plugins_clear_staging_button")
                                ) {
                                    Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("清理", "Clear"))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
            }

            // Segmented category filter bar (Stitch plugins.html)
            if (bundles.isNotEmpty()) {
                item(key = "filter_bar") {
                    DshnSegmentedControl(
                        options = listOf(
                            SegmentedOption(PluginFilterTab.ALL, tr("全部", "All")),
                            SegmentedOption(PluginFilterTab.INSTALLED, tr("已装(${installedExternal.size})", "Installed")),
                            SegmentedOption(PluginFilterTab.OPTIONAL, tr("可选(${shippedOptional.size + officialOnDemand.size})", "Optional")),
                            SegmentedOption(PluginFilterTab.CORE, tr("核心(${coreBuiltIn.size})", "Core"))
                        ),
                        selected = activeFilter,
                        onSelect = { activeFilter = it }
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }

            // Initial loading state
            if (runtimeUsable && loading && snapshot == null) {
                item(key = "loading_spinner") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
            }

            // 1. User-installed external bundles
            if (activeFilter == PluginFilterTab.ALL || activeFilter == PluginFilterTab.INSTALLED) {
                if (installedExternal.isNotEmpty()) {
                    pluginBundleSection(
                        sectionKey = "external",
                        titleZh = "已安装的外部插件 (${installedExternal.size})",
                        titleEn = "Installed plugins (${installedExternal.size})",
                        bundles = installedExternal,
                        busyPredicate = { busyName == it.name },
                        anyBusy = busyName != null,
                        onToggle = { bundle, enabled -> vm.setPluginEnabled(bundle.name, enabled) },
                        onInstall = { bundle -> pendingInstall = PendingPluginInstall.OnDemandBundle(bundle) },
                        onRequestRemove = { bundle -> pendingRemove = bundle }
                    )
                } else if (activeFilter == PluginFilterTab.INSTALLED) {
                    item(key = "empty_installed") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, semantic.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                DshnIconWell(
                                    icon = Icons.Rounded.Extension,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    size = 44.dp,
                                    cornerRadius = 14.dp,
                                    iconSize = 22.dp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    tr("尚未安装外部插件", "No external plugins installed"),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    tr("可在上方输入 npm 包名安装，或点击「导入本地包」安装 .tgz / .zip 离线包。", "Install an npm spec above or tap \"Import local\" for a .tgz / .zip archive."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // 2. Shipped official optional bundles (instant toggle, zero download)
            if ((activeFilter == PluginFilterTab.ALL || activeFilter == PluginFilterTab.OPTIONAL) && shippedOptional.isNotEmpty()) {
                pluginBundleSection(
                    sectionKey = "shipped",
                    titleZh = "内置可选插件 (${shippedOptional.size})",
                    titleEn = "Built-in optional bundles (${shippedOptional.size})",
                    footerZh = "以上插件已随 DSH 内置，直接开关并重启运行环境即可生效，无需联网下载。",
                    footerEn = "These bundles ship with DSH and require no download. Toggle and restart the runtime to apply.",
                    bundles = shippedOptional,
                    busyPredicate = { busyName == it.name },
                    anyBusy = busyName != null,
                    onToggle = { bundle, enabled -> vm.setPluginEnabled(bundle.name, enabled) },
                    onInstall = { bundle -> vm.installPlugin(bundle.name) },
                    onRequestRemove = null
                )
            }

            // 3. Official on-demand bundles
            if ((activeFilter == PluginFilterTab.ALL || activeFilter == PluginFilterTab.OPTIONAL) && officialOnDemand.isNotEmpty()) {
                pluginBundleSection(
                    sectionKey = "ondemand",
                    titleZh = "官方按需插件 (${officialOnDemand.size})",
                    titleEn = "Official on-demand bundles (${officialOnDemand.size})",
                    bundles = officialOnDemand,
                    busyPredicate = { busyName == it.name || busyName == "__install__" },
                    anyBusy = busyName != null,
                    onToggle = { bundle, enabled -> vm.setPluginEnabled(bundle.name, enabled) },
                    onInstall = { bundle -> pendingInstall = PendingPluginInstall.OnDemandBundle(bundle) },
                    onRequestRemove = null
                )
            }

            // 4. Core protected bundles
            if ((activeFilter == PluginFilterTab.ALL || activeFilter == PluginFilterTab.CORE) && coreBuiltIn.isNotEmpty()) {
                pluginBundleSection(
                    sectionKey = "core",
                    titleZh = "核心内置组件 (${coreBuiltIn.size})",
                    titleEn = "Core bundles (${coreBuiltIn.size})",
                    footerZh = "核心组件维持 ACP 与基础工具运行，处于受保护状态不可停用。",
                    footerEn = "Core bundles power ACP and base tools and are protected from disabling.",
                    bundles = coreBuiltIn,
                    busyPredicate = { false },
                    anyBusy = busyName != null,
                    onToggle = { _, _ -> },
                    onInstall = { _ -> },
                    onRequestRemove = null
                )
            }
        }
    }

    pendingInstall?.let { req ->
        val (pkgLabel, sourceZh, sourceEn) = when (req) {
            is PendingPluginInstall.Spec -> Triple(
                req.preview.packageName,
                req.preview.sourceZh,
                req.preview.sourceEn
            )
            is PendingPluginInstall.OnDemandBundle -> Triple(
                if (req.bundle.displayName != req.bundle.name) "${req.bundle.displayName} (${req.bundle.name})" else req.bundle.name,
                "DSH 官方按需包（经内置 pnpm 下载）",
                "Official DSH on-demand bundle (via bundled pnpm)"
            )
            is PendingPluginInstall.LocalArchive -> {
                val sizeSuffix = req.sizeBytes?.let { bytes ->
                    val kb = bytes / 1024.0
                    if (kb >= 1024.0) String.format(Locale.US, " (%.1f MB)", kb / 1024.0)
                    else String.format(Locale.US, " (%.0f KB)", kb.coerceAtLeast(1.0))
                }.orEmpty()
                Triple(
                    req.displayName,
                    "手机本地文件$sizeSuffix",
                    "Local device archive$sizeSuffix"
                )
            }
        }
        ConfirmDialog(
            title = tr("确认安装插件？", "Confirm plugin install?"),
            text = tr(
                "包名：$pkgLabel\n来源：$sourceZh\n\n安全提示：安装插件会在容器内以完整权限执行安装脚本（如 postinstall / prepare），并可访问工作区与已配置环境变量。请确认信任该来源后再继续。",
                "Package: $pkgLabel\nSource: $sourceEn\n\nSecurity warning: installing a plugin runs its install scripts with full container privileges and access to your workspace and environment variables. Continue only if you trust this source."
            ),
            confirmLabel = tr("确认安装", "Install"),
            onConfirm = {
                when (req) {
                    is PendingPluginInstall.Spec -> vm.installPlugin(req.rawSpec) { ok ->
                        if (ok) installSpec = ""
                    }
                    is PendingPluginInstall.OnDemandBundle -> vm.installPlugin(req.bundle.name)
                    is PendingPluginInstall.LocalArchive -> vm.importLocalPlugin(context, req.uri)
                }
                pendingInstall = null
            },
            onDismiss = { pendingInstall = null }
        )
    }

    if (confirmClearStaging) {
        ConfirmDialog(
            title = tr("清理本地插件暂存？", "Clear local plugin staging?"),
            text = tr(
                "将删除 /root/.dsh/local-plugins/ 下未被当前插件引用的暂存归档与解压目录以释放空间（已安装生效的本地插件文件会自动保留）。",
                "Deletes unreferenced staged archives under /root/.dsh/local-plugins/ to free disk space. Files referenced by active local plugins are preserved automatically."
            ),
            confirmLabel = tr("清理", "Clear"),
            destructive = true,
            onConfirm = {
                vm.clearLocalPluginStaging()
                confirmClearStaging = false
            },
            onDismiss = { confirmClearStaging = false }
        )
    }

    pendingRemove?.let { target ->
        ConfirmDialog(
            title = tr("卸载插件？", "Remove plugin?"),
            text = tr(
                "确定从 acp 配置中卸载「${target.displayName}」（${target.name}）吗？卸载后需要重启运行环境生效。",
                "Remove \"${target.displayName}\" (${target.name}) from the acp profile? A runtime restart is required."
            ),
            confirmLabel = tr("卸载", "Remove"),
            destructive = true,
            onConfirm = {
                vm.removePlugin(target.name)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null }
        )
    }
}

@Composable
private fun PluginBundleRow(
    bundle: PluginBundleInfo,
    busy: Boolean,
    anyBusy: Boolean,
    onToggle: (Boolean) -> Unit,
    onInstall: () -> Unit,
    onRequestRemove: (() -> Unit)?
) {
    val semantic = LocalDshnColors.current
    val iconTint = when {
        bundle.isProtected -> MaterialTheme.colorScheme.secondary
        bundle.enabled -> semantic.success
        bundle.isOnDemandMissing -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DshnIconWell(
            icon = if (bundle.isProtected) Icons.Rounded.Lock else Icons.Rounded.Extension,
            tint = iconTint,
            modifier = Modifier.padding(top = 2.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = bundle.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!bundle.version.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = semantic.subtleBg
                            ) {
                                Text(
                                    text = "v${bundle.version}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    if (bundle.name != bundle.displayName) {
                        Text(
                            text = bundle.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                when {
                    busy -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    bundle.isProtected -> StatusPill(tr("核心", "Core"), PillTone.NEUTRAL)
                    bundle.isOnDemandMissing -> {
                        FilledTonalButton(
                            onClick = onInstall,
                            enabled = !anyBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr("安装", "Install"), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (bundle.removable && onRequestRemove != null) {
                                IconButton(
                                    onClick = onRequestRemove,
                                    enabled = !anyBusy,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = tr("卸载", "Remove"),
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(2.dp))
                            }
                            Switch(
                                checked = bundle.enabled,
                                onCheckedChange = onToggle,
                                enabled = !anyBusy
                            )
                        }
                    }
                }
            }

            if (bundle.description.isNotBlank()) {
                Text(
                    text = bundle.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val showMetaRow = bundle.pluginCount > 0 || (!bundle.isProtected && (bundle.enabled || bundle.isOnDemandMissing))
            if (showMetaRow) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!bundle.isProtected && bundle.enabled) {
                        StatusPill(tr("已启用", "Active"), PillTone.SUCCESS, showDot = true)
                    } else if (bundle.isOnDemandMissing) {
                        StatusPill(tr("按需下载", "On-demand"), PillTone.INFO)
                    }
                    if (bundle.pluginCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = semantic.subtleBg
                        ) {
                            Text(
                                text = tr("${bundle.pluginCount} 个子插件", "${bundle.pluginCount} plugin(s)"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            if (!bundle.errorMessage.isNullOrBlank()) {
                Text(
                    text = tr("状态提示：${bundle.errorMessage}", "Status: ${bundle.errorMessage}"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

private fun LazyListScope.pluginBundleSection(
    sectionKey: String,
    titleZh: String,
    titleEn: String,
    bundles: List<PluginBundleInfo>,
    busyPredicate: (PluginBundleInfo) -> Boolean,
    anyBusy: Boolean,
    onToggle: (PluginBundleInfo, Boolean) -> Unit,
    onInstall: (PluginBundleInfo) -> Unit,
    onRequestRemove: ((PluginBundleInfo) -> Unit)?,
    footerZh: String? = null,
    footerEn: String? = null
) {
    item(key = "${sectionKey}_header") {
        Text(
            text = tr(titleZh, titleEn),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
        )
    }
    itemsIndexed(
        items = bundles,
        key = { _, bundle -> "${sectionKey}_${bundle.name}" }
    ) { idx, bundle ->
        val semantic = LocalDshnColors.current
        val isFirst = idx == 0
        val isLast = idx == bundles.lastIndex
        val shape = RoundedCornerShape(
            topStart = if (isFirst) 20.dp else 0.dp,
            topEnd = if (isFirst) 20.dp else 0.dp,
            bottomStart = if (isLast) 20.dp else 0.dp,
            bottomEnd = if (isLast) 20.dp else 0.dp
        )
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, semantic.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                if (idx > 0) SettingsDivider(indent = 64.dp)
                PluginBundleRow(
                    bundle = bundle,
                    busy = busyPredicate(bundle),
                    anyBusy = anyBusy,
                    onToggle = { onToggle(bundle, it) },
                    onInstall = { onInstall(bundle) },
                    onRequestRemove = onRequestRemove?.let { cb -> { cb(bundle) } }
                )
            }
        }
    }
    item(key = "${sectionKey}_footer") {
        if (!footerZh.isNullOrBlank() && !footerEn.isNullOrBlank()) {
            Text(
                text = tr(footerZh, footerEn),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, top = 7.dp)
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}
