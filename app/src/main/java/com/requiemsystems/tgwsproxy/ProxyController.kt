package com.requiemsystems.tgwsproxy

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.requiemsystems.tgwsproxy.core.ProxyConfig
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.TlsSplitMode
import kotlinx.coroutines.flow.first
import java.security.SecureRandom

object ProxyController {

    suspend fun buildConfigFromSavedSettings(context: Context): ProxyConfig? {
        val settingsStore = SettingsStore(context)
        val snap = settingsStore.readSnapshot()

        val port = snap.port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val bindIp = snap.bindIp.trim().ifBlank { "127.0.0.1" }
        val poolSize = snap.poolSize.coerceIn(0, 16)
        val secretKey = snap.secretKey.trim().lowercase().takeIf { isValidSecret(it) }
            ?: generateRandomSecret().also { settingsStore.saveSecretKey(it) }

        val dcRedirects: Map<Int, String> = if (snap.isDcAuto) {
            ProxyConstants.DEFAULT_DC_REDIRECTS
        } else {
            val map = LinkedHashMap<Int, String>()
            fun putDc(dc: Int, rawIp: String) {
                val ip = rawIp.trim()
                if (ip.isNotEmpty() && ProxyConstants.isValidIpv4(ip)) {
                    map[dc] = ip
                }
            }
            putDc(1, snap.dc1)
            putDc(2, snap.dc2)
            putDc(3, snap.dc3)
            putDc(4, snap.dc4)
            if (snap.isExperimentalMode) {
                putDc(5, snap.dc5)
                putDc(203, snap.dc203)
                putDc(-1, snap.dc1m)
                putDc(-2, snap.dc2m)
                putDc(-3, snap.dc3m)
                putDc(-4, snap.dc4m)
                putDc(-5, snap.dc5m)
                putDc(-203, snap.dc203m)
            }
            map
        }

        val customCf = snap.customCfDomain.trim()
        val userDomains = if (snap.customCfDomainEnabled && snap.cfproxyEnabled && customCf.isNotEmpty()) {
            ProxyConstants.coerceDomainList(customCf)
        } else {
            emptyList()
        }

        val workerDomains = ProxyConstants.coerceDomainList(snap.cfWorkerDomains.trim())

        return ProxyConfig(
            host = bindIp,
            port = port,
            secret = secretKey,
            dcRedirects = dcRedirects,
            bufferSize = 256 * 1024,
            poolSize = poolSize,
            fallbackCfProxy = snap.cfproxyEnabled,
            cfProxyUserDomains = userDomains,
            cfProxyWorkerDomains = workerDomains,
            cfProxyH2Media = snap.cfH2MediaEnabled,
            disableSecure = snap.disableSecure,
            tlsSplitMode = TlsSplitMode.fromPref(snap.tlsSplitMode),
            fakeTlsDomain = snap.fakeTlsDomain.trim(),
            proxyProtocol = false,
            forceTestDc = false,
            verbose = snap.logShowDebug,
            cacheDir = context.cacheDir
        )
    }

    suspend fun startFromSavedSettings(
        context: Context,
        showInvalidPortToast: Boolean = false
    ): Boolean {
        val config = buildConfigFromSavedSettings(context)
        if (config == null) {
            if (showInvalidPortToast) {
                Toast.makeText(context, context.getString(R.string.invalid_port), Toast.LENGTH_SHORT).show()
            }
            ProxyTileService.requestSync(context)
            return false
        }

        ContextCompat.startForegroundService(
            context,
            Intent(context, ProxyService::class.java).apply {
                action = ProxyService.ACTION_START
            }
        )
        ProxyTileService.requestSync(context)
        return true
    }

    fun stop(context: Context) {
        runCatching {
            context.startService(
                Intent(context, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_STOP
                }
            )
        }
        ProxyTileService.requestSync(context)
    }

    suspend fun ensureSecretKey(settingsStore: SettingsStore): String {
        val current = settingsStore.secretKey.first().trim().lowercase()
        if (isValidSecret(current)) {
            return current
        }
        val generated = generateRandomSecret()
        settingsStore.saveSecretKey(generated)
        return generated
    }

    fun generateRandomSecret(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun isValidSecret(value: String): Boolean {
        return value.length == 32 && value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    }
}
