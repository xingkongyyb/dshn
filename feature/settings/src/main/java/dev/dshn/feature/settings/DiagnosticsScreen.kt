package dev.dshn.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.core.ui.ConfirmDialog
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.SettingsRow
import dev.dshn.core.ui.tr

@Composable
fun DiagnosticsScreen(
    vm: EnvironmentDiagnosticsViewModel,
    onBack: () -> Unit
) {
    val logs by vm.runtimeLogs.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    val semantic = LocalDshnColors.current

    LaunchedEffect(Unit) {
        vm.onDiagnosticsEntered()
    }

    SecondaryScaffold(
        title = tr("日志与诊断", "Logs & diagnostics"),
        subtitle = tr("运行日志 · 脱敏排障导出", "Runtime log · Sanitized export"),
        onBack = onBack,
        actions = {
            IconButton(onClick = { vm.refreshLogsAndStatus() }) {
                Icon(Icons.Rounded.Refresh, contentDescription = tr("刷新日志", "Refresh logs"))
            }
        }
    ) { inner ->
        SettingsList(inner) {
            item {
                SettingsGroup(
                    title = tr("排障工具", "Troubleshooting"),
                    footer = tr("诊断信息会自动去掉 API Key 等敏感内容，可直接发给开发者排查问题。", "Diagnostics are sanitized (API keys removed) and safe to share for troubleshooting.")
                ) {
                    SettingsRow(
                        title = tr("复制脱敏诊断信息", "Copy sanitized diagnostics"),
                        subtitle = tr("包含设备信息、组件版本与近期错误摘要", "Includes device info, component versions & error summary"),
                        icon = Icons.Rounded.ContentCopy,
                        iconTint = MaterialTheme.colorScheme.primary,
                        onClick = { vm.exportSanitizedDiagnosticsToClipboard() },
                        showChevron = false
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("刷新运行日志", "Refresh logs"),
                        icon = Icons.Rounded.Refresh,
                        iconTint = MaterialTheme.colorScheme.tertiary,
                        onClick = { vm.refreshLogsAndStatus() },
                        showChevron = false
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = tr("清空运行日志", "Clear logs"),
                        icon = Icons.Rounded.CleaningServices,
                        iconTint = MaterialTheme.colorScheme.error,
                        onClick = { confirmClear = true },
                        showChevron = false
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr("运行日志控制台", "Runtime log console"),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = semantic.terminalBg,
                        border = BorderStroke(1.dp, semantic.cardBorder.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Terminal,
                                        contentDescription = null,
                                        tint = semantic.terminalFg.copy(alpha = 0.7f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "runtime.log",
                                        color = semantic.terminalFg,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(
                                    text = tr("最近 ${logs.size} 行", "${logs.size} lines"),
                                    color = semantic.terminalFg.copy(alpha = 0.6f),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            }
                            HorizontalDivider(color = semantic.terminalFg.copy(alpha = 0.1f))
                            SelectionContainer {
                                Text(
                                    if (logs.isEmpty()) tr("暂无日志", "No logs yet") else logs.takeLast(150).joinToString("\n"),
                                    color = semantic.terminalFg,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.5.sp,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            title = tr("清空运行日志？", "Clear runtime logs?"),
            text = tr("当前保存的运行日志将被删除，之后排查问题时将无法查看。", "Saved runtime logs will be deleted and can't be used for troubleshooting afterwards."),
            confirmLabel = tr("清空", "Clear"),
            destructive = true,
            onConfirm = { vm.clearRuntimeLogs() },
            onDismiss = { confirmClear = false }
        )
    }
}
