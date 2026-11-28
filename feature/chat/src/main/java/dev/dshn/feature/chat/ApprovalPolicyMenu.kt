package dev.dshn.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.runtime.SessionApprovalSnapshot
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.LocalIsZh
import dev.dshn.core.ui.tr

internal fun approvalChipLabel(
    policy: AcpApprovalPolicy,
    sessionApprovals: SessionApprovalSnapshot,
    isZh: Boolean
): String = when {
    policy == AcpApprovalPolicy.AUTO_APPROVE_ALL -> if (isZh) "自动允许" else "Auto-allow"
    policy == AcpApprovalPolicy.ASK_EVERY_TIME -> if (isZh) "逐次确认" else "Ask each"
    sessionApprovals.trustAll -> if (isZh) "本对话免确认" else "Chat trusted"
    sessionApprovals.trustedTools.isNotEmpty() -> {
        val count = sessionApprovals.trustedTools.size
        if (isZh) "免确认 $count 项" else "$count trusted"
    }
    else -> if (isZh) "按需确认" else "Ask once"
}

@Composable
internal fun ApprovalPolicyMenuChip(
    policy: AcpApprovalPolicy,
    sessionApprovals: SessionApprovalSnapshot,
    sessionAttached: Boolean,
    onSetPolicy: (AcpApprovalPolicy) -> Unit,
    onToggleSessionTrustAll: (Boolean) -> Unit,
    onRevokeTool: (String) -> Unit,
    onClearSessionApprovals: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val semantic = LocalDshnColors.current
    val isZh = LocalIsZh.current
    val config = LocalConfiguration.current
    val menuWidth = modelMenuLayout(config.screenWidthDp, config.screenHeightDp, config.fontScale).listWidth

    val isRelaxed = policy == AcpApprovalPolicy.AUTO_APPROVE_ALL ||
        (policy == AcpApprovalPolicy.REMEMBER_IN_SESSION && sessionApprovals.hasAnyGrant)
    val icon = when {
        policy == AcpApprovalPolicy.AUTO_APPROVE_ALL -> Icons.Rounded.FlashOn
        isRelaxed -> Icons.Rounded.GppGood
        else -> Icons.Rounded.Shield
    }
    val tint = when {
        policy == AcpApprovalPolicy.AUTO_APPROVE_ALL -> semantic.warning
        isRelaxed -> semantic.success
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val chipBg = when {
        expanded -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        policy == AcpApprovalPolicy.AUTO_APPROVE_ALL -> semantic.warningContainer
        isRelaxed -> semantic.successContainer
        else -> semantic.subtleBg
    }
    val label = approvalChipLabel(policy, sessionApprovals, isZh)

    Box {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(999.dp),
            color = chipBg,
            modifier = Modifier.testTag("approval_policy_menu_chip")
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = tint)
                Spacer(Modifier.width(4.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp)
                )
                Icon(
                    if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, semantic.cardBorder)
        ) {
            Column(Modifier.width(menuWidth).padding(vertical = 6.dp)) {
                if (sessionAttached) {
                    ApprovalMenuHeader(tr("当前对话", "This chat"))
                    val effectiveSessionTrusted = policy == AcpApprovalPolicy.AUTO_APPROVE_ALL ||
                        (policy == AcpApprovalPolicy.REMEMBER_IN_SESSION && sessionApprovals.trustAll)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onToggleSessionTrustAll(!effectiveSessionTrusted)
                                expanded = false
                            }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                            .testTag("approval_menu_toggle_chat_trust"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr("本对话免确认授权", "Auto-allow in this chat"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                tr("开启后本对话后续工具操作不再弹窗", "Skip repeated prompts for this chat"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = effectiveSessionTrusted,
                            onCheckedChange = { checked ->
                                onToggleSessionTrustAll(checked)
                                expanded = false
                            }
                        )
                    }
                    if (policy == AcpApprovalPolicy.REMEMBER_IN_SESSION && sessionApprovals.trustedTools.isNotEmpty()) {
                        for (tool in sessionApprovals.trustedTools) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onRevokeTool(tool) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    tr("已免确认：", "Trusted: ") + tool,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = semantic.success,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = tr("撤销", "Revoke"),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (sessionApprovals.hasAnyGrant) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onClearSessionApprovals()
                                        expanded = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                                    .testTag("approval_menu_clear_session_grants"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    tr("清除本对话已记住的授权", "Clear remembered approvals"),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = semantic.cardBorder)
                }

                ApprovalMenuHeader(tr("全局授权策略", "Global approval policy"))
                ApprovalPolicyChoiceRow(
                    title = tr("授权后本对话免确认（推荐）", "Remember per chat (Recommended)"),
                    description = tr("首次确认后可一键记住，不再多次弹窗", "Confirm once, then skip repeat prompts"),
                    selected = policy == AcpApprovalPolicy.REMEMBER_IN_SESSION,
                    tag = "approval_policy_item_remember",
                    onClick = {
                        onSetPolicy(AcpApprovalPolicy.REMEMBER_IN_SESSION)
                        expanded = false
                    }
                )
                ApprovalPolicyChoiceRow(
                    title = tr("始终自动允许（不再弹窗）", "Always auto-allow"),
                    description = tr("所有对话自动放行工具请求", "Auto-approve tool actions in every chat"),
                    selected = policy == AcpApprovalPolicy.AUTO_APPROVE_ALL,
                    tag = "approval_policy_item_auto",
                    onClick = {
                        onSetPolicy(AcpApprovalPolicy.AUTO_APPROVE_ALL)
                        expanded = false
                    }
                )
                ApprovalPolicyChoiceRow(
                    title = tr("每次操作都确认", "Ask every time"),
                    description = tr("不记住授权，每次均弹窗确认", "Never remember; prompt on every action"),
                    selected = policy == AcpApprovalPolicy.ASK_EVERY_TIME,
                    tag = "approval_policy_item_ask",
                    onClick = {
                        onSetPolicy(AcpApprovalPolicy.ASK_EVERY_TIME)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun ApprovalMenuHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun ApprovalPolicyChoiceRow(
    title: String,
    description: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val semantic = LocalDshnColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(if (selected) Modifier.background(semantic.subtleBg) else Modifier)
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = tr("当前选择", "Selected"),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}
