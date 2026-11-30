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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.dshn.app.acp.AcpConfigOption
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.data.AsrMode
import dev.dshn.app.runtime.AsrEngine
import dev.dshn.app.runtime.ContainerUploads
import dev.dshn.app.runtime.ContextInspectSnapshot
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.app.runtime.SessionApprovalSnapshot
import dev.dshn.app.runtime.SlashCommandDescriptor
import dev.dshn.app.runtime.UiImageAttachment
import dev.dshn.app.runtime.UiPendingUpload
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
    pendingFiles: List<UiPendingUpload> = emptyList(),
    attachingFile: Boolean = false,
    voiceState: VoiceUiState,
    onOpenAttachSheet: () -> Unit = {},
    onRemoveImage: (String) -> Unit,
    onRemoveFile: (String) -> Unit = {},
    onStartVoiceRecording: () -> Unit,
    onStopVoiceAndTranscribe: () -> Unit,
    onFinishSystemDictation: () -> Unit,
    onCancelVoiceRecording: () -> Unit,
    onStartSystemDictation: () -> Unit,
    onSetTtsVoice: (String) -> Unit,
    onSetAutoReadAloud: (Boolean) -> Unit,
    onSetAsrMode: (AsrMode) -> Unit,
    currentAsrEngine: AsrEngine,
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
    val configuration = LocalConfiguration.current
    // Below ~400dp (or with large fonts) the toolbar has no room for the percentage text next to
    // the approval chip, so the context indicator shrinks to its ring; the popup shows the number.
    val showContextPercent = configuration.screenWidthDp >= 400 && configuration.fontScale <= 1.15f
    Surface(
        modifier = Modifier
            .onSizeChanged { with(density) { onHeight(it.height.toDp() + 16.dp) } }
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(26.dp),
        color = semantic.composerBg,
        border = BorderStroke(1.dp, semantic.cardBorder),
        shadowElevation = if (semantic.isDark) 0.dp else 3.dp
    ) {
        Column(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
            // Pending Vision image attachments + container file uploads strip
            if (pendingImages.isNotEmpty() || attachingImage || pendingFiles.isNotEmpty() || attachingFile) {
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
                    for (file in pendingFiles) {
                        PendingFileChip(file = file, onRemove = { onRemoveFile(file.id) })
                    }
                    if (attachingFile) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = semantic.subtleBg,
                            modifier = Modifier.height(44.dp)
                        ) {
                            Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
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
                                onClick = {
                                    if (voiceState.activeEngine == AsrEngine.SYSTEM) onFinishSystemDictation()
                                    else onStopVoiceAndTranscribe()
                                },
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

            // Cloud ASR failed: offer a one-tap switch to the system recognizer (the user must speak
            // again -- cloud audio cannot be replayed into the system recognizer). AUTO mode shows this
            // alongside the one-time auto-switch banner from VoiceManager; CLOUD mode never auto-switches
            // and relies entirely on this inline action.
            val voiceCloudFailedError = voiceState.error
            if (!voiceState.recording && !voiceState.transcribing && voiceState.cloudAsrFailed && voiceCloudFailedError != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 6.dp)
                        .testTag("chat_voice_cloud_failed_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            voiceCloudFailedError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = onStartSystemDictation,
                            modifier = Modifier.testTag("chat_voice_use_system_action")
                        ) {
                            Text(tr("改用系统语音识别", "Use system voice"), style = MaterialTheme.typography.labelSmall)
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
                                else if (pendingImages.isNotEmpty() || pendingFiles.isNotEmpty()) tr("补充说明，或直接发送附件", "Add a caption, or send the attachments directly")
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
            // One toolbar row: [+ attach] [scrollable approval/other-option/context chips]
            // [speaker] [mic] [send]. Model/effort moved to the top bar's ModelStatusPill; the old
            // per-row model chip and image-only attach button are gone (see the DSHN redesign SPEC).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("composer_action_row"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!readOnly) {
                    IconButton(
                        onClick = onOpenAttachSheet,
                        enabled = enabled && !streaming && !attachingImage && !attachingFile,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("chat_attach_button")
                    ) {
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = tr("添加附件", "Add attachment"),
                            tint = if (pendingImages.isNotEmpty() || pendingFiles.isNotEmpty()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                if (!readOnly) {
                    ComposerChipScroller(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 2.dp, end = 6.dp),
                        rowTag = "composer_action_chips",
                        hintTag = "composer_action_chips_scroll_hint"
                    ) {
                        ApprovalPolicyMenuChip(
                            policy = approvalPolicy,
                            sessionApprovals = sessionApprovals,
                            sessionAttached = sessionAttached,
                            onSetPolicy = onSetApprovalPolicy,
                            onToggleSessionTrustAll = onToggleSessionTrustAll,
                            onRevokeTool = onRevokeToolApproval,
                            onClearSessionApprovals = onClearSessionApprovals
                        )
                        key(configKey) {
                            val groups = groupComposerConfigOptions(configOptions)
                            for (opt in groups.others) {
                                key(opt.id) { OptionMenuChip(opt, onSetOption) }
                            }
                        }
                        if (usageSize > 0L || sessionAttached) {
                            ContextUsageMenuChip(
                                used = usageUsed,
                                size = usageSize,
                                snapshot = contextInspect,
                                loading = contextInspectLoading,
                                error = contextInspectError,
                                onInspect = onInspectContext,
                                onCopy = onCopy,
                                showPercent = showContextPercent
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (!readOnly) {
                    VoiceSettingsIconButton(
                        voiceState = voiceState,
                        currentAsrEngine = currentAsrEngine,
                        onSetTtsVoice = onSetTtsVoice,
                        onSetAutoReadAloud = onSetAutoReadAloud,
                        onSetAsrMode = onSetAsrMode,
                        onStartSystemDictation = onStartSystemDictation,
                        onStopSpeaking = onStopSpeaking
                    )
                    val recording = voiceState.recording
                    Surface(
                        onClick = {
                            when {
                                !recording -> onStartVoiceRecording()
                                // System dictation has its own recognizer; the cloud stop path is a no-op for it.
                                voiceState.activeEngine == AsrEngine.SYSTEM -> onFinishSystemDictation()
                                else -> onStopVoiceAndTranscribe()
                            }
                        },
                        enabled = enabled && !voiceState.transcribing,
                        shape = CircleShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("chat_voice_input_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (recording) {
                                // Same visual size as the other toolbar icons, not a bigger blob.
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error)
                                )
                            }
                            Icon(
                                if (recording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = if (recording) tr("停止录音", "Stop recording") else tr("语音输入", "Voice input"),
                                tint = if (recording) MaterialTheme.colorScheme.onError
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(if (recording) 16.dp else 20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                }
                val sendEnabled = streaming || canSend
                Surface(
                    onClick = { if (streaming) onStop() else if (canSend) onSend() },
                    enabled = sendEnabled,
                    shape = CircleShape,
                    color = if (sendEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag(if (streaming) "chat_stop_button" else "chat_send_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (streaming) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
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

/**
 * One horizontally scrollable row of composer chips. When the chips are wider than the row, a fade
 * at the trailing edge hints that more can be scrolled into view (testTag [hintTag]).
 */
@Composable
private fun ComposerChipScroller(
    modifier: Modifier,
    rowTag: String,
    hintTag: String,
    content: @Composable RowScope.() -> Unit
) {
    val semantic = LocalDshnColors.current
    val scroll = rememberScrollState()
    val showHint by remember { derivedStateOf { scroll.canScrollForward } }
    Box(modifier = modifier.height(IntrinsicSize.Min)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .testTag(rowTag),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            content()
            // Trailing room so the fade never covers the last chip once it is scrolled into view, and
            // so the last glyph of a tight-fitting chip (e.g. the context-usage percentage) always has
            // a few dp of slack before the clip boundary instead of sitting flush against it.
            Spacer(Modifier.width(if (showHint) 14.dp else 4.dp))
        }
        if (showHint) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(20.dp)
                    .fillMaxHeight()
                    .testTag(hintTag)
                    .background(
                        Brush.horizontalGradient(listOf(semantic.composerBg.copy(alpha = 0f), semantic.composerBg))
                    )
            )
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

/** A pending container-upload chip: file icon, ellipsized name, formatted size, remove button. */
@Composable
private fun PendingFileChip(file: UiPendingUpload, onRemove: () -> Unit) {
    val semantic = LocalDshnColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = semantic.subtleBg,
        border = BorderStroke(1.dp, semantic.cardBorder),
        modifier = Modifier.height(44.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                Icons.Rounded.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Column(modifier = Modifier.widthIn(max = 120.dp)) {
                Text(
                    file.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    ContainerUploads.formatSize(file.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                onClick = onRemove,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(18.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, contentDescription = tr("移除文件", "Remove file"), modifier = Modifier.size(12.dp))
                }
            }
        }
    }
}

/**
 * Speaker icon button for voice settings (auto-read + TTS voice + ASR engine). Deliberately a lone
 * icon -- not a capsule merged with the mic -- per the redesign feedback that speaker and mic must
 * stay two separate icons placed next to each other.
 */
@Composable
private fun VoiceSettingsIconButton(
    voiceState: VoiceUiState,
    currentAsrEngine: AsrEngine,
    onSetTtsVoice: (String) -> Unit,
    onSetAutoReadAloud: (Boolean) -> Unit,
    onSetAsrMode: (AsrMode) -> Unit,
    onStartSystemDictation: () -> Unit,
    onStopSpeaking: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val activeSpeaking = voiceState.speakingMessageId != null
    val active = activeSpeaking || voiceState.autoReadAloud
    val label = when {
        activeSpeaking -> tr("正在朗读，点按停止", "Speaking, tap to stop")
        voiceState.autoReadAloud -> tr("自动朗读已开启，点按设置", "Auto read is on, tap for settings")
        else -> tr("语音设置", "Voice settings")
    }
    Box {
        Surface(
            onClick = { if (activeSpeaking) onStopSpeaking() else expanded = true },
            shape = CircleShape,
            color = if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else Color.Transparent,
            modifier = Modifier
                .size(40.dp)
                .testTag("chat_voice_menu_chip")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (activeSpeaking) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                    contentDescription = label,
                    modifier = Modifier.size(20.dp),
                    tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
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
            Text(
                tr(
                    "语音识别引擎 · 当前：" + when {
                        currentAsrEngine == AsrEngine.CLOUD -> "云端"
                        voiceState.asrMode == AsrMode.AUTO -> "系统（自动选择）"
                        else -> "系统"
                    },
                    "Speech recognition · Active: " + when {
                        currentAsrEngine == AsrEngine.CLOUD -> "Cloud"
                        voiceState.asrMode == AsrMode.AUTO -> "System (auto)"
                        else -> "System"
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp)
            )
            DropdownMenuItem(
                text = { Text(tr("自动（优先云端，失败用系统）", "Auto (cloud first, then system)")) },
                leadingIcon = {
                    if (voiceState.asrMode == AsrMode.AUTO) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                modifier = Modifier.testTag("chat_voice_menu_asr_mode_auto"),
                onClick = { onSetAsrMode(AsrMode.AUTO); expanded = false }
            )
            DropdownMenuItem(
                text = { Text(tr("仅 DeepSeek 云端", "DeepSeek Cloud only")) },
                leadingIcon = {
                    if (voiceState.asrMode == AsrMode.CLOUD) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                modifier = Modifier.testTag("chat_voice_menu_asr_mode_cloud"),
                onClick = { onSetAsrMode(AsrMode.CLOUD); expanded = false }
            )
            DropdownMenuItem(
                text = { Text(tr("仅系统语音识别", "System recognition only")) },
                leadingIcon = {
                    if (voiceState.asrMode == AsrMode.SYSTEM) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                },
                modifier = Modifier.testTag("chat_voice_menu_asr_mode_system"),
                onClick = { onSetAsrMode(AsrMode.SYSTEM); expanded = false }
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(tr("立即用系统语音听写 (免 Key)", "Dictate now with system voice")) },
                leadingIcon = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp)) },
                onClick = { expanded = false; onStartSystemDictation() }
            )
        }
    }
}
