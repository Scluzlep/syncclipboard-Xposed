package com.scluzlep.syncclipboard.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.scluzlep.syncclipboard.BuildConfig
import com.scluzlep.syncclipboard.protocol.ProfileHashUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256SumsUrl: String?,
    val assetSha256Hex: String?
)

data class UpdateCheckResult(
    val currentVersionName: String,
    val currentVersionCode: Int,
    val latest: ReleaseInfo,
    val hasUpdate: Boolean
)

/**
 * GitHub Releases in-app updater with strict 64-hex SHA-256 verification before install.
 */
class AppUpdateManager(
    private val context: Context,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val repoSlug: String = DEFAULT_REPO_SLUG
) {

    suspend fun checkLatestRelease(
        currentVersionName: String = BuildConfig.VERSION_NAME,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = apiBaseUrl.trimEnd('/')
            val url = "$base/repos/$repoSlug/releases/latest"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "SyncClipboard-Xposed/$currentVersionName")
                .get()
                .build()

            val body = execute(req).use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                    throw IOException("GitHub API HTTP ${resp.code}: $errBody")
                }
                resp.body?.string() ?: throw IOException("Empty GitHub Releases response")
            }

            val json = JSONObject(body)
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
                throw IOException("Latest release is draft or prerelease")
            }

            val tagName = json.optString("tag_name", "").trim()
            val (parsedVersionName, parsedVersionCode) = parseReleaseVersion(tagName)
                ?: throw IOException("Unsupported release tag format: $tagName")

            val assets = json.optJSONArray("assets") ?: JSONArray()
            val apkAsset = findSignedApkAsset(assets)
                ?: throw IOException("No signed APK asset found in release $tagName")
            val apkName = apkAsset.optString("name", "").trim()
            val apkDownloadUrl = apkAsset.optString("browser_download_url", "").trim()
            if (apkName.isEmpty() || apkDownloadUrl.isEmpty()) {
                throw IOException("Incomplete APK asset metadata in release $tagName")
            }

            val sha256SumsUrl = findAssetUrlByName(assets, SHA256_SUMS_FILE)
            val assetSha256Hex = parseAssetDigestSha256(
                if (apkAsset.has("digest") && !apkAsset.isNull("digest")) apkAsset.optString("digest") else null
            )

            val releaseInfo = ReleaseInfo(
                tagName = tagName,
                versionName = parsedVersionName,
                versionCode = parsedVersionCode,
                title = json.optString("name", tagName).ifBlank { tagName },
                notes = json.optString("body", ""),
                htmlUrl = json.optString(
                    "html_url",
                    "https://github.com/$repoSlug/releases/tag/$tagName"
                ),
                publishedAt = json.optString("published_at", ""),
                apkName = apkName,
                apkDownloadUrl = apkDownloadUrl,
                apkSizeBytes = apkAsset.optLong("size", 0L).coerceAtLeast(0L),
                sha256SumsUrl = sha256SumsUrl,
                assetSha256Hex = assetSha256Hex
            )

            val hasUpdate = isNewerVersion(
                latestVersionCode = releaseInfo.versionCode,
                latestVersionName = releaseInfo.versionName,
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName
            )

            UpdateCheckResult(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
                latest = releaseInfo,
                hasUpdate = hasUpdate
            )
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(resolveCacheDir(), "updates").apply { mkdirs() }
        val safeName = ProfileHashUtils.safeFileName(release.apkName).let { name ->
            if (name.endsWith(".apk", ignoreCase = true)) name else "$name.apk"
        }
        val partFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)

        try {
            val expectedSha = resolveExpectedSha256(release)
                ?: throw SecurityException("Release ${release.tagName} lacks a valid 64-hex SHA-256 checksum")

            if (partFile.exists()) {
                partFile.delete()
            }

            val req = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "SyncClipboard-Xposed")
                .get()
                .build()

            val actualSha = execute(req).use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("APK download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IOException("Empty APK download body")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReported = 0L

                onProgress(0L, totalBytes)
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(81920)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReported >= 32_768L || downloaded == totalBytes) {
                                lastReported = downloaded
                                onProgress(downloaded, totalBytes)
                            }
                        }
                    }
                }
                onProgress(downloaded, maxOf(downloaded, totalBytes))
                ProfileHashUtils.bytesToUpperHex(digest.digest())
            }

            if (!ProfileHashUtils.sha256Same(actualSha, expectedSha)) {
                partFile.delete()
                finalFile.delete()
                throw IOException("APK SHA-256 verification failed. Expected $expectedSha, got $actualSha")
            }

            val pkgInfo = runCatching {
                context.packageManager?.getPackageArchiveInfo(partFile.absolutePath, 0)
            }.getOrNull()
            if (pkgInfo != null && !pkgInfo.packageName.isNullOrBlank() &&
                pkgInfo.packageName != context.packageName
            ) {
                partFile.delete()
                finalFile.delete()
                throw SecurityException(
                    "Downloaded APK package mismatch: expected ${context.packageName}, got ${pkgInfo.packageName}"
                )
            }

            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            // Remove stale older APKs in cache/updates
            updatesDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name != finalFile.name && file.name.endsWith(".apk", ignoreCase = true)) {
                    file.delete()
                }
            }

            Result.success(finalFile)
        } catch (ce: CancellationException) {
            partFile.delete()
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            Result.failure(t)
        }
    }

    fun canInstallPackages(): Boolean {
        return runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    }

    fun buildManageUnknownAppSourcesIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private suspend fun resolveExpectedSha256(release: ReleaseInfo): String? {
        val sumsUrl = release.sha256SumsUrl
        if (!sumsUrl.isNullOrBlank()) {
            val sumsText = runCatching {
                val req = Request.Builder()
                    .url(sumsUrl)
                    .header("User-Agent", "SyncClipboard-Xposed")
                    .get()
                    .build()
                execute(req).use { resp ->
                    if (!resp.isSuccessful) throw IOException("SHA256SUMS.txt HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }.getOrNull()

            if (!sumsText.isNullOrBlank()) {
                val parsed = parseSha256Sums(sumsText, release.apkName)
                if (parsed != null) return parsed
            }
        }
        return release.assetSha256Hex?.takeIf { ProfileHashUtils.isValidSha256(it) }
            ?.uppercase(Locale.ROOT)
    }

    private fun resolveCacheDir(): File {
        return context.cacheDir ?: File(System.getProperty("java.io.tmpdir"), "scx_updates_cache")
    }

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }
    }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.github.com"
        const val DEFAULT_REPO_SLUG = "Scluzlep/syncclipboard-Xposed"
        private const val SHA256_SUMS_FILE = "SHA256SUMS.txt"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        private val TAG_VERSION_REGEX = Regex("""^v?(\d+)\.(\d+)(?:\.(\d+))?(?:[+-].*)?$""", RegexOption.IGNORE_CASE)
        private val SHA256_LINE_REGEX = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        fun parseReleaseVersion(tagName: String): Pair<String, Int>? {
            val trimmed = tagName.trim()
            val match = TAG_VERSION_REGEX.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            if (minor >= 1000 || patch >= 1000 || major > 2000) return null
            val versionCode = major * 1_000_000 + minor * 1_000 + patch + 1
            val versionName = trimmed.removePrefix("v").removePrefix("V")
            return versionName to versionCode
        }

        fun isNewerVersion(
            latestVersionCode: Int,
            latestVersionName: String,
            currentVersionCode: Int,
            currentVersionName: String
        ): Boolean {
            if (latestVersionCode != currentVersionCode) {
                return latestVersionCode > currentVersionCode
            }
            return ProfileHashUtils.isVersionAtLeast(latestVersionName, currentVersionName) &&
                latestVersionName.trim() != currentVersionName.trim()
        }

        fun parseSha256Sums(content: String, targetFileName: String): String? {
            for (line in content.lineSequence()) {
                val match = SHA256_LINE_REGEX.matchEntire(line) ?: continue
                val hex = match.groupValues[1]
                val fileToken = match.groupValues[2].trim()
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                if (fileToken == targetFileName && ProfileHashUtils.isValidSha256(hex)) {
                    return hex.uppercase(Locale.ROOT)
                }
            }
            return null
        }

        fun parseAssetDigestSha256(digest: String?): String? {
            if (digest.isNullOrBlank()) return null
            val trimmed = digest.trim()
            val rawHex = if (trimmed.startsWith("sha256:", ignoreCase = true)) {
                trimmed.substring(7).trim()
            } else {
                return null
            }
            return if (ProfileHashUtils.isValidSha256(rawHex)) {
                rawHex.uppercase(Locale.ROOT)
            } else {
                null
            }
        }

        private fun findSignedApkAsset(assets: JSONArray): JSONObject? {
            var fallback: JSONObject? = null
            for (i in 0 until assets.length()) {
                val obj = assets.optJSONObject(i) ?: continue
                val name = obj.optString("name", "")
                val url = obj.optString("browser_download_url", "")
                if (name.endsWith(".apk", ignoreCase = true) &&
                    !name.contains("unsigned", ignoreCase = true) &&
                    url.isNotBlank()
                ) {
                    if (name.startsWith("syncclipboard", ignoreCase = true)) {
                        return obj
                    }
                    if (fallback == null) fallback = obj
                }
            }
            return fallback
        }

        private fun findAssetUrlByName(assets: JSONArray, targetName: String): String? {
            for (i in 0 until assets.length()) {
                val obj = assets.optJSONObject(i) ?: continue
                val name = obj.optString("name", "")
                val url = obj.optString("browser_download_url", "").trim()
                if (name.equals(targetName, ignoreCase = true) && url.isNotBlank()) {
                    return url
                }
            }
            return null
        }
    }
}
