package com.requiemsystems.tgwsproxy.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@Immutable
data class ReleaseUpdateInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long,
    val apkFileName: String?
)

sealed interface UpdateCheckOutcome {
    data class Available(val release: ReleaseUpdateInfo) : UpdateCheckOutcome
    data object UpToDate : UpdateCheckOutcome
    data class Error(val message: String) : UpdateCheckOutcome
}

object AppUpdater {
    const val AUTHOR_GITHUB_URL = "https://github.com/requiemxdxd"
    const val REPO_GITHUB_URL = "https://github.com/requiemxdxd/android-tg-ws-proxy"
    const val ISSUES_NEW_URL = "$REPO_GITHUB_URL/issues/new"
    const val DISCUSSIONS_URL = "$REPO_GITHUB_URL/discussions"
    const val RELEASES_URL = "$REPO_GITHUB_URL/releases"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/requiemxdxd/android-tg-ws-proxy/releases/latest"

    private val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Parses semantic version components from strings like "v1.2.0", "1.0.5", "v1.2.3-rc1".
     */
    fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').mapNotNull { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull()
        }
    }

    /**
     * Returns true iff [remoteVersion] is strictly newer than [currentVersion].
     */
    fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteVersion)
        val currentParts = parseVersionParts(currentVersion)
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    suspend fun checkForUpdate(currentVersion: String): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TG-WS-Proxy-Android/$currentVersion")
                .build()

            apiClient.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    return@withContext UpdateCheckOutcome.UpToDate
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckOutcome.Error("HTTP ${response.code}")
                }
                val bodyStr = response.body?.string().orEmpty()
                if (bodyStr.isBlank()) {
                    return@withContext UpdateCheckOutcome.Error("Empty response")
                }

                val json = JSONObject(bodyStr)
                if (json.optBoolean("draft", false)) {
                    return@withContext UpdateCheckOutcome.UpToDate
                }

                val tagName = json.optString("tag_name").trim()
                if (tagName.isEmpty() || !isNewerVersion(tagName, currentVersion)) {
                    return@withContext UpdateCheckOutcome.UpToDate
                }

                val title = json.optString("name").trim().ifEmpty { tagName }
                val notes = json.optString("body").trim()
                val htmlUrl = json.optString("html_url").trim().ifEmpty { "$REPO_GITHUB_URL/releases" }

                var chosenApkUrl: String? = null
                var chosenApkSize = 0L
                var chosenApkName: String? = null

                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name").trim()
                        val url = asset.optString("browser_download_url").trim()
                        val size = asset.optLong("size", 0L)
                        if (name.endsWith(".apk", ignoreCase = true) && url.isNotEmpty()) {
                            if (chosenApkUrl == null || name.contains("release", ignoreCase = true)) {
                                chosenApkUrl = url
                                chosenApkSize = size
                                chosenApkName = name
                            }
                        }
                    }
                }

                val normalizedVersion = tagName.removePrefix("v").removePrefix("V")
                UpdateCheckOutcome.Available(
                    ReleaseUpdateInfo(
                        tagName = tagName,
                        versionName = normalizedVersion,
                        title = title,
                        releaseNotes = notes,
                        htmlUrl = htmlUrl,
                        apkDownloadUrl = chosenApkUrl,
                        apkSizeBytes = chosenApkSize,
                        apkFileName = chosenApkName
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateCheckOutcome.Error(e.message ?: e.javaClass.simpleName)
        }
    }
}
