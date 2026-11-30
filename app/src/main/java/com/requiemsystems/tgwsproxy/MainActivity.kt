package com.requiemsystems.tgwsproxy

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.requiemsystems.tgwsproxy.core.AppUpdater
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.ReleaseUpdateInfo
import com.requiemsystems.tgwsproxy.core.UpdateCheckOutcome
import com.requiemsystems.tgwsproxy.ui.components.AppUpdateDialog
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveFloatingNavBar
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveNavDestination
import com.requiemsystems.tgwsproxy.ui.components.ExternalLinks
import com.requiemsystems.tgwsproxy.ui.components.UpdateInstallPhase
import com.requiemsystems.tgwsproxy.ui.screens.AboutScreen
import com.requiemsystems.tgwsproxy.ui.screens.LogsScreen
import com.requiemsystems.tgwsproxy.ui.screens.ProxyScreen
import com.requiemsystems.tgwsproxy.ui.screens.SettingsScreen
import com.requiemsystems.tgwsproxy.ui.theme.TgWsProxyTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()

        setContent {
            val context = LocalContext.current
            val settingsStore = remember { SettingsStore(context.applicationContext) }
            val theme by settingsStore.themeSettings.collectAsStateWithLifecycle(initialValue = ThemeSettings())

            LaunchedEffect(theme.logShowDebug) {
                ProxyLogger.verbose.set(theme.logShowDebug)
            }

            TgWsProxyTheme(
                themeMode = theme.themeMode,
                dynamicColor = theme.isDynamicColor,
                themePalette = theme.themePalette
            ) {
                TgWsProxyApp(
                    settingsStore = settingsStore,
                    autoCheckUpdates = theme.autoCheckUpdates
                )
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun TgWsProxyApp(
    settingsStore: SettingsStore,
    autoCheckUpdates: Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var isIgnoringBattery by remember {
        mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context))
    }

    var isCheckingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var installPhase by remember { mutableStateOf<UpdateInstallPhase>(UpdateInstallPhase.Idle) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var suppressNextStartCheck by remember { mutableStateOf(false) }

    val currentAutoCheck by rememberUpdatedState(autoCheckUpdates)

    val launchInstall: (java.io.File) -> Unit = remember(context) {
        { apkFile ->
            if (!AppUpdater.canRequestPackageInstalls(context)) {
                installPhase = UpdateInstallPhase.NeedsPermission(apkFile)
            } else {
                suppressNextStartCheck = true
                if (!AppUpdater.installApk(context, apkFile)) {
                    Toast.makeText(context, context.getString(R.string.update_install_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val runUpdateCheck: (manual: Boolean) -> Unit = remember(context) {
        { manual ->
            if (!isCheckingUpdate && downloadJob == null) {
                isCheckingUpdate = true
                scope.launch {
                    when (val outcome = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)) {
                        is UpdateCheckOutcome.Available -> {
                            val sameTag = availableUpdate?.tagName == outcome.release.tagName
                            availableUpdate = outcome.release
                            if (!sameTag || installPhase is UpdateInstallPhase.Failed) {
                                installPhase = UpdateInstallPhase.Idle
                            }
                            showUpdateDialog = true
                        }
                        UpdateCheckOutcome.UpToDate -> {
                            availableUpdate = null
                            installPhase = UpdateInstallPhase.Idle
                            if (manual) {
                                Toast.makeText(context, context.getString(R.string.update_up_to_date), Toast.LENGTH_SHORT).show()
                            }
                        }
                        is UpdateCheckOutcome.Error -> {
                            if (manual) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.update_check_failed, outcome.message),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    isCheckingUpdate = false
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (suppressNextStartCheck) {
                        suppressNextStartCheck = false
                    } else if (currentAutoCheck && downloadJob == null) {
                        runUpdateCheck(false)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isIgnoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
                    val phase = installPhase
                    if (phase is UpdateInstallPhase.NeedsPermission && AppUpdater.canRequestPackageInstalls(context)) {
                        installPhase = UpdateInstallPhase.ReadyToInstall(phase.apkFile)
                        suppressNextStartCheck = true
                        AppUpdater.installApk(context, phase.apkFile)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { destinations.size })
    val selectedPage by remember { derivedStateOf { pagerState.currentPage } }
    val pageBottomPadding = remember { PaddingValues(bottom = 8.dp) }
    val requestBatteryExemption = remember(context) {
        {
            suppressNextStartCheck = true
            BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            ExpressiveFloatingNavBar(
                destinations = destinations,
                selectedIndex = selectedPage,
                onSelect = { target ->
                    scope.launch { pagerState.animateScrollToPage(target) }
                }
            )
        }
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) { page ->
            when (page) {
                0 -> ProxyScreen(
                    settingsStore = settingsStore,
                    isIgnoringBattery = isIgnoringBattery,
                    onRequestBatteryExemption = requestBatteryExemption,
                    bottomContentPadding = pageBottomPadding
                )
                1 -> SettingsScreen(
                    settingsStore = settingsStore,
                    bottomContentPadding = pageBottomPadding
                )
                2 -> LogsScreen(
                    settingsStore = settingsStore,
                    bottomContentPadding = pageBottomPadding
                )
                3 -> AboutScreen(
                    settingsStore = settingsStore,
                    isCheckingUpdate = isCheckingUpdate,
                    availableUpdate = availableUpdate,
                    onCheckForUpdates = {
                        val existing = availableUpdate
                        if (existing != null && installPhase !is UpdateInstallPhase.Idle) {
                            showUpdateDialog = true
                        } else {
                            runUpdateCheck(true)
                        }
                    },
                    bottomContentPadding = pageBottomPadding
                )
            }
        }
    }

    val activeRelease = availableUpdate
    if (showUpdateDialog && activeRelease != null) {
        AppUpdateDialog(
            release = activeRelease,
            phase = installPhase,
            onStartDownload = {
                if (downloadJob != null) return@AppUpdateDialog
                installPhase = UpdateInstallPhase.Downloading(0L, activeRelease.apkSizeBytes)
                downloadJob = scope.launch {
                    val result = AppUpdater.downloadApk(
                        context = context,
                        release = activeRelease,
                        onProgress = { downloaded, total ->
                            installPhase = UpdateInstallPhase.Downloading(downloaded, total)
                        }
                    )
                    downloadJob = null
                    result.onSuccess { file ->
                        if (AppUpdater.canRequestPackageInstalls(context)) {
                            installPhase = UpdateInstallPhase.ReadyToInstall(file)
                            launchInstall(file)
                        } else {
                            installPhase = UpdateInstallPhase.NeedsPermission(file)
                        }
                    }.onFailure { err ->
                        installPhase = UpdateInstallPhase.Failed(
                            err.message ?: err.javaClass.simpleName
                        )
                    }
                }
            },
            onCancelDownload = {
                downloadJob?.cancel()
                downloadJob = null
                installPhase = UpdateInstallPhase.Idle
            },
            onRequestInstallPermission = {
                val intent = AppUpdater.createUnknownSourcesSettingsIntent(context)
                if (intent != null) {
                    suppressNextStartCheck = true
                    runCatching { context.startActivity(intent) }
                }
            },
            onInstallApk = launchInstall,
            onOpenGitHub = {
                suppressNextStartCheck = true
                ExternalLinks.openUrl(context, activeRelease.htmlUrl)
            },
            onDismiss = {
                if (downloadJob == null) {
                    showUpdateDialog = false
                }
            }
        )
    }
}
