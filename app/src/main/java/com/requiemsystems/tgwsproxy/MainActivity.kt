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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveEase
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveFloatingNavBar
import com.requiemsystems.tgwsproxy.ui.components.ExpressiveNavDestination
import com.requiemsystems.tgwsproxy.ui.components.ExternalLinks
import com.requiemsystems.tgwsproxy.ui.screens.AboutScreen
import com.requiemsystems.tgwsproxy.ui.screens.LogsScreen
import com.requiemsystems.tgwsproxy.ui.screens.ProxyScreen
import com.requiemsystems.tgwsproxy.ui.screens.SettingsScreen
import com.requiemsystems.tgwsproxy.ui.theme.TgWsProxyTheme
import kotlinx.coroutines.launch
import kotlin.math.abs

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
    var suppressNextStartCheck by remember { mutableStateOf(false) }

    val currentAutoCheck by rememberUpdatedState(autoCheckUpdates)

    val runUpdateCheck: (manual: Boolean) -> Unit = remember(context) {
        { manual ->
            if (!isCheckingUpdate) {
                isCheckingUpdate = true
                scope.launch {
                    when (val outcome = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)) {
                        is UpdateCheckOutcome.Available -> {
                            availableUpdate = outcome.release
                            showUpdateDialog = true
                        }
                        UpdateCheckOutcome.UpToDate -> {
                            availableUpdate = null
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
                    } else if (currentAutoCheck) {
                        runUpdateCheck(false)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isIgnoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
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
    val selectedPage by remember { derivedStateOf { pagerState.targetPage } }
    val pagerJumpAlpha = remember { Animatable(1f) }
    val navigateToTab: (Int) -> Unit = { target ->
        if (target != pagerState.currentPage) {
            scope.launch {
                val jumpDistance = abs(target - pagerState.currentPage)
                if (jumpDistance > 1) {
                    // Instant jump skips intermediate tabs (no flashing Settings/Logs or sweeping pill)
                    pagerJumpAlpha.snapTo(0.80f)
                    pagerState.scrollToPage(target)
                    pagerJumpAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 150, easing = ExpressiveEase)
                    )
                } else {
                    pagerState.animateScrollToPage(
                        page = target,
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 480f)
                    )
                }
            }
        }
    }
    val requestBatteryExemption = remember(context) {
        {
            suppressNextStartCheck = true
            BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
        }
    }

    val barInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    val safeTop = barInsets.calculateTopPadding()
    val safeBottom = barInsets.calculateBottomPadding()
    val cs = MaterialTheme.colorScheme

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp
        val floatingBarSpace = if (useNavRail) safeBottom else safeBottom + 88.dp
        val pageContentPadding = remember(safeTop, floatingBarSpace) {
            PaddingValues(top = safeTop, bottom = floatingBarSpace)
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = cs.background,
            contentColor = cs.onBackground,
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { _ ->
            Box(modifier = Modifier.fillMaxSize()) {
                // Full-bleed edge-to-edge content scrolling freely behind status bar & floating nav bar
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                ) {
                    if (useNavRail) {
                        NavigationRail(
                            containerColor = cs.surfaceContainerLow,
                            contentColor = cs.onSurface,
                            modifier = Modifier.padding(top = safeTop, bottom = safeBottom)
                        ) {
                            Spacer(modifier = Modifier.weight(1f))
                            destinations.forEachIndexed { idx, dest ->
                                NavigationRailItem(
                                    selected = selectedPage == idx,
                                    onClick = { navigateToTab(idx) },
                                    icon = { Icon(dest.icon, contentDescription = null) },
                                    label = { Text(dest.label) }
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = 3,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = pagerJumpAlpha.value }
                                .then(if (useNavRail) Modifier.widthIn(max = 680.dp) else Modifier)
                        ) { page ->
                            when (page) {
                                0 -> ProxyScreen(
                                    settingsStore = settingsStore,
                                    isIgnoringBattery = isIgnoringBattery,
                                    onRequestBatteryExemption = requestBatteryExemption,
                                    contentPadding = pageContentPadding
                                )
                                1 -> SettingsScreen(
                                    settingsStore = settingsStore,
                                    contentPadding = pageContentPadding
                                )
                                2 -> LogsScreen(
                                    settingsStore = settingsStore,
                                    contentPadding = pageContentPadding
                                )
                                3 -> AboutScreen(
                                    settingsStore = settingsStore,
                                    isCheckingUpdate = isCheckingUpdate,
                                    availableUpdate = availableUpdate,
                                    onCheckForUpdates = { runUpdateCheck(true) },
                                    contentPadding = pageContentPadding
                                )
                            }
                        }
                    }
                }

                // Solid status bar protection + silky feathered fade right beneath status bar
                if (safeTop > 0.dp) {
                    val fadeHeight = 24.dp
                    val totalHeight = safeTop + fadeHeight
                    val solidStop = (safeTop / totalHeight).coerceIn(0.4f, 0.9f)
                    val midStop = solidStop + (1f - solidStop) * 0.45f
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(totalHeight)
                            .background(
                                Brush.verticalGradient(
                                    0f to cs.background,
                                    solidStop to cs.background,
                                    midStop to cs.background.copy(alpha = 0.65f),
                                    1f to Color.Transparent
                                )
                            )
                    )
                }

                // Fully floating bottom pill with soft scrim underneath so scrolled cards never clash with gesture bar
                if (!useNavRail) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(safeBottom + 88.dp)
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.45f to cs.background.copy(alpha = 0.80f),
                                    0.82f to cs.background,
                                    1f to cs.background
                                )
                            )
                    )
                    ExpressiveFloatingNavBar(
                        destinations = destinations,
                        selectedIndex = selectedPage,
                        pagerPosition = {
                            pagerState.currentPage + pagerState.currentPageOffsetFraction
                        },
                        onSelect = navigateToTab,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }
    }

    val activeRelease = availableUpdate
    if (showUpdateDialog && activeRelease != null) {
        AppUpdateDialog(
            release = activeRelease,
            onOpenGitHub = {
                suppressNextStartCheck = true
                showUpdateDialog = false
                ExternalLinks.openUrl(context, activeRelease.htmlUrl)
            },
            onDismiss = { showUpdateDialog = false }
        )
    }
}
