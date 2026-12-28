package com.requiemsystems.tgwsproxy.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.requiemsystems.tgwsproxy.AppSettings
import com.requiemsystems.tgwsproxy.BuildConfig
import com.requiemsystems.tgwsproxy.LogEntry
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.SettingsStore
import com.requiemsystems.tgwsproxy.core.AppUpdater
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveCard
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSectionHeader
import com.requiemsystems.tgwsproxy.ui.components.ExternalLinks
import com.requiemsystems.tgwsproxy.ui.components.VersionChangelogDialog
import com.requiemsystems.tgwsproxy.ui.components.hairlineColor
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private const val UPSTREAM_REPO_URL = "https://github.com/Flowseal/tg-ws-proxy"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    settingsStore: SettingsStore,
    isCheckingUpdate: Boolean,
    availableUpdate: ReleaseUpdateInfo?,
    onCheckForUpdates: () -> Unit,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    var showHelpSheet by remember { mutableStateOf(false) }
    var showChangelogDialog by remember { mutableStateOf(false) }

    val settings by settingsStore.appSettings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val cs = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(
                top = contentPadding.calculateTopPadding() + 12.dp,
                bottom = contentPadding.calculateBottomPadding() + 12.dp
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = stringResource(R.string.about_title),
                style = MaterialTheme.typography.headlineSmall,
                color = cs.onSurface
            )
        }

        // ─── 1. Hero Identity & Primary Actions (Updates + Changelog) ───
        ExpressiveCard(
            containerColor = lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.50f),
            contentColor = cs.onPrimaryContainer,
            shape = RoundedCornerShape(28.dp),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onPrimaryContainer
                    )
                    Text(
                        text = "Core v${ProxyConstants.CORE_UPSTREAM_VERSION} · requiemsystems",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum"
                        ),
                        color = cs.onPrimaryContainer.copy(alpha = 0.78f)
                    )
                }
                Surface(
                    onClick = { showChangelogDialog = true },
                    shape = CircleShape,
                    color = cs.primary,
                    contentColor = cs.onPrimary,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum"
                        ),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = stringResource(R.string.about_hero_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onPrimaryContainer.copy(alpha = 0.88f)
            )

            // Clear primary / secondary actions right in the hero
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { if (!isCheckingUpdate) onCheckForUpdates() },
                    enabled = !isCheckingUpdate,
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1.05f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    if (isCheckingUpdate) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = cs.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.check_updates_short_checking),
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (availableUpdate != null) {
                                stringResource(R.string.check_updates_short_found, availableUpdate.versionName)
                            } else {
                                stringResource(R.string.check_updates_short)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                FilledTonalButton(
                    onClick = { showChangelogDialog = true },
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.changelog_short_btn),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // ─── 2. Support & Diagnostics (2 compact quick-action tiles + 1 guide row) ───
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickActionTile(
                    title = stringResource(R.string.build_report_short),
                    subtitle = stringResource(R.string.build_report_short_sub),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = {
                        val report = buildDiagnosticReport(
                            port = settings.port,
                            poolSize = settings.poolSize,
                            cfEnabled = settings.cfproxyEnabled,
                            h2Enabled = settings.cfH2MediaEnabled,
                            tlsSplitMode = settings.tlsSplitMode,
                            logs = ProxyLogger.logs.value
                        )
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cb.setPrimaryClip(ClipData.newPlainText("TG WS Proxy Report", report))
                        Toast.makeText(context, context.getString(R.string.report_copied), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f)
                )
                QuickActionTile(
                    title = stringResource(R.string.report_problem_short),
                    subtitle = stringResource(R.string.report_problem_short_sub),
                    icon = Icons.Rounded.BugReport,
                    onClick = {
                        val issueUrl = buildGitHubIssueUrl(
                            manufacturer = Build.MANUFACTURER,
                            model = Build.MODEL,
                            androidRelease = Build.VERSION.RELEASE,
                            sdkInt = Build.VERSION.SDK_INT,
                            appVersion = BuildConfig.VERSION_NAME,
                            coreVersion = ProxyConstants.CORE_UPSTREAM_VERSION,
                            port = settings.port,
                            poolSize = settings.poolSize,
                            cfEnabled = settings.cfproxyEnabled,
                            h2Enabled = settings.cfH2MediaEnabled,
                            tlsSplitMode = settings.tlsSplitMode,
                            logs = ProxyLogger.logs.value
                        )
                        ExternalLinks.openUrl(context, issueUrl)
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            Surface(
                onClick = { showHelpSheet = true },
                shape = RoundedCornerShape(22.dp),
                color = cs.surfaceContainer,
                contentColor = cs.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 60.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.help_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface
                        )
                        Text(
                            text = stringResource(R.string.help_subtitle_short),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // ─── 3. Project Links (calm borderless tonal list, no nested icon boxes) ───
        ExpressiveCard(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ExpressiveSectionHeader(
                title = stringResource(R.string.about_project),
                icon = Icons.Rounded.Code
            )
            Spacer(modifier = Modifier.height(8.dp))
            CleanLinkRow(
                title = stringResource(R.string.about_repo_label),
                subtitle = "requiemxdxd/android-tg-ws-proxy",
                onClick = { ExternalLinks.openUrl(context, AppUpdater.REPO_GITHUB_URL) },
                leading = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            )
            HorizontalDivider(color = hairlineColor())
            CleanLinkRow(
                title = stringResource(R.string.about_discussions_label),
                subtitle = stringResource(R.string.about_discussions_subtitle_short),
                onClick = { ExternalLinks.openUrl(context, AppUpdater.DISCUSSIONS_URL) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Forum,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            )
            HorizontalDivider(color = hairlineColor())
            CleanLinkRow(
                title = stringResource(R.string.about_author_label),
                subtitle = "requiemsystems · @requiemxdxd",
                onClick = { ExternalLinks.openUrl(context, AppUpdater.AUTHOR_GITHUB_URL) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            )
            HorizontalDivider(color = hairlineColor())
            CleanLinkRow(
                title = stringResource(R.string.about_core_label),
                subtitle = "Flowseal/tg-ws-proxy",
                onClick = { ExternalLinks.openUrl(context, UPSTREAM_REPO_URL) },
                leading = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            )
        }
    }

    if (showHelpSheet) {
        ModalBottomSheet(
            onDismissRequest = { showHelpSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetMaxWidth = 640.dp,
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.help_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = cs.onSurface
                )
                HelpBlock(stringResource(R.string.help_auto_dc_title), stringResource(R.string.help_auto_dc_text))
                HorizontalDivider(color = hairlineColor())
                HelpBlock(stringResource(R.string.help_cf_h2_title), stringResource(R.string.help_cf_h2_text))
                HorizontalDivider(color = hairlineColor())
                HelpBlock(stringResource(R.string.help_fake_tls_title), stringResource(R.string.help_fake_tls_text))
                HorizontalDivider(color = hairlineColor())
                HelpBlock(stringResource(R.string.help_network_title), stringResource(R.string.help_network_text))
                HorizontalDivider(color = hairlineColor())
                HelpBlock(stringResource(R.string.help_battery_title), stringResource(R.string.help_battery_text))
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = { showHelpSheet = false },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(stringResource(R.string.understood))
                }
            }
        }
    }

    if (showChangelogDialog) {
        VersionChangelogDialog(
            versionName = BuildConfig.VERSION_NAME,
            changelogMarkdown = stringResource(R.string.current_version_changelog),
            onOpenReleases = {
                showChangelogDialog = false
                ExternalLinks.openUrl(context, AppUpdater.RELEASES_URL)
            },
            onDismiss = { showChangelogDialog = false }
        )
    }
}

@Composable
private fun QuickActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainer,
        contentColor = cs.onSurface,
        modifier = modifier.defaultMinSize(minHeight = 92.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CleanLinkRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 0.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center
        ) {
            leading()
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = null,
            tint = cs.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun HelpBlock(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun buildDiagnosticReport(
    port: String,
    poolSize: Int,
    cfEnabled: Boolean,
    h2Enabled: Boolean,
    tlsSplitMode: String,
    logs: List<LogEntry>
): String {
    val recentErrors = logs.asReversed().filter { it.priority >= 5 }.take(12)
    val errText = if (recentErrors.isEmpty()) {
        "none"
    } else {
        recentErrors.joinToString("\n") { e ->
            val lvl = if (e.priority >= 6) "ERR" else "WRN"
            "- [${e.timestamp} $lvl] ${e.message}${if (e.count > 1) " (x${e.count})" else ""}"
        }
    }
    return buildString {
        appendLine("TG WS Proxy v${BuildConfig.VERSION_NAME} (Core v${ProxyConstants.CORE_UPSTREAM_VERSION}) by requiemsystems")
        appendLine("Device: ${formatDeviceName(Build.MANUFACTURER, Build.MODEL)} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
        appendLine("Config: port=$port pool=$poolSize cf=$cfEnabled h2=$h2Enabled tlsSplit=$tlsSplitMode")
        appendLine("Recent warnings/errors:")
        append(errText)
    }
}

internal fun formatDeviceName(manufacturer: String, model: String): String {
    val cleanManufacturer = manufacturer.trim()
    val cleanModel = model.trim()
    if (cleanManufacturer.isEmpty()) return cleanModel
    if (cleanModel.isEmpty()) return cleanManufacturer
    return if (cleanModel.startsWith(cleanManufacturer, ignoreCase = true)) {
        cleanModel
    } else {
        val displayManufacturer = cleanManufacturer.replaceFirstChar { it.uppercase() }
        "$displayManufacturer $cleanModel"
    }
}

internal fun buildGitHubIssueUrl(
    manufacturer: String,
    model: String,
    androidRelease: String,
    sdkInt: Int,
    appVersion: String,
    coreVersion: String,
    port: String,
    poolSize: Int,
    cfEnabled: Boolean,
    h2Enabled: Boolean,
    tlsSplitMode: String,
    logs: List<LogEntry>
): String {
    val device = formatDeviceName(manufacturer, model)
    val recentErrors = logs.asReversed()
        .filter { it.priority >= 5 }
        .take(6)
        .map { e ->
            val lvl = if (e.priority >= 6) "ERR" else "WRN"
            val msg = e.message.replace('\n', ' ').take(140)
            "[${e.timestamp} $lvl] $msg${if (e.count > 1) " (x${e.count})" else ""}"
        }

    val body = buildString {
        appendLine("### Устройство / Device")
        appendLine("- **Модель / Model:** $device")
        appendLine("- **Android:** Android $androidRelease (API $sdkInt)")
        appendLine("- **Приложение / App:** v$appVersion (Core v$coreVersion)")
        appendLine("- **Конфиг / Config:** `port=$port pool=$poolSize cf=$cfEnabled h2=$h2Enabled tlsSplit=$tlsSplitMode`")
        appendLine()
        appendLine("### Описание проблемы / Description")
        appendLine("<!-- Опишите, что произошло, какой провайдер/оператор и как воспроизвести -->")
        appendLine()
        appendLine("### Последние ошибки / Recent logs")
        appendLine("```text")
        if (recentErrors.isEmpty()) {
            appendLine("none")
        } else {
            recentErrors.forEach { appendLine(it) }
        }
        append("```")
    }

    val encodedBody = URLEncoder.encode(body, StandardCharsets.UTF_8.name()).replace("+", "%20")
    return "${AppUpdater.ISSUES_NEW_URL}?labels=bug&body=$encodedBody"
}
