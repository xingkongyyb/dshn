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
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.runtime.GitPluginImporter
import dev.dshn.app.runtime.LocalPluginImporter
import dev.dshn.app.runtime.PluginBundleInfo
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.DshnSectionCard
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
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

private sealed interface PendingPluginInstall {
    data class Spec(val rawSpec: String, val preview: ParsedPluginSpecPreview) : PendingPluginInstall
    data class OnDemandBundle(val bundle: PluginBundleInfo) : PendingPluginInstall
    data class LocalArchive(val uri: Uri, val displayName: String, val sizeBytes: Long?) : PendingPluginInstall
    data class GitRepo(val url: String, val ref: String, val subdir: String, val token: String, val displayLabel: String) : PendingPluginInstall
}

@Composable
fun PluginsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit
) {
    val runtime by vm.runtimeStatus.collectAsStateWithLifecycle()
    val snapshot by vm.pluginsSnapshot.collectAsStateWithLifecycle()
    val loading by vm.pluginsLoading.collectAsStateWithLifecycle()
    val busyName by vm.pluginsBusyName.collectAsStateWithLifecycle()
    val error by vm.pluginsError.collectAsStateWithLifecycle()
    val restartRequired by vm.pluginsRestartRequired.collectAsStateWithLifecycle()
    val localStagingBytes by vm.localPluginStagingBytes.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var installSpec by rememberSaveable { mutableStateOf("") }
    var showGitImportDialog by rememberSaveable { mutableStateOf(false) }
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

    SecondaryScaffold(
        title = tr("插件管理", "Plugins"),
        subtitle = snapshot?.let { "profile: ${it.profile} · ${bundles.count { b -> b.enabled }} " + tr("已启用", "enabled") },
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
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
                    Spacer(Modifier.height(22.dp))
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
                    Spacer(Modifier.height(22.dp))
                }
            }

            // Missing pnpm banner (needed for installing third-party / on-demand plugins)
            if (runtimeUsable && snapshot != null && snapshot?.available == true && snapshot?.pnpmAvailable == false) {
                item(key = "banner_pnpm") {
                    val installingPnpm = busyName == "__pnpm__" || busyName == "__install__"
                    InfoBanner(
                        title = tr("安装外部插件需要 pnpm", "pnpm required for external plugins"),
                        text = tr(
                            "下方「内置可选插件」可直接免下载开关。首次安装 npm / GitHub 第三方插件或官方按需插件时，会自动联网准备 pnpm（约需 1 分钟），无需手动操作；下方按钮仅用于手动预装/修复。",
                            "Built-in optional bundles below can be toggled offline. The first npm/GitHub or on-demand install automatically prepares pnpm over the network (about 1 minute) - no manual step needed. The button below is only for manually pre-installing or repairing it."
                        ),
                        tone = PillTone.INFO,
                        progress = installingPnpm,
                        actionLabel = if (installingPnpm) null else tr("安装 pnpm（可选）", "Install pnpm (optional)"),
                        onAction = { vm.installPnpm() }
                    )
                    Spacer(Modifier.height(22.dp))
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
                    Spacer(Modifier.height(22.dp))
                }
            }

            // Install third-party / npm / GitHub / local plugin card
            if (runtimeUsable) {
                item(key = "card_install") {
                    val installing = busyName == "__install__"
                    DshnSectionCard(
                        title = tr("安装或导入插件", "Install or import plugin"),
                        subtitle = tr(
                            "支持 npm 包名、GitHub 仓库、容器绝对路径，或从手机本地选择 .tgz / .tar.gz / .zip 插件包导入",
                            "Supports npm packages, GitHub specs, container absolute paths, or local .tgz / .tar.gz / .zip archives"
                        ),
                        icon = Icons.Rounded.Extension
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = installSpec,
                                onValueChange = { installSpec = it },
                                singleLine = true,
                                enabled = !installing && busyName == null,
                                placeholder = {
                                    Text(
                                        "dsh-cost-meter / /root/my-plugin.tgz",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("plugins_install_input")
                            )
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
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.testTag("plugins_install_button")
                            ) {
                                if (installing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("安装", "Install"))
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { showGitImportDialog = true },
                            enabled = busyName == null,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("plugins_import_git_button")
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(tr("从 Git 仓库导入插件（GitHub / GitLab / Gitee）", "Import plugin from Git repo (GitHub / GitLab / Gitee)"))
                        }
                        OutlinedButton(
                            onClick = {
                                localPluginPicker.launch(
                                    arrayOf(
                                        "application/gzip",
                                        "application/x-gzip",
                                        "application/x-compressed-tar",
                                        "application/zip",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            enabled = busyName == null,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("plugins_import_local_button")
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(tr("从本地导入插件包（.tgz / .tar.gz / .zip）", "Import local plugin package (.tgz / .tar.gz / .zip)"))
                        }
                        if (localStagingBytes > 0L) {
                            val mb = String.format(Locale.US, "%.1f", localStagingBytes / (1024.0 * 1024.0))
                            TextButton(
                                onClick = { confirmClearStaging = true },
                                enabled = busyName == null,
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .testTag("plugins_clear_staging_button")
                            ) {
                                Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("清理本地插件暂存（$mb MB）", "Clear local plugin staging ($mb MB)"))
                            }
                        }
                    }
                    Spacer(Modifier.height(22.dp))
                }
            }

            // Initial loading state
            if (runtimeUsable && loading && snapshot == null) {
                item(key = "loading_plugins") {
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

            // 1. User-installed external bundles (row-level LazyColumn virtualization)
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
            }

            // 2. Shipped official optional bundles (instant toggle, zero download)
            if (shippedOptional.isNotEmpty()) {
                pluginBundleSection(
                    sectionKey = "shipped_optional",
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
            if (officialOnDemand.isNotEmpty()) {
                pluginBundleSection(
                    sectionKey = "on_demand",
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
            if (coreBuiltIn.isNotEmpty()) {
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
                "DSH 官方按需包（经 pnpm 下载）",
                "Official DSH on-demand bundle (via pnpm)"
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
            is PendingPluginInstall.GitRepo -> Triple(
                req.displayLabel,
                "Git 仓库拉取：${req.url}${if (req.ref.isNotBlank()) " #${req.ref}" else ""}${if (req.subdir.isNotBlank()) " (子目录: ${req.subdir})" else ""}",
                "Git repository: ${req.url}${if (req.ref.isNotBlank()) " #${req.ref}" else ""}${if (req.subdir.isNotBlank()) " (subdir: ${req.subdir})" else ""}"
            )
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
                    is PendingPluginInstall.GitRepo -> vm.importGitPlugin(
                        url = req.url,
                        ref = req.ref,
                        subdir = req.subdir,
                        accessToken = req.token
                    )
                }
                pendingInstall = null
            },
            onDismiss = { pendingInstall = null }
        )
    }

    if (showGitImportDialog) {
        GitPluginImportDialog(
            onSubmit = { url, ref, subdir, token ->
                val parsed = GitPluginImporter.parseGitSpec(url, explicitRef = ref, explicitSubdir = subdir)
                val label = parsed.getOrNull()?.displayLabel ?: url.trim()
                showGitImportDialog = false
                pendingInstall = PendingPluginInstall.GitRepo(
                    url = url.trim(),
                    ref = ref.trim(),
                    subdir = subdir.trim(),
                    token = token.trim(),
                    displayLabel = label
                )
            },
            onDismiss = { showGitImportDialog = false }
        )
    }

    if (confirmClearStaging) {
        ConfirmDialog(
            title = tr("清理本地插件暂存？", "Clear local plugin staging?"),
            text = tr(
                "将删除 /root/.dsh/local-plugins/ 下的所有暂存归档与解压目录以释放空间。若已有本地插件依赖该暂存路径，后续重新安装时可能需要重新导入。",
                "This deletes all staged archives and extracted folders under /root/.dsh/local-plugins/ to free disk space. Local plugins referencing these paths may need to be re-imported if reinstalled."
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
private fun GitPluginImportDialog(
    onSubmit: (url: String, ref: String, subdir: String, token: String) -> Unit,
    onDismiss: () -> Unit
) {
    var url by rememberSaveable { mutableStateOf("") }
    var ref by rememberSaveable { mutableStateOf("") }
    var subdir by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    val validation = remember(url, ref, subdir) {
        if (url.isBlank()) null
        else GitPluginImporter.parseGitSpec(url, explicitRef = ref, explicitSubdir = subdir).exceptionOrNull()?.message
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("从 Git 仓库导入插件", "Import plugin from Git")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    tr(
                        "直接通过 HTTPS 拉取仓库归档并解压导入，无需容器内安装 git。支持 GitHub / GitLab / Gitee 链接或 owner/repo 简写。",
                        "Downloads the repository archive over HTTPS without requiring git in the container. Supports GitHub, GitLab, Gitee, or owner/repo shorthand."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text(tr("Git 仓库地址", "Repository URL")) },
                    placeholder = { Text("https://github.com/owner/dsh-plugin") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("plugins_git_url_input")
                )
                OutlinedTextField(
                    value = ref,
                    onValueChange = { ref = it },
                    singleLine = true,
                    label = { Text(tr("分支 / Tag / Commit（可选，默认主分支）", "Branch / Tag / Commit (optional)")) },
                    placeholder = { Text("main") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = subdir,
                    onValueChange = { subdir = it },
                    singleLine = true,
                    label = { Text(tr("插件子目录（Monorepo 可选）", "Subdirectory (optional for monorepos)")) },
                    placeholder = { Text("packages/my-dsh-plugin") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(tr("Access Token（私有仓库可选，不落盘）", "Access Token (optional, not saved)")) },
                    placeholder = { Text("ghp_...") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!validation.isNullOrBlank()) {
                    Text(
                        validation,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("取消", "Cancel")) }
        },
        confirmButton = {
            Button(
                enabled = url.isNotBlank() && validation == null,
                onClick = { onSubmit(url, ref, subdir, token) },
                modifier = Modifier.testTag("plugins_git_confirm_button")
            ) {
                Text(tr("下一步", "Next"))
            }
        }
    )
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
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
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!bundle.version.isNullOrBlank()) {
                        Text(
                            text = "v${bundle.version}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    when {
                        bundle.isProtected -> StatusPill(tr("核心", "Core"), PillTone.NEUTRAL)
                        bundle.enabled -> StatusPill(tr("已启用", "On"), PillTone.SUCCESS)
                        bundle.isOnDemandMissing -> StatusPill(tr("按需", "On-demand"), PillTone.INFO)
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
                bundle.isProtected -> Spacer(Modifier.width(4.dp))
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
                            Spacer(Modifier.width(4.dp))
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
        if (bundle.pluginCount > 0) {
            Text(
                text = tr("包含 ${bundle.pluginCount} 个子插件", "Contains ${bundle.pluginCount} plugin(s)"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        if (!bundle.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = tr("状态提示：${bundle.errorMessage}", "Status: ${bundle.errorMessage}"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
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
            color = MaterialTheme.colorScheme.primary,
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
                if (idx > 0) SettingsDivider(indent = 16.dp)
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
                modifier = Modifier.padding(start = 6.dp, top = 8.dp)
            )
        }
        Spacer(Modifier.height(22.dp))
    }
}
