package com.requiemsystems.tgwsproxy.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
    bottomContentPadding: PaddingValues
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
            .padding(top = 12.dp, bottom = bottomContentPadding.calculateBottomPadding() + 8.dp),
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

        // Color-highlighted Material You hero identity card
        ExpressiveCard(
            accented = true,
            containerColor = cs.primaryContainer,
            contentColor = cs.onPrimaryContainer,
            borderColor = cs.primary.copy(alpha = 0.30f),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onPrimaryContainer
                )
                Surface(
                    onClick = { showChangelogDialog = true },
                    shape = CircleShape,
                    color = cs.primary,
                    contentColor = cs.onPrimary
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            ),
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = stringResource(R.string.changelog_dialog_title),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.about_hero_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onPrimaryContainer.copy(alpha = 0.88f)
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = cs.surface.copy(alpha = 0.45f),
                contentColor = cs.onPrimaryContainer,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.18f))
            ) {
                Text(
                    text = "requiemsystems · Core v${ProxyConstants.CORE_UPSTREAM_VERSION}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum"
                    ),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // Updates, Diagnostics & Help card
        ExpressiveCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ExpressiveSectionHeader(
                title = stringResource(R.string.about_actions),
                icon = Icons.Rounded.Info
            )
            Spacer(modifier = Modifier.height(4.dp))
            AboutRow(
                title = stringResource(R.string.check_updates),
                subtitle = when {
                    isCheckingUpdate -> stringResource(R.string.check_updates_checking)
                    availableUpdate != null -> stringResource(R.string.check_updates_found, availableUpdate.versionName)
                    else -> stringResource(R.string.check_updates_current, BuildConfig.VERSION_NAME)
                },
                onClick = if (isCheckingUpdate) null else onCheckForUpdates,
                leading = {
                    if (isCheckingUpdate) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = cs.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                showArrow = !isCheckingUpdate,
                highlightSubtitle = availableUpdate != null
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.build_report),
                subtitle = stringResource(R.string.build_report_subtitle),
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
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.report_problem),
                subtitle = stringResource(R.string.report_problem_subtitle),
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
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.help_title),
                subtitle = stringResource(R.string.help_subtitle),
                onClick = { showHelpSheet = true },
                leading = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
        }

        // Credits card (Author GitHub + Repository + Flowseal/tg-ws-proxy)
        ExpressiveCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ExpressiveSectionHeader(
                title = stringResource(R.string.about_project),
                icon = Icons.Rounded.Code
            )
            Spacer(modifier = Modifier.height(4.dp))
            AboutRow(
                title = stringResource(R.string.about_author_label),
                subtitle = stringResource(R.string.about_author_subtitle),
                onClick = { ExternalLinks.openUrl(context, AppUpdater.AUTHOR_GITHUB_URL) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.about_repo_label),
                subtitle = stringResource(R.string.about_repo_subtitle),
                onClick = { ExternalLinks.openUrl(context, AppUpdater.REPO_GITHUB_URL) },
                leading = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.about_discussions_label),
                subtitle = stringResource(R.string.about_discussions_subtitle),
                onClick = { ExternalLinks.openUrl(context, AppUpdater.DISCUSSIONS_URL) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Forum,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
            HorizontalDivider(color = hairlineColor())
            AboutRow(
                title = stringResource(R.string.about_core_label),
                subtitle = stringResource(R.string.about_core_subtitle),
                onClick = { ExternalLinks.openUrl(context, UPSTREAM_REPO_URL) },
                leading = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                },
                showArrow = true
            )
        }
    }

    if (showHelpSheet) {
        ModalBottomSheet(
            onDismissRequest = { showHelpSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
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
private fun AboutRow(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    leading: @Composable () -> Unit,
    showArrow: Boolean,
    highlightSubtitle: Boolean = false
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier.size(34.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                leading()
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (highlightSubtitle) FontWeight.SemiBold else FontWeight.Normal,
                color = if (highlightSubtitle) cs.primary else cs.onSurfaceVariant
            )
        }
        if (showArrow) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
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
