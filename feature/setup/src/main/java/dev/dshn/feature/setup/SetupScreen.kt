package dev.dshn.feature.setup

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.runtime.EnvManager
import dev.dshn.core.ui.ApiKeyField
import dev.dshn.core.ui.BrandMark
import dev.dshn.core.ui.BundledEnvProgressCard
import dev.dshn.core.ui.CheckRow
import dev.dshn.core.ui.DEEPSEEK_API_KEYS_URL
import dev.dshn.core.ui.DshnIconWell
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.LocalIsZh
import dev.dshn.core.ui.PermissionTierCards
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.RootfsPrepGuide
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.buildEnvironmentChecks
import dev.dshn.core.ui.hasNotificationPermission
import dev.dshn.core.ui.isIgnoringBatteryOptimizations
import dev.dshn.core.ui.openNotificationSettings
import dev.dshn.core.ui.openUrl
import dev.dshn.core.ui.rememberResumeTick
import dev.dshn.core.ui.requestIgnoreBatteryOptimizations
import dev.dshn.core.ui.tierLabel
import dev.dshn.core.ui.tr

private enum class SetupStep { WELCOME, ENVIRONMENT, API_KEY, PERMISSION, BACKGROUND, DONE }

@Composable
fun SetupScreen(
    vm: SetupViewModel,
    reopened: Boolean,
    onCompleted: () -> Unit,
    onCancelReopened: () -> Unit
) {
    val semantic = LocalDshnColors.current
    val steps = SetupStep.entries
    val initialStep = remember(reopened) { vm.initialWizardStep(reopened, steps.size) }
    var stepIndex by rememberSaveable(reopened) { mutableIntStateOf(initialStep) }
    val step = steps[stepIndex]
    val hasAnyCredential by vm.hasAnyModelCredential.collectAsStateWithLifecycle()
    var apiDraft by rememberSaveable { mutableStateOf("") }
    var savingKey by remember { mutableStateOf(false) }

    fun next() {
        if (stepIndex < steps.lastIndex) stepIndex++
    }

    fun finishSetup() {
        vm.completeSetup()
        onCompleted()
    }

    LaunchedEffect(reopened) {
        if (reopened) vm.onReopenedEntered()
    }

    BackHandler(enabled = stepIndex > 0 || reopened) {
        if (stepIndex > 0) stepIndex-- else onCancelReopened()
    }

    LaunchedEffect(stepIndex, reopened) {
        vm.recordSetupWizardStep(stepIndex, reopened)
    }

    LaunchedEffect(step) {
        when (step) {
            SetupStep.ENVIRONMENT -> vm.refreshEnvironment()
            SetupStep.API_KEY -> vm.refreshApiKeyMask()
            else -> {}
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .consumeWindowInsets(inner)
                .imePadding()
        ) {
            // Minimal Stitch onboarding header: back + step pill + 6-segment bar + skip/close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if ((stepIndex > 0 || reopened) && step != SetupStep.DONE) {
                    IconButton(
                        onClick = { if (stepIndex > 0) stepIndex-- else onCancelReopened() },
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("setup_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = tr("上一步", "Back"))
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, semantic.cardBorder)
                ) {
                    Text(
                        text = tr("步骤 ${stepIndex + 1} / ${steps.size}", "Step ${stepIndex + 1}/${steps.size}"),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                StepSegments(
                    current = stepIndex,
                    total = steps.size,
                    modifier = Modifier.weight(1f)
                )
                if (step != SetupStep.DONE) {
                    if (reopened) {
                        TextButton(
                            onClick = onCancelReopened,
                            modifier = Modifier.testTag("setup_close_button")
                        ) { Text(tr("关闭", "Close")) }
                    } else {
                        TextButton(
                            onClick = { finishSetup() },
                            modifier = Modifier.testTag("setup_skip_button")
                        ) { Text(tr("跳过", "Skip")) }
                    }
                }
            }

            AnimatedContent(
                targetState = stepIndex,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn()) togetherWith
                        (slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
                },
                modifier = Modifier.weight(1f),
                label = "setupStep"
            ) { idx ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    when (steps[idx]) {
                        SetupStep.WELCOME -> WelcomeStep()
                        SetupStep.ENVIRONMENT -> EnvironmentStep(vm)
                        SetupStep.API_KEY -> ApiKeyStep(vm, apiDraft) { apiDraft = it }
                        SetupStep.PERMISSION -> PermissionStep(vm)
                        SetupStep.BACKGROUND -> BackgroundStep()
                        SetupStep.DONE -> DoneStep(vm)
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }

            // Sticky bottom action dock (Stitch setup-wizard.html)
            val envManifest by vm.envManifest.collectAsStateWithLifecycle()
            val envInstall by vm.envInstallProgress.collectAsStateWithLifecycle()
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    HorizontalDivider(color = semantic.cardBorder)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        when (step) {
                            SetupStep.WELCOME -> PrimaryButton(tr("开始设置", "Get started"), tag = "setup_primary_button") { next() }
                            SetupStep.ENVIRONMENT -> {
                                when {
                                    envManifest.rootfsReady -> PrimaryButton(tr("下一步", "Next"), tag = "setup_primary_button") { next() }
                                    envInstall.inProgress -> PrimaryButton(tr("后台安装中，继续下一步", "Continue while installing"), tag = "setup_primary_button") { next() }
                                    else -> PrimaryButton(tr("先跳过这一步", "Skip for now"), tag = "setup_primary_button") { next() }
                                }
                            }
                            SetupStep.API_KEY -> {
                                val draft = apiDraft.trim()
                                if (draft.isNotEmpty()) {
                                    PrimaryButton(
                                        text = if (savingKey) tr("正在保存…", "Saving…") else tr("保存并继续", "Save and continue"),
                                        enabled = !savingKey,
                                        tag = "setup_primary_button"
                                    ) {
                                        savingKey = true
                                        vm.saveApiKey(draft) { ok ->
                                            savingKey = false
                                            if (ok) {
                                                apiDraft = ""
                                                next()
                                            }
                                        }
                                    }
                                } else if (hasAnyCredential) {
                                    PrimaryButton(tr("下一步", "Next"), tag = "setup_primary_button") { next() }
                                } else {
                                    PrimaryButton(tr("保存并继续", "Save and continue"), enabled = false, tag = "setup_primary_button") {}
                                    TextButton(
                                        onClick = { next() },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("setup_api_key_later_button")
                                    ) {
                                        Text(tr("稍后再设置", "Set it later"))
                                    }
                                }
                            }
                            SetupStep.PERMISSION, SetupStep.BACKGROUND ->
                                PrimaryButton(tr("下一步", "Next"), tag = "setup_primary_button") { next() }
                            SetupStep.DONE ->
                                PrimaryButton(tr("开始使用", "Start using DSHN"), tag = "setup_complete_button") { finishSetup() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryButton(
    text: String,
    enabled: Boolean = true,
    tag: String = "setup_primary_button",
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .testTag(tag)
    ) { Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun StepSegments(current: Int, total: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until total) {
            val active = i <= current
            val color by animateColorAsState(
                targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                label = "stepSeg$i"
            )
            Box(
                Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

@Composable
private fun ColumnScope.StepHeader(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Spacer(Modifier.height(10.dp))
    DshnIconWell(
        icon = icon,
        tint = MaterialTheme.colorScheme.primary,
        size = 54.dp,
        cornerRadius = 17.dp,
        iconSize = 27.dp,
        modifier = Modifier.align(Alignment.CenterHorizontally)
    )
    Spacer(Modifier.height(14.dp))
    Text(
        title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(6.dp))
    Text(
        subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
    )
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun FeatureCardRow(icon: ImageVector, title: String, text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        DshnIconWell(
            icon = icon,
            tint = MaterialTheme.colorScheme.primary,
            size = 40.dp,
            cornerRadius = 12.dp,
            iconSize = 20.dp
        )
        Spacer(Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ColumnScope.WelcomeStep() {
    Spacer(Modifier.height(22.dp))
    BrandMark(size = 82.dp, modifier = Modifier.align(Alignment.CenterHorizontally))
    Spacer(Modifier.height(20.dp))
    Text(
        tr("欢迎使用 DSHN", "Welcome to DSHN"),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(6.dp))
    Text(
        tr("把 DeepSeek Harness 编码智能体装进手机", "The DeepSeek Harness coding agent, native on your phone"),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(26.dp))
    SettingsGroup(title = null) {
        FeatureCardRow(
            Icons.Rounded.Terminal,
            tr("本地 Ubuntu 容器 + 内置 pnpm", "Local Ubuntu container + bundled pnpm"),
            tr("免 Root、免 Termux，离线集成 Node 24、DSH 与 pnpm 10.34.9", "Rootless & offline — ships Ubuntu 24.04, Node 24, DSH & pnpm 10.34.9")
        )
        SettingsDivider(indent = 70.dp)
        FeatureCardRow(
            Icons.Rounded.Forum,
            tr("原生对话与实时速率", "Native chat & live telemetry"),
            tr("流式回复、工具卡片、tok/s 速度统计，关键操作逐次由你确认", "Streaming replies, tool cards, tok/s speed metrics & per-step approvals")
        )
        SettingsDivider(indent = 70.dp)
        FeatureCardRow(
            Icons.Rounded.Shield,
            tr("安全默认", "Safe by default"),
            tr("设备桥能力默认全部关闭，所有凭证经 AndroidKeyStore 加密保存", "Device bridge is off by default; all credentials use AndroidKeyStore")
        )
    }
}

@Composable
private fun ColumnScope.EnvironmentStep(vm: SetupViewModel) {
    val manifest by vm.envManifest.collectAsStateWithLifecycle()
    val bundled by vm.bundledEnvManifest.collectAsStateWithLifecycle()
    val install by vm.envInstallProgress.collectAsStateWithLifecycle()
    val checking by vm.envChecking.collectAsStateWithLifecycle()
    var showGuide by rememberSaveable { mutableStateOf(false) }

    StepHeader(
        icon = Icons.Rounded.Storage,
        title = tr("准备本地运行环境", "Prepare local runtime"),
        subtitle = if (bundled != null) {
            tr(
                "安装包已离线内置 Ubuntu ${bundled!!.ubuntuVersion}、Node.js ${bundled!!.nodeVersion}、DSH ${bundled!!.dshVersion} 与 pnpm 10.34.9，无需电脑。",
                "This APK bundles Ubuntu ${bundled!!.ubuntuVersion}, Node.js ${bundled!!.nodeVersion}, DSH ${bundled!!.dshVersion} & pnpm 10.34.9 offline — no PC needed."
            )
        } else {
            tr("DSHN 在手机里用一个 Ubuntu 容器运行 DSH，这里确认它已准备好。", "DSHN runs DSH inside an Ubuntu container on your phone. Let's make sure it's ready.")
        }
    )

    if (install.inProgress) {
        BundledEnvProgressCard(
            stageIndex = install.stageIndex,
            stageCount = install.stageCount,
            stageLabelZh = install.stageLabelZh,
            stageLabelEn = install.stageLabelEn,
            bytesDone = install.bytesDone,
            totalBytes = install.totalBytes,
            fraction = install.fraction
        )
        Spacer(Modifier.height(14.dp))
    }

    val checks = buildEnvironmentChecks(
        rootfsReady = manifest.rootfsReady,
        nodeVersion = manifest.nodeVersion,
        nodeCompatible = EnvManager.isNodeVersionCompatible(manifest.nodeVersion),
        dshVersion = manifest.dshVersion,
        dshAtTarget = EnvManager.isDshVersionAtTarget(manifest.dshVersion),
        targetDshVersion = EnvManager.TARGET_DSH_VERSION,
        assetBundleHash = manifest.assetBundleHash
    )
    SettingsGroup(title = tr("组件就绪状态", "Component status")) {
        checks.forEachIndexed { i, c ->
            if (i > 0) SettingsDivider(indent = 60.dp)
            CheckRow(c, checking || install.inProgress)
        }
    }
    Spacer(Modifier.height(14.dp))
    if (!manifest.rootfsReady && bundled != null && !install.inProgress) {
        Button(
            onClick = { vm.installBundledEnvironment(reinstall = false) },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("setup_install_bundled_button")
        ) {
            Text(
                if (install.error != null) tr("重试安装内置环境", "Retry bundled runtime install")
                else tr("安装内置运行环境", "Install bundled runtime")
            )
        }
        Spacer(Modifier.height(8.dp))
    }
    OutlinedButton(
        onClick = { vm.refreshEnvironment() },
        enabled = !checking && !install.inProgress,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_recheck_env_button")
    ) {
        Text(if (checking) tr("正在检测…", "Checking…") else tr("重新检测", "Check again"))
    }

    if (!install.error.isNullOrBlank() && !install.inProgress) {
        Spacer(Modifier.height(14.dp))
        InfoBanner(
            title = tr("内置环境安装未完成", "Bundled install failed"),
            text = install.error.orEmpty(),
            tone = PillTone.ERROR
        )
    }

    if (!manifest.rootfsReady && !checking && !install.inProgress && bundled == null) {
        Spacer(Modifier.height(16.dp))
        InfoBanner(
            title = tr("还没有检测到运行环境", "Runtime environment not found"),
            text = tr(
                "当前安装包未内置运行环境，请用电脑推送 Ubuntu 运行环境（只需一次）。你也可以先跳过，之后在「设置 › 运行环境」里查看步骤。",
                "This build does not bundle a runtime. Push the Ubuntu environment with a computer once, or skip and check Settings › Runtime later."
            ),
            tone = PillTone.WARNING
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { showGuide = !showGuide }) {
            Text(if (showGuide) tr("收起准备步骤", "Hide steps") else tr("查看准备步骤", "Show steps"))
            Icon(if (showGuide) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
        }
        AnimatedVisibility(visible = showGuide) {
            RootfsPrepGuide(
                targetDshVersion = EnvManager.TARGET_DSH_VERSION,
                requiredAllowScripts = EnvManager.REQUIRED_ALLOW_SCRIPTS,
                onCopy = { vm.copyToClipboard("commands", it) }
            )
        }
    }
}

@Composable
private fun ColumnScope.ApiKeyStep(vm: SetupViewModel, draft: String, onDraft: (String) -> Unit) {
    val ctx = LocalContext.current
    val isZh = LocalIsZh.current
    val masked by vm.apiKeyMasked.collectAsStateWithLifecycle()
    val hasApiKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val accountState by vm.deepSeekAccountState.collectAsStateWithLifecycle()

    StepHeader(
        icon = Icons.Rounded.Key,
        title = tr("连接 DeepSeek 或模型服务", "Connect DeepSeek or model"),
        subtitle = tr(
            "可以直接登录 DeepSeek 开放平台官方账号，或输入官方 API Key；第三方 OpenAI 接口可在设置中添加。",
            "Sign in with your official DeepSeek account or enter an official API key. Third-party OpenAI providers can also be added in Settings."
        )
    )

    SettingsGroup(tr("方式一：DeepSeek 官方账号登录（推荐）", "Option 1: DeepSeek official account")) {
        SettingsRow(
            title = if (accountState.signedIn) {
                accountState.profile?.displayName
                    ?: accountState.profile?.contact
                    ?: tr("已登录 DeepSeek 开放平台账号", "Signed in to DeepSeek account")
            } else {
                tr("登录 DeepSeek 开放平台账号", "Sign in with DeepSeek account")
            },
            subtitle = when {
                accountState.signedIn -> tr("免创建 API Key，直接调用官方 DeepSeek 模型", "Ready to call official DeepSeek models directly")
                accountState.signingIn -> tr("请在浏览器中完成授权，完成后会自动返回", "Finish signing in in your browser to return")
                else -> tr("通过官方 OAuth 授权登录，安全加密保存在本机", "Official OAuth sign-in, encrypted on device")
            },
            icon = Icons.Rounded.AccountCircle,
            iconTint = if (accountState.signedIn) LocalDshnColors.current.success else MaterialTheme.colorScheme.primary,
            showChevron = false,
            trailing = {
                if (accountState.signingIn) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else if (accountState.signedIn) {
                    StatusPill(tr("已登录", "Signed in"), PillTone.SUCCESS, showDot = true)
                }
            }
        )
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!accountState.error.isNullOrBlank()) {
                InfoBanner(text = accountState.error.orEmpty(), tone = PillTone.ERROR)
            }
            if (!accountState.signedIn) {
                if (accountState.signingIn) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        accountState.authorizeUrl?.let { url ->
                            FilledTonalButton(onClick = { openUrl(ctx, url) }, shape = RoundedCornerShape(12.dp)) {
                                Text(tr("重新打开授权页", "Open auth page"))
                            }
                        }
                        OutlinedButton(onClick = { vm.cancelDeepSeekAccountSignIn() }, shape = RoundedCornerShape(12.dp)) {
                            Text(tr("取消", "Cancel"))
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            vm.startDeepSeekAccountSignIn(isZh = isZh) { url ->
                                openUrl(ctx, url)
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_deepseek_signin_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("使用 DeepSeek 官方账号登录", "Sign in with DeepSeek"))
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))

    SettingsGroup(tr("方式二：DeepSeek 官方 API Key", "Option 2: DeepSeek official API key")) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (hasApiKey) {
                InfoBanner(
                    title = tr("已设置官方 API Key", "Official API key is set"),
                    text = (masked ?: "sk-••••••••") + tr("。如需更换，在下方输入新的 Key。", ". Enter a new key below to replace it."),
                    tone = PillTone.SUCCESS
                )
            }
            ApiKeyField(draft, onDraft)
            TextButton(onClick = { openUrl(ctx, DEEPSEEK_API_KEYS_URL) }) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("还没有 Key？去 DeepSeek 开放平台创建", "No key yet? Create one on the DeepSeek platform"))
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(horizontal = 4.dp)) {
        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(8.dp))
        Text(
            tr(
                "账号凭证与 API Key 均用 AndroidKeyStore 加密保存。第三方 OpenAI 格式模型可在完成后于「设置 › 模型与 API Key」独立配置。",
                "Account tokens and API keys are encrypted with AndroidKeyStore. Third-party OpenAI-compatible APIs can be configured under Settings › Model & API key."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ColumnScope.PermissionStep(vm: SetupViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    StepHeader(
        icon = Icons.Rounded.Security,
        title = tr("DSH 可以做多少事？", "How much can DSH do?"),
        subtitle = tr("选择智能体在容器里的执行权限，之后随时可以在设置里修改。", "Pick what the agent may do inside the container. You can change this later.")
    )
    PermissionTierCards(selected = settings.permissionMode, onSelect = { vm.setPermissionTier(it) })
}

@Composable
private fun ColumnScope.BackgroundStep() {
    val ctx = LocalContext.current
    val tick = rememberResumeTick()
    val notifOk = remember(tick) { hasNotificationPermission(ctx) }
    val batteryOk = remember(tick) { isIgnoringBatteryOptimizations(ctx) }
    var notifAsked by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifAsked = true }

    StepHeader(
        icon = Icons.Rounded.BatteryChargingFull,
        title = tr("保持后台运行", "Keep running in background"),
        subtitle = tr("长任务需要在息屏或切到后台时继续。下面两项建议开启。", "Long tasks should keep going when the screen is off. These two are recommended.")
    )
    SettingsGroup(title = null) {
        SettingsRow(
            title = tr("通知权限", "Notifications"),
            subtitle = tr("显示运行状态，并在需要你确认时提醒你", "Shows runtime status and alerts you when approval is needed"),
            icon = Icons.Rounded.Notifications,
            showChevron = false,
            trailing = {
                if (notifOk) StatusPill(tr("已允许", "Allowed"), PillTone.SUCCESS, showDot = true)
                else FilledTonalButton(
                    shape = RoundedCornerShape(12.dp),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifAsked) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            openNotificationSettings(ctx)
                        }
                    }
                ) { Text(tr("允许", "Allow")) }
            }
        )
        SettingsDivider()
        SettingsRow(
            title = tr("电池不受限制", "Unrestricted battery"),
            subtitle = tr("避免系统在后台把运行环境杀掉", "Prevents the system from killing the runtime"),
            icon = Icons.Rounded.BatteryChargingFull,
            iconTint = LocalDshnColors.current.success,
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
    Spacer(Modifier.height(14.dp))
    InfoBanner(
        text = tr(
            "vivo、OPPO、小米等系统可能还需要在系统设置中允许「自启动」和「后台高耗电」。",
            "Some OEM systems also require allowing auto-start and background activity in system settings."
        ),
        tone = PillTone.NEUTRAL
    )
}

@Composable
private fun DoneStep(vm: SetupViewModel) {
    val hasApiKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val hasDeepSeekAccount by vm.hasDeepSeekAccount.collectAsStateWithLifecycle()
    val hasAnyCredential by vm.hasAnyModelCredential.collectAsStateWithLifecycle()
    val manifest by vm.envManifest.collectAsStateWithLifecycle()
    val install by vm.envInstallProgress.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val semantic = LocalDshnColors.current
    Spacer(Modifier.height(28.dp))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = semantic.successContainer,
            border = BorderStroke(1.dp, semantic.success.copy(alpha = 0.25f)),
            modifier = Modifier.size(84.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = semantic.success, modifier = Modifier.size(44.dp))
            }
        }
    }
    Spacer(Modifier.height(20.dp))
    val allReady = hasAnyCredential && manifest.rootfsReady
    Text(
        if (allReady) tr("一切就绪", "You're all set") else tr("基本设置完成", "Basic setup done"),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            allReady -> tr("运行环境会在后台启动，稍等片刻就可以开始对话。", "The runtime will start in the background; you can chat in a moment.")
            install.inProgress -> tr("内置运行环境仍在后台解压，完成后会自动就绪。", "The bundled runtime is still unpacking in the background and will be ready shortly.")
            else -> tr("还有项目没完成，可以稍后在设置里补上。", "Some items are still missing; you can finish them later in Settings.")
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(24.dp))
    val credStatus = when {
        hasDeepSeekAccount && hasApiKey -> tr("官方账号 + Key", "Account + Key")
        hasDeepSeekAccount -> tr("官方账号已登录", "Signed in")
        hasApiKey -> tr("官方 Key 已设置", "API key set")
        hasAnyCredential -> tr("第三方已配置", "Third-party set")
        else -> tr("未配置", "Missing")
    }
    SettingsGroup(title = tr("配置摘要", "Summary")) {
        SummaryRow(tr("模型凭证", "Model access"), credStatus, hasAnyCredential)
        SettingsDivider(indent = 16.dp)
        SummaryRow(
            tr("运行环境", "Runtime"),
            when {
                manifest.rootfsReady -> tr("已就绪", "Ready")
                install.inProgress -> tr("正在安装 ${(install.fraction * 100).toInt()}%", "Installing ${(install.fraction * 100).toInt()}%")
                else -> tr("未就绪", "Not ready")
            },
            manifest.rootfsReady
        )
        SettingsDivider(indent = 16.dp)
        SummaryRow(tr("执行权限", "Permission"), tierLabel(settings.permissionMode), true)
    }
}

@Composable
private fun SummaryRow(title: String, value: String, ok: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        StatusPill(value, if (ok) PillTone.SUCCESS else PillTone.WARNING, showDot = true)
    }
}
