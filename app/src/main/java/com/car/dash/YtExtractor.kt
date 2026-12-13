package com.car.dash

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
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
        "https://api.piped.private.coffee"
    )

    @Volatile
    private var initialized = false
    @Volatile
    private var activeCookies = ""

    fun init(ctx: Context? = null) {
        if (ctx != null) activeCookies = AppConfig.getGoogleCookies(ctx)
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(object : Downloader() {
                override fun execute(req: NpReq): NpRes {
                    val cookieHeader = if (activeCookies.isNotBlank()) activeCookies
                    else "CONSENT=YES+cb.20210328-17-p0.en+FX+417"
                    val builder = Request.Builder()
                        .url(req.url())
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                        )
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cookie", cookieHeader)

                    req.headers().forEach { (key, values) ->
                        if (!key.equals("User-Agent", ignoreCase = true) && !key.equals("Cookie", ignoreCase = true)) {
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

    suspend fun search(ctx: Context, query: String, isMusic: Boolean): List<MediaEntry> = withContext(Dispatchers.IO) {
        init(ctx)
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
     * Direct Innertube API (ANDROID_VR / IOS) — bypasses "The page needs to be reloaded"
     * and works directly from device IP with optional Google login cookies.
     */
    private fun fetchViaInnertube(videoId: String, audioOnly: Boolean, cookies: String): String? {
        val clients = listOf(
            Triple("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            Triple("IOS", "19.45.4", "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)")
        )
        val mediaType = "application/json; charset=utf-8".toMediaType()
        for ((cName, cVer, ua) in clients) {
            try {
                val payload = JSONObject().apply {
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", cName)
                            put("clientVersion", cVer)
                            put("hl", "en")
                            put("gl", "IN")
                        })
                    })
                }
                val reqBuilder = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", ua)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(mediaType))
                if (cookies.isNotBlank()) reqBuilder.header("Cookie", cookies)

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val streaming = root.optJSONObject("streamingData") ?: return@use

                    if (audioOnly) {
                        val adaptive = streaming.optJSONArray("adaptiveFormats")
                        if (adaptive != null) {
                            var bestUrl = ""
                            var bestBr = -1
                            for (i in 0 until adaptive.length()) {
                                val f = adaptive.getJSONObject(i)
                                val mime = f.optString("mimeType", "")
                                val u = f.optString("url", "")
                                val br = f.optInt("bitrate", 0)
                                if (mime.startsWith("audio/") && u.isNotBlank() && br > bestBr) {
                                    bestBr = br
                                    bestUrl = u
                                }
                            }
                            if (bestUrl.isNotBlank()) return bestUrl
                        }
                    }

                    // Muxed formats (video + audio)
                    val formats = streaming.optJSONArray("formats")
                    if (formats != null && formats.length() > 0) {
                        var bestUrl = ""
                        var bestHeight = -1
                        for (i in 0 until formats.length()) {
                            val f = formats.getJSONObject(i)
                            val u = f.optString("url", "")
                            val h = f.optInt("height", 0)
                            if (u.isNotBlank() && h >= bestHeight) {
                                bestHeight = h
                                bestUrl = u
                            }
                        }
                        if (bestUrl.isNotBlank()) return bestUrl
                    }

                    val hls = streaming.optString("hlsManifestUrl", "")
                    if (hls.isNotBlank()) return hls
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    suspend fun getPlayableUrl(ctx: Context, ytUrl: String, audioOnly: Boolean): String? = withContext(Dispatchers.IO) {
        init(ctx)
        val cookies = AppConfig.getGoogleCookies(ctx)
        val videoId = extractVideoId(ytUrl)

        // 1. Innertube ANDROID_VR / IOS (fastest & most reliable)
        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(videoId, audioOnly, cookies)?.let { return@withContext it }
        }

        // 2. NewPipeExtractor fallback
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
        }

        // 3. Piped API fallback
        if (videoId.isNullOrBlank()) return@withContext null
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
                            var bestBr = -1
                            for (i in 0 until audioArr.length()) {
                                val s = audioArr.getJSONObject(i)
                                val br = s.optInt("bitrate", 0)
                                val u = s.optString("url", "")
                                if (u.isNotBlank() && br > bestBr) {
                                    bestBr = br
                                    bestUrl = u
                                }
                            }
                            if (bestUrl.isNotBlank()) return@withContext bestUrl
                        }
                    } else {
                        val videoArr = json.optJSONArray("videoStreams")
                        if (videoArr != null && videoArr.length() > 0) {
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
            }
        }
        null
    }
}
