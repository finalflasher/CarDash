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

data class ReleaseInfo(
    val version: String,
    val apkUrl: String,
    val notes: String
)

object OtaUpdater {
    private val client = OkHttpClient.Builder().followRedirects(true).build()

    suspend fun checkLatest(): ReleaseInfo? = withContext(Dispatchers.IO) {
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
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    break
                }
            }
            if (tag.isBlank() || apkUrl.isBlank()) return@withContext null
            ReleaseInfo(tag, apkUrl, notes)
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

    fun getCachedApkIfValid(ctx: Context, version: String): File? {
        val f = File(ctx.cacheDir, "Vektor-update-$version.apk")
        return if (f.exists() && f.length() > 1_000_000L) f else null
    }

    suspend fun downloadApk(
        ctx: Context,
        apkUrl: String,
        version: String = "latest",
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val outFile = File(ctx.cacheDir, "Vektor-update-$version.apk")
        val req = Request.Builder().url(apkUrl).build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body ?: error("Empty download body")
            val total = body.contentLength().coerceAtLeast(1L)
            var downloaded = 0L
            body.byteStream().use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        outFile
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
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
