package com.music.bitchord.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.music.bitchord.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentVersion: String) : UpdateState
    data class Available(val release: UpdateReleaseInfo) : UpdateState
    data class Downloading(
        val release: UpdateReleaseInfo,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState
    data class ReadyToInstall(val release: UpdateReleaseInfo, val apkFile: File) : UpdateState
    data class Error(val message: String, val release: UpdateReleaseInfo? = null) : UpdateState
}

object AppUpdater {
    private const val REPO_LATEST_RELEASE_URL =
        "https://api.github.com/repos/UjjalMallik/UMtify/releases/latest"
    private const val REPO_WEB_LATEST_URL =
        "https://github.com/UjjalMallik/UMtify/releases/latest"
    private const val REPO_WEB_EXPANDED_ASSETS_URL =
        "https://github.com/UjjalMallik/UMtify/releases/expanded_assets/"
    private const val USER_AGENT = "UMtify-Android/${BuildConfig.VERSION_NAME}"
    private const val PREFS_NAME = "umtify_updater_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_PENDING_VERSION = "pending_update_version"
    private const val CHECK_COOLDOWN_MS = 6 * 60 * 60 * 1000L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    fun isOriginOsFlavor(): Boolean =
        BuildConfig.FLAVOR.contains("originos", ignoreCase = true)

    fun currentFlavorLabel(): String =
        if (isOriginOsFlavor()) "originos" else "prod"

    fun dismiss() {
        _state.value = UpdateState.Idle
    }

    /**
     * Deletes any cached update APKs/temp files when the app has updated past
     * (or to) the recorded pending version, or when no download/install is active.
     */
    fun cleanupOldUpdatesIfInstalled(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pendingVersion = prefs.getString(KEY_PENDING_VERSION, null)
        val currentState = _state.value

        val isUpdateInProgress = currentState is UpdateState.Downloading ||
            currentState is UpdateState.ReadyToInstall

        val shouldClean = when {
            pendingVersion != null && !isRemoteNewer(pendingVersion, BuildConfig.VERSION_NAME) -> true
            !isUpdateInProgress -> true
            else -> false
        }

        if (shouldClean) {
            val updatesDir = File(context.cacheDir, "updates")
            if (updatesDir.exists()) {
                updatesDir.listFiles()?.forEach { file ->
                    runCatching { file.delete() }
                }
            }
            if (pendingVersion != null && !isRemoteNewer(pendingVersion, BuildConfig.VERSION_NAME)) {
                prefs.edit().remove(KEY_PENDING_VERSION).apply()
            }
        }
    }

    suspend fun checkForUpdates(context: Context, manual: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual) {
            val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
            if (now - lastCheck < CHECK_COOLDOWN_MS) {
                return
            }
        }

