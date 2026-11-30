package com.requiemsystems.tgwsproxy.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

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
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/requiemxdxd/android-tg-ws-proxy/releases/latest"

    private val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Parses semantic version components from strings like "v1.1.0", "1.0.5", "v1.2.3-rc1".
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
                            if (chosenApkUrl == null || name.equals("app-release.apk", ignoreCase = true)) {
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

    suspend fun downloadApk(
        context: Context,
        release: ReleaseUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val url = release.apkDownloadUrl
            ?: return@withContext Result.failure(IllegalStateException("APK asset missing"))

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeTag = release.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val finalFile = File(updatesDir, "tg-ws-proxy-$safeTag.apk")
        val partFile = File(updatesDir, "tg-ws-proxy-$safeTag.apk.part")

        try {
            // Remove older cached APKs
            updatesDir.listFiles()?.forEach { file ->
                if (file.name != finalFile.name && file.name != partFile.name) {
                    runCatching { file.delete() }
                }
            }

            if (finalFile.exists() && release.apkSizeBytes > 0L && finalFile.length() == release.apkSizeBytes) {
                onProgress(release.apkSizeBytes, release.apkSizeBytes)
                return@withContext Result.success(finalFile)
            }

            if (partFile.exists()) {
                partFile.delete()
            }

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "TG-WS-Proxy-Android")
                .build()

            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${response.code}"))
                }
                val body = response.body
                    ?: return@withContext Result.failure(IllegalStateException("Empty body"))

                val contentLength = body.contentLength().let {
                    if (it > 0L) it else release.apkSizeBytes
                }

                var downloaded = 0L
                val buffer = ByteArray(32 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, contentLength)
                        }
                        output.flush()
                    }
                }

                if (downloaded <= 0L) {
                    partFile.delete()
                    return@withContext Result.failure(IllegalStateException("Downloaded 0 bytes"))
                }
                if (finalFile.exists()) {
                    finalFile.delete()
                }
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                Result.success(finalFile)
            }
        } catch (e: CancellationException) {
            runCatching { partFile.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { partFile.delete() }
            Result.failure(e)
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownSourcesSettingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
