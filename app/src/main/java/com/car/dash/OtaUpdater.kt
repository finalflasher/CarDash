package com.car.dash

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class ReleaseInfo(
    val version: String,
    val apkUrl: String,
    val notes: String
)

object OtaUpdater {
    private val downloading = AtomicBoolean(false)
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(false)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun checkLatest(): ReleaseInfo? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${AppConfig.GITHUB_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Vektor-Android")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                val tag = json.optString("tag_name", "").removePrefix("v")
                val notes = json.optString("body", "")
                val assets = json.optJSONArray("assets") ?: return@withContext null
                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "")
                        break
                    }
                }
                if (tag.isBlank() || !apkUrl.startsWith("https://")) return@withContext null
                ReleaseInfo(tag, apkUrl, notes)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    fun isNewer(remoteVersion: String, currentVersion: String = AppConfig.APP_VERSION): Boolean {
        val r = remoteVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val c = currentVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun isValidApkFile(ctx: Context, f: File, expectedVersion: String? = null): Boolean {
        if (!f.exists() || f.length() < 2_000_000L) return false
        return try {
            val info = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)
            if (info == null || info.packageName != ctx.packageName) return false
            if (!expectedVersion.isNullOrBlank() && expectedVersion != "latest") {
                val cleanExp = expectedVersion.removePrefix("v").trim()
                val cleanApk = info.versionName.orEmpty().removePrefix("v").trim()
                if (cleanApk.isNotBlank() && cleanApk != cleanExp) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getCachedApkIfValid(ctx: Context, version: String): File? {
        val f = File(ctx.cacheDir, "Vektor-update-$version.apk")
        if (!f.exists()) return null
        if (isValidApkFile(ctx, f, version)) return f
        runCatching { f.delete() }
        return null
    }

    suspend fun downloadApk(
        ctx: Context,
        apkUrl: String,
        version: String = "latest",
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        check(apkUrl.startsWith("https://")) { "Update URL must use HTTPS" }
        check(downloading.compareAndSet(false, true)) { "Download already in progress" }
        try {
        val outFile = File(ctx.cacheDir, "Vektor-update-$version.apk")
        val tmpFile = File(ctx.cacheDir, "Vektor-update-$version.apk.tmp")
        runCatching { tmpFile.delete() }

        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "Vektor-Android")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
            val body = resp.body ?: error("Empty download body")
            val total = body.contentLength()
            var downloaded = 0L
            body.byteStream().use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                    output.flush()
                }
            }
            if (total > 0L && downloaded < total) {
                runCatching { tmpFile.delete() }
                error("Incomplete download ($downloaded / $total bytes)")
            }
        }
        if (!isValidApkFile(ctx, tmpFile, version)) {
            runCatching { tmpFile.delete() }
            error("Downloaded APK failed integrity check — please retry")
        }
        runCatching { outFile.delete() }
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            runCatching { tmpFile.delete() }
        }
        outFile
        } finally {
            downloading.set(false)
        }
    }

    fun formatReleaseNotes(rawNotes: String, version: String): String {
        val cleaned = rawNotes
            .replace("\r\n", "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("## ") && !it.startsWith("# ") }
            .map { ln ->
                val stripped = ln
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .removePrefix("• ")
                    .replace("**", "")
                    .trim()
                "• $stripped"
            }
            .joinToString("\n")
        return if (cleaned.isNotBlank()) cleaned else "• Performance improvements, UI polish & bug fixes in v$version."
    }

    fun installApk(ctx: Context, apkFile: File) {
        if (!isValidApkFile(ctx, apkFile)) {
            runCatching { apkFile.delete() }
            throw IllegalStateException("Corrupted update APK removed — tap Update again")
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
