package com.bgbxxx.originplayer.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.bgbxxx.originplayer.BuildConfig
import com.bgbxxx.originplayer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val remoteSha: String?,
    val changelog: String,
    val downloadUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val isUpdateAvailable: Boolean
)

object AppUpdater {

    private const val RELEASE_TAG = "latest"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val CACHE_TTL_MS = 5 * 60_000L

    private val shaBodyRegex = Regex("(?im)^build_sha:\\s*([0-9a-f]{7,40})\\b")
    private val runBodyRegex = Regex("(?im)^build_run:\\s*(\\d+)\\b")
    private val versionTitleRegex = Regex("1\\.0\\.([0-9a-f]{7,12})#(\\d+)", RegexOption.IGNORE_CASE)
    private val shaAssetRegex = Regex("1\\.0\\.([0-9a-f]{7,12})(?:-b(\\d+))?\\.apk$", RegexOption.IGNORE_CASE)

    private val cacheLock = Any()
    private var cachedRelease: ReleaseInfo? = null
    private var cachedAtElapsedMs: Long = 0L

    suspend fun checkLatestRelease(
        context: Context,
        forceRefresh: Boolean = false
    ): Result<ReleaseInfo> {
        if (!forceRefresh) {
            synchronized(cacheLock) {
                val cached = cachedRelease
                if (cached != null && (SystemClock.elapsedRealtime() - cachedAtElapsedMs) < CACHE_TTL_MS) {
                    return Result.success(cached)
                }
            }
        }

        return withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            try {
                val apiUrl = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/tags/$RELEASE_TAG"
                val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "OriginPlayer/${BuildConfig.VERSION_NAME}")
                }

                try {
                    val code = conn.responseCode
                    if (code == 404) {
                        error(appContext.getString(R.string.updates_err_not_published, RELEASE_TAG))
                    }
                    if (code !in 200..299) {
                        error(appContext.getString(R.string.updates_err_http, code))
                    }

                    val jsonText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val root = JSONObject(jsonText)

                    val tagName = root.optString("tag_name", RELEASE_TAG)
                    val title = root.optString("name", "").ifBlank { "OriginPlayer ($tagName)" }
                    val body = root.optString("body", "").trim()
                    val assets = root.optJSONArray("assets")

                    var preferredUrl = ""
                    var preferredName = ""
                    var preferredSize = 0L
                    var fallbackUrl = ""
                    var fallbackName = ""
                    var fallbackSize = 0L
                    var assetSha: String? = null
                    var assetRun: Int? = null

                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val item = assets.optJSONObject(i) ?: continue
                            val name = item.optString("name", "")
                            if (!name.endsWith(".apk", ignoreCase = true)) continue
                            val url = item.optString("browser_download_url", "")
                            if (url.isBlank()) continue
                            val size = item.optLong("size", 0L)

                            val match = shaAssetRegex.find(name)
                            if (match != null) {
                                assetSha = match.groupValues[1].lowercase(Locale.US)
                                assetRun = match.groupValues.getOrNull(2)?.toIntOrNull()
                                preferredUrl = url
                                preferredName = name
                                preferredSize = size
                            } else if (fallbackUrl.isBlank()) {
                                fallbackUrl = url
                                fallbackName = name
                                fallbackSize = size
                            }
                        }
                    }

                    val finalUrl = preferredUrl.ifBlank { fallbackUrl }
                    val finalName = preferredName.ifBlank { fallbackName }
                    val finalSize = if (preferredUrl.isNotBlank()) preferredSize else fallbackSize
                    if (finalUrl.isBlank()) {
                        error(appContext.getString(R.string.updates_err_no_apk, tagName))
                    }

                    val titleMatch = versionTitleRegex.find(title)
                    val remoteSha = shaBodyRegex.find(body)?.groupValues?.get(1)?.take(7)?.lowercase(Locale.US)
                        ?: titleMatch?.groupValues?.get(1)?.take(7)?.lowercase(Locale.US)
                        ?: assetSha?.take(7)
                    val remoteRun = runBodyRegex.find(body)?.groupValues?.get(1)?.toIntOrNull()
                        ?: titleMatch?.groupValues?.get(2)?.toIntOrNull()
                        ?: assetRun

                    val localSha = BuildConfig.GIT_SHA.trim().take(7).lowercase(Locale.US)
                    val updateAvailable = when {
                        localSha.isBlank() || localSha == "local" -> true
                        remoteRun != null && remoteRun > BuildConfig.VERSION_CODE -> true
                        remoteRun != null && remoteRun < BuildConfig.VERSION_CODE -> false
                        remoteSha.isNullOrBlank() -> false
                        else -> remoteSha != localSha
                    }

                    val cleanChangelog = body.lines()
                        .filterNot { line ->
                            val trimmed = line.trim()
                            trimmed.startsWith("build_sha:", ignoreCase = true) ||
                                trimmed.startsWith("build_run:", ignoreCase = true)
                        }
                        .joinToString("\n")
                        .trim()

                    val info = ReleaseInfo(
                        tagName = tagName,
                        title = title,
                        remoteSha = remoteSha,
                        changelog = cleanChangelog,
                        downloadUrl = finalUrl,
                        assetName = finalName,
                        assetSizeBytes = finalSize,
                        isUpdateAvailable = updateAvailable
                    )
                    synchronized(cacheLock) {
                        cachedRelease = info
                        cachedAtElapsedMs = SystemClock.elapsedRealtime()
                    }
                    Result.success(info)
                } finally {
                    conn.disconnect()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    fun openReleaseDownload(context: Context, release: ReleaseInfo): Result<Unit> = runCatching {
        require(release.downloadUrl.startsWith("https://", ignoreCase = true)) {
            "Unsupported release download URL"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun formatBytes(context: Context, bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return context.getString(R.string.format_mb, mb)
    }
}
