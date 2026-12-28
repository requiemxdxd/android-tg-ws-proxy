package com.requiemsystems.tgwsproxy.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.requiemsystems.tgwsproxy.AppSettings
import com.requiemsystems.tgwsproxy.ProxyController
import com.requiemsystems.tgwsproxy.ProxyService
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.SettingsStore
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.RouteDiagnostics
import com.requiemsystems.tgwsproxy.core.RouteProbeResult
import com.requiemsystems.tgwsproxy.core.TlsSplitMode
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveCard
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveEase
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveEffectsSpring
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveIconTileButton
import com.requiemsystems.tgwsproxy.ui.components.ExpressivePowerTile
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSectionHeader
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSegmentedRow
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveShapeSpring
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSpatialSpring
import com.requiemsystems.tgwsproxy.ui.components.ExternalLinks
import com.requiemsystems.tgwsproxy.ui.components.MonoTag
import com.requiemsystems.tgwsproxy.ui.components.RouteBadgePill
import com.requiemsystems.tgwsproxy.ui.components.TunnelHopSignature
import com.requiemsystems.tgwsproxy.ui.components.hairlineColor
import com.requiemsystems.tgwsproxy.ui.components.semanticNegative
import com.requiemsystems.tgwsproxy.ui.components.semanticPositive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxyScreen(
    settingsStore: SettingsStore,
    isIgnoringBattery: Boolean,
    onRequestBatteryExemption: () -> Unit,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isRunning by ProxyService.isRunning.collectAsStateWithLifecycle()
    val isVerifiedRunning by ProxyService.isVerifiedRunning.collectAsStateWithLifecycle()
    val settings by settingsStore.appSettings.collectAsStateWithLifecycle(initialValue = AppSettings())

    if (!settings.isLoaded && !LocalInspectionMode.current) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
        }
        return
    }

    LaunchedEffect(settings.isLoaded, settings.secretKey) {
        if (settings.isLoaded && settings.secretKey.isBlank()) {
            settingsStore.saveSecretKey(ProxyController.generateRandomSecret())
        }
    }

    var isStarting by remember { mutableStateOf(false) }
    var isStopping by remember { mutableStateOf(false) }
    var applyMode by rememberSaveable { mutableStateOf("packages") }
    var showConnectSheet by remember { mutableStateOf(false) }
    var showDiagnosticsSheet by remember { mutableStateOf(false) }
    var isProbing by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<RouteProbeResult>>(emptyList()) }

    LaunchedEffect(isRunning, isVerifiedRunning) {
        if (isVerifiedRunning) {
            isStarting = false
            isStopping = false
        } else if (!isRunning) {
            isStarting = false
            isStopping = false
        }
    }
    LaunchedEffect(isStopping) {
        if (isStopping) {
            delay(3_000L)
            isStopping = false
        }
    }
    LaunchedEffect(isStarting) {
        if (isStarting) {
            delay(6_000L)
            isStarting = false
        }
    }

    val port = remember(settings.port) { settings.port.toIntOrNull() ?: 1443 }
    val secretHex = remember(settings.secretKey) {
        val raw = settings.secretKey.trim().lowercase()
        if (ProxyController.isValidSecret(raw)) raw else "00000000000000000000000000000000"
    }
    val secretWithPrefix = remember(secretHex, settings.fakeTlsDomain) {
        val ftls = settings.fakeTlsDomain.trim()
        if (ftls.isEmpty()) {
            "dd$secretHex"
        } else {
            val domainHex = ftls.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }
            "ee$secretHex$domainHex"
        }
    }
    val linkHost = remember(settings.bindIp) {
        val raw = settings.bindIp.trim()
        if (raw.isEmpty() || raw == "0.0.0.0") "127.0.0.1" else raw
    }
    val tgProxyUri = remember(linkHost, port, secretWithPrefix) {
        "tg://proxy?server=$linkHost&port=$port&secret=$secretWithPrefix"
    }
    val httpsProxyUri = remember(linkHost, port, secretWithPrefix) {
        "https://t.me/proxy?server=$linkHost&port=$port&secret=$secretWithPrefix"
    }

    val isConnecting = (isStarting || (isRunning && !isVerifiedRunning)) && !isStopping
    val effectiveRunning = isVerifiedRunning && !isStopping
    val statusText = when {
        effectiveRunning -> stringResource(R.string.status_connected)
        isConnecting -> stringResource(R.string.status_connecting)
        else -> stringResource(R.string.status_disconnected)
    }

    val resolvedSplitMode = remember(settings.tlsSplitMode) { TlsSplitMode.fromPref(settings.tlsSplitMode) }

    val runDiagnostics: () -> Unit = remember(
        settings.customCfDomainEnabled,
        settings.customCfDomain,
        settings.disableSecure,
        resolvedSplitMode
    ) {
        {
            showDiagnosticsSheet = true
            if (!isProbing) {
                isProbing = true
                probeResults = emptyList()
                scope.launch {
                    val customList = if (settings.customCfDomainEnabled) {
                        ProxyConstants.coerceDomainList(settings.customCfDomain)
                    } else {
                        emptyList()
                    }
                    probeResults = RouteDiagnostics.runAll(
                        customCfDomains = customList,
                        disableSecure = settings.disableSecure,
                        tlsSplitMode = resolvedSplitMode
                    )
                    isProbing = false
                }
            }
        }
    }

    val activeRouteModeFlow = remember {
        ProxyService.liveMetrics
            .map { it.activeRouteMode }
            .distinctUntilChanged()
    }
    val liveRouteMode by activeRouteModeFlow.collectAsStateWithLifecycle(initialValue = null)

    val modeTag = if (isRunning && !liveRouteMode.isNullOrBlank()) {
        liveRouteMode!!
    } else {
        when {
            settings.cfproxyEnabled && settings.disableSecure -> "CF 80"
            settings.cfproxyEnabled && resolvedSplitMode.isSplitting -> "CF·${resolvedSplitMode.shortLabel}"
            settings.cfproxyEnabled && settings.cfH2MediaEnabled -> "CF + H2"
            settings.cfproxyEnabled -> "CF WS"
            else -> stringResource(R.string.direct_mode)
        }
    }

    var hintDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(isVerifiedRunning) {
        if (!isVerifiedRunning) {
            hintDismissed = false
        }
    }
    val showRouteFailureHintFlow = remember {
        ProxyService.liveMetrics
            .map { it.routeFailures >= 2L && it.bytesDown == 0L }
            .distinctUntilChanged()
    }
    val hasRouteFailures by showRouteFailureHintFlow.collectAsStateWithLifecycle(initialValue = false)

    val modePackagesLabel = stringResource(R.string.mode_packages)
    val modeLinkLabel = stringResource(R.string.mode_link)
    val applyModes = remember(modePackagesLabel, modeLinkLabel) {
        listOf("packages" to modePackagesLabel, "link" to modeLinkLabel)
    }

    val cs = MaterialTheme.colorScheme
    val heroBg by animateColorAsState(
        targetValue = if (effectiveRunning) {
            lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.48f)
        } else {
            cs.surfaceContainer
        },
        animationSpec = ExpressiveEffectsSpring,
        label = "hero_card_bg"
    )
    val autoTuneSummaryFlow = remember {
        ProxyService.liveMetrics
            .map { it.autoTuneSummary }
            .distinctUntilChanged()
    }
    val liveAutoTuneSummary by autoTuneSummaryFlow.collectAsStateWithLifecycle(initialValue = null)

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
        // Header: title left, borderless tonal mode tag right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                color = cs.onSurface
            )
            MonoTag(
                text = "$modeTag · :${settings.port}",
                accented = true
            )
        }

        // Battery exemption prompt (only if not yet granted)
        AnimatedVisibility(
            visible = !isIgnoringBattery,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            BatteryExemptionBanner(onAllowClick = onRequestBatteryExemption)
        }

        // Error-triggered routing hint (shown ONLY when real route errors occur with 0 received bytes)
        AnimatedVisibility(
            visible = isVerifiedRunning && hasRouteFailures && !hintDismissed,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            RouteFailureHintBanner(
                onDiagnoseClick = runDiagnostics,
                onDismiss = { hintDismissed = true }
            )
        }

        // ─── Card 1: Borderless Hero Control Surface (fixed height — zero vertical jump on toggle) ───
        ExpressiveCard(
            containerColor = heroBg,
            shape = RoundedCornerShape(28.dp),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TunnelControlHeaderRow(
                statusText = statusText,
                endpoint = "$linkHost:$port",
                isVerifiedRunning = effectiveRunning,
                isConnecting = isConnecting,
                onToggle = {
                    when {
                        isRunning -> {
                            if (!isStopping) {
                                isStopping = true
                                isStarting = false
                                ProxyController.stop(context)
                            }
                        }
                        isStarting -> {
                            isStarting = false
                            ProxyController.stop(context)
                        }
                        !isStopping -> {
                            isStarting = true
                            scope.launch {
                                val started = ProxyController.startFromSavedSettings(
                                    context = context,
                                    showInvalidPortToast = true
                                )
                                if (!started) isStarting = false
                            }
                        }
                    }
                }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tuneText = if (effectiveRunning) liveAutoTuneSummary else null
                AnimatedVisibility(
                    visible = !tuneText.isNullOrBlank(),
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(120))
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surface.copy(alpha = 0.42f),
                        contentColor = cs.onSurface
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(cs.primary)
                            )
                            Text(
                                text = stringResource(R.string.telemetry_auto_tuned, tuneText.orEmpty()),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum"
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                val poolChipBg by animateColorAsState(
                    targetValue = if (effectiveRunning) {
                        cs.surface.copy(alpha = 0.42f)
                    } else {
                        cs.surfaceContainerHigh
                    },
                    animationSpec = ExpressiveEffectsSpring,
                    label = "pool_chip_bg"
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = poolChipBg,
                    contentColor = cs.onSurfaceVariant
                ) {
                    Text(
                        text = stringResource(R.string.pool_short, settings.poolSize),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum"
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // ─── Compact Split-Action Row: inactive circles/pill -> active rounded squares ───
        val connectInteraction = remember { MutableInteractionSource() }
        val connectPressed by connectInteraction.collectIsPressedAsState()
        val connectCorner by animateDpAsState(
            targetValue = when {
                connectPressed -> 14.dp
                isRunning -> 18.dp
                else -> 26.dp
            },
            animationSpec = ExpressiveShapeSpring,
            label = "connect_btn_corner"
        )
        val connectScale by animateFloatAsState(
            targetValue = if (connectPressed) 0.97f else 1f,
            animationSpec = ExpressiveSpatialSpring,
            label = "connect_btn_scale"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = {
                    if (applyMode == "packages") {
                        ExternalLinks.applyToTelegramPackages(context, tgProxyUri, httpsProxyUri)
                    } else {
                        ExternalLinks.openTelegramLink(context, tgProxyUri, httpsProxyUri)
                    }
                },
                enabled = isRunning,
                interactionSource = connectInteraction,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 52.dp)
                    .graphicsLayer {
                        scaleX = connectScale
                        scaleY = connectScale
                    },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(connectCorner),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = cs.secondaryContainer,
                    contentColor = cs.onSecondaryContainer,
                    disabledContainerColor = cs.surfaceContainerHigh,
                    disabledContentColor = cs.onSurfaceVariant.copy(alpha = 0.62f)
                )
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.apply_in_telegram),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ExpressiveIconTileButton(
                icon = Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.copy),
                onClick = {
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cb.setPrimaryClip(ClipData.newPlainText("TG WS Proxy", tgProxyUri))
                    Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
                },
                containerColor = cs.surfaceContainerHigh,
                contentColor = cs.primary
            )
            ExpressiveIconTileButton(
                icon = Icons.Rounded.Tune,
                contentDescription = stringResource(R.string.connect_options_title),
                active = showConnectSheet,
                onClick = { showConnectSheet = true },
                containerColor = if (showConnectSheet) cs.primaryContainer else cs.surfaceContainerHigh,
                contentColor = if (showConnectSheet) cs.onPrimaryContainer else cs.onSurfaceVariant
            )
        }

        // ─── Card 2: Borderless Tonal Traffic Telemetry Monitor ───
        LiveTelemetryCard(
            isRunning = isVerifiedRunning
        )

        // Secondary action: Route Diagnostics (pill resting -> rounded square pressed)
        val diagInteraction = remember { MutableInteractionSource() }
        val diagPressed by diagInteraction.collectIsPressedAsState()
        val diagCorner by animateDpAsState(
            targetValue = if (diagPressed || showDiagnosticsSheet) 16.dp else 27.dp,
            animationSpec = ExpressiveShapeSpring,
            label = "diag_row_corner"
        )
        val diagScale by animateFloatAsState(
            targetValue = if (diagPressed) 0.98f else 1f,
            animationSpec = ExpressiveSpatialSpring,
            label = "diag_row_scale"
        )
        Surface(
            onClick = runDiagnostics,
            interactionSource = diagInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .graphicsLayer {
                    scaleX = diagScale
                    scaleY = diagScale
                },
            shape = RoundedCornerShape(diagCorner),
            color = cs.surfaceContainer,
            contentColor = cs.onSurface
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.check_routes),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    if (showConnectSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConnectSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.connect_options_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = cs.onSurface
                )
                Text(
                    text = stringResource(R.string.connect_options_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
                ExpressiveSegmentedRow(
                    items = applyModes,
                    selected = applyMode,
                    onSelect = { applyMode = it }
                )
                Surface(
                    onClick = {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cb.setPrimaryClip(ClipData.newPlainText("TG WS Proxy", tgProxyUri))
                        Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = tgProxyUri,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            ),
                            color = cs.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.copy),
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Button(
                    onClick = { showConnectSheet = false },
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

    if (showDiagnosticsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnosticsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface
        ) {
            RouteDiagnosticsSheetContent(
                isProbing = isProbing,
                results = probeResults,
                onRerun = runDiagnostics,
                onClose = { showDiagnosticsSheet = false }
            )
        }
    }
}

@Composable
private fun TunnelControlHeaderRow(
    statusText: String,
    endpoint: String,
    isVerifiedRunning: Boolean,
    isConnecting: Boolean,
    onToggle: () -> Unit
) {
    // Only recomposes when the primary active route string actually changes (never on speed ticks)
    val activeRouteFlow = remember {
        ProxyService.liveMetrics
            .map { it.activeRoutes.firstOrNull() }
            .distinctUntilChanged()
    }
    val activeRoute by activeRouteFlow.collectAsStateWithLifecycle(initialValue = null)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedContent(
                targetState = statusText,
                transitionSpec = {
                    fadeIn(tween(180, easing = ExpressiveEase)) togetherWith
                        fadeOut(tween(140, easing = ExpressiveEase))
                },
                label = "hero_status_text"
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TunnelHopSignature(
                endpoint = endpoint,
                activeRoute = activeRoute,
                isRunning = isVerifiedRunning,
                isConnecting = isConnecting
            )
        }

        ExpressivePowerTile(
            isRunning = isVerifiedRunning,
            isConnecting = isConnecting,
            onClick = onToggle,
            contentDescriptionText = stringResource(
                if (isVerifiedRunning || isConnecting) R.string.action_stop else R.string.action_start
            ),
            stateDescriptionText = statusText
        )
    }
}

