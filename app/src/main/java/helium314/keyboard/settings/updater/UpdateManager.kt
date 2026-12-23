// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val tagName: String,
    val versionName: String,
    val changelog: String,
    val downloadUrl: String,
    val apkSize: Long
)

object UpdateManager {
    private const val GITHUB_API_URL = "https://api.github.com/repos/lorvance/LorKeys/releases/latest"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun checkForUpdate(
        context: Context,
        isManual: Boolean = false,
        onResult: (UpdateInfo?) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val request = Request.Builder()
                    .url(GITHUB_API_URL)
                    .header("User-Agent", "LorKeys-App")
                    .header("Accept", "application/vnd.github.v3+json")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        withContext(Dispatchers.Main) {
                            if (isManual) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.update_error, "HTTP ${response.code}"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            onResult(null)
                        }
                        return@launch
                    }

                    val body = response.body?.string() ?: ""
                    val json = JSONObject(body)
                    val tagName = json.optString("tag_name", "")
                    val versionName = tagName.ifBlank { json.optString("name") }
                    val changelog = if (json.isNull("body")) "" else json.optString("body")

                    val assets = json.optJSONArray("assets")
                    var downloadUrl = ""
                    var apkSize = 0L

                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            val name = asset.optString("name", "")
                            val url = asset.optString("browser_download_url", "")
                            if (url.startsWith("https://") && name.endsWith(".apk", ignoreCase = true) &&
                                !name.contains("unsigned", ignoreCase = true)
                            ) {
                                downloadUrl = url
                                apkSize = asset.optLong("size", 0L)
                                break
                            }
                        }
                    }

                    val remoteClean = versionName.removePrefix("v").removePrefix("V").trim()
                    val currentClean = BuildConfig.VERSION_NAME.removePrefix("v").removePrefix("V").trim()

                    val isNewer = isVersionNewer(remoteClean, currentClean)

                    withContext(Dispatchers.Main) {
                        if (isNewer && downloadUrl.isNotEmpty()) {
                            onResult(
                                UpdateInfo(
                                    tagName = tagName,
                                    versionName = remoteClean,
                                    changelog = changelog,
                                    downloadUrl = downloadUrl,
                                    apkSize = apkSize
                                )
                            )
                        } else {
                            if (isManual) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.update_no_updates, BuildConfig.VERSION_NAME),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            onResult(null)
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isManual) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.update_error, e.localizedMessage ?: "Unknown error"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    onResult(null)
                }
            }
        }
    }

    fun isVersionNewer(remote: String, current: String): Boolean {
        try {
            val remoteParts = remote.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
            val currentParts = current.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(remoteParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (r > c) return true
                if (r < c) return false
            }
        } catch (_: Exception) {
        }
        return false
    }

    fun downloadApk(
        context: Context,
        url: String,
        expectedSize: Long,
        onProgress: (progress: Float, downloaded: Long, total: Long) -> Unit,
        onComplete: (File) -> Unit,
        onError: (Exception) -> Unit
    ): () -> Unit {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "LorKeys-App")
            .build()
        val call = httpClient.newCall(request)
        val job = CoroutineScope(Dispatchers.IO).launch {
            var partialApk: File? = null
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}")
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    val total = body.contentLength().takeIf { it >= 0 } ?: expectedSize
                    val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                    val apkFile = File.createTempFile("LorKeys_update_", ".apk", updatesDir)
                    partialApk = apkFile
                    var totalRead = 0L
                    var lastProgress = 0L
                    apkFile.outputStream().buffered().use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val bytesRead = input.read(buffer)
                                if (bytesRead == -1) break
                                output.write(buffer, 0, bytesRead)
                                totalRead += bytesRead
                                if (totalRead - lastProgress >= 256 * 1024) {
                                    lastProgress = totalRead
                                    withContext(Dispatchers.Main) {
                                        onProgress(if (total > 0) totalRead.toFloat() / total else 0f, totalRead, total)
                                    }
                                }
                            }
                        }
                    }
                    if (totalRead == 0L || (total > 0 && totalRead != total) ||
                        (expectedSize > 0 && totalRead != expectedSize)
                    ) {
                        throw IOException(context.getString(R.string.update_invalid_apk))
                    }
                    @Suppress("DEPRECATION")
                    val signatureFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        PackageManager.GET_SIGNING_CERTIFICATES
                    } else {
                        PackageManager.GET_SIGNATURES
                    }
                    val packageManager = context.packageManager
                    val archive = packageManager.getPackageArchiveInfo(apkFile.path, signatureFlags)
                    if (archive == null || archive.packageName != context.packageName ||
                        PackageInfoCompat.getLongVersionCode(archive) <= BuildConfig.VERSION_CODE
                    ) {
                        throw IOException(context.getString(R.string.update_invalid_apk))
                    }
                    val installed = packageManager.getPackageInfo(context.packageName, signatureFlags)
                    if (!hasCompatibleSignature(installed, archive)) {
                        throw IOException(context.getString(R.string.update_signature_mismatch))
                    }

                    withContext(Dispatchers.Main) {
                        partialApk = null
                        onComplete(apkFile)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e) }
            } finally {
                partialApk?.delete()
            }
        }

        return {
            job.cancel()
            call.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private fun hasCompatibleSignature(installed: PackageInfo, archive: PackageInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val current = installed.signingInfo ?: return false
            val incoming = archive.signingInfo ?: return false
            val signers = current.apkContentsSigners.toSet()
            if (signers.isEmpty()) return false
            return if (current.hasMultipleSigners() || incoming.hasMultipleSigners()) {
                signers == incoming.apkContentsSigners.toSet()
            } else {
                signers.all { incoming.signingCertificateHistory?.contains(it) == true }
            }
        }

        val signers = installed.signatures?.toSet() ?: return false
        return signers.isNotEmpty() && signers == archive.signatures?.toSet()
    }

    fun installApk(context: Context, apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                Toast.makeText(context, R.string.update_allow_install, Toast.LENGTH_LONG).show()
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                context,
                context.getString(R.string.update_install_error, e.localizedMessage.orEmpty()),
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
