package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object KinoParser {
    private val client = OkHttpClient.Builder().followRedirects(true).build()

    suspend fun loadFromLink(inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
        val clean = inputUrl.trim()
        if (clean.endsWith(".mpd", true) || clean.endsWith(".mp4", true) || clean.endsWith(".mkv", true)) {
            return@withContext listOf(
                MediaEntry(
                    title = clean.substringAfterLast("/").ifBlank { "Kino Stream" },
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
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
            )
            .build()

        val html = client.newCall(req).execute().use { it.body?.string().orEmpty() }

        // Extract direct video-downloads URLs if present in album data
        val videoDownloadRegex = Regex("https://video-downloads\\.googleusercontent\\.com/[A-Za-z0-9_\\-=%&?/.]+")
        val directVideos = videoDownloadRegex.findAll(html).map { it.value }.distinct().toList()

        // Extract lh3 base URLs from shared album
        val lh3Regex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val lh3Urls = lh3Regex.findAll(html).map { it.value }.distinct().toList()

        // Try extracting filenames (e.g., .mp4/.mkv) as friendly titles
        val titleRegex = Regex("\"([^\"]{3,90}\\.(?:mp4|mkv|mov|webm))\"", RegexOption.IGNORE_CASE)
        val titles = titleRegex.findAll(html).map {
            it.groupValues[1].substringBeforeLast(".")
        }.distinct().toList()

        if (directVideos.isNotEmpty()) {
            return@withContext directVideos.mapIndexed { idx, vUrl ->
                MediaEntry(
                    title = titles.getOrElse(idx) { "Kino Movie #${idx + 1}" },
                    subtitle = "Kino Album • HD Stream",
                    url = vUrl,
                    sourceType = MediaSourceType.KINO
                )
            }
        }

        if (lh3Urls.isNotEmpty()) {
            return@withContext lh3Urls.mapIndexed { idx, base ->
                MediaEntry(
                    title = titles.getOrElse(idx) { "Kino Movie #${idx + 1}" },
                    subtitle = "Kino Google Photos • HD",
                    url = "$base=m22",
                    sourceType = MediaSourceType.KINO
                )
            }
        }

        emptyList()
    }
}
