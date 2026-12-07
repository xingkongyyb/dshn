package dev.dshn.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.runtime.DshnNativeCore
import dev.dshn.core.ui.BrandMark
import dev.dshn.core.ui.DshnHeroCard
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.SettingsDivider
import dev.dshn.core.ui.SettingsGroup
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.appVersionName
import dev.dshn.core.ui.tr

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val manifest by vm.envManifest.collectAsStateWithLifecycle()
    SecondaryScaffold(title = tr("关于 DSHN", "About DSHN"), onBack = onBack) { inner ->
        SettingsList(inner) {
            item {
                DshnHeroCard {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Spacer(Modifier.height(4.dp))
                        BrandMark(size = 72.dp)
                        Spacer(Modifier.height(14.dp))
                        Text("DSHN", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "DeepSeek Harness Native",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusPill("v${appVersionName(ctx)}", PillTone.INFO)
                            if (manifest.dshVersion.isNotBlank()) {
                                StatusPill("DSH ${manifest.dshVersion}", PillTone.SUCCESS)
                            }
                            StatusPill("pnpm 10.34.9", PillTone.NEUTRAL)
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            tr(
                                "在安卓上以原生应用运行完整的 DeepSeek Harness 智能体：本地 Ubuntu 容器、Rust 原生加速核心、标准 ACP 协议、零 DSH 补丁。",
                                "Run the full DeepSeek Harness agent as a native Android app: local Ubuntu container, Rust native engine, standard ACP protocol, and zero DSH patches."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item {
                SettingsGroup(tr("核心组件", "Core components")) {
                    AboutRow("DSH", manifest.dshVersion.ifBlank { tr("未安装", "Not installed") })
                    SettingsDivider(indent = 16.dp)
                    AboutRow("Node.js", manifest.nodeVersion.ifBlank { "—" })
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("内置包管理器", "Bundled pnpm"), "10.34.9")
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("原生加速引擎", "Native Rust core"), DshnNativeCore.engineInfo())
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("容器运行时", "Container runtime"), "bxroot v0.2.5")
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("系统", "Rootfs"), "Ubuntu 24.04 arm64")
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("通信协议", "Protocol"), "ACP (Agent Client Protocol)")
                }
            }
            item {
                SettingsGroup(tr("致谢", "Acknowledgements")) {
                    AboutCreditRow(
                        title = "DeepSeek Harness (@deepseek-ai/dsh)",
                        subtitle = tr("上游智能体核心与标准 ACP 协议", "Upstream agent core & standard ACP protocol")
                    )
                    SettingsDivider(indent = 16.dp)
                    AboutCreditRow(
                        title = "bxroot (@qiannianhuanxiang)",
                        subtitle = tr("免 Root Android 用户态容器与 seccomp-unotify 引擎", "Rootless Android container & seccomp-unotify engine")
                    )
                    SettingsDivider(indent = 16.dp)
                    AboutCreditRow(
                        title = "DSH Sugar",
                        subtitle = tr("DSH 插件与多端生态设计启发", "Inspiration for DSH plugin & client workflows")
                    )
                }
            }
            item {
                SettingsGroup(
                    tr("开源许可", "Open source"),
                    footer = tr(
                        "DSHN 是社区开源项目，与 DeepSeek 官方无隶属关系。DeepSeek 是其所有者的商标。",
                        "DSHN is a community project, not affiliated with DeepSeek. DeepSeek is a trademark of its owner."
                    )
                ) {
                    AboutRow(tr("许可证", "License"), "MIT")
                    SettingsDivider(indent = 16.dp)
                    AboutRow(tr("第三方声明", "Third-party notices"), "THIRD_PARTY_NOTICES.md")
                }
            }
        }
    }
}

@Composable
private fun AboutRow(title: String, value: String) {
    val semantic = LocalDshnColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = semantic.subtleBg
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun AboutCreditRow(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
