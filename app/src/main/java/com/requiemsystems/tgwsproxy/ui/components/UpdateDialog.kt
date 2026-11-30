package com.requiemsystems.tgwsproxy.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.requiemsystems.tgwsproxy.BuildConfig
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo
import java.io.File

sealed interface UpdateInstallPhase {
    data object Idle : UpdateInstallPhase
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : UpdateInstallPhase
    data class NeedsPermission(val apkFile: File) : UpdateInstallPhase
    data class ReadyToInstall(val apkFile: File) : UpdateInstallPhase
    data class Failed(val message: String) : UpdateInstallPhase
}

@Composable
fun AppUpdateDialog(
    release: ReleaseUpdateInfo,
    phase: UpdateInstallPhase,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onRequestInstallPermission: () -> Unit,
    onInstallApk: (File) -> Unit,
    onOpenGitHub: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val canDismiss = phase !is UpdateInstallPhase.Downloading

    AlertDialog(
        onDismissRequest = {
            if (canDismiss) onDismiss()
        },
        shape = RoundedCornerShape(28.dp),
        containerColor = cs.surfaceContainerLow,
        tonalElevation = 4.dp,
        icon = {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(10.dp)
                        .size(24.dp)
                )
            }
        },
        title = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.update_available_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = cs.onSurface
                )
                Surface(
                    shape = CircleShape,
                    color = cs.primaryContainer,
                    contentColor = cs.onPrimaryContainer,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} → v${release.versionName}",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum"
                        ),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val notes = release.releaseNotes.ifBlank { release.title }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainer,
                    border = BorderStroke(1.dp, hairlineColor()),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface
                        )
                        if (release.apkSizeBytes > 0L) {
                            Text(
                                text = stringResource(
                                    R.string.update_apk_size,
                                    ProxyConstants.humanBytes(release.apkSizeBytes)
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }

                when (phase) {
                    is UpdateInstallPhase.Downloading -> {
                        val hasTotal = phase.totalBytes > 0L
                        val progress = if (hasTotal) {
                            (phase.downloadedBytes.toFloat() / phase.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (hasTotal) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.update_downloading),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant
                                )
                                Text(
                                    text = if (hasTotal) {
                                        "${(progress * 100).toInt()}% · ${ProxyConstants.humanBytes(phase.downloadedBytes)}"
                                    } else {
                                        ProxyConstants.humanBytes(phase.downloadedBytes)
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = cs.primary
                                )
                            }
                        }
                    }

                    is UpdateInstallPhase.NeedsPermission -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cs.tertiaryContainer,
                            contentColor = cs.onTertiaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.update_permission_hint),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    is UpdateInstallPhase.ReadyToInstall -> {
                        Text(
                            text = stringResource(R.string.update_ready_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = semanticPositive()
                        )
                    }

                    is UpdateInstallPhase.Failed -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cs.errorContainer,
                            contentColor = cs.onErrorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.update_error_fmt, phase.message),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    UpdateInstallPhase.Idle -> Unit
                }
            }
        },
        confirmButton = {
            when (phase) {
                UpdateInstallPhase.Idle -> {
                    if (release.apkDownloadUrl != null) {
                        Button(
                            onClick = onStartDownload,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.update_now))
                        }
                    } else {
                        Button(
                            onClick = onOpenGitHub,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.update_open_github))
                        }
                    }
                }

                is UpdateInstallPhase.Downloading -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.update_cancel))
                    }
                }

                is UpdateInstallPhase.NeedsPermission -> {
                    Button(
                        onClick = onRequestInstallPermission,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.InstallMobile,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.update_allow_install))
                    }
                }

                is UpdateInstallPhase.ReadyToInstall -> {
                    Button(
                        onClick = { onInstallApk(phase.apkFile) },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.InstallMobile,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.update_install))
                    }
                }

                is UpdateInstallPhase.Failed -> {
                    Button(
                        onClick = onStartDownload,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.diagnostics_rerun))
                    }
                }
            }
        },
        dismissButton = {
            if (canDismiss) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (phase is UpdateInstallPhase.Failed || (phase is UpdateInstallPhase.Idle && release.apkDownloadUrl != null)) {
                        TextButton(onClick = onOpenGitHub) {
                            Text(stringResource(R.string.update_open_github))
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.update_later))
                    }
                }
            }
        }
    )
}
