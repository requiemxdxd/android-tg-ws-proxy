package com.requiemsystems.tgwsproxy.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.requiemsystems.tgwsproxy.LogEntry
import com.requiemsystems.tgwsproxy.LogFilterSettings
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.SettingsStore
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.ui.components.MonoTag
import com.requiemsystems.tgwsproxy.ui.components.RouteBadgePill
import com.requiemsystems.tgwsproxy.ui.components.hairlineColor
import com.requiemsystems.tgwsproxy.ui.components.semanticNegative
import com.requiemsystems.tgwsproxy.ui.components.semanticWarning
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    settingsStore: SettingsStore,
    bottomContentPadding: PaddingValues
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentLogs by ProxyLogger.logs.collectAsStateWithLifecycle()
    val filters by settingsStore.logFilterSettings.collectAsStateWithLifecycle(initialValue = LogFilterSettings())

    var searchQuery by remember { mutableStateOf("") }
    var autoScrollPinned by remember { mutableStateOf(true) }

    val filteredLogs = remember(currentLogs, filters, searchQuery) {
        val q = searchQuery.trim()
        currentLogs.filter { entry ->
            val levelMatch = when (entry.priority) {
                3 -> filters.showDebug
                4 -> filters.showInfo || entry.isEssential
                else -> filters.showError
            }
            if (!levelMatch) return@filter false
            if (q.isEmpty()) return@filter true
            entry.message.contains(q, ignoreCase = true) ||
                entry.dcBadge?.contains(q, ignoreCase = true) == true ||
                entry.routeBadge?.contains(q, ignoreCase = true) == true
        }
    }

    val listState = rememberLazyListState()
    val isAtBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    LaunchedEffect(listState.isScrollInProgress, isAtBottom) {
        if (listState.isScrollInProgress) {
            autoScrollPinned = isAtBottom
        } else if (isAtBottom) {
            autoScrollPinned = true
        }
    }

    LaunchedEffect(filteredLogs.size, autoScrollPinned) {
        if (autoScrollPinned && filteredLogs.isNotEmpty()) {
            listState.animateScrollToItem(filteredLogs.size - 1)
        }
    }

    val cs = MaterialTheme.colorScheme
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = cs.primaryContainer,
        selectedLabelColor = cs.onPrimaryContainer,
        selectedLeadingIconColor = cs.onPrimaryContainer
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = bottomContentPadding.calculateBottomPadding() + 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + Material You accented action icons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.logs_title),
                style = MaterialTheme.typography.headlineSmall,
                color = cs.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { shareLogsAsFile(context, filteredLogs) }) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = stringResource(R.string.share),
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = {
                    val text = ProxyLogger.formatLogsForExport(filteredLogs)
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cb.setPrimaryClip(ClipData.newPlainText("TG WS Proxy Logs", text))
                    Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(R.string.copy),
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { ProxyLogger.clear() }) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.clear),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(stringResource(R.string.logs_search_hint), style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            } else {
                null
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = filters.showInfo,
                onClick = {
                    scope.launch {
                        settingsStore.saveLogFilters(filters.showDebug, !filters.showInfo, filters.showError)
                    }
                },
                label = { Text(stringResource(R.string.logs_filter_info)) },
                leadingIcon = if (filters.showInfo) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                colors = chipColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = filters.showError,
                onClick = {
                    scope.launch {
                        settingsStore.saveLogFilters(filters.showDebug, filters.showInfo, !filters.showError)
                    }
                },
                label = { Text(stringResource(R.string.logs_filter_errors)) },
                leadingIcon = if (filters.showError) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                colors = chipColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = filters.showDebug,
                onClick = {
                    val next = !filters.showDebug
                    ProxyLogger.verbose.set(next)
                    scope.launch {
                        settingsStore.saveLogFilters(next, filters.showInfo, filters.showError)
                    }
                },
                label = { Text(stringResource(R.string.logs_filter_debug)) },
                leadingIcon = if (filters.showDebug) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                colors = chipColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
        }

        // Console panel with subtle Material You tonal border
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(20.dp),
            color = cs.surfaceContainer,
            contentColor = cs.onSurface,
            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.18f))
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (filteredLogs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.logs_empty_hint),
                            color = cs.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        items(
                            items = filteredLogs,
                            key = { it.key },
                            contentType = { "log_row" }
                        ) { entry ->
                            LogRow(entry)
                            HorizontalDivider(color = hairlineColor())
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = !autoScrollPinned && filteredLogs.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                ) {
                    Surface(
                        onClick = {
                            autoScrollPinned = true
                            scope.launch {
                                if (filteredLogs.isNotEmpty()) {
                                    listState.animateScrollToItem(filteredLogs.size - 1)
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = cs.primary,
                        contentColor = cs.onPrimary,
                        tonalElevation = 4.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(
                                text = stringResource(R.string.logs_jump_latest),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val cs = MaterialTheme.colorScheme
    val msgColor = when (entry.priority) {
        6 -> semanticNegative()
        5 -> semanticWarning()
        3 -> cs.onSurfaceVariant
        else -> cs.onSurface
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = entry.timestamp,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum"
                ),
                color = cs.onSurfaceVariant
            )
            entry.dcBadge?.let { dc ->
                MonoTag(text = dc)
            }
            entry.routeBadge?.let { route ->
                RouteBadgePill(text = route)
            }
            if (entry.count > 1) {
                Text(
                    text = "×${entry.count}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum"
                    ),
                    color = cs.onSurfaceVariant
                )
            }
        }

        Text(
            text = entry.message,
            color = msgColor,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            lineHeight = 17.sp
        )
    }
}

private fun shareLogsAsFile(context: Context, entries: List<LogEntry>) {
    try {
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "tg_ws_proxy_$stamp.txt")
        file.writeText(ProxyLogger.formatLogsForExport(entries).ifBlank { "(empty)" })

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "TG WS Proxy Logs")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.logs_share_title)))
    } catch (_: Exception) {
        Toast.makeText(context, context.getString(R.string.logs_share_failed), Toast.LENGTH_SHORT).show()
    }
}
