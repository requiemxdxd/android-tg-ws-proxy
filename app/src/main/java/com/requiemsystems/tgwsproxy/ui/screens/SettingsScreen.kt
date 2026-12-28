package com.requiemsystems.tgwsproxy.ui.screens

import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.requiemsystems.tgwsproxy.AppSettings
import com.requiemsystems.tgwsproxy.ProxyController
import com.requiemsystems.tgwsproxy.ProxyService
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.SettingsStore
import com.requiemsystems.tgwsproxy.core.TlsSplitMode
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveCard
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSectionHeader
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveSegmentedRow
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveShapeSpring
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveToggleRow
import com.requiemsystems.tgwsproxy.ui.components.hairlineColor
import com.requiemsystems.tgwsproxy.ui.theme.PalettePreviewColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settingsStore: SettingsStore,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isRunning by ProxyService.isRunning.collectAsStateWithLifecycle()
    val saved by settingsStore.appSettings.collectAsStateWithLifecycle(initialValue = AppSettings())

    var bindIp by remember { mutableStateOf(saved.bindIp) }
    var port by remember { mutableStateOf(saved.port) }
    var secret by remember { mutableStateOf(saved.secretKey) }
    var isDcAuto by remember { mutableStateOf(saved.isDcAuto) }
    var isExp by remember { mutableStateOf(saved.isExperimentalMode) }
    var dc1 by remember { mutableStateOf(saved.dc1) }
    var dc2 by remember { mutableStateOf(saved.dc2) }
    var dc3 by remember { mutableStateOf(saved.dc3) }
    var dc4 by remember { mutableStateOf(saved.dc4) }
    var dc5 by remember { mutableStateOf(saved.dc5) }
    var dc203 by remember { mutableStateOf(saved.dc203) }
    var dc1m by remember { mutableStateOf(saved.dc1m) }
    var dc2m by remember { mutableStateOf(saved.dc2m) }
    var dc3m by remember { mutableStateOf(saved.dc3m) }
    var dc4m by remember { mutableStateOf(saved.dc4m) }
    var dc5m by remember { mutableStateOf(saved.dc5m) }
    var dc203m by remember { mutableStateOf(saved.dc203m) }
    var poolSize by remember { mutableIntStateOf(saved.poolSize) }
    var cfEnabled by remember { mutableStateOf(saved.cfproxyEnabled) }
    var h2Media by remember { mutableStateOf(saved.cfH2MediaEnabled) }
    var disableSecure by remember { mutableStateOf(saved.disableSecure) }
    var tlsSplitMode by remember { mutableStateOf(saved.tlsSplitMode) }
    var customCfEnabled by remember { mutableStateOf(saved.customCfDomainEnabled) }
    var customCf by remember { mutableStateOf(saved.customCfDomain) }
    var cfWorker by remember { mutableStateOf(saved.cfWorkerDomains) }
    var fakeTls by remember { mutableStateOf(saved.fakeTlsDomain) }

    var showDcSheet by remember { mutableStateOf(false) }

    // Sync editable form fields once DataStore snapshot arrives or proxy config is saved externally
    LaunchedEffect(
        saved.isLoaded,
        saved.bindIp,
        saved.port,
        saved.secretKey,
        saved.isDcAuto,
        saved.isExperimentalMode,
        saved.dc1,
        saved.dc2,
        saved.dc3,
        saved.dc4,
        saved.dc5,
        saved.dc203,
        saved.dc1m,
        saved.dc2m,
        saved.dc3m,
        saved.dc4m,
        saved.dc5m,
        saved.dc203m,
        saved.poolSize,
        saved.cfproxyEnabled,
        saved.cfH2MediaEnabled,
        saved.disableSecure,
        saved.tlsSplitMode,
        saved.customCfDomainEnabled,
        saved.customCfDomain,
        saved.cfWorkerDomains,
        saved.fakeTlsDomain
    ) {
        if (!saved.isLoaded) return@LaunchedEffect
        bindIp = saved.bindIp
        port = saved.port
        if (saved.secretKey.isNotBlank()) secret = saved.secretKey
        isDcAuto = saved.isDcAuto
        isExp = saved.isExperimentalMode
        dc1 = saved.dc1
        dc2 = saved.dc2
        dc3 = saved.dc3
        dc4 = saved.dc4
        dc5 = saved.dc5
        dc203 = saved.dc203
        dc1m = saved.dc1m
        dc2m = saved.dc2m
        dc3m = saved.dc3m
        dc4m = saved.dc4m
        dc5m = saved.dc5m
        dc203m = saved.dc203m
        poolSize = saved.poolSize
        cfEnabled = saved.cfproxyEnabled
        h2Media = saved.cfH2MediaEnabled
        disableSecure = saved.disableSecure
        tlsSplitMode = saved.tlsSplitMode
        customCfEnabled = saved.customCfDomainEnabled
        customCf = saved.customCfDomain
        cfWorker = saved.cfWorkerDomains
        fakeTls = saved.fakeTlsDomain
    }

    val poolOptions = remember { listOf(0 to "0", 2 to "2", 4 to "4", 6 to "6") }
    val splitAutoLabel = stringResource(R.string.tls_split_auto)
    val splitOffLabel = stringResource(R.string.tls_split_off)
    val tlsSplitOptions = remember(splitAutoLabel, splitOffLabel) {
        listOf(
            TlsSplitMode.AUTO.prefValue to splitAutoLabel,
            TlsSplitMode.OFF.prefValue to splitOffLabel,
            TlsSplitMode.TLS_RECORD.prefValue to "Rec",
            TlsSplitMode.SNI.prefValue to "SNI",
            TlsSplitMode.HEADER_2B.prefValue to "2B"
        )
    }
    val themeSystemLabel = stringResource(R.string.theme_system)
    val themeLightLabel = stringResource(R.string.theme_light)
    val themeDarkLabel = stringResource(R.string.theme_dark)
    val themeOptions = remember(themeSystemLabel, themeLightLabel, themeDarkLabel) {
        listOf("system" to themeSystemLabel, "light" to themeLightLabel, "dark" to themeDarkLabel)
    }

    val saveSettings: () -> Unit = {
        val portNum = port.trim().toIntOrNull()
        val cleanSecret = secret.trim().lowercase()
        when {
            portNum == null || portNum !in 1..65535 -> {
                Toast.makeText(context, context.getString(R.string.invalid_port), Toast.LENGTH_SHORT).show()
            }
            !ProxyController.isValidSecret(cleanSecret) -> {
                Toast.makeText(context, context.getString(R.string.invalid_secret), Toast.LENGTH_SHORT).show()
            }
            else -> {
                scope.launch {
                    settingsStore.saveAll(
                        isDcAuto = isDcAuto,
                        dc1 = dc1.trim(),
                        dc2 = dc2.trim(),
                        dc3 = dc3.trim(),
                        dc4 = dc4.trim(),
                        dc5 = dc5.trim(),
                        dc203 = dc203.trim(),
                        dc1m = dc1m.trim(),
                        dc2m = dc2m.trim(),
                        dc3m = dc3m.trim(),
                        dc4m = dc4m.trim(),
                        dc5m = dc5m.trim(),
                        dc203m = dc203m.trim(),
                        isExperimental = isExp,
                        bindIp = bindIp.trim().ifBlank { "127.0.0.1" },
                        port = portNum.toString(),
                        poolSize = poolSize,
                        cfproxyEnabled = cfEnabled,
                        cfH2MediaEnabled = h2Media,
                        disableSecure = disableSecure,
                        tlsSplitMode = tlsSplitMode,
                        customCfDomainEnabled = customCfEnabled,
                        customCfDomain = customCf.trim(),
                        cfWorkerDomains = cfWorker.trim(),
                        fakeTlsDomain = fakeTls.trim(),
                        secretKey = cleanSecret
                    )
                    if (isRunning) {
                        ContextCompat.startForegroundService(
                            context,
                            Intent(context, ProxyService::class.java).apply {
                                action = ProxyService.ACTION_RESTART
                            }
                        )
                    }
                    Toast.makeText(context, context.getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val cs = MaterialTheme.colorScheme
    val tonalFieldColors = TextFieldDefaults.colors(
        focusedContainerColor = cs.surfaceContainerHigh,
        unfocusedContainerColor = cs.surfaceContainerHigh,
        disabledContainerColor = cs.surfaceContainerHigh.copy(alpha = 0.5f),
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        errorIndicatorColor = Color.Transparent
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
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
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = cs.onSurface
            )
        }

        // ─── Card 1: Network and startup (calm tonal container) ───
        ExpressiveCard {
            ExpressiveSectionHeader(
                title = stringResource(R.string.settings_group_network),
                icon = Icons.Rounded.Router
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextField(
                    value = bindIp,
                    onValueChange = { bindIp = it },
                    label = { Text(stringResource(R.string.bind_ip_label)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum"
                    ),
                    colors = tonalFieldColors,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1.4f)
                )
                TextField(
                    value = port,
                    onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) port = it },
                    label = { Text(stringResource(R.string.port_label)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum"
                    ),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = tonalFieldColors,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(0.9f)
                )
            }

            TextField(
                value = secret,
                onValueChange = { if (it.length <= 32) secret = it },
                label = { Text(stringResource(R.string.secret_key_label)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                trailingIcon = {
                    IconButton(onClick = { secret = ProxyController.generateRandomSecret() }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.regenerate_secret),
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                colors = tonalFieldColors,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(color = hairlineColor())

            ExpressiveToggleRow(
                title = stringResource(R.string.autostart_title),
                subtitle = stringResource(R.string.autostart_subtitle),
                checked = saved.autoStartOnBoot,
                onCheckedChange = { enabled ->
                    scope.launch { settingsStore.saveAutoStartOnBoot(enabled) }
                }
            )

            ExpressiveToggleRow(
                title = stringResource(R.string.auto_check_updates_title),
                subtitle = stringResource(R.string.auto_check_updates_subtitle),
                checked = saved.autoCheckUpdates,
                onCheckedChange = { enabled ->
                    scope.launch { settingsStore.saveAutoCheckUpdates(enabled) }
                }
            )
        }

        // ─── Card 2: Routing and Cloudflare ───
        ExpressiveCard {
            ExpressiveSectionHeader(
                title = stringResource(R.string.settings_group_routing),
                icon = Icons.Rounded.Cloud
            )

            ExpressiveToggleRow(
                title = stringResource(R.string.dc_auto_routing_title),
                subtitle = stringResource(R.string.dc_auto_routing_subtitle),
                checked = isDcAuto,
                onCheckedChange = { isDcAuto = it }
            )

            AnimatedVisibility(visible = !isDcAuto) {
                FilledTonalButton(
                    onClick = { showDcSheet = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.manual_dc_ips))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.ws_pool_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurface
                    )
                    Text(
                        text = stringResource(R.string.ws_pool_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )
                }
                ExpressiveSegmentedRow(
                    items = poolOptions,
                    selected = poolSize,
                    onSelect = { poolSize = it }
                )
            }

            HorizontalDivider(color = hairlineColor())

            ExpressiveToggleRow(
                title = stringResource(R.string.cf_fallback_title),
                subtitle = stringResource(R.string.cf_fallback_subtitle),
                checked = cfEnabled,
                onCheckedChange = { cfEnabled = it }
            )

            ExpressiveToggleRow(
                title = stringResource(R.string.cf_h2_media_title),
                subtitle = stringResource(R.string.cf_h2_media_subtitle),
                checked = h2Media,
                enabled = cfEnabled && !disableSecure,
                onCheckedChange = { h2Media = it }
            )

            ExpressiveToggleRow(
                title = stringResource(R.string.disable_secure_title),
                subtitle = stringResource(R.string.disable_secure_subtitle),
                checked = disableSecure,
                enabled = cfEnabled,
                onCheckedChange = { disableSecure = it }
            )

            val tlsSplitEnabled = cfEnabled && !disableSecure
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.cf_tls_split_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (tlsSplitEnabled) cs.onSurface else cs.onSurface.copy(alpha = 0.45f)
                    )
                    Text(
                        text = stringResource(R.string.cf_tls_split_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (tlsSplitEnabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.45f)
                    )
                }
                ExpressiveSegmentedRow(
                    items = tlsSplitOptions,
                    selected = tlsSplitMode,
                    onSelect = { tlsSplitMode = it },
                    enabled = tlsSplitEnabled
                )
            }

            ExpressiveToggleRow(
                title = stringResource(R.string.custom_cf_domain_title),
                checked = customCfEnabled,
                enabled = cfEnabled,
                onCheckedChange = { customCfEnabled = it }
            )

            AnimatedVisibility(visible = cfEnabled && customCfEnabled) {
                TextField(
                    value = customCf,
                    onValueChange = { customCf = it },
                    placeholder = { Text(stringResource(R.string.custom_cf_domain_hint)) },
                    singleLine = true,
                    colors = tonalFieldColors,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            TextField(
                value = cfWorker,
                onValueChange = { cfWorker = it },
                label = { Text(stringResource(R.string.cf_worker_domains_label)) },
                placeholder = { Text(stringResource(R.string.cf_worker_domains_hint)) },
                singleLine = true,
                colors = tonalFieldColors,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // ─── Card 3: Fake TLS Masking ───
        ExpressiveCard {
            ExpressiveSectionHeader(
                title = stringResource(R.string.settings_group_masking),
                icon = Icons.Rounded.Security
            )
            TextField(
                value = fakeTls,
                onValueChange = { fakeTls = it },
                label = { Text(stringResource(R.string.fake_tls_domain_label)) },
                placeholder = { Text(stringResource(R.string.fake_tls_domain_hint)) },
                singleLine = true,
                colors = tonalFieldColors,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Primary Save action
        Button(
            onClick = saveSettings,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (isRunning) stringResource(R.string.save_apply) else stringResource(R.string.save_only),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }

        // ─── Card 4: Appearance (Material You + Palettes) ───
        ExpressiveCard {
            ExpressiveSectionHeader(
                title = stringResource(R.string.settings_group_appearance),
                icon = Icons.Rounded.Palette
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.theme_mode_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
                ExpressiveSegmentedRow(
                    items = themeOptions,
                    selected = saved.themeMode,
                    onSelect = { mode -> scope.launch { settingsStore.saveThemeMode(mode) } }
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ExpressiveToggleRow(
                    title = stringResource(R.string.dynamic_color_title),
                    subtitle = stringResource(R.string.dynamic_color_subtitle),
                    checked = saved.isDynamicColor,
                    onCheckedChange = { dc -> scope.launch { settingsStore.saveDynamicColor(dc) } }
                )
            }

            AnimatedVisibility(visible = !saved.isDynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.palette_label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                    val pIndigo = stringResource(R.string.palette_indigo)
                    val pOcean = stringResource(R.string.palette_ocean)
                    val pTeal = stringResource(R.string.palette_teal)
                    val pForest = stringResource(R.string.palette_forest)
                    val pViolet = stringResource(R.string.palette_violet)
                    val pPlum = stringResource(R.string.palette_plum)
                    val pCrimson = stringResource(R.string.palette_crimson)
                    val pEspresso = stringResource(R.string.palette_espresso)
                    val paletteRows = remember(pIndigo, pOcean, pTeal, pForest, pViolet, pPlum, pCrimson, pEspresso) {
                        listOf(
                            Triple("indigo", pIndigo, PalettePreviewColors.indigo),
                            Triple("ocean", pOcean, PalettePreviewColors.ocean),
                            Triple("teal", pTeal, PalettePreviewColors.teal),
                            Triple("forest", pForest, PalettePreviewColors.forest),
                            Triple("violet", pViolet, PalettePreviewColors.violet),
                            Triple("plum", pPlum, PalettePreviewColors.plum),
                            Triple("crimson", pCrimson, PalettePreviewColors.crimson),
                            Triple("espresso", pEspresso, PalettePreviewColors.espresso)
                        ).chunked(4)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        paletteRows.forEach { rowPalettes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowPalettes.forEach { (id, label, swatch) ->
                                    val selected = saved.themePalette == id
                                    val tileCorner by animateDpAsState(
                                        targetValue = if (selected) 16.dp else 12.dp,
                                        animationSpec = ExpressiveShapeSpring,
                                        label = "pal_tile_$id"
                                    )
                                    val swatchCorner by animateDpAsState(
                                        targetValue = if (selected) 7.dp else 12.dp,
                                        animationSpec = ExpressiveShapeSpring,
                                        label = "pal_swatch_$id"
                                    )
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(tileCorner))
                                            .clickable { scope.launch { settingsStore.saveThemePalette(id) } },
                                        shape = RoundedCornerShape(tileCorner),
                                        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(RoundedCornerShape(swatchCorner))
                                                    .background(swatch),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (selected) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = Color.White,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDcSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDcSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cs.surfaceContainerLow,
            contentColor = cs.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.manual_dc_ips_title),
                    style = MaterialTheme.typography.headlineSmall
                )
                DcIpField("DC1", dc1) { dc1 = it }
                DcIpField("DC2", dc2) { dc2 = it }
                DcIpField("DC3", dc3) { dc3 = it }
                DcIpField("DC4", dc4) { dc4 = it }

                ExpressiveToggleRow(
                    title = stringResource(R.string.experimental_dc_title),
                    subtitle = stringResource(R.string.experimental_dc_subtitle),
                    checked = isExp,
                    onCheckedChange = { isExp = it }
                )

                AnimatedVisibility(visible = isExp) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DcIpField("DC5", dc5) { dc5 = it }
                        DcIpField("DC203", dc203) { dc203 = it }
                        DcIpField("DC1 Media", dc1m) { dc1m = it }
                        DcIpField("DC2 Media", dc2m) { dc2m = it }
                        DcIpField("DC3 Media", dc3m) { dc3m = it }
                        DcIpField("DC4 Media", dc4m) { dc4m = it }
                        DcIpField("DC5 Media", dc5m) { dc5m = it }
                        DcIpField("DC203 Media", dc203m) { dc203m = it }
                    }
                }

                Button(
                    onClick = { showDcSheet = false },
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
}

@Composable
private fun DcIpField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    TextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text("149.154.167.220") },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = cs.surfaceContainerHigh,
            unfocusedContainerColor = cs.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    )
}
