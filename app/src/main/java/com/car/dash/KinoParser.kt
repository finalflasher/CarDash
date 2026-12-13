package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object KinoParser {
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun cleanMovieTitle(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\\"", "\"")
            .replace(Regex("\\.(mp4|mkv|mov|webm|avi)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[._]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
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

        // Collect all unique lh3 photo/video base URLs with their positions in HTML
        val lh3Regex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val seenUrls = LinkedHashSet<String>()
        val results = mutableListOf<MediaEntry>()

        // Match media items & search nearby window for filename/caption/description
        val fileTitleRegex = Regex("\"([^\"\\\\]{2,110}\\.(?:mp4|mkv|mov|webm|avi))\"", RegexOption.IGNORE_CASE)
        val captionRegex = Regex(",\"([A-Za-z0-9][A-Za-z0-9\\s\\-:,()&'._]{2,80})\",(?:null|\\d|\\[)")

        for (match in lh3Regex.findAll(html)) {
            val baseUrl = match.value
            if (!seenUrls.add(baseUrl)) continue

            // Look in a local window around this URL in the Google Photos JSON blob
            val start = (match.range.first - 250).coerceAtLeast(0)
            val end = (match.range.last + 1800).coerceAtMost(html.length)
            val window = html.substring(start, end)

            // 1. Check if there's a direct video-downloads URL in this item's window
            val directVideo = Regex("https://video-downloads\\.googleusercontent\\.com/[A-Za-z0-9_\\-=%&?/.]+")
                .find(window)?.value

            // 2. Try to find real movie filename (.mp4/.mkv) or caption in this item's window
            val fileTitle = fileTitleRegex.find(window)?.groupValues?.getOrNull(1)
            val captionTitle = captionRegex.findAll(window)
                .map { it.groupValues[1].trim() }
                .firstOrNull { cand ->
                    !cand.startsWith("http") &&
                        !cand.startsWith("AF1Qip") &&
                        !cand.startsWith("lh3.") &&
                        !cand.equals("video/mp4", true) &&
                        cand.any { it.isLetter() }
                }

            val finalTitle = when {
                !fileTitle.isNullOrBlank() -> cleanMovieTitle(fileTitle)
                !captionTitle.isNullOrBlank() -> cleanMovieTitle(captionTitle)
                else -> "Kino Movie #${results.size + 1}"
            }

            results.add(
                MediaEntry(
                    title = finalTitle,
                    subtitle = "Kino Cinema • Hindi Priority",
                    url = directVideo ?: "$baseUrl=m22",
                    sourceType = MediaSourceType.KINO
                )
            )
        }

        results
    }
}
