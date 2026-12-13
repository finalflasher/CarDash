package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object KinoParser {
    private val client = OkHttpClient.Builder().followRedirects(true).build()

    /**
     * Parses a Google Photos shared album link (or direct DASH .mpd / .mp4 URL)
     * into playable Kino entries.
     */
    suspend fun loadFromLink(inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
        val clean = inputUrl.trim()
        if (clean.endsWith(".mpd", true) || clean.endsWith(".mp4", true) || clean.endsWith(".mkv", true)) {
            return@withContext listOf(
                MediaEntry(
                    title = clean.substringAfterLast("/").ifBlank { "Kino Stream" },
                    subtitle = "DASH / Direct • Hindi Priority",
                    url = clean
                )
            )
        }

        val req = Request.Builder()
            .url(clean)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36")
            .build()

        val html = client.newCall(req).execute().use { it.body?.string().orEmpty() }
        val baseRegex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val urls = baseRegex.findAll(html).map { it.value }.distinct().take(20).toList()

        if (urls.isEmpty()) {
            return@withContext defaultDemoItems()
        }

        urls.mapIndexed { idx, base ->
            MediaEntry(
                title = "Kino Video #${idx + 1}",
                subtitle = "Google Photos • DASH / HD",
                url = "$base=m22"
            )
        }
    }

    fun defaultDemoItems(): List<MediaEntry> = listOf(
        MediaEntry(
            title = "Big Buck Bunny (DASH Demo)",
            subtitle = "Kino DASH • Multi-Audio",
            url = "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"
        ),
        MediaEntry(
            title = "Sintel Trailer (DASH Demo)",
            subtitle = "Kino DASH • 1080p",
            url = "https://bitmovin-a.akamaihd.net/content/sintel/sintel.mpd"
        )
    )
}