/**
 * Borderless tonal Traffic Telemetry Card:
 * - 3 compact parameter tiles: ↑ Отдача (+ total), ↓ Загрузка (+ total), Сессии (+ H2)
 * - Active routes strip with borderless Material You pills
 * - Collects `ProxyService.liveMetrics` internally so 1s updates never recompose parent screens
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveTelemetryCard(
    isRunning: Boolean
) {
    val metrics by ProxyService.liveMetrics.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme

    ExpressiveCard(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ExpressiveSectionHeader(
            title = stringResource(R.string.telemetry_speed),
            icon = Icons.Rounded.Speed
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TelemetryTile(
                label = "↑ ${stringResource(R.string.telemetry_up)}",
                value = ProxyConstants.humanSpeed(metrics.speedUpBps),
                subValue = ProxyConstants.humanBytes(metrics.bytesUp),
                accentValue = isRunning && metrics.speedUpBps > 0L,
                modifier = Modifier.weight(1f)
            )
            TelemetryTile(
                label = "↓ ${stringResource(R.string.telemetry_down)}",
                value = ProxyConstants.humanSpeed(metrics.speedDownBps),
                subValue = ProxyConstants.humanBytes(metrics.bytesDown),
                accentValue = isRunning && metrics.speedDownBps > 0L,
                modifier = Modifier.weight(1f)
            )
            TelemetryTile(
                label = stringResource(R.string.telemetry_sessions),
                value = metrics.activeConnections.toString(),
                subValue = "H2: ${metrics.h2Connections}",
                accentValue = isRunning && metrics.activeConnections > 0L,
                modifier = Modifier.weight(0.76f)
            )
        }

        HorizontalDivider(color = hairlineColor())

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.telemetry_routes),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant
            )
            if (metrics.activeRoutes.isEmpty()) {
                Text(
                    text = stringResource(R.string.telemetry_no_routes),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant.copy(alpha = 0.78f)
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    metrics.activeRoutes.forEach { route ->
                        RouteBadgePill(text = route)
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryTile(
    label: String,
    value: String,
    subValue: String,
    accentValue: Boolean,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = cs.surfaceContainerHigh,
        contentColor = cs.onSurface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum"
                ),
                fontWeight = FontWeight.SemiBold,
                color = if (accentValue) cs.primary else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum"
                ),
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RouteFailureHintBanner(
    onDiagnoseClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.errorContainer,
        contentColor = cs.onErrorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = cs.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.route_hint_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onErrorContainer
                    )
                    Text(
                        text = stringResource(R.string.route_hint_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer.copy(alpha = 0.88f)
                    )
                }
                IconButton(
                    onClick = onDismiss
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.diagnostics_close),
                        tint = cs.onErrorContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Button(
                onClick = onDiagnoseClick,
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = cs.onError
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.check_routes),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun BatteryExemptionBanner(onAllowClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.tertiaryContainer,
        contentColor = cs.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.BatteryAlert,
                contentDescription = null,
                tint = cs.onTertiaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.battery_opt_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onTertiaryContainer
                )
                Text(
                    text = stringResource(R.string.battery_opt_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onTertiaryContainer.copy(alpha = 0.85f)
                )
            }
            Button(
                onClick = onAllowClick,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.tertiary,
                    contentColor = cs.onTertiary
                )
            ) {
                Text(
                    text = stringResource(R.string.battery_opt_action),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun RouteDiagnosticsSheetContent(
    isProbing: Boolean,
    results: List<RouteProbeResult>,
    onRerun: () -> Unit,
    onClose: () -> Unit
) {
    val okColor = semanticPositive()
    val errColor = semanticNegative()
    val cs = MaterialTheme.colorScheme
    val windowHeightDp = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val maxListHeight = (windowHeightDp * 0.56f).coerceIn(240.dp, 520.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.diagnostics_title),
            style = MaterialTheme.typography.headlineSmall,
            color = cs.onSurface
        )
        Text(
            text = stringResource(R.string.diagnostics_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant
        )

        if (isProbing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.diagnostics_running),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
            }
        } else {
            val bestWorking = remember(results) {
                results.filter { it.ok }.minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (bestWorking != null) cs.primaryContainer else cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = if (bestWorking != null) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = if (bestWorking != null) okColor else errColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (bestWorking != null) {
                                    stringResource(
                                        R.string.diagnostics_best_route,
                                        bestWorking.routeBadge,
                                        bestWorking.latencyMs ?: 0L
                                    )
                                } else {
                                    stringResource(R.string.diagnostics_none_working)
                                },
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                color = if (bestWorking != null) cs.onPrimaryContainer else cs.onSurface
                            )
                            val failedCount = remember(results) { results.count { !it.ok } }
                            if (bestWorking != null && failedCount > 0) {
                                Text(
                                    text = stringResource(R.string.diagnostics_isp_blocked_hint, bestWorking.routeBadge),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onPrimaryContainer.copy(alpha = 0.82f)
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    results.forEach { res ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = if (res.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (res.ok) okColor else errColor,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        MonoTag(
                                            text = res.routeBadge,
                                            dotColor = if (res.ok) okColor else errColor
                                        )
                                        Text(
                                            text = res.target,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = res.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (res.ok) okColor else cs.onSurfaceVariant
                                    )
                                }
                                if (res.latencyMs != null) {
                                    Text(
                                        text = "${res.latencyMs} ms",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = okColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onRerun,
                enabled = !isProbing,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, hairlineColor()),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.diagnostics_rerun))
            }
            Button(
                onClick = onClose,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Text(stringResource(R.string.diagnostics_close))
            }
        }
    }
}
