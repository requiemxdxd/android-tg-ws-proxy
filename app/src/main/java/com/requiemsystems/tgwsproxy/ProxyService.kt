package com.requiemsystems.tgwsproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.requiemsystems.tgwsproxy.core.ProxyConfig
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ProxyDispatchers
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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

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

    private var statsJob: Job? = null
    private var proxyServer: TgWsProxyServer? = null
    private var networkMonitor: NetworkMonitor? = null
    private var screenReceiverRegistered = false

    private var lastNotificationContent: String = ""
    private var lastNotificationAtMs: Long = 0L
    private var notificationStartedAtMs: Long = 0L

    private val lifecycleMutex = Mutex()
    private val serviceScope = CoroutineScope(SupervisorJob() + ProxyDispatchers.control)
    @Volatile
    private var latestStartId: Int = 0

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    serviceScope.launch { proxyServer?.onScreenOff() }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    serviceScope.launch { proxyServer?.onScreenOn() }
                }
            }
        }
    }

    companion object {
        const val ACTION_START = "com.requiemsystems.tgwsproxy.START"
        const val ACTION_STOP = "com.requiemsystems.tgwsproxy.STOP"
        const val ACTION_TOGGLE = "com.requiemsystems.tgwsproxy.TOGGLE"
        const val ACTION_RESTART = "com.requiemsystems.tgwsproxy.RESTART"

        private const val NOTIFICATION_ID = 101
        private const val CHANNEL_ID = "tg_ws_proxy_service_channel"

        private const val STATS_UI_VISIBLE_MS = 1_000L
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
        registerScreenReceiver()
        networkMonitor = NetworkMonitor(applicationContext, serviceScope) {
            proxyServer?.onNetworkChanged()
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenReceiverRegistered = true
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { unregisterReceiver(screenStateReceiver) }
        screenReceiverRegistered = false
    }

    private fun isScreenCurrentlyOn(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                proxyServer?.abortImmediately()
                serviceScope.launch { stopProxyInternal(stopServiceSelf = true, stopStartId = startId) }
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

            val server = TgWsProxyServer(
                config = config,
                initialScreenOn = isScreenCurrentlyOn(),
                onRouteModeChanged = { mode ->
                    if (_isRunning.value) {
                        val base = getString(R.string.notification_running)
                        val text = if (!mode.isNullOrBlank()) "$base • $mode" else base
                        updateNotification(text, force = true)
                    }
                }
            )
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

    private suspend fun stopProxyInternal(stopServiceSelf: Boolean, stopStartId: Int? = null) {
        lifecycleMutex.withLock {
            updateNotification(getString(R.string.notification_stopping), force = true)
            stopStatsLoop()
            networkMonitor?.stop()
            val srv = proxyServer
            proxyServer = null
            if (srv != null) {
                runCatching { srv.stop() }
            }
            _liveMetrics.value = ProxyLiveMetrics()
            updateRunningState(false)
            if (stopServiceSelf && (stopStartId == null || latestStartId == stopStartId)) {
                stopForegroundAndSelf(stopStartId)
            }
        }
    }

    private fun stopForegroundAndSelf(stopStartId: Int? = null) {
        notificationStartedAtMs = 0L
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        if (stopStartId != null) {
            stopSelf(stopStartId)
        } else {
            stopSelf()
        }
    }

    /**
     * Zero-CPU background telemetry loop:
     * Completely suspends when no UI screen is observing [liveMetrics] (0 wakeups/hour while minimized
     * or screen-off). Resumes immediately the instant the app UI opens and streams 1 Hz metrics.
     */
    private fun startStatsLoop(server: TgWsProxyServer) {
        stopStatsLoop()
        statsJob = serviceScope.launch {
            var prevUp = 0L
            var prevDown = 0L
            var prevSampleMs = SystemClock.elapsedRealtime()
            while (isActive && _isRunning.value) {
                if (_liveMetrics.subscriptionCount.value == 0) {
                    _liveMetrics.subscriptionCount.first { it > 0 }
                    if (!isActive || !_isRunning.value) break
                    val stNow = server.stats
                    prevUp = stNow.bytesUp.get()
                    prevDown = stNow.bytesDown.get()
                    prevSampleMs = SystemClock.elapsedRealtime()
                    publishLiveSnapshot(server, speedUp = 0L, speedDown = 0L)
                }

                delay(STATS_UI_VISIBLE_MS)
                if (_liveMetrics.subscriptionCount.value == 0) continue

                val nowMs = SystemClock.elapsedRealtime()
                val elapsedSec = ((nowMs - prevSampleMs).coerceAtLeast(250L)) / 1000.0
                prevSampleMs = nowMs

                val st = server.stats
                val up = st.bytesUp.get()
                val down = st.bytesDown.get()
                val speedUp = ((up - prevUp).coerceAtLeast(0L) / elapsedSec).toLong()
                val speedDown = ((down - prevDown).coerceAtLeast(0L) / elapsedSec).toLong()
                prevUp = up
                prevDown = down

                publishLiveSnapshot(server, speedUp = speedUp, speedDown = speedDown)

                val active = st.connectionsActive.get()
                val routeMode = server.currentRouteModeBadge()
                val totalStr = ProxyConstants.humanBytes(up + down)
                val base = getString(R.string.notification_traffic, totalStr, active.toInt())
                val text = if (!routeMode.isNullOrBlank()) "$base • $routeMode" else base
                updateNotification(text)
            }
        }
    }

    private fun publishLiveSnapshot(server: TgWsProxyServer, speedUp: Long, speedDown: Long) {
        val st = server.stats
        val next = ProxyLiveMetrics(
            bytesUp = st.bytesUp.get(),
            bytesDown = st.bytesDown.get(),
            speedUpBps = speedUp,
            speedDownBps = speedDown,
            activeConnections = st.connectionsActive.get(),
            wsConnections = st.connectionsWs.get(),
            h2Connections = st.connectionsH2.get(),
            cfConnections = st.connectionsCfProxy.get(),
            tcpConnections = st.connectionsTcpFallback.get(),
            activeRoutes = st.recentRoutes(),
            activePort = server.config.port,
            routeFailures = st.routeFailures.get(),
            autoTuneSummary = server.currentAutoTuneSummary(),
            activeRouteMode = server.currentRouteModeBadge()
        )
        if (_liveMetrics.value != next) {
            _liveMetrics.value = next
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
        unregisterScreenReceiver()
        networkMonitor?.stop()
        val srv = proxyServer
        proxyServer = null
        if (srv != null) {
            srv.abortImmediately()
            CoroutineScope(ProxyDispatchers.control).launch { runCatching { srv.stop() } }
        }
        if (_isRunning.value) {
            updateRunningState(false)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
