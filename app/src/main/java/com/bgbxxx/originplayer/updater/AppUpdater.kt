package com.bgbxxx.originplayer.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bgbxxx.originplayer.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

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

    private val shaBodyRegex = Regex("(?im)^build_sha:\\s*([0-9a-f]{7,40})\\b")
    private val shaTitleRegex = Regex("\\(([0-9a-f]{7,12})\\)", RegexOption.IGNORE_CASE)
    private val shaAssetRegex = Regex("-([0-9a-f]{7,12})\\.apk$", RegexOption.IGNORE_CASE)

    suspend fun checkLatestRelease(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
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
                    error("Релиз '$RELEASE_TAG' ещё не опубликован на GitHub")
                }
                if (code !in 200..299) {
                    error("GitHub API вернул HTTP $code")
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
                            assetSha = match.groupValues[1].lowercase()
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
                    error("В релизе '$tagName' не найден .apk файл")
                }

                val remoteSha = shaBodyRegex.find(body)?.groupValues?.get(1)?.take(7)?.lowercase()
                    ?: assetSha?.take(7)
                    ?: shaTitleRegex.find(title)?.groupValues?.get(1)?.take(7)?.lowercase()

                val localSha = BuildConfig.GIT_SHA.trim().take(7).lowercase()
                val updateAvailable = when {
                    remoteSha.isNullOrBlank() -> true
                    localSha.isBlank() || localSha == "local" -> true
                    else -> remoteSha != localSha
                }

                val cleanChangelog = body.lines()
                    .filterNot { it.trim().startsWith("build_sha:", ignoreCase = true) }
                    .joinToString("\n")
                    .trim()

                ReleaseInfo(
                    tagName = tagName,
                    title = title,
                    remoteSha = remoteSha,
                    changelog = cleanChangelog,
                    downloadUrl = finalUrl,
                    assetName = finalName,
                    assetSizeBytes = finalSize,
                    isUpdateAvailable = updateAvailable
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Opens the direct APK URL in the system browser / downloader so the app never needs
     * REQUEST_INSTALL_PACKAGES (which triggers Play Protect dropper heuristics alongside Accessibility).
     */
    fun openReleaseDownload(context: Context, release: ReleaseInfo): Result<Unit> = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.1f МБ", mb)
    }
}
