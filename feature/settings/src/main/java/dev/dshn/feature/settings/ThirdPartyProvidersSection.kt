package dev.dshn.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dshn.app.data.ModelCapabilityCatalog
import dev.dshn.app.data.ThirdPartyModelEntry
import dev.dshn.app.data.ThirdPartyProviderConfig
import dev.dshn.app.data.isLoopbackBaseUrl
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.InfoBanner
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ThirdPartyPreset(val label: String, val displayName: String, val baseUrl: String)

private val THIRD_PARTY_PRESETS = listOf(
    ThirdPartyPreset("OpenAI", "OpenAI", "https://api.openai.com/v1"),
    ThirdPartyPreset("Gemini (OpenAI)", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
    ThirdPartyPreset("OpenRouter", "OpenRouter", "https://openrouter.ai/api/v1"),
    ThirdPartyPreset("硅基流动", "SiliconFlow", "https://api.siliconflow.cn/v1"),
    ThirdPartyPreset("火山方舟", "Volcengine Ark", "https://ark.cn-beijing.volces.com/api/v3")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThirdPartyProvidersSection(
    providers: List<ThirdPartyProviderConfig>,
    keyMasks: Map<String, String>,
    fetchStates: Map<String, ThirdPartyFetchUiState>,
    onAddProvider: (displayName: String, baseUrl: String, apiKey: String) -> Unit,
    onUpdateProvider: (id: String, displayName: String, baseUrl: String, newApiKey: String?, enabled: Boolean) -> Unit,
    onSetProviderEnabled: (id: String, enabled: Boolean) -> Unit,
    onSaveApiKey: (id: String, rawKey: String) -> Unit,
    onDeleteProvider: (id: String) -> Unit,
    onFetchModelsManually: (id: String, overrideBaseUrl: String?, overrideApiKey: String?) -> Unit,
    onToggleModelEnabled: (providerId: String, modelId: String, enabled: Boolean) -> Unit,
    onSetFilteredModelsEnabled: (providerId: String, enabled: Boolean, query: String) -> Unit,
    onAddManualModel: (providerId: String, modelId: String, supportsImage: Boolean) -> Unit,
    onUpdateModel: (providerId: String, updated: ThirdPartyModelEntry) -> Unit,
    onTestModel: (providerId: String, modelId: String?) -> Unit,
    onRemoveModel: (providerId: String, modelId: String) -> Unit,
    onApplyToRuntime: () -> Unit
) {
    var showAddForm by rememberSaveable { mutableStateOf(providers.isEmpty()) }
    var newName by rememberSaveable { mutableStateOf("") }
    var newBaseUrl by rememberSaveable { mutableStateOf("") }
    var newApiKey by rememberSaveable { mutableStateOf("") }
    var showNewKey by remember { mutableStateOf(false) }

    SettingsGroup(
        tr("第三方 API（OpenAI 兼容格式）", "Third-party API (OpenAI-compatible)"),
        footer = tr(
            "与 DeepSeek 官方 API Key 完全独立存储。模型列表仅在点击「拉取模型列表」时由你手动拉取，勾选启用后即可在对话模型列表中选用。",
            "Stored completely separately from your official DeepSeek API key. Model lists are fetched only when you tap \"Fetch models\"; enable the models you want in the chat picker."
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        tr("已配置 ${providers.size} 个第三方服务商", "${providers.size} provider(s) configured"),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                TextButton(
                    onClick = { showAddForm = !showAddForm },
                    modifier = Modifier.testTag("settings_toggle_add_third_party_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (showAddForm) tr("收起", "Hide") else tr("添加接口", "Add provider"))
                }
            }

            if (showAddForm) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = LocalDshnColors.current.subtleBg,
                    border = BorderStroke(1.dp, LocalDshnColors.current.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            tr("新增第三方 OpenAI 兼容服务商", "Add OpenAI-compatible provider"),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            for (preset in THIRD_PARTY_PRESETS) {
                                AssistChip(
                                    onClick = {
                                        newName = preset.displayName
                                        newBaseUrl = preset.baseUrl
                                    },
                                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            singleLine = true,
                            label = { Text(tr("服务商名称", "Provider name")) },
                            placeholder = { Text("OpenAI / Gemini / OpenRouter") },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("third_party_new_name_input")
                        )
                        OutlinedTextField(
                            value = newBaseUrl,
                            onValueChange = { newBaseUrl = it },
                            singleLine = true,
                            label = { Text(tr("OpenAI 格式 Base URL", "OpenAI Base URL")) },
                            placeholder = { Text("https://api.openai.com/v1") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("third_party_new_baseurl_input")
                        )
                        OutlinedTextField(
                            value = newApiKey,
                            onValueChange = { newApiKey = it },
                            singleLine = true,
                            label = { Text(tr("第三方 API Key（独立加密保存）", "Third-party API key (encrypted separately)")) },
                            placeholder = { Text("sk-...") },
                            visualTransformation = if (showNewKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showNewKey = !showNewKey }) {
                                    Icon(
                                        if (showNewKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null
                                    )
                                }
                            },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("third_party_new_apikey_input")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (providers.isNotEmpty()) {
                                TextButton(onClick = { showAddForm = false }) {
                                    Text(tr("取消", "Cancel"))
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                enabled = newName.isNotBlank() && newBaseUrl.isNotBlank(),
                                modifier = Modifier.testTag("third_party_add_save_button"),
                                onClick = {
                                    onAddProvider(newName, newBaseUrl, newApiKey)
                                    newName = ""
                                    newBaseUrl = ""
                                    newApiKey = ""
                                    showAddForm = false
                                }
                            ) {
                                Text(tr("添加", "Add"))
                            }
                        }
                    }
                }
            }

            if (providers.isEmpty() && !showAddForm) {
                Text(
                    tr(
                        "尚未添加第三方接口。点击右上角「添加接口」即可接入任意 OpenAI 格式中转或官方接口（如 OpenAI、Google Gemini、OpenRouter、硅基流动等）。",
                        "No third-party providers yet. Tap \"Add provider\" to connect any OpenAI-compatible API."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            for (provider in providers) {
                ThirdPartyProviderCard(
                    provider = provider,
                    keyMask = keyMasks[provider.id],
                    fetchState = fetchStates[provider.id] ?: ThirdPartyFetchUiState(),
                    onUpdateProvider = { name, url, key, enabled ->
                        onUpdateProvider(provider.id, name, url, key, enabled)
                    },
                    onSetEnabled = { onSetProviderEnabled(provider.id, it) },
                    onSaveApiKey = { onSaveApiKey(provider.id, it) },
                    onDelete = { onDeleteProvider(provider.id) },
                    onFetchModels = { overrideUrl, overrideKey ->
                        onFetchModelsManually(provider.id, overrideUrl, overrideKey)
                    },
                    onToggleModel = { modelId, enabled ->
                        onToggleModelEnabled(provider.id, modelId, enabled)
                    },
                    onSetFilteredModelsEnabled = { enabled, q ->
                        onSetFilteredModelsEnabled(provider.id, enabled, q)
                    },
                    onAddManualModel = { modelId, supportsImg ->
                        onAddManualModel(provider.id, modelId, supportsImg)
                    },
                    onUpdateModel = { updated -> onUpdateModel(provider.id, updated) },
                    onTestModel = { modelId -> onTestModel(provider.id, modelId) },
                    onRemoveModel = { modelId -> onRemoveModel(provider.id, modelId) },
                    onApplyToRuntime = onApplyToRuntime
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThirdPartyProviderCard(
    provider: ThirdPartyProviderConfig,
    keyMask: String?,
    fetchState: ThirdPartyFetchUiState,
    onUpdateProvider: (displayName: String, baseUrl: String, newApiKey: String?, enabled: Boolean) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onDelete: () -> Unit,
    onFetchModels: (overrideBaseUrl: String?, overrideApiKey: String?) -> Unit,
    onToggleModel: (modelId: String, enabled: Boolean) -> Unit,
    onSetFilteredModelsEnabled: (enabled: Boolean, query: String) -> Unit,
    onAddManualModel: (modelId: String, supportsImage: Boolean) -> Unit,
    onUpdateModel: (ThirdPartyModelEntry) -> Unit,
    onTestModel: (modelId: String?) -> Unit,
    onRemoveModel: (modelId: String) -> Unit,
    onApplyToRuntime: () -> Unit
) {
    val semantic = LocalDshnColors.current
    var editing by remember(provider.id) { mutableStateOf(false) }
    var nameDraft by remember(provider.id, provider.displayName) { mutableStateOf(provider.displayName) }
    var urlDraft by remember(provider.id, provider.baseUrl) { mutableStateOf(provider.baseUrl) }
    var keyDraft by remember(provider.id) { mutableStateOf("") }
    var showKeyDraft by remember(provider.id) { mutableStateOf(false) }
    var modelSearch by remember(provider.id) { mutableStateOf("") }
    var manualModelDraft by remember(provider.id) { mutableStateOf("") }
    var manualSupportsImage by remember(provider.id) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editingModel by remember(provider.id) { mutableStateOf<ThirdPartyModelEntry?>(null) }
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    val hasKey = !keyMask.isNullOrBlank()
    val canConnect = hasKey || isLoopbackBaseUrl(provider.baseUrl)
    val enabledModelsCount = provider.enabledModels().size
    val statusTone = when {
        !provider.enabled -> PillTone.NEUTRAL
        !canConnect -> PillTone.WARNING
        enabledModelsCount > 0 -> PillTone.SUCCESS
        else -> PillTone.INFO
    }
    val statusText = when {
        !provider.enabled -> tr("已停用", "Disabled")
        !canConnect -> tr("未设 Key", "No key")
        enabledModelsCount > 0 -> tr("已启用 $enabledModelsCount 个模型", "$enabledModelsCount model(s)")
        provider.models.isNotEmpty() -> tr("请勾选模型", "Pick models")
        else -> tr("待拉取模型", "Fetch models")
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, semantic.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            provider.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        StatusPill(statusText, statusTone, showDot = true)
                    }
                    Text(
                        provider.baseUrl,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (hasKey) tr("第三方 Key：$keyMask", "Key: $keyMask")
                        else tr("第三方 Key：尚未填写", "Key: not set"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasKey) semantic.success else semantic.warning
                    )
                }
                Switch(
                    checked = provider.enabled,
                    onCheckedChange = onSetEnabled
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    enabled = !fetchState.loading,
                    modifier = Modifier.testTag("third_party_fetch_models_${provider.id}"),
                    onClick = {
                        onFetchModels(
                            if (editing) urlDraft else null,
                            keyDraft.takeIf { it.isNotBlank() }
                        )
                    }
                ) {
                    if (fetchState.loading) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(tr("拉取中…", "Fetching…"))
                    } else {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("手动拉取模型列表", "Fetch models"))
                    }
                }
                OutlinedButton(onClick = { editing = !editing }) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (editing) tr("收起配置", "Done") else tr("编辑接口/Key", "Edit"))
                }
                OutlinedButton(
                    enabled = canConnect,
                    onClick = { onTestModel(null) }
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr("测试配置", "Test"))
                }
                TextButton(
                    onClick = { confirmDelete = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr("删除", "Delete"))
                }
            }

            if (editing || !hasKey) {
                SettingsDivider()
                if (editing) {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        singleLine = true,
                        label = { Text(tr("服务商名称", "Provider name")) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        singleLine = true,
                        label = { Text(tr("OpenAI Base URL", "OpenAI Base URL")) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = keyDraft,
                    onValueChange = { keyDraft = it },
                    singleLine = true,
                    label = {
                        Text(
                            if (hasKey) tr("更换第三方 API Key（留空保持不变）", "Replace API key (leave blank to keep)")
                            else tr("输入第三方 API Key", "Enter third-party API key")
                        )
                    },
                    placeholder = { Text("sk-...") },
                    visualTransformation = if (showKeyDraft) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKeyDraft = !showKeyDraft }) {
                            Icon(
                                if (showKeyDraft) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = if (editing) nameDraft.isNotBlank() && urlDraft.isNotBlank() else keyDraft.isNotBlank(),
                        onClick = {
                            if (editing) {
                                onUpdateProvider(nameDraft, urlDraft, keyDraft.takeIf { it.isNotBlank() }, provider.enabled)
                                editing = false
                            } else {
                                onSaveApiKey(keyDraft)
                            }
                            keyDraft = ""
                        }
                    ) { Text(tr("保存", "Save")) }
                    if (hasKey) {
                        OutlinedButton(onClick = { onSaveApiKey("") }) {
                            Text(tr("清除 Key", "Clear key"))
                        }
                    }
                }
            }

            if (!fetchState.error.isNullOrBlank()) {
                InfoBanner(
                    text = fetchState.error,
                    tone = PillTone.ERROR
                )
            }

            SettingsDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        tr(
                            "模型列表（已勾选 $enabledModelsCount / 共 ${provider.models.size}）",
                            "Models ($enabledModelsCount enabled / ${provider.models.size} total)"
                        ),
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (provider.lastFetchedAtMs > 0L) {
                        Text(
                            tr("上次手动拉取：", "Last fetched: ") + timeFmt.format(Date(provider.lastFetchedAtMs)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (provider.models.isNotEmpty()) {
                    TextButton(onClick = { onSetFilteredModelsEnabled(true, modelSearch) }) {
                        Text(tr("全选", "All"))
                    }
                    TextButton(onClick = { onSetFilteredModelsEnabled(false, modelSearch) }) {
                        Text(tr("清空", "None"))
                    }
                }
            }

            if (provider.models.size > 6) {
                OutlinedTextField(
                    value = modelSearch,
                    onValueChange = { modelSearch = it },
                    singleLine = true,
                    label = { Text(tr("搜索已拉取的模型", "Filter fetched models")) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val q = modelSearch.trim().lowercase()
            val visibleModels = remember(provider.models, q) {
                if (q.isEmpty()) provider.models
                else provider.models.filter {
                    it.id.lowercase().contains(q) || it.name.lowercase().contains(q)
                }
            }

            if (visibleModels.isEmpty()) {
                Text(
                    if (provider.models.isEmpty()) {
                        tr(
                            "尚未拉取模型列表。请点击上方「手动拉取模型列表」从服务端获取，或在下方手动输入模型 ID。",
                            "No models yet. Tap \"Fetch models\" above or add a model ID manually below."
                        )
                    } else {
                        tr("没有匹配「$modelSearch」的模型", "No models match \"$modelSearch\"")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    for (model in visibleModels) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleModel(model.id, !model.enabled) }
                                .padding(vertical = 2.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = model.enabled,
                                    onCheckedChange = { onToggleModel(model.id, it) }
                                )
                                Text(
                                    model.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { editingModel = model },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Tune,
                                        contentDescription = tr("配置上下文与工具", "Configure context & tools"),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (canConnect) {
                                    IconButton(
                                        onClick = { onTestModel(model.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.PlayArrow,
                                            contentDescription = tr("测试此模型", "Test model"),
                                            modifier = Modifier.size(16.dp),
                                            tint = semantic.success
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onRemoveModel(model.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = tr("移除模型", "Remove model"),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            val ctxWin = ModelCapabilityCatalog.effectiveContextWindow(model)
                            val maxOut = ModelCapabilityCatalog.effectiveMaxTokens(model)
                            val meta = buildList {
                                add("${ctxWin / 1000}K / ${maxOut / 1000}K")
                                if (model.supportsTools) add(tr("工具", "Tools"))
                                if (model.supportsImage) add(tr("识图", "Vision"))
                                if (model.supportsAudio) add(tr("语音", "Audio"))
                                if (model.supportsReasoning) add(tr("思考", "Reason"))
                            }.joinToString(" · ")
                            Text(
                                meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 48.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = manualModelDraft,
                    onValueChange = { manualModelDraft = it },
                    singleLine = true,
                    label = { Text(tr("手动添加模型 ID", "Add model ID manually")) },
                    placeholder = { Text("gpt-4o / gemini-2.5-pro") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FilterChip(
                        selected = manualSupportsImage,
                        onClick = { manualSupportsImage = !manualSupportsImage },
                        label = { Text("Vision", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilledTonalButton(
                        enabled = manualModelDraft.isNotBlank(),
                        onClick = {
                            onAddManualModel(manualModelDraft, manualSupportsImage)
                            manualModelDraft = ""
                            manualSupportsImage = false
                        }
                    ) { Text(tr("添加", "Add")) }
                }
            }

            if (enabledModelsCount > 0 && canConnect && provider.enabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onApplyToRuntime) {
                        Text(tr("应用到运行环境", "Apply to runtime"))
                    }
                }
            }
        }
    }

    editingModel?.let { target ->
        ThirdPartyModelEditorDialog(
            providerBaseUrl = provider.baseUrl,
            model = target,
            onSave = { updated ->
                onUpdateModel(updated)
                editingModel = null
            },
            onTestModel = { updated ->
                editingModel = null
                onTestModel(updated.id)
            },
            onDismiss = { editingModel = null }
        )
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = tr("删除第三方服务商？", "Delete third-party provider?"),
            text = tr(
                "将移除「${provider.displayName}」及其独立保存的第三方 API Key，不会影响 DeepSeek 官方 API Key。",
                "Removes \"${provider.displayName}\" and its stored third-party API key. Your official DeepSeek API key is unaffected."
            ),
            confirmLabel = tr("删除", "Delete"),
            destructive = true,
            onConfirm = onDelete,
            onDismiss = { confirmDelete = false }
        )
    }
}