        if (manual) {
            _state.value = UpdateState.Checking
        }

        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(REPO_LATEST_RELEASE_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", USER_AGENT)
                    .build()

                val response = client.newCall(request).execute()
                response.use { res ->
                    if (res.code == 403 || res.code == 429) {
                        checkViaWebFallback(prefs, manual)
                        return@withContext
                    }
                    if (!res.isSuccessful) {
                        if (manual) {
                            _state.value = UpdateState.Error("GitHub API returned HTTP ${res.code}")
                        }
                        return@withContext
                    }
                    val bodyStr = res.body?.string().orEmpty()
                    if (bodyStr.isBlank()) {
                        if (manual) {
                            _state.value = UpdateState.Error("Empty response from GitHub Releases")
                        }
                        return@withContext
                    }

                    prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()

                    val json = JSONObject(bodyStr)
                    val tagName = json.optString("tag_name").ifBlank { json.optString("name") }
                    val remoteVersion = tagName.trim().removePrefix("v").removePrefix("V")
                    val releaseNotes = json.optString("body").ifBlank { "No release notes provided." }

                    if (remoteVersion.isBlank() || !isRemoteNewer(remoteVersion, BuildConfig.VERSION_NAME)) {
                        _state.value = if (manual) {
                            UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                        } else {
                            UpdateState.Idle
                        }
                        return@withContext
                    }

                    val assets = json.optJSONArray("assets") ?: JSONArray()
                    val matchedAsset = findFlavorApkAsset(assets, isOriginOsFlavor())
                    if (matchedAsset == null) {
                        _state.value = if (manual) {
                            UpdateState.Error(
                                "Update $remoteVersion is available, but no ${currentFlavorLabel()} APK is published yet."
                            )
                        } else {
                            UpdateState.Idle
                        }
                        return@withContext
                    }

                    val apkName = matchedAsset.optString("name")
                    val apkUrl = matchedAsset.optString("browser_download_url")
                    val apkSize = matchedAsset.optLong("size", 0L)
                    val expectedSha256 = extractSha256(matchedAsset, releaseNotes, apkName)
                    // The hash is required, not optional: without one the
                    // downloaded APK cannot be verified, and offering it
                    // for install anyway made verification decorative.
                    if (!isValidSha256(expectedSha256)) {
                        _state.value = if (manual) {
                            UpdateState.Error(
                                "Update $remoteVersion has no SHA-256 checksum to verify against, so it cannot be installed from here."
                            )
                        } else {
                            UpdateState.Idle
                        }
                        return@withContext
                    }

                    _state.value = UpdateState.Available(
                        UpdateReleaseInfo(
                            versionName = remoteVersion,
                            tagName = tagName,
                            releaseNotes = releaseNotes,
                            apkUrl = apkUrl,
                            apkName = apkName,
                            apkSizeBytes = apkSize,
                            expectedSha256 = expectedSha256,
                        )
                    )
                }
            } catch (e: Exception) {
                if (manual) {
                    _state.value = UpdateState.Error(e.message ?: "Failed to check for updates")
                }
            }
        }
    }

    private fun checkViaWebFallback(
        prefs: android.content.SharedPreferences,
        manual: Boolean,
    ) {
        val latestReq = Request.Builder()
            .url(REPO_WEB_LATEST_URL)
            .header("User-Agent", USER_AGENT)
            .build()
        val tagName = client.newCall(latestReq).execute().use { res ->
            if (!res.isSuccessful) {
                if (manual) {
                    _state.value = UpdateState.Error("GitHub Releases returned HTTP ${res.code}")
                }
                return
            }
            val finalUrl = res.request.url.toString()
            if (!finalUrl.contains("/releases/tag/")) {
                if (manual) {
                    _state.value = UpdateState.Error("Could not resolve latest release tag")
                }
                return
            }
            finalUrl.substringAfterLast("/releases/tag/")
                .substringBefore("?")
                .substringBefore("#")
                .trim()
        }

        prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()

        val remoteVersion = tagName.removePrefix("v").removePrefix("V")
        if (remoteVersion.isBlank() || !isRemoteNewer(remoteVersion, BuildConfig.VERSION_NAME)) {
            _state.value = if (manual) {
                UpdateState.UpToDate(BuildConfig.VERSION_NAME)
            } else {
                UpdateState.Idle
            }
            return
        }

        val assetsReq = Request.Builder()
            .url("$REPO_WEB_EXPANDED_ASSETS_URL$tagName")
            .header("User-Agent", USER_AGENT)
            .build()
        val assetsHtml = client.newCall(assetsReq).execute().use { res ->
            if (!res.isSuccessful) {
                if (manual) {
                    _state.value = UpdateState.Error("Failed to fetch release assets (HTTP ${res.code})")
                }
                return
            }
            res.body?.string().orEmpty()
        }

        val apkRegex = Regex("""/UjjalMallik/UMtify/releases/download/[^"'\s<>]+\.apk""")
        val apkPaths = apkRegex.findAll(assetsHtml).map { it.value }.distinct().toList()
        val wantOriginOs = isOriginOsFlavor()
        val matchedPath = apkPaths.firstOrNull { path ->
            val lower = path.lowercase()
            val isOriginAsset = lower.contains("originos") || lower.contains("vivo") || lower.contains("iqoo")
            if (wantOriginOs) isOriginAsset else !isOriginAsset
        }

        if (matchedPath == null) {
            _state.value = if (manual) {
                UpdateState.Error(
                    "Update $remoteVersion is available, but no ${currentFlavorLabel()} APK is published yet."
                )
            } else {
                UpdateState.Idle
            }
            return
        }

        val apkName = matchedPath.substringAfterLast("/")
        val apkUrl = "https://github.com$matchedPath"
        val shaMatch = Regex("""sha256:([0-9a-fA-F]{64})""").find(
            assetsHtml.substringAfter(apkName, "")
        )
        val expectedSha256 = shaMatch?.groupValues?.getOrNull(1)?.lowercase()
        if (!isValidSha256(expectedSha256)) {
            if (manual) {
                _state.value = UpdateState.Error(
                    "Update $remoteVersion has no SHA-256 checksum to verify against, so it cannot be installed from here."
                )
            } else {
                _state.value = UpdateState.Idle
            }
            return
        }

        _state.value = UpdateState.Available(
            UpdateReleaseInfo(
                versionName = remoteVersion,
                tagName = tagName,
                releaseNotes = "Update $remoteVersion is available.",
                apkUrl = apkUrl,
                apkName = apkName,
                apkSizeBytes = 0L,
                expectedSha256 = expectedSha256,
            )
        )
    }

    suspend fun downloadUpdate(context: Context, release: UpdateReleaseInfo) {
        // Defence in depth: even a release object built by another path
        // never downloads without a checksum to verify it against.
        if (!isValidSha256(release.expectedSha256)) {
            _state.value = UpdateState.Error(
                "This update has no SHA-256 checksum to verify against, so it cannot be installed from here.",
                release,
            )
            return
        }
        withContext(Dispatchers.IO) {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val tempFile = File(updatesDir, "umtify-update-${currentFlavorLabel()}.apk.tmp")
            val finalFile = File(updatesDir, "umtify-update-${currentFlavorLabel()}.apk")

            runCatching { tempFile.delete() }
            runCatching { finalFile.delete() }

            _state.value = UpdateState.Downloading(release, 0, 0L, release.apkSizeBytes)

            try {
                val request = Request.Builder()
                    .url(release.apkUrl)
                    .header("Accept", "application/octet-stream")
                    .header("User-Agent", "UMtify/${BuildConfig.VERSION_NAME} (${currentFlavorLabel()})")
                    .build()

                val response = client.newCall(request).execute()
                response.use { res ->
                    if (!res.isSuccessful) {
                        _state.value = UpdateState.Error("Download failed (HTTP ${res.code})", release)
                        return@withContext
                    }
                    val body = res.body ?: run {
                        _state.value = UpdateState.Error("Empty download body", release)
                        return@withContext
                    }

                    val totalBytes = body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes
                    var downloadedBytes = 0L
                    var lastReportedPercent = -1

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                val percent = if (totalBytes > 0) {
                                    ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                } else {
                                    0
                                }
                                if (percent != lastReportedPercent) {
                                    lastReportedPercent = percent
                                    _state.value = UpdateState.Downloading(
                                        release = release,
                                        progressPercent = percent,
                                        downloadedBytes = downloadedBytes,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (release.apkSizeBytes > 0 && downloadedBytes != release.apkSizeBytes) {
                        tempFile.delete()
                        _state.value = UpdateState.Error(
                            "Downloaded APK size does not match the release.",
                            release,
                        )
                        return@withContext
                    }
                    // Verify the temp file before it becomes the
                    // installable final file: an unverified APK must
                    // never sit at the path the installer is handed.
                    val expectedHash = release.expectedSha256.orEmpty()
                    val actualHash = computeSha256(tempFile)
                    if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                        tempFile.delete()
                        _state.value = UpdateState.Error(
                            "Downloaded APK failed SHA-256 verification.",
                            release,
                        )
                        return@withContext
                    }
                    if (!tempFile.renameTo(finalFile)) {
                        tempFile.copyTo(finalFile, overwrite = true)
                        tempFile.delete()
                    }

                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_PENDING_VERSION, release.versionName)
                        .apply()

                    _state.value = UpdateState.ReadyToInstall(release, finalFile)
                }
            } catch (e: Exception) {
                runCatching { tempFile.delete() }
                runCatching { finalFile.delete() }
                _state.value = UpdateState.Error(e.message ?: "Download failed", release)
            }
        }
    }

    /**
     * Launches the Android Package Installer for [apkFile] via FileProvider.
     * Returns false if the user must first grant "Install unknown apps" permission.
     */
    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    private fun findFlavorApkAsset(assets: JSONArray, isOriginOs: Boolean): JSONObject? {
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val isOriginOsAsset = isOriginOsApkName(name)
            if (isOriginOs && isOriginOsAsset) return asset
            if (!isOriginOs && !isOriginOsAsset) return asset
        }
        return null
    }

    private fun isOriginOsApkName(name: String): Boolean =
        name.contains("originos", ignoreCase = true) ||
            name.contains("vivo", ignoreCase = true) ||
            name.contains("iqoo", ignoreCase = true)

    private fun extractSha256(asset: JSONObject, releaseNotes: String, apkName: String): String? {
        val digest = asset.optString("digest")
        if (digest.startsWith("sha256:", ignoreCase = true)) {
            val hex = digest.substringAfter(":").trim()
            if (isValidSha256(hex)) return hex.lowercase()
        }
        val shaRegex = Regex("""(?i)\b([a-f0-9]{64})\b""")
        val lineWithApk = releaseNotes.lines().firstOrNull { line ->
            line.contains(apkName, ignoreCase = true) && shaRegex.containsMatchIn(line)
        }
        if (lineWithApk != null) {
            return shaRegex.find(lineWithApk)?.groupValues?.getOrNull(1)
        }
        return null
    }

    /** A full 64-hex-digit SHA-256, nothing shorter or non-hex. */
    internal fun isValidSha256(value: String?): Boolean =
        value != null && value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isRemoteNewer(remote: String, current: String): Boolean {
        val remoteParts = parseVersionParts(remote)
        val currentParts = parseVersionParts(current)
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> =
        version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .substringBefore("+")
            .split(".")
            .map { part -> part.filter { it.isDigit() }.toIntOrNull() ?: 0 }
}
