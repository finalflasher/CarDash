package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

object KinoParser {
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun cleanMovieTitle(raw: String): String {
        val decoded = try { URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { raw }
        return decoded
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\\"", "\"")
            .replace(Regex("\\.(mp4|mkv|mov|webm|avi)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[._]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Fetches the real filename from Content-Disposition header (Google Photos returns exact uploaded filename).
     */
    private fun fetchFilenameViaHead(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                val cd = resp.header("Content-Disposition").orEmpty()
                val m1 = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
                val m2 = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
                val raw = m1?.groupValues?.getOrNull(1) ?: m2?.groupValues?.getOrNull(1)
                if (!raw.isNullOrBlank()) cleanMovieTitle(raw) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun loadFromLink(inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
        val clean = inputUrl.trim()
        if (clean.endsWith(".mpd", true) || clean.endsWith(".mp4", true) || clean.endsWith(".mkv", true)) {
            val name = cleanMovieTitle(clean.substringAfterLast("/").ifBlank { "Kino Stream" })
            return@withContext listOf(
                MediaEntry(
                    title = name,
                    subtitle = "Direct / DASH • Hindi Priority",
                    url = clean,
                    sourceType = MediaSourceType.KINO
                )
            )
        }

        val req = Request.Builder()
            .url(clean)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
            .build()

        val html = client.newCall(req).execute().use { it.body?.string().orEmpty() }

        val lh3Regex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val seenUrls = LinkedHashSet<String>()
        val results = mutableListOf<MediaEntry>()

        val fileTitleRegex = Regex("\"([^\"\\\\]{2,110}\\.(?:mp4|mkv|mov|webm|avi))\"", RegexOption.IGNORE_CASE)

        for (match in lh3Regex.findAll(html)) {
            val baseUrl = match.value
            if (!seenUrls.add(baseUrl)) continue

            val start = (match.range.first - 300).coerceAtLeast(0)
            val end = (match.range.last + 2200).coerceAtMost(html.length)
            val window = html.substring(start, end)

            val directVideo = Regex("https://video-downloads\\.googleusercontent\\.com/[A-Za-z0-9_\\-=%&?/.]+")
                .find(window)?.value

            val playUrl = directVideo ?: "$baseUrl=m22"

            // 1. Check inline filename in HTML window
            var title = fileTitleRegex.find(window)?.groupValues?.getOrNull(1)?.let { cleanMovieTitle(it) }

            // 2. Fallback: HTTP HEAD Content-Disposition on the actual stream/download URL
            if (title.isNullOrBlank()) {
                title = fetchFilenameViaHead(directVideo ?: "$baseUrl=dv")
            }

            results.add(
                MediaEntry(
                    title = title?.takeIf { it.isNotBlank() } ?: "Kino Movie #${results.size + 1}",
                    subtitle = "Kino Cinema • Hindi Priority",
                    url = playUrl,
                    sourceType = MediaSourceType.KINO
                )
            )
        }

        results
    }
}
