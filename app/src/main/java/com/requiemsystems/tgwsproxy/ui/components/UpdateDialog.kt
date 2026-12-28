package com.requiemsystems.tgwsproxy.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.requiemsystems.tgwsproxy.BuildConfig
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateDialog(
    release: ReleaseUpdateInfo,
    onOpenGitHub: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 640.dp,
        containerColor = cs.surfaceContainerLow,
        contentColor = cs.onSurface
    ) {
        ReleaseNotesSheetContent(
            icon = Icons.Rounded.SystemUpdate,
            title = stringResource(R.string.update_available_title),
            versionPill = "v${BuildConfig.VERSION_NAME} → v${release.versionName}",
            secondaryMeta = if (release.apkSizeBytes > 0L) {
                stringResource(R.string.update_apk_size, ProxyConstants.humanBytes(release.apkSizeBytes))
            } else {
                null
            },
            markdown = release.releaseNotes.ifBlank { release.title },
            primaryLabel = stringResource(R.string.update_now),
            primaryIcon = Icons.AutoMirrored.Rounded.OpenInNew,
            onPrimaryClick = onOpenGitHub,
            secondaryLabel = stringResource(R.string.update_later),
            secondaryIcon = null,
            onSecondaryClick = onDismiss,
            onCloseClick = onDismiss
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionChangelogDialog(
    versionName: String,
    changelogMarkdown: String,
    onOpenReleases: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 640.dp,
        containerColor = cs.surfaceContainerLow,
        contentColor = cs.onSurface
    ) {
        ReleaseNotesSheetContent(
            icon = Icons.Rounded.History,
            title = stringResource(R.string.changelog_dialog_title),
            versionPill = "v$versionName",
            secondaryMeta = "Core v${ProxyConstants.CORE_UPSTREAM_VERSION}",
            markdown = changelogMarkdown,
            primaryLabel = stringResource(R.string.diagnostics_close),
            primaryIcon = null,
            onPrimaryClick = onDismiss,
            secondaryLabel = stringResource(R.string.changelog_all_releases),
            secondaryIcon = Icons.AutoMirrored.Rounded.OpenInNew,
            onSecondaryClick = onOpenReleases,
            onCloseClick = onDismiss
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReleaseNotesSheetContent(
    icon: ImageVector,
    title: String,
    versionPill: String,
    secondaryMeta: String?,
    markdown: String,
    primaryLabel: String,
    primaryIcon: ImageVector?,
    onPrimaryClick: () -> Unit,
    secondaryLabel: String,
    secondaryIcon: ImageVector?,
    onSecondaryClick: () -> Unit,
    onCloseClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val windowHeightDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val maxBodyHeight = (windowHeightDp * 0.62f).coerceIn(300.dp, 580.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Spacious header with icon badge, title, version pills & close button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = cs.primary,
                        contentColor = cs.onPrimary
                    ) {
                        Text(
                            text = versionPill,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                    if (!secondaryMeta.isNullOrBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant
                        ) {
                            Text(
                                text = secondaryMeta,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum"
                                ),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = onCloseClick,
                modifier = Modifier.offset(x = 12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.diagnostics_close),
                    tint = cs.onSurfaceVariant
                )
            }
        }

        // Spacious, borderless scrollable section cards
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxBodyHeight)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MarkdownChangelogContent(
                markdown = markdown,
                structuredSections = true
            )
        }

        HorizontalDivider(color = hairlineColor())

        // Sticky action bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onSecondaryClick,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                if (secondaryIcon != null) {
                    Icon(
                        imageVector = secondaryIcon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = secondaryLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onPrimaryClick,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                if (primaryIcon != null) {
                    Icon(
                        imageVector = primaryIcon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = primaryLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
