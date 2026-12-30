package com.bgbxxx.originplayer.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.bgbxxx.originplayer.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

            val partFile = File(updatesDir, "originplayer_update.apk.part")
            val finalFile = File(updatesDir, "originplayer_update.apk")

            val conn = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OriginPlayer/${BuildConfig.VERSION_NAME}")
            }

            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("Ошибка загрузки APK: HTTP $code")
                }

                val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.assetSizeBytes
                var downloaded = 0L
                var lastReportAt = 0L
                val buffer = ByteArray(16 * 1024)

                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 80L || (total > 0L && downloaded >= total)) {
                                lastReportAt = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                onProgress(downloaded, if (total > 0L) total else downloaded)
                finalFile
            } finally {
                conn.disconnect()
            }
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun installApk(context: Context, apkFile: File): Result<Unit> = runCatching {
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
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.1f МБ", mb)
    }
}
