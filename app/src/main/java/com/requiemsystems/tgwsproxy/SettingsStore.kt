package com.requiemsystems.tgwsproxy

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.requiemsystems.tgwsproxy.core.TlsSplitMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "tg_ws_proxy_prefs")

@Immutable
data class ThemeSettings(
    val themeMode: String = "system",
    val isDynamicColor: Boolean = true,
    val themePalette: String = "indigo",
    val logShowDebug: Boolean = SettingsStore.DEFAULT_LOG_SHOW_DEBUG,
    val autoCheckUpdates: Boolean = SettingsStore.DEFAULT_AUTO_CHECK_UPDATES
)

@Immutable
data class LogFilterSettings(
    val showDebug: Boolean = SettingsStore.DEFAULT_LOG_SHOW_DEBUG,
    val showInfo: Boolean = SettingsStore.DEFAULT_LOG_SHOW_INFO,
    val showError: Boolean = SettingsStore.DEFAULT_LOG_SHOW_ERROR
)

@Immutable
data class AppSettings(
    val isLoaded: Boolean = false,
    val themeMode: String = "system",
    val isDynamicColor: Boolean = true,
    val themePalette: String = "indigo",
    val autoStartOnBoot: Boolean = false,
    val isDcAuto: Boolean = true,
    val isExperimentalMode: Boolean = false,
    val dc1: String = "",
    val dc2: String = SettingsStore.DEFAULT_DIRECT_DC2_IP,
    val dc3: String = "",
    val dc4: String = SettingsStore.DEFAULT_DIRECT_DC4_IP,
    val dc5: String = "",
    val dc203: String = "",
    val dc1m: String = "",
    val dc2m: String = "",
    val dc3m: String = "",
    val dc4m: String = "",
    val dc5m: String = "",
    val dc203m: String = "",
    val bindIp: String = "127.0.0.1",
    val port: String = "1443",
    val poolSize: Int = 4,
    val cfproxyEnabled: Boolean = true,
    val cfH2MediaEnabled: Boolean = true,
    val disableSecure: Boolean = false,
    val tlsSplitMode: String = TlsSplitMode.AUTO.prefValue,
    val customCfDomainEnabled: Boolean = false,
    val customCfDomain: String = "",
    val cfWorkerDomains: String = "",
    val fakeTlsDomain: String = "",
    val secretKey: String = "",
    val logShowDebug: Boolean = SettingsStore.DEFAULT_LOG_SHOW_DEBUG,
    val logShowInfo: Boolean = SettingsStore.DEFAULT_LOG_SHOW_INFO,
    val logShowError: Boolean = SettingsStore.DEFAULT_LOG_SHOW_ERROR,
    val autoCheckUpdates: Boolean = SettingsStore.DEFAULT_AUTO_CHECK_UPDATES
)

class SettingsStore(private val context: Context) {

