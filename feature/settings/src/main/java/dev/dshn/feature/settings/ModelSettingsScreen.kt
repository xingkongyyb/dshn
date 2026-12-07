package dev.dshn.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.runtime.DeepSeekAccountSignInPhase
import dev.dshn.core.ui.ApiKeyField
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.DEEPSEEK_API_KEYS_URL
import dev.dshn.core.ui.DshnHeroCard
import dev.dshn.core.ui.DshnIconWell
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.LocalIsZh
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.openUrl
import dev.dshn.core.ui.tr

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelSettingsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val isZh = LocalIsZh.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasApiKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val masked by vm.apiKeyMasked.collectAsStateWithLifecycle()
    val accountState by vm.deepSeekAccountState.collectAsStateWithLifecycle()
    val thirdPartyKeyMasks by vm.thirdPartyKeyMasks.collectAsStateWithLifecycle()
    val thirdPartyFetchStates by vm.thirdPartyFetchStates.collectAsStateWithLifecycle()
    val modelTestState by vm.modelTestState.collectAsStateWithLifecycle()

    var draft by rememberSaveable { mutableStateOf("") }
    var savingKey by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var baseUrl by remember(settings.deepseekBaseUrl) { mutableStateOf(settings.deepseekBaseUrl.orEmpty()) }
    var searchUrl by remember(settings.deepseekSearchBaseUrl) { mutableStateOf(settings.deepseekSearchBaseUrl.orEmpty()) }
    var provider by remember(settings.webSearchProvider) { mutableStateOf(settings.webSearchProvider) }

    LaunchedEffect(Unit) {
        vm.onModelSettingsEntered(isZh = isZh)
    }

    val semantic = LocalDshnColors.current
    val enabledThirdPartyCount = remember(settings.thirdPartyProviders) {
        settings.thirdPartyProviders.count { it.enabled && it.enabledModels().isNotEmpty() }
    }
    val hasAnyCred = accountState.signedIn || hasApiKey || enabledThirdPartyCount > 0

    SecondaryScaffold(
        title = tr("模型与 API Key", "Model & API key"),
        subtitle = tr("DeepSeek 官方账号 · API Key · 第三方通道", "DeepSeek account · API key · 3rd-party"),
        onBack = onBack,
        actions = {
            if (hasApiKey) {
                TextButton(onClick = { vm.openModelTesterForOfficial() }) {
                    Text(tr("测试配置", "Test"))
                }
            }
        }
    ) { inner ->
        SettingsList(inner) {
            // 0. Active Credentials Overview Hero Card (Stitch model-settings)
            item {
                DshnHeroCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DshnIconWell(
                            icon = Icons.Rounded.AutoAwesome,
                            tint = if (hasAnyCred) semantic.success else MaterialTheme.colorScheme.primary,
                            size = 42.dp,
                            cornerRadius = 13.dp,
                            iconSize = 21.dp
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = when {
                                    accountState.signedIn -> tr("DeepSeek 官方账号已就绪", "DeepSeek account ready")
                                    hasApiKey -> tr("DeepSeek 官方 API Key 已就绪", "Official API key ready")
                                    enabledThirdPartyCount > 0 -> tr("第三方 OpenAI 通道已就绪", "Third-party provider ready")
                                    else -> tr("尚未配置模型凭证", "No model credentials yet")
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = tr(
                                    "可独立配置官方账号、API Key 与第三方服务商，对话顶部随时切换模型",
                                    "Configure account, API key, and 3rd-party providers independently"
                                ),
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
                            text = if (accountState.signedIn) tr("官方账号: 已登录", "Account: On") else tr("官方账号: 未登录", "Account: Off"),
                            tone = if (accountState.signedIn) PillTone.SUCCESS else PillTone.NEUTRAL,
                            showDot = true
                        )
                        StatusPill(
                            text = if (hasApiKey) tr("官方 Key: 已配置", "API Key: Set") else tr("官方 Key: 未设置", "API Key: None"),
                            tone = if (hasApiKey) PillTone.SUCCESS else PillTone.NEUTRAL,
                            showDot = true
                        )
                        if (settings.thirdPartyProviders.isNotEmpty()) {
                            StatusPill(
                                text = tr("第三方: ${settings.thirdPartyProviders.size} 个", "3rd-party: ${settings.thirdPartyProviders.size}"),
                                tone = if (enabledThirdPartyCount > 0) PillTone.INFO else PillTone.NEUTRAL
                            )
                        }
                    }
                }
            }

            // 1. DeepSeek Official Open Platform Account Login
            item {
                val accountTone = when {
                    accountState.signedIn -> PillTone.SUCCESS
                    accountState.signingIn -> PillTone.INFO
                    !accountState.error.isNullOrBlank() -> PillTone.ERROR
                    else -> PillTone.NEUTRAL
                }
                val accountPill = when {
                    accountState.signedIn -> tr("已登录", "Signed in")
                    accountState.phase == DeepSeekAccountSignInPhase.STARTING -> tr("初始化中…", "Starting…")
                    accountState.phase == DeepSeekAccountSignInPhase.WAITING_BROWSER -> tr("等待浏览器授权…", "Waiting…")
                    accountState.phase == DeepSeekAccountSignInPhase.EXCHANGING -> tr("换取凭证中…", "Signing in…")
                    else -> tr("未登录", "Signed out")
                }
                SettingsGroup(
                    tr("DeepSeek 官方账号登录", "DeepSeek official account"),
                    footer = tr(
                        "使用 DeepSeek 开放平台账号（platform.deepseek.com）OAuth 登录，免手动创建 API Key 即可直接调用官方 DeepSeek 模型，登录凭证仅加密保存在本机。",
                        "Sign in with your DeepSeek Open Platform account (platform.deepseek.com) via OAuth to call official DeepSeek models directly without creating an API key."
                    )
                ) {
                    val profileTitle = when {
                        accountState.signedIn -> accountState.profile?.displayName
                            ?: accountState.profile?.contact
                            ?: tr("DeepSeek 开放平台账号", "DeepSeek Open Platform account")
                        else -> tr("尚未登录官方账号", "Not signed in")
                    }
                    val profileSub = when {
                        accountState.signedIn -> buildString {
                            accountState.profile?.contact?.takeIf { it != profileTitle }?.let { append(it) }
                            val walletsText = buildList {
                                for (w in accountState.normalWallets) {
                                    add("${tr("余额", "Balance")} ${formatWalletAmount(w.currency, w.balance)}")
                                }
                                for (w in accountState.bonusWallets) {
                                    add("${tr("赠金", "Bonus")} ${formatWalletAmount(w.currency, w.balance)}")
                                }
                            }.joinToString(" · ")
                            if (walletsText.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append(walletsText)
                            } else if (isEmpty()) {
                                append(tr("可直接调用 DeepSeek 官方模型", "Ready to call official DeepSeek models"))
                            }
                        }
                        accountState.signingIn -> tr(
                            "请在浏览器完成登录并点击确认授权，授权成功后会自动返回 DSHN。",
                            "Finish signing in and approving in your browser; you will return to DSHN automatically."
                        )
                        else -> tr(
                            "点击下方按钮通过浏览器安全登录，凭证自动同步给 DSH",
                            "Sign in securely via browser; credentials sync to DSH automatically"
                        )
                    }
                    SettingsRow(
                        title = profileTitle,
                        subtitle = profileSub,
                        icon = Icons.Rounded.AccountCircle,
                        iconTint = if (accountState.signedIn) LocalDshnColors.current.success else MaterialTheme.colorScheme.primary,
                        showChevron = false,
                        trailing = {
                            if (accountState.signingIn || accountState.loadingDetails) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                StatusPill(accountPill, accountTone, showDot = true)
                            }
                        }
                    )
                    Column(
                        Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!accountState.error.isNullOrBlank()) {
                            InfoBanner(
                                text = accountState.error.orEmpty(),
                                tone = PillTone.ERROR
                            )
                        }
                        if (accountState.signedIn) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    enabled = !accountState.loadingDetails,
                                    onClick = { vm.refreshDeepSeekAccountDetails(isZh = isZh) }
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr("刷新余额", "Refresh"))
                                }
                                OutlinedButton(onClick = { openUrl(ctx, accountState.usageUrl) }) {
                                    Text(tr("用量", "Usage"))
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                }
                                OutlinedButton(onClick = { openUrl(ctx, accountState.topUpUrl) }) {
                                    Text(tr("充值", "Top up"))
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                }
                                OutlinedButton(
                                    onClick = { confirmSignOut = true },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.testTag("settings_deepseek_signout_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr("退出登录", "Sign out"))
                                }
                            }
                        } else if (accountState.signingIn) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                accountState.authorizeUrl?.let { url ->
                                    FilledTonalButton(onClick = { openUrl(ctx, url) }) {
                                        Text(tr("重新打开授权页", "Open auth page"))
                                        Spacer(Modifier.width(4.dp))
                                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                    }
                                }
                                OutlinedButton(onClick = { vm.cancelDeepSeekAccountSignIn() }) {
                                    Text(tr("取消登录", "Cancel"))
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    vm.startDeepSeekAccountSignIn(isZh = isZh) { authUrl ->
                                        openUrl(ctx, authUrl)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_deepseek_signin_button")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(tr("登录 DeepSeek 开放平台账号", "Sign in with DeepSeek account"))
                            }
                        }
                    }
                }
            }

            // 2. DeepSeek Official API Key (UNCHANGED)
            item {
                SettingsGroup(
                    tr("DeepSeek 官方 API Key", "DeepSeek official API key"),
                    footer = tr(
                        "DeepSeek 官方 API Key 逻辑保持不变，用 AndroidKeyStore 加密保存。与下方第三方 API Key 完全分离。",
                        "Official DeepSeek API key (unchanged), encrypted with AndroidKeyStore and kept separate from third-party API keys."
                    )
                ) {
                    SettingsRow(
                        title = if (hasApiKey) tr("已设置", "Configured") else tr("未设置", "Not set"),
                        subtitle = masked ?: if (hasApiKey) "sk-••••••••" else tr("可选：填写官方 API Key 或使用上方账号登录", "Optional if signed in above or using a third-party provider"),
                        icon = Icons.Rounded.Key,
                        iconTint = if (hasApiKey) LocalDshnColors.current.success else LocalDshnColors.current.warning,
                        showChevron = false
                    )
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ApiKeyField(draft, onValueChange = { draft = it })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                enabled = draft.isNotBlank() && !savingKey,
                                modifier = Modifier.testTag("settings_save_api_key_button"),
                                onClick = {
                                    savingKey = true
                                    vm.saveApiKey(draft) { ok ->
                                        savingKey = false
                                        if (ok) draft = ""
                                    }
                                }
                            ) {
                                Text(
                                    when {
                                        savingKey -> tr("保存中…", "Saving…")
                                        hasApiKey -> tr("更换", "Replace")
                                        else -> tr("保存", "Save")
                                    }
                                )
                            }
                            if (hasApiKey) {
                                OutlinedButton(
                                    onClick = { vm.openModelTesterForOfficial() },
                                    modifier = Modifier.testTag("settings_test_official_model_button")
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("测试配置", "Test"))
                                }
                                OutlinedButton(
                                    onClick = { confirmClear = true },
                                    modifier = Modifier.testTag("settings_clear_api_key_button")
                                ) { Text(tr("清除", "Clear")) }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { openUrl(ctx, DEEPSEEK_API_KEYS_URL) }) {
                                Text(tr("获取 Key", "Get a key"))
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }

            // 3. Third-Party OpenAI-Compatible API Keys & Manual Model Fetching
            item {
                ThirdPartyProvidersSection(
                    providers = settings.thirdPartyProviders,
                    keyMasks = thirdPartyKeyMasks,
                    fetchStates = thirdPartyFetchStates,
                    onAddProvider = { name, url, key -> vm.addThirdPartyProvider(name, url, key) },
                    onUpdateProvider = { id, name, url, key, enabled ->
                        vm.updateThirdPartyProvider(id, name, url, key, enabled)
                    },
                    onSetProviderEnabled = { id, enabled -> vm.setThirdPartyProviderEnabled(id, enabled) },
                    onSaveApiKey = { id, rawKey -> vm.saveThirdPartyApiKey(id, rawKey) },
                    onDeleteProvider = { id -> vm.deleteThirdPartyProvider(id) },
                    onFetchModelsManually = { id, overrideUrl, overrideKey ->
                        vm.fetchThirdPartyModelsManually(id, overrideUrl, overrideKey)
                    },
                    onToggleModelEnabled = { pid, mid, enabled -> vm.toggleThirdPartyModelEnabled(pid, mid, enabled) },
                    onSetFilteredModelsEnabled = { pid, enabled, query ->
                        vm.setFilteredThirdPartyModelsEnabled(pid, enabled, query)
                    },
                    onAddManualModel = { pid, mid, supportsImg -> vm.addManualThirdPartyModel(pid, mid, supportsImg) },
                    onUpdateModel = { pid, updated -> vm.updateThirdPartyModel(pid, updated) },
                    onTestModel = { pid, mid -> vm.openModelTesterForThirdParty(pid, mid) },
                    onRemoveModel = { pid, mid -> vm.removeThirdPartyModel(pid, mid) },
                    onApplyToRuntime = { vm.applyThirdPartyProvidersToRuntime() }
                )
            }

            // 4. DeepSeek Official Endpoint & Web Search (Advanced)
            item {
                SettingsGroup(
                    tr("DeepSeek 官方接口与联网搜索（高级）", "DeepSeek official endpoint & web search (advanced)"),
                    footer = tr(
                        "仅作用于 DeepSeek 官方 API Key；留空即使用 DeepSeek 官方接口。第三方 OpenAI 接口请在上方单独配置。",
                        "Applies to the official DeepSeek API key only; leave empty for the default endpoint. Configure third-party OpenAI APIs separately above."
                    )
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            label = { Text(tr("官方 API 地址（DEEPSEEK_BASE_URL）", "Official API base URL (DEEPSEEK_BASE_URL)")) },
                            placeholder = { Text("https://api.deepseek.com") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = searchUrl,
                            onValueChange = { searchUrl = it },
                            label = { Text(tr("搜索网关地址（可选）", "Search gateway URL (optional)")) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(tr("联网搜索方式", "Web search provider"), style = MaterialTheme.typography.labelLarge)
                        val providers = listOf(
                            "" to tr("自动（推荐）", "Auto (recommended)"),
                            "deepseek-official" to tr("DeepSeek 官方消息搜索", "DeepSeek official (messages)"),
                            "deepseek-search-api" to tr("DeepSeek Search API", "DeepSeek Search API")
                        )
                        for ((value, label) in providers) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { provider = value }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = provider == value, onClick = null, modifier = Modifier.padding(8.dp))
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Button(
                            onClick = { vm.saveEndpointAndSearchConfig(baseUrl, searchUrl, provider) },
                            modifier = Modifier
                                .align(Alignment.End)
                                .testTag("settings_save_endpoint_button")
                        ) { Text(tr("保存", "Save")) }
                    }
                }
            }
            item {
                InfoBanner(
                    text = tr(
                        "模型和思考强度可以点对话页顶部的模型名随时切换（含 DeepSeek 官方账号、官方 API Key 及第三方 OpenAI 模型），每个对话单独生效。",
                        "Switch models (DeepSeek official account, official API key, or third-party OpenAI models) and reasoning effort by tapping the model name at the top of the chat."
                    ),
                    tone = PillTone.NEUTRAL
                )
            }
        }
    }

    if (modelTestState.open) {
        ModelConfigTestDialog(
            state = modelTestState,
            onUpdateOptions = { modelId, tools, vision ->
                vm.updateModelTestOptions(modelId, tools, vision)
            },
            onRunTest = { vm.runCurrentModelTest() },
            onApplySuggestedPatch = { vm.applyModelTestSuggestedPatch() },
            onCopyReport = { vm.copyToClipboard("model-test", it) },
            onDismiss = { vm.dismissModelTester() }
        )
    }

    if (confirmClear) {
        ConfirmDialog(
            title = tr("清除 DeepSeek 官方 API Key？", "Clear official DeepSeek API key?"),
            text = tr(
                "仅清除 DeepSeek 官方 API Key，不会影响你的 DeepSeek 官方账号登录或第三方 API Key。",
                "Clears only the official DeepSeek API key. Your DeepSeek account login and third-party API keys remain untouched."
            ),
            confirmLabel = tr("清除", "Clear"),
            destructive = true,
            onConfirm = { vm.saveApiKey("") },
            onDismiss = { confirmClear = false }
        )
    }

    if (confirmSignOut) {
        ConfirmDialog(
            title = tr("退出 DeepSeek 官方账号？", "Sign out of DeepSeek account?"),
            text = tr(
                "将注销并删除本机保存的 DeepSeek 开放平台登录凭证，不会影响官方 API Key 或第三方 API Key。",
                "Signs out and deletes the stored DeepSeek account token on this phone. Your API keys remain unaffected."
            ),
            confirmLabel = tr("退出登录", "Sign out"),
            destructive = true,
            onConfirm = { vm.signOutDeepSeekAccount(isZh = isZh) },
            onDismiss = { confirmSignOut = false }
        )
    }
}

private fun formatWalletAmount(currency: String, balance: String): String {
    val symbol = when (currency.uppercase()) {
        "CNY", "RMB" -> "¥"
        "USD" -> "$"
        else -> "$currency "
    }
    return "$symbol$balance"
}
