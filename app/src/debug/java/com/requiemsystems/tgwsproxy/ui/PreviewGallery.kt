package com.requiemsystems.tgwsproxy.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo
import com.requiemsystems.tgwsproxy.ui.components.AppUpdateDialog
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveFloatingNavBar
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveNavDestination
import com.requiemsystems.tgwsproxy.ui.components.VersionChangelogDialog
import com.requiemsystems.tgwsproxy.ui.screens.AboutScreen
import com.requiemsystems.tgwsproxy.ui.screens.LogsScreen
import com.requiemsystems.tgwsproxy.ui.screens.ProxyScreen
import com.requiemsystems.tgwsproxy.ui.screens.SettingsScreen
import com.requiemsystems.tgwsproxy.ui.theme.TgWsProxyTheme

@Composable
private fun PreviewAppScaffold(
    selectedIndex: Int,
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
        themeMode = "dark",
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                ExpressiveFloatingNavBar(
                    destinations = destinations,
                    selectedIndex = selectedIndex,
                    onSelect = {}
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                content(PaddingValues(bottom = 8.dp))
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
            bottomContentPadding = bottomPadding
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
            val dummyFocus = remember { FocusRequester() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { enter = { FocusRequester.Cancel } }
            ) {
                SettingsScreen(
                    settingsStore = SettingsStore(context),
                    bottomContentPadding = bottomPadding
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
            bottomContentPadding = bottomPadding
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
            bottomContentPadding = bottomPadding
        )
    }
}

@Preview(
    name = "5. Changelog Dialog (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 760,
    showBackground = true
)
@Composable
fun VersionChangelogDialogPreview() {
    TgWsProxyTheme(
        themeMode = "dark",
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                VersionChangelogDialog(
                    versionName = "1.2.1",
                    changelogMarkdown = stringResource(R.string.current_version_changelog),
                    onOpenReleases = {},
                    onDismiss = {}
                )
            }
        }
    }
}

@Preview(
    name = "6. Update Dialog (RU)",
    locale = "ru",
    widthDp = 412,
    heightDp = 760,
    showBackground = true
)
@Composable
fun AppUpdateDialogPreview() {
    TgWsProxyTheme(
        themeMode = "dark",
        dynamicColor = false,
        themePalette = "espresso"
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AppUpdateDialog(
                    release = ReleaseUpdateInfo(
                        tagName = "v1.2.1",
                        versionName = "1.2.1",
                        title = "TG WS Proxy v1.2.1",
                        releaseNotes = stringResource(R.string.current_version_changelog),
                        htmlUrl = "https://github.com/requiemxdxd/android-tg-ws-proxy/releases/tag/v1.2.1",
                        apkDownloadUrl = null,
                        apkSizeBytes = 2_097_152L,
                        apkFileName = "TG-WS-Proxy-v1.2.1-release.apk"
                    ),
                    onOpenGitHub = {},
                    onDismiss = {}
                )
            }
        }
    }
}
