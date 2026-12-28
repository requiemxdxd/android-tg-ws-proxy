package com.requiemsystems.tgwsproxy.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.requiemsystems.tgwsproxy.R
import com.requiemsystems.tgwsproxy.SettingsStore
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveFloatingNavBar
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveNavDestination
import com.requiemsystems.tgwsproxy.ui.components.ReleaseNotesSheetContent
import com.requiemsystems.tgwsproxy.ui.screens.AboutScreen
import com.requiemsystems.tgwsproxy.ui.screens.LogsScreen
import com.requiemsystems.tgwsproxy.ui.screens.ProxyScreen
import com.requiemsystems.tgwsproxy.ui.screens.SettingsScreen
import com.requiemsystems.tgwsproxy.ui.theme.TgWsProxyTheme

@Composable
private fun PreviewAppScaffold(
    selectedIndex: Int,
    themeMode: String = "dark",
    content: @Composable (PaddingValues) -> Unit
) {
    val navProxy = stringResource(R.string.nav_proxy)
    val navSettings = stringResource(R.string.nav_settings)
    val navLogs = stringResource(R.string.nav_logs)
    val navInfo = stringResource(R.string.nav_info)
    val destinations = remember(navProxy, navSettings, navLogs, navInfo) {
        listOf(
            ExpressiveNavDestination(navProxy, Icons.Rounded.PowerSettingsNew),
            ExpressiveNavDestination(navSettings, Icons.Rounded.Settings),
            ExpressiveNavDestination(navLogs, Icons.Rounded.Terminal),
            ExpressiveNavDestination(navInfo, Icons.Rounded.Info)
        )
    }

    TgWsProxyTheme(
        themeMode = themeMode,
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { _ ->
            Box(modifier = Modifier.fillMaxSize()) {
                content(PaddingValues(top = 0.dp, bottom = 88.dp))
                ExpressiveFloatingNavBar(
                    destinations = destinations,
                    selectedIndex = selectedIndex,
                    onSelect = {},
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

@Preview(
    name = "1. Proxy Screen (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun ProxyScreenPreview() {
    val context = LocalContext.current
    PreviewAppScaffold(selectedIndex = 0) { bottomPadding ->
        ProxyScreen(
            settingsStore = SettingsStore(context),
            isIgnoringBattery = true,
            onRequestBatteryExemption = {},
            contentPadding = bottomPadding
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Preview(
    name = "2. Settings Screen (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun SettingsScreenPreview() {
    val context = LocalContext.current
    val noOpKeyboard = remember {
        object : SoftwareKeyboardController {
            override fun show() {}
            override fun hide() {}
        }
    }
    CompositionLocalProvider(LocalSoftwareKeyboardController provides noOpKeyboard) {
        PreviewAppScaffold(selectedIndex = 1) { bottomPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { onEnter = { cancelFocusChange() } }
            ) {
                SettingsScreen(
                    settingsStore = SettingsStore(context),
                    contentPadding = bottomPadding
                )
            }
        }
    }
}

@Preview(
    name = "3. Logs Screen (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun LogsScreenPreview() {
    val context = LocalContext.current
    remember {
        if (ProxyLogger.logs.value.isEmpty()) {
            ProxyLogger.info("Локальный прокси запущен на 127.0.0.1:1443", essential = true)
            ProxyLogger.info("Пул WS для DC2 прогрет (4 сокета)", dcBadge = "DC2", routeBadge = "WS Pool")
            ProxyLogger.info("Автоподбор маршрута CF: выбран порт 80 (122 ms)", routeBadge = "CF WS")
            ProxyLogger.info("[127.0.0.1:44256] DC2 media -> CF WS pool (soro*.c*.uk)", dcBadge = "DC2m", routeBadge = "CF WS")
            ProxyLogger.info("[127.0.0.1:44378] DC2 -> WS Pool", dcBadge = "DC2", routeBadge = "WS Pool")
        }
        true
    }
    PreviewAppScaffold(selectedIndex = 2) { bottomPadding ->
        LogsScreen(
            settingsStore = SettingsStore(context),
            contentPadding = bottomPadding
        )
    }
}

@Preview(
    name = "4. About Screen (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun AboutScreenPreview() {
    val context = LocalContext.current
    PreviewAppScaffold(selectedIndex = 3) { bottomPadding ->
        AboutScreen(
            settingsStore = SettingsStore(context),
            isCheckingUpdate = false,
            availableUpdate = null,
            onCheckForUpdates = {},
            contentPadding = bottomPadding
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(
    name = "5. Changelog Sheet (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun VersionChangelogDialogPreview() {
    TgWsProxyTheme(
        themeMode = "dark",
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        val cs = MaterialTheme.colorScheme
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = cs.scrim.copy(alpha = 0.50f)
            ) {}
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = cs.surfaceContainerLow,
                contentColor = cs.onSurface
            ) {
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BottomSheetDefaults.DragHandle()
                    ReleaseNotesSheetContent(
                        icon = Icons.Rounded.History,
                        title = stringResource(R.string.changelog_dialog_title),
                        versionPill = "v1.3.0",
                        secondaryMeta = "Core v${ProxyConstants.CORE_UPSTREAM_VERSION}",
                        markdown = stringResource(R.string.current_version_changelog),
                        primaryLabel = stringResource(R.string.diagnostics_close),
                        primaryIcon = null,
                        onPrimaryClick = {},
                        secondaryLabel = stringResource(R.string.changelog_all_releases),
                        secondaryIcon = Icons.AutoMirrored.Rounded.OpenInNew,
                        onSecondaryClick = {},
                        onCloseClick = {}
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(
    name = "6. Update Sheet (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    showBackground = true
)
@Composable
fun AppUpdateDialogPreview() {
    TgWsProxyTheme(
        themeMode = "dark",
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        val cs = MaterialTheme.colorScheme
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = cs.scrim.copy(alpha = 0.50f)
            ) {}
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = cs.surfaceContainerLow,
                contentColor = cs.onSurface
            ) {
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BottomSheetDefaults.DragHandle()
                    ReleaseNotesSheetContent(
                        icon = Icons.Rounded.SystemUpdate,
                        title = stringResource(R.string.update_available_title),
                        versionPill = "v1.2.1 → v1.3.0",
                        secondaryMeta = stringResource(R.string.update_apk_size, ProxyConstants.humanBytes(2_111_321L)),
                        markdown = stringResource(R.string.current_version_changelog),
                        primaryLabel = stringResource(R.string.update_now),
                        primaryIcon = Icons.AutoMirrored.Rounded.OpenInNew,
                        onPrimaryClick = {},
                        secondaryLabel = stringResource(R.string.update_later),
                        secondaryIcon = null,
                        onSecondaryClick = {},
                        onCloseClick = {}
                    )
                }
            }
        }
    }
}

@Preview(
    name = "8. About Screen Light + 1.3x Font (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    fontScale = 1.3f,
    showBackground = true
)
@Composable
fun AboutScreenLightLargeFontPreview() {
    val context = LocalContext.current
    PreviewAppScaffold(selectedIndex = 3, themeMode = "light") { bottomPadding ->
        AboutScreen(
            settingsStore = SettingsStore(context),
            isCheckingUpdate = false,
            availableUpdate = null,
            onCheckForUpdates = {},
            contentPadding = bottomPadding
        )
    }
}

@Preview(
    name = "7. Proxy Screen Light + 1.3x Font (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 915,
    fontScale = 1.3f,
    showBackground = true
)
@Composable
fun ProxyScreenLightLargeFontPreview() {
    val context = LocalContext.current
    PreviewAppScaffold(selectedIndex = 0, themeMode = "light") { bottomPadding ->
        ProxyScreen(
            settingsStore = SettingsStore(context),
            isIgnoringBattery = true,
            onRequestBatteryExemption = {},
            contentPadding = bottomPadding
        )
    }
}
