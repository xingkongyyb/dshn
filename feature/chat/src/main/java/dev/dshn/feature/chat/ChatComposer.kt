package dev.dshn.feature.chat

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.dshn.app.acp.AcpConfigOption
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.runtime.ContextInspectSnapshot
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.app.runtime.SessionApprovalSnapshot
import dev.dshn.app.runtime.SlashCommandDescriptor
import dev.dshn.app.runtime.UiImageAttachment
import dev.dshn.app.runtime.VoiceUiState
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.StatusDot
import dev.dshn.core.ui.tr
import java.util.Locale

@Composable
internal fun runtimeStateLabel(state: RuntimeLifecycleState): Pair<String, PillTone> = when (state) {
    RuntimeLifecycleState.HEALTHY -> tr("就绪", "Ready") to PillTone.SUCCESS
    RuntimeLifecycleState.STARTING -> tr("正在启动", "Starting") to PillTone.WARNING
    RuntimeLifecycleState.DEGRADED -> tr("运行不稳定", "Degraded") to PillTone.WARNING
    RuntimeLifecycleState.STOPPING -> tr("正在停止", "Stopping") to PillTone.NEUTRAL
    RuntimeLifecycleState.STOPPED -> tr("未启动", "Stopped") to PillTone.NEUTRAL
    RuntimeLifecycleState.ERROR -> tr("出错", "Error") to PillTone.ERROR
}

internal fun optionKind(opt: AcpConfigOption): String {
    val key = "${opt.id} ${opt.category} ${opt.name}".lowercase()
    return when {
        "model" in key -> "model"
        "effort" in key || "reason" in key || "think" in key || "thought" in key -> "effort"
        else -> "other"
    }
}

internal fun currentChoiceName(opt: AcpConfigOption): String =
    opt.choices.firstOrNull { it.value == opt.currentValue }?.name ?: opt.currentValue

