package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpReq
import org.schabi.newpipe.extractor.downloader.Response as NpRes
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit

enum class MediaSourceType { YT_MUSIC, YOUTUBE, KINO }

data class MediaEntry(
    val title: String,
    val subtitle: String,
    val url: String,
    val sourceType: MediaSourceType
)

object YtExtractor {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val pipedInstances = listOf(
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.adminforge.de",
        "https://api.piped.private.coffee",
        "https://pipedapi.darkness.services"
    )

    @Volatile
    private var initialized = false

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(object : Downloader() {
                override fun execute(req: NpReq): NpRes {
                    val builder = Request.Builder()
                        .url(req.url())
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                        )
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+417")

                    req.headers().forEach { (key, values) ->
                        if (!key.equals("User-Agent", ignoreCase = true)) {
                            values.forEach { builder.addHeader(key, it) }
                        }
                    }
                    if (req.httpMethod() == "POST") {
                        builder.post((req.dataToSend() ?: ByteArray(0)).toRequestBody())
                    }
                    client.newCall(builder.build()).execute().use { resp ->
                        return NpRes(
                            resp.code,
                            resp.message,
                            resp.headers.toMultimap(),
                            resp.body?.string() ?: "",
                            resp.request.url.toString()
                        )
                    }
                }
            })
            initialized = true
        }
    }

    suspend fun search(query: String, isMusic: Boolean): List<MediaEntry> = withContext(Dispatchers.IO) {
        init()
        val filter = if (isMusic) listOf("music_songs") else listOf("videos")
        val extractor = ServiceList.YouTube.getSearchExtractor(query, filter, "")
        extractor.fetchPage()
        extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .take(15)
            .map { item ->
                MediaEntry(
                    title = item.name ?: "Untitled",
                    subtitle = item.uploaderName ?: if (isMusic) "YT Music" else "YouTube",
                    url = item.url,
                    sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
                )
            }
    }

    private fun extractVideoId(ytUrl: String): String? {
        val regex = Regex("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})")
        return regex.find(ytUrl)?.groupValues?.getOrNull(1)
    }

    /**
     * Tries NewPipeExtractor first; if YouTube returns "The page needs to be reloaded.",
     * automatically falls back to Piped API instances so playback never breaks.
     */
    suspend fun getPlayableUrl(ytUrl: String, audioOnly: Boolean): String? = withContext(Dispatchers.IO) {
        init()
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val url = if (audioOnly) {
                info.audioStreams.maxByOrNull { it.averageBitrate }?.content
            } else {
                info.videoStreams.firstOrNull { it.resolution in listOf("720p", "480p", "360p") }?.content
                    ?: info.videoStreams.firstOrNull()?.content
            }
            if (!url.isNullOrBlank()) return@withContext url
        } catch (_: Exception) {
            // Fall through to Piped API fallback
        }

        val videoId = extractVideoId(ytUrl) ?: return@withContext null
        for (base in pipedInstances) {
            try {
                val req = Request.Builder()
                    .url("$base/streams/$videoId")
                    .header("User-Agent", "CarDash-Android/${AppConfig.APP_VERSION}")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val json = JSONObject(resp.body?.string().orEmpty())
                    if (audioOnly) {
                        val audioArr = json.optJSONArray("audioStreams")
                        if (audioArr != null && audioArr.length() > 0) {
                            var bestUrl = ""
                            var bestBitrate = -1
                            for (i in 0 until audioArr.length()) {
                                val s = audioArr.getJSONObject(i)
                                val br = s.optInt("bitrate", 0)
                                val u = s.optString("url", "")
                                if (u.isNotBlank() && br > bestBitrate) {
                                    bestBitrate = br
                                    bestUrl = u
                                }
                            }
                            if (bestUrl.isNotBlank()) return@withContext bestUrl
                        }
                    } else {
                        val videoArr = json.optJSONArray("videoStreams")
                        if (videoArr != null && videoArr.length() > 0) {
                            // Prefer muxed (videoOnly == false) 720p/480p/360p
                            for (pref in listOf("720p", "480p", "360p")) {
                                for (i in 0 until videoArr.length()) {
                                    val s = videoArr.getJSONObject(i)
                                    if (!s.optBoolean("videoOnly", true) && s.optString("quality") == pref) {
                                        val u = s.optString("url", "")
                                        if (u.isNotBlank()) return@withContext u
                                    }
                                }
                            }
                            // Any muxed stream
                            for (i in 0 until videoArr.length()) {
                                val s = videoArr.getJSONObject(i)
                                if (!s.optBoolean("videoOnly", true)) {
                                    val u = s.optString("url", "")
                                    if (u.isNotBlank()) return@withContext u
                                }
                            }
                        }
                        val hls = json.optString("hls", "")
                        if (hls.isNotBlank()) return@withContext hls
                    }
                }
            } catch (_: Exception) {
                // Try next Piped instance
            }
        }
        null
    }
}