    companion object {
        const val DEFAULT_DIRECT_DC2_IP = "149.154.167.220"
        const val DEFAULT_DIRECT_DC4_IP = "149.154.167.220"
        const val DEFAULT_LOG_SHOW_INFO = true
        const val DEFAULT_LOG_SHOW_ERROR = true
        const val DEFAULT_LOG_SHOW_DEBUG = false
        const val DEFAULT_AUTO_CHECK_UPDATES = true
    }

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val IS_DYNAMIC_COLOR = booleanPreferencesKey("is_dynamic_color")
        val THEME_PALETTE = stringPreferencesKey("theme_palette")
        val IS_DC_AUTO = booleanPreferencesKey("is_dc_auto")
        val DC1 = stringPreferencesKey("dc1")
        val DC2 = stringPreferencesKey("dc2")
        val DC3 = stringPreferencesKey("dc3")
        val DC4 = stringPreferencesKey("dc4")
        val DC5 = stringPreferencesKey("dc5")
        val DC203 = stringPreferencesKey("dc203")
        val DC1M = stringPreferencesKey("dc1m")
        val DC2M = stringPreferencesKey("dc2m")
        val DC3M = stringPreferencesKey("dc3m")
        val DC4M = stringPreferencesKey("dc4m")
        val DC5M = stringPreferencesKey("dc5m")
        val DC203M = stringPreferencesKey("dc203m")
        val PORT = stringPreferencesKey("port")
        val BIND_IP = stringPreferencesKey("bind_ip")
        val POOL_SIZE = intPreferencesKey("pool_size")
        val CFPROXY_ENABLED = booleanPreferencesKey("cfproxy_enabled")
        val CF_H2_MEDIA_ENABLED = booleanPreferencesKey("cf_h2_media_enabled")
        val DISABLE_SECURE = booleanPreferencesKey("disable_secure")
        val CF_TLS_SPLIT = booleanPreferencesKey("cf_tls_split")
        val TLS_SPLIT_MODE = stringPreferencesKey("tls_split_mode")
        val CUSTOM_CF_DOMAIN_ENABLED = booleanPreferencesKey("custom_cf_domain_enabled")
        val CUSTOM_CF_DOMAIN = stringPreferencesKey("custom_cf_domain")
        val CF_WORKER_DOMAINS = stringPreferencesKey("cf_worker_domains")
        val FAKE_TLS_DOMAIN = stringPreferencesKey("fake_tls_domain")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val SECRET_KEY = stringPreferencesKey("secret_key")
        val LOG_SHOW_DEBUG = booleanPreferencesKey("log_show_debug")
        val LOG_SHOW_INFO = booleanPreferencesKey("log_show_info")
        val LOG_SHOW_ERROR = booleanPreferencesKey("log_show_error")
        val IS_EXPERIMENTAL_MODE = booleanPreferencesKey("is_experimental_mode")
        val AUTO_CHECK_UPDATES = booleanPreferencesKey("auto_check_updates")
    }

    private fun Preferences.toAppSettings(): AppSettings = AppSettings(
        isLoaded = true,
        themeMode = this[Keys.THEME_MODE] ?: "system",
        isDynamicColor = this[Keys.IS_DYNAMIC_COLOR] ?: true,
        themePalette = this[Keys.THEME_PALETTE] ?: "indigo",
        autoStartOnBoot = this[Keys.AUTO_START_ON_BOOT] ?: false,
        isDcAuto = this[Keys.IS_DC_AUTO] ?: true,
        isExperimentalMode = this[Keys.IS_EXPERIMENTAL_MODE] ?: false,
        dc1 = this[Keys.DC1] ?: "",
        dc2 = this[Keys.DC2] ?: DEFAULT_DIRECT_DC2_IP,
        dc3 = this[Keys.DC3] ?: "",
        dc4 = this[Keys.DC4] ?: DEFAULT_DIRECT_DC4_IP,
        dc5 = this[Keys.DC5] ?: "",
        dc203 = this[Keys.DC203] ?: "",
        dc1m = this[Keys.DC1M] ?: "",
        dc2m = this[Keys.DC2M] ?: "",
        dc3m = this[Keys.DC3M] ?: "",
        dc4m = this[Keys.DC4M] ?: "",
        dc5m = this[Keys.DC5M] ?: "",
        dc203m = this[Keys.DC203M] ?: "",
        bindIp = this[Keys.BIND_IP] ?: "127.0.0.1",
        port = this[Keys.PORT] ?: "1443",
        poolSize = this[Keys.POOL_SIZE] ?: 4,
        cfproxyEnabled = this[Keys.CFPROXY_ENABLED] ?: true,
        cfH2MediaEnabled = this[Keys.CF_H2_MEDIA_ENABLED] ?: true,
        disableSecure = this[Keys.DISABLE_SECURE] ?: false,
        tlsSplitMode = this[Keys.TLS_SPLIT_MODE]
            ?: if (this[Keys.CF_TLS_SPLIT] == true) TlsSplitMode.SNI.prefValue else TlsSplitMode.AUTO.prefValue,
        customCfDomainEnabled = this[Keys.CUSTOM_CF_DOMAIN_ENABLED] ?: false,
        customCfDomain = this[Keys.CUSTOM_CF_DOMAIN] ?: "",
        cfWorkerDomains = this[Keys.CF_WORKER_DOMAINS] ?: "",
        fakeTlsDomain = this[Keys.FAKE_TLS_DOMAIN] ?: "",
        secretKey = this[Keys.SECRET_KEY] ?: "",
        logShowDebug = this[Keys.LOG_SHOW_DEBUG] ?: DEFAULT_LOG_SHOW_DEBUG,
        logShowInfo = this[Keys.LOG_SHOW_INFO] ?: DEFAULT_LOG_SHOW_INFO,
        logShowError = this[Keys.LOG_SHOW_ERROR] ?: DEFAULT_LOG_SHOW_ERROR,
        autoCheckUpdates = this[Keys.AUTO_CHECK_UPDATES] ?: DEFAULT_AUTO_CHECK_UPDATES
    )

    val appSettings: Flow<AppSettings> = context.dataStore.data
        .map { it.toAppSettings() }
        .distinctUntilChanged()

    val themeSettings: Flow<ThemeSettings> = context.dataStore.data
        .map { prefs ->
            ThemeSettings(
                themeMode = prefs[Keys.THEME_MODE] ?: "system",
                isDynamicColor = prefs[Keys.IS_DYNAMIC_COLOR] ?: true,
                themePalette = prefs[Keys.THEME_PALETTE] ?: "indigo",
                logShowDebug = prefs[Keys.LOG_SHOW_DEBUG] ?: DEFAULT_LOG_SHOW_DEBUG,
                autoCheckUpdates = prefs[Keys.AUTO_CHECK_UPDATES] ?: DEFAULT_AUTO_CHECK_UPDATES
            )
        }
        .distinctUntilChanged()

    val logFilterSettings: Flow<LogFilterSettings> = context.dataStore.data
        .map { prefs ->
            LogFilterSettings(
                showDebug = prefs[Keys.LOG_SHOW_DEBUG] ?: DEFAULT_LOG_SHOW_DEBUG,
                showInfo = prefs[Keys.LOG_SHOW_INFO] ?: DEFAULT_LOG_SHOW_INFO,
                showError = prefs[Keys.LOG_SHOW_ERROR] ?: DEFAULT_LOG_SHOW_ERROR
            )
        }
        .distinctUntilChanged()

    suspend fun readSnapshot(): AppSettings = context.dataStore.data.first().toAppSettings()

    // Kept for BootReceiver & targeted single-field callers
    val autoStartOnBoot: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.AUTO_START_ON_BOOT] ?: false }
        .distinctUntilChanged()
    val secretKey: Flow<String> = context.dataStore.data
        .map { it[Keys.SECRET_KEY] ?: "" }
        .distinctUntilChanged()

    suspend fun saveSecretKey(key: String) {
        context.dataStore.edit { it[Keys.SECRET_KEY] = key }
    }

    suspend fun saveThemeMode(mode: String) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun saveDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.IS_DYNAMIC_COLOR] = enabled }
    }

    suspend fun saveThemePalette(palette: String) {
        context.dataStore.edit { it[Keys.THEME_PALETTE] = palette }
    }

    suspend fun saveLogFilters(debug: Boolean, info: Boolean, error: Boolean) {
        context.dataStore.edit {
            it[Keys.LOG_SHOW_DEBUG] = debug
            it[Keys.LOG_SHOW_INFO] = info
            it[Keys.LOG_SHOW_ERROR] = error
        }
    }

    suspend fun saveAutoStartOnBoot(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun saveAutoCheckUpdates(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CHECK_UPDATES] = enabled }
    }

    suspend fun saveAll(
        isDcAuto: Boolean,
        dc1: String,
        dc2: String,
        dc3: String,
        dc4: String,
        dc5: String,
        dc203: String,
        dc1m: String,
        dc2m: String,
        dc3m: String,
        dc4m: String,
        dc5m: String,
        dc203m: String,
        isExperimental: Boolean,
        bindIp: String,
        port: String,
        poolSize: Int,
        cfproxyEnabled: Boolean,
        cfH2MediaEnabled: Boolean,
        disableSecure: Boolean,
        tlsSplitMode: String,
        customCfDomainEnabled: Boolean,
        customCfDomain: String,
        cfWorkerDomains: String,
        fakeTlsDomain: String,
        secretKey: String
    ) {
        context.dataStore.edit {
            it[Keys.IS_DC_AUTO] = isDcAuto
            it[Keys.DC1] = dc1
            it[Keys.DC2] = dc2
            it[Keys.DC3] = dc3
            it[Keys.DC4] = dc4
            it[Keys.DC5] = dc5
            it[Keys.DC203] = dc203
            it[Keys.DC1M] = dc1m
            it[Keys.DC2M] = dc2m
            it[Keys.DC3M] = dc3m
            it[Keys.DC4M] = dc4m
            it[Keys.DC5M] = dc5m
            it[Keys.DC203M] = dc203m
            it[Keys.IS_EXPERIMENTAL_MODE] = isExperimental
            it[Keys.BIND_IP] = bindIp
            it[Keys.PORT] = port
            it[Keys.POOL_SIZE] = poolSize
            it[Keys.CFPROXY_ENABLED] = cfproxyEnabled
            it[Keys.CF_H2_MEDIA_ENABLED] = cfH2MediaEnabled
            it[Keys.DISABLE_SECURE] = disableSecure
            it[Keys.TLS_SPLIT_MODE] = tlsSplitMode
            it[Keys.CF_TLS_SPLIT] = TlsSplitMode.fromPref(tlsSplitMode).isSplitting
            it[Keys.CUSTOM_CF_DOMAIN_ENABLED] = customCfDomainEnabled
            it[Keys.CUSTOM_CF_DOMAIN] = customCfDomain
            it[Keys.CF_WORKER_DOMAINS] = cfWorkerDomains
            it[Keys.FAKE_TLS_DOMAIN] = fakeTlsDomain
            it[Keys.SECRET_KEY] = secretKey
        }
    }
}