@Composable
internal fun SlashSuggestions(input: String, commands: List<SlashCommandDescriptor>, onPick: (String) -> Unit) {
    if (!input.startsWith("/") || input.contains(' ') || commands.isEmpty()) return
    val query = input.removePrefix("/").lowercase()
    val matches = commands.filter { it.name.lowercase().contains(query) }.take(6)
    if (matches.isEmpty()) return
    val semantic = LocalDshnColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, semantic.cardBorder),
        shadowElevation = 2.dp
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            for (cmd in matches) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(cmd.name) }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "/${cmd.name}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (cmd.description.isNotBlank()) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            cmd.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Composer(
    onHeight: (Dp) -> Unit,
    value: String,
    onValueChange: (String) -> Unit,
    pendingImages: List<UiImageAttachment>,
    attachingImage: Boolean,
    voiceState: VoiceUiState,
    onPickImages: () -> Unit,
    onRemoveImage: (String) -> Unit,
    onStartVoiceRecording: () -> Unit,
    onStopVoiceAndTranscribe: () -> Unit,
    onCancelVoiceRecording: () -> Unit,
    onStartSystemDictation: () -> Unit,
    onSetTtsVoice: (String) -> Unit,
    onSetAutoReadAloud: (Boolean) -> Unit,
    onStopSpeaking: () -> Unit,
    enabled: Boolean,
    canSend: Boolean,
    streaming: Boolean,
    readOnly: Boolean,
    sessionAttached: Boolean,
    configOptions: List<AcpConfigOption>,
    approvalPolicy: AcpApprovalPolicy,
    sessionApprovals: SessionApprovalSnapshot,
    onSetApprovalPolicy: (AcpApprovalPolicy) -> Unit,
    onToggleSessionTrustAll: (Boolean) -> Unit,
    onRevokeToolApproval: (String) -> Unit,
    onClearSessionApprovals: () -> Unit,
    usageUsed: Long,
    usageSize: Long,
    contextInspect: ContextInspectSnapshot?,
    contextInspectLoading: Boolean,
    contextInspectError: String?,
    onInspectContext: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onSetOption: SetConfigOption,
    configKey: Any?,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val semantic = LocalDshnColors.current
    val density = LocalDensity.current
    Surface(
        modifier = Modifier
            .onSizeChanged { with(density) { onHeight(it.height.toDp() + 16.dp) } }
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(26.dp),
        color = semantic.composerBg,
        border = BorderStroke(1.dp, semantic.cardBorder),
        shadowElevation = if (semantic.isDark) 0.dp else 3.dp
    ) {
        Column(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
            // Pending Vision image attachments strip
            if (pendingImages.isNotEmpty() || attachingImage) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 4.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (img in pendingImages) {
                        PendingImageThumb(img = img, onRemove = { onRemoveImage(img.id) })
                    }
                    if (attachingImage) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(semantic.subtleBg),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }

            // Live Voice Recording / Transcribing bar (DSH 0.2.3 preview voice input)
            if (voiceState.recording || voiceState.transcribing) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (voiceState.recording) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                    else semantic.subtleBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (voiceState.recording) {
                            StatusDot(PillTone.ERROR, size = 8.dp, pulsing = true)
                            val secs = (voiceState.durationMs / 1000L).toInt()
                            val timeStr = String.format(Locale.US, "%02d:%02d", secs / 60, secs % 60)
                            Text(
                                tr("正在录音 $timeStr", "Recording $timeStr"),
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace
                            )
                            // Simple live amplitude bar
                            val barWidth = (16f + voiceState.amplitude * 44f).dp
                            Box(
                                modifier = Modifier
                                    .width(barWidth)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(MaterialTheme.colorScheme.error)
                            )
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = onCancelVoiceRecording,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag("chat_voice_cancel_button")
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = tr("取消录音", "Cancel"), modifier = Modifier.size(18.dp))
                            }
                            Surface(
                                onClick = onStopVoiceAndTranscribe,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag("chat_voice_finish_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = tr("完成转写", "Finish & transcribe"),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                tr("正在识别语音并插入输入框…", "Transcribing speech to draft…"),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, top = 8.dp, bottom = 6.dp, end = 8.dp)
                    .testTag("chat_composer_input"),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                if (readOnly) tr("只读对话，不能发送", "Read-only chat")
                                else if (pendingImages.isNotEmpty()) tr("补充图片说明，或直接发送识图", "Add a caption or send images directly")
                                else tr("给 DSH 发消息，输入 / 使用命令", "Message DSH, or type / for commands"),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                }
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!readOnly) {
                        key(configKey) {
                            val groups = groupComposerConfigOptions(configOptions)
                            groups.model?.let { ModelEffortMenuChip(it, groups.effort, onSetOption) }
                            for (opt in groups.others) {
                                key(opt.id) { OptionMenuChip(opt, onSetOption) }
                            }
                            ApprovalPolicyMenuChip(
                                policy = approvalPolicy,
                                sessionApprovals = sessionApprovals,
                                sessionAttached = sessionAttached,
                                onSetPolicy = onSetApprovalPolicy,
                                onToggleSessionTrustAll = onToggleSessionTrustAll,
                                onRevokeTool = onRevokeToolApproval,
                                onClearSessionApprovals = onClearSessionApprovals
                            )
                            VoiceSettingsMenuChip(
                                voiceState = voiceState,
                                onSetTtsVoice = onSetTtsVoice,
                                onSetAutoReadAloud = onSetAutoReadAloud,
                                onStartSystemDictation = onStartSystemDictation,
                                onStopSpeaking = onStopSpeaking
                            )
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                if (!readOnly && (usageSize > 0L || sessionAttached)) {
                    key(configKey) {
                        ContextUsageMenuChip(
                            used = usageUsed,
                            size = usageSize,
                            snapshot = contextInspect,
                            loading = contextInspectLoading,
                            error = contextInspectError,
                            onInspect = onInspectContext,
                            onCopy = onCopy
                        )
                    }
                }
                if (!readOnly) {
                    IconButton(
                        onClick = onPickImages,
                        enabled = enabled && !streaming && !attachingImage,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("chat_attach_image_button")
                    ) {
                        Icon(
                            Icons.Rounded.AddPhotoAlternate,
                            contentDescription = tr("添加图片（识图）", "Attach image (vision)"),
                            tint = if (pendingImages.isNotEmpty()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            if (voiceState.recording) onStopVoiceAndTranscribe()
                            else onStartVoiceRecording()
                        },
                        enabled = enabled && !voiceState.transcribing,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("chat_voice_input_button")
                    ) {
                        Icon(
                            if (voiceState.recording) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                            contentDescription = tr("语音输入", "Voice input"),
                            tint = if (voiceState.recording) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                val sendEnabled = streaming || canSend
                Surface(
                    onClick = { if (streaming) onStop() else if (canSend) onSend() },
                    enabled = sendEnabled,
                    shape = CircleShape,
                    color = if (sendEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag(if (streaming) "chat_stop_button" else "chat_send_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (streaming) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.Send,
                            contentDescription = if (streaming) tr("停止", "Stop") else tr("发送", "Send"),
                            tint = if (sendEnabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingImageThumb(img: UiImageAttachment, onRemove: () -> Unit) {
    val bmp = remember(img.id) {
        runCatching {
            val raw = Base64.decode(img.base64Data, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
        }.getOrNull()
    }
    Box(modifier = Modifier.size(60.dp)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, LocalDshnColors.current.cardBorder),
            modifier = Modifier.size(56.dp).align(Alignment.BottomStart)
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = img.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp)
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
        }
        Surface(
            onClick = onRemove,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .size(20.dp)
                .align(Alignment.TopEnd)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, contentDescription = tr("移除图片", "Remove image"), modifier = Modifier.size(13.dp))
            }
        }
    }
}

@Composable
private fun VoiceSettingsMenuChip(
    voiceState: VoiceUiState,
    onSetTtsVoice: (String) -> Unit,
    onSetAutoReadAloud: (Boolean) -> Unit,
    onStartSystemDictation: () -> Unit,
    onStopSpeaking: () -> Unit
) {
    val semantic = LocalDshnColors.current
    var expanded by remember { mutableStateOf(false) }
    val activeSpeaking = voiceState.speakingMessageId != null
    val label = when {
        activeSpeaking -> tr("正在朗读", "Speaking")
        voiceState.autoReadAloud -> tr("自动朗读", "Auto read")
        voiceState.ttsVoice == VoiceUiState.VOICE_TIDE -> tr("语音 · Tide", "Voice · Tide")
        voiceState.ttsVoice == VoiceUiState.VOICE_SYSTEM -> tr("系统语音", "System TTS")
        else -> tr("语音", "Voice")
    }
    Box {
        Surface(
            onClick = { if (activeSpeaking) onStopSpeaking() else expanded = true },
            shape = RoundedCornerShape(14.dp),
            color = if (activeSpeaking || voiceState.autoReadAloud) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            else semantic.subtleBg,
            border = BorderStroke(1.dp, semantic.cardBorder),
            modifier = Modifier.testTag("chat_voice_menu_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    if (activeSpeaking) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (activeSpeaking || voiceState.autoReadAloud) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("自动朗读回复", "Auto read replies"), modifier = Modifier.weight(1f))
                        Switch(checked = voiceState.autoReadAloud, onCheckedChange = { onSetAutoReadAloud(it) })
                    }
                },
                onClick = { onSetAutoReadAloud(!voiceState.autoReadAloud) }
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(tr("DeepSeek 预览女声 (Stella)", "DeepSeek Stella (Female)")) },
                leadingIcon = {
                    if (voiceState.ttsVoice == VoiceUiState.VOICE_STELLA) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                onClick = { onSetTtsVoice(VoiceUiState.VOICE_STELLA); expanded = false }
            )
            DropdownMenuItem(
                text = { Text(tr("DeepSeek 预览男声 (Tide)", "DeepSeek Tide (Male)")) },
                leadingIcon = {
                    if (voiceState.ttsVoice == VoiceUiState.VOICE_TIDE) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                onClick = { onSetTtsVoice(VoiceUiState.VOICE_TIDE); expanded = false }
            )
            DropdownMenuItem(
                text = { Text(tr("Android 系统朗读引擎", "Android System TTS")) },
                leadingIcon = {
                    if (voiceState.ttsVoice == VoiceUiState.VOICE_SYSTEM) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                onClick = { onSetTtsVoice(VoiceUiState.VOICE_SYSTEM); expanded = false }
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(tr("使用系统语音听写 (免 Key)", "Android System Dictation")) },
                leadingIcon = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp)) },
                onClick = { expanded = false; onStartSystemDictation() }
            )
        }
    }
}
