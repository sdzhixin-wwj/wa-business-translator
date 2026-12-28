package com.wabiz.translator.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.wabiz.translator.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val digest: String,
    val hasUpdate: Boolean
)

/**
 * Checks GitHub Releases for newer APK versions, streams the APK download with live progress,
 * and launches the system package installer via FileProvider.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/sdzhixin-wwj/wa-business-translator/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun checkForUpdate(): Result<ReleaseUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "WABizTranslator/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.code == 404) {
                    throw IOException("仓库尚未发布任何 Release 版本，请等待云端构建完成")
                }
                if (!response.isSuccessful) {
                    throw IOException("检查更新失败 (HTTP ${response.code})")
                }

                val json = JSONObject(body)
                val tagName = json.optString("tag_name", "").trim()
                val remoteVersion = tagName.removePrefix("v").removePrefix("V").trim()
                val notes = json.optString("body", "").trim()
                val assets = json.optJSONArray("assets")

                var apkUrl = ""
                var apkSize = 0L
                var digest = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            digest = asset.optString("digest", "").takeIf { it.startsWith("sha256:") }.orEmpty()
                            apkSize = asset.optLong("size", 0L)
                            break
                        }
                    }
                }

                if (apkUrl.isBlank()) {
                    throw IOException("最新版本 ($tagName) 中未找到 APK 安装包")
                }

                val hasUpdate = compareVersions(remoteVersion, BuildConfig.VERSION_NAME) > 0
                ReleaseUpdateInfo(
                    versionName = remoteVersion,
                    tagName = tagName,
                    releaseNotes = notes,
                    apkDownloadUrl = apkUrl,
                    apkSizeBytes = apkSize,
                    digest = digest,
                    hasUpdate = hasUpdate
                )
            }
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val digest = java.security.MessageDigest.getInstance("SHA-256")

            val targetFile = File.createTempFile("download-", ".part", updatesDir)
            try {
                val request = Request.Builder()
                    .url(release.apkDownloadUrl)
                    .header("User-Agent", "WABizTranslator/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("下载失败 (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IOException("下载内容为空")
                    val totalBytes = body.contentLength()
                    var downloaded = 0L
                    var lastReportMs = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 120L || downloaded == totalBytes) {
                                    lastReportMs = now
                                    onProgress(downloaded, totalBytes)
                                }
                            }
                            output.flush()
                        }
                    }

                    if (downloaded < 100_000L || (totalBytes > 0 && downloaded != totalBytes) ||
                        (release.apkSizeBytes > 0 && downloaded != release.apkSizeBytes)) {
                        throw IOException("下载的 APK 文件不完整，请重试")
                    }
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (release.digest.isNotEmpty() && release.digest != "sha256:$hash") {
                        throw IOException("安装包校验失败，请重新下载")
                    }
                    val apk = File(updatesDir, "$hash.apk")
                    if (!targetFile.renameTo(apk)) throw IOException("无法保存安装包")
                    updatesDir.listFiles()?.filter { it != apk && it.extension == "apk" }?.forEach { it.delete() }
                    apk
                }
            } finally {
                targetFile.delete()
            }
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun compareVersions(remote: String, local: String): Int {
        val rParts = remote.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val lParts = local.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r.compareTo(l)
        }
        return 0
    }
}
