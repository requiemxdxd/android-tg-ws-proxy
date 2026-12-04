package com.requiemsystems.tgwsproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import com.requiemsystems.tgwsproxy.core.ProxyConfig
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.TgWsProxyServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class ProxyLiveMetrics(
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
    val speedUpBps: Long = 0L,
    val speedDownBps: Long = 0L,
    val activeConnections: Long = 0L,
    val wsConnections: Long = 0L,
    val h2Connections: Long = 0L,
    val cfConnections: Long = 0L,
    val tcpConnections: Long = 0L,
    val activeRoutes: List<String> = emptyList(),
    val activePort: Int = 1443,
    val routeFailures: Long = 0L,
    val autoTuneSummary: String? = null,
    val activeRouteMode: String? = null
)

class ProxyService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val wakeLockHeld = AtomicBoolean(false)
    private val wakeLockLastAcquireMs = AtomicLong(0L)
    private val wakeLockLock = Any()
    private var statsJob: Job? = null
    private var proxyServer: TgWsProxyServer? = null
    private var networkMonitor: NetworkMonitor? = null

    private var lastNotificationContent: String = ""
    private var lastNotificationAtMs: Long = 0L
    private var notificationStartedAtMs: Long = 0L

    private val lifecycleMutex = Mutex()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val ACTION_START = "com.requiemsystems.tgwsproxy.START"
        const val ACTION_STOP = "com.requiemsystems.tgwsproxy.STOP"
        const val ACTION_RESTART = "com.requiemsystems.tgwsproxy.RESTART"

        private const val NOTIFICATION_ID = 101
        private const val CHANNEL_ID = "tg_ws_proxy_service_channel"

        private const val WAKELOCK_LEASE_MS = 60_000L
        private const val WAKELOCK_REFRESH_THRESHOLD_MS = 30_000L
        private const val WAKELOCK_IDLE_RELEASE_MS = 45_000L
        private const val STATS_UI_VISIBLE_MS = 1_000L
        private const val STATS_BG_ACTIVE_MS = 5_000L
        private const val STATS_BG_IDLE_MS = 15_000L
        private const val NOTIFICATION_MIN_UPDATE_MS = 4_000L

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isVerifiedRunning = MutableStateFlow(false)
        val isVerifiedRunning: StateFlow<Boolean> = _isVerifiedRunning.asStateFlow()

        private val _liveMetrics = MutableStateFlow(ProxyLiveMetrics())
        val liveMetrics: StateFlow<ProxyLiveMetrics> = _liveMetrics.asStateFlow()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        networkMonitor = NetworkMonitor(applicationContext, serviceScope) {
            touchWakeLock()
            proxyServer?.onNetworkChanged()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch { stopProxyInternal(stopServiceSelf = true) }
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                enterForegroundImmediately(getString(R.string.notification_restarting))
                serviceScope.launch { restartProxyInternal() }
                return START_STICKY
            }
            ACTION_START, null -> {
                enterForegroundImmediately(getString(R.string.notification_starting))
                serviceScope.launch {
                    if (intent?.action == ACTION_START) {
                        ProxyLogger.clear()
                    }
                    startProxyInternal()
                }
                return START_STICKY
            }
        }
        return START_STICKY
    }

    private fun enterForegroundImmediately(initialText: String) {
        if (notificationStartedAtMs == 0L) {
            notificationStartedAtMs = System.currentTimeMillis()
        }
        lastNotificationContent = initialText
        lastNotificationAtMs = System.currentTimeMillis()
        val notification = createNotification(initialText)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { e ->
            ProxyLogger.error("Failed to promote service to foreground", e)
        }
    }

    private suspend fun startProxyInternal() {
        lifecycleMutex.withLock {
            if (_isRunning.value && proxyServer != null) {
                return
            }
            _isVerifiedRunning.value = false

            val config: ProxyConfig = ProxyController.buildConfigFromSavedSettings(applicationContext) ?: run {
                ProxyLogger.error(getString(R.string.invalid_port))
                stopForegroundAndSelf()
                return
            }

            if (!isPortAvailable(config.host, config.port)) {
                val msg = getString(R.string.port_is_not_available, config.port)
                ProxyLogger.error(msg)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ProxyService, msg, Toast.LENGTH_SHORT).show()
                }
                updateNotification(msg, force = true)
                delay(1500L)
                stopForegroundAndSelf()
                return
            }

            touchWakeLock()

            val server = TgWsProxyServer(config, onTrafficActivity = ::touchWakeLock)
            try {
                server.start()
                proxyServer = server
                networkMonitor?.start()
                _liveMetrics.value = ProxyLiveMetrics(activePort = config.port)
                updateRunningState(true)
                _isVerifiedRunning.value = true
                updateNotification(getString(R.string.notification_running), force = true)
                startStatsLoop(server)
            } catch (e: Throwable) {
                ProxyLogger.error("Не удалось запустить прокси", e)
                runCatching { server.stop() }
                proxyServer = null
                networkMonitor?.stop()
                releaseWakeLock()
                updateRunningState(false)
                updateNotification(getString(R.string.notification_error, e.message ?: "error"), force = true)
                delay(2500L)
                stopForegroundAndSelf()
            }
        }
    }

    private suspend fun restartProxyInternal() {
        lifecycleMutex.withLock {
            ProxyLogger.info("Перезапуск прокси-сервера...", essential = true)
            updateNotification(getString(R.string.notification_restarting), force = true)
            stopStatsLoop()
            networkMonitor?.stop()
            proxyServer?.let { runCatching { it.stop() } }
            proxyServer = null
            updateRunningState(false)
            delay(250L)
        }
        startProxyInternal()
    }

    private suspend fun stopProxyInternal(stopServiceSelf: Boolean) {
        lifecycleMutex.withLock {
            updateNotification(getString(R.string.notification_stopping), force = true)
            stopStatsLoop()
            networkMonitor?.stop()
            val srv = proxyServer
            proxyServer = null
            if (srv != null) {
                runCatching { srv.stop() }
            }
            releaseWakeLock()
            _liveMetrics.value = ProxyLiveMetrics()
            updateRunningState(false)
            if (stopServiceSelf) {
                stopForegroundAndSelf()
            }
        }
    }

    private fun stopForegroundAndSelf() {
        notificationStartedAtMs = 0L
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    private fun startStatsLoop(server: TgWsProxyServer) {
        stopStatsLoop()
        statsJob = serviceScope.launch {
            var prevUp = 0L
            var prevDown = 0L
            var prevActive = -1L
            var prevRouteMode: String? = null
            var prevSampleMs = SystemClock.elapsedRealtime()
            while (isActive && _isRunning.value) {
                val uiVisible = _liveMetrics.subscriptionCount.value > 0
                val trafficIdle = server.isTrafficIdle()

                // Release PARTIAL_WAKE_LOCK during idle so Android CPU enters deep sleep
                if (server.isTrafficIdle(WAKELOCK_IDLE_RELEASE_MS) && wakeLockHeld.get()) {
                    releaseWakeLock()
                }

                val intervalMs = when {
                    uiVisible -> STATS_UI_VISIBLE_MS
                    !trafficIdle -> STATS_BG_ACTIVE_MS
                    else -> STATS_BG_IDLE_MS
                }
                if (uiVisible) {
                    delay(intervalMs)
                } else {
                    withTimeoutOrNull(intervalMs) {
                        _liveMetrics.subscriptionCount.first { it > 0 }
                    }
                }

                val nowMs = SystemClock.elapsedRealtime()
                val elapsedSec = ((nowMs - prevSampleMs).coerceAtLeast(250L)) / 1000.0
                prevSampleMs = nowMs

                val st = server.stats
                val up = st.bytesUp.get()
                val down = st.bytesDown.get()
                val active = st.connectionsActive.get()
                val routeMode = server.currentRouteModeBadge()
                val trafficChanged = (up != prevUp) || (down != prevDown) || (active != prevActive)
                val routeModeChanged = routeMode != prevRouteMode
                val speedUp = ((up - prevUp).coerceAtLeast(0L) / elapsedSec).toLong()
                val speedDown = ((down - prevDown).coerceAtLeast(0L) / elapsedSec).toLong()
                prevUp = up
                prevDown = down
                prevActive = active
                prevRouteMode = routeMode

                val visibleNow = _liveMetrics.subscriptionCount.value > 0
                if (visibleNow) {
                    val next = ProxyLiveMetrics(
                        bytesUp = up,
                        bytesDown = down,
                        speedUpBps = speedUp,
                        speedDownBps = speedDown,
                        activeConnections = active,
                        wsConnections = st.connectionsWs.get(),
                        h2Connections = st.connectionsH2.get(),
                        cfConnections = st.connectionsCfProxy.get(),
                        tcpConnections = st.connectionsTcpFallback.get(),
                        activeRoutes = st.recentRoutes(),
                        activePort = server.config.port,
                        routeFailures = st.routeFailures.get(),
                        autoTuneSummary = server.currentAutoTuneSummary(),
                        activeRouteMode = routeMode
                    )
                    if (_liveMetrics.value != next) {
                        _liveMetrics.value = next
                    }
                }

                if (trafficChanged || routeModeChanged) {
                    val totalStr = ProxyConstants.humanBytes(up + down)
                    val base = getString(R.string.notification_traffic, totalStr, active.toInt())
                    val text = if (!routeMode.isNullOrBlank()) "$base • $routeMode" else base
                    updateNotification(text, force = routeModeChanged)
                }
            }
        }
    }

    private fun stopStatsLoop() {
        statsJob?.cancel()
        statsJob = null
    }

    private fun isPortAvailable(bindIp: String, port: Int): Boolean {
        return try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(InetAddress.getByName(bindIp), port))
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun updateNotification(content: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force) {
            if (content == lastNotificationContent) return
            if (lastNotificationAtMs != 0L && now - lastNotificationAtMs < NOTIFICATION_MIN_UPDATE_MS) return
        }
        lastNotificationContent = content
        lastNotificationAtMs = now
        runCatching {
            val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(NOTIFICATION_ID, createNotification(content))
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (_isRunning.value) {
            ProxyLogger.debug("App task swiped from recents; ForegroundService remains active")
        }
    }

    /**
     * Adaptive WakeLock: acquired lazily on real Telegram traffic with a short 60s lease,
     * refreshed at most once every 30s while traffic flows, and released automatically after 45s idle.
     */
    private fun touchWakeLock() {
        val now = SystemClock.elapsedRealtime()
        if (wakeLockHeld.get() && (now - wakeLockLastAcquireMs.get()) < WAKELOCK_REFRESH_THRESHOLD_MS) {
            return
        }
        synchronized(wakeLockLock) {
            val nowLocked = SystemClock.elapsedRealtime()
            if (wakeLockHeld.get() && (nowLocked - wakeLockLastAcquireMs.get()) < WAKELOCK_REFRESH_THRESHOLD_MS) {
                return
            }
            runCatching {
                val wl = wakeLock ?: run {
                    val pm = getSystemService(POWER_SERVICE) as PowerManager
                    pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TgWsProxy::ServiceWakeLock").apply {
                        setReferenceCounted(false)
                        wakeLock = this
                    }
                }
                wl.acquire(WAKELOCK_LEASE_MS)
                wakeLockLastAcquireMs.set(nowLocked)
                wakeLockHeld.set(true)
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockLock) {
            runCatching {
                wakeLock?.let { if (it.isHeld) it.release() }
            }
            wakeLockHeld.set(false)
            wakeLockLastAcquireMs.set(0L)
        }
    }

    private fun updateRunningState(running: Boolean) {
        _isRunning.value = running
        if (!running) {
            _isVerifiedRunning.value = false
        }
        ProxyTileService.requestSync(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ProxyService::class.java).apply { action = ACTION_STOP }
        val restartIntent = Intent(this, ProxyService::class.java).apply { action = ACTION_RESTART }

        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val restartPendingIntent = PendingIntent.getService(
            this,
            2,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_qs_proxy)
            .setContentIntent(openPendingIntent)
            .addAction(
                R.drawable.ic_stop,
                getString(R.string.notification_disconnect),
                stopPendingIntent
            )
            .addAction(
                android.R.drawable.ic_popup_sync,
                getString(R.string.notification_restart),
                restartPendingIntent
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setWhen(notificationStartedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        stopStatsLoop()
        networkMonitor?.stop()
        val srv = proxyServer
        proxyServer = null
        if (srv != null) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { srv.stop() } }
        }
        releaseWakeLock()
        if (_isRunning.value) {
            updateRunningState(false)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
