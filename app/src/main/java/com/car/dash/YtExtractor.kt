package com.car.dash

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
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
import java.security.MessageDigest

enum class MediaSourceType { YT_MUSIC, YOUTUBE, KINO }

data class MediaEntry(
    var title: String,
    val subtitle: String,
    val url: String,
    val sourceType: MediaSourceType,
    val thumbUrl: String = "",
    val baseMediaUrl: String = ""
)

/**
 * Resolved playable YouTube / YT Music stream carrying the EXACT matching User-Agent & headers
 * so ExoPlayer never receives HTTP 403 from googlevideo.com CDN.
 */
data class YtPlayableStream(
    val videoUrl: String,
    val audioUrl: String? = null, // When non-null, ExoPlayer uses MergingMediaSource (HD video + best audio)
    val userAgent: String = TurboNetwork.CHROME_DESKTOP_UA,
    val headers: Map<String, String> = emptyMap(),
    val isHls: Boolean = false
)

object YtExtractor {

    private data class InnertubeClient(
        val name: String,
        val id: String,
        val version: String,
        val userAgent: String,
        val androidSdkVersion: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val isEmbedded: Boolean = false
    )

    // Updated 2025/2026 Innertube clients that return direct playable streams without PO token stalls
    private val clients = listOf(
        InnertubeClient(
            name = "ANDROID_VR",
            id = "28",
            version = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            androidSdkVersion = 32,
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            osName = "Android",
            osVersion = "12L"
        ),
        InnertubeClient(
            name = "IOS",
            id = "5",
            version = "20.10.4",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82"
        ),
        InnertubeClient(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            id = "85",
            version = "2.0",
            userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 7.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 TV Safari/537.36",
            isEmbedded = true
        ),
        InnertubeClient(
            name = "ANDROID_CREATOR",
            id = "14",
            version = "24.47.100",
            userAgent = "com.google.android.apps.youtube.creator/24.47.100 (Linux; U; Android 14) gzip",
            androidSdkVersion = 34,
            osName = "Android",
            osVersion = "14"
        )
    )

    private val pipedInstances = listOf(
        "https://pipedapi.kavin.rocks",
        "https://api.piped.private.coffee",
        "https://pipedapi.adminforge.de"
    )

    @Volatile
    private var initialized = false
    @Volatile
    private var activeCookies = ""

    fun refreshCookies(ctx: Context) {
        activeCookies = AppConfig.getGoogleCookies(ctx)
    }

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

                    var hasUa = false
                    var hasLang = false
                    var hasCookie = false
                    req.headers().forEach { (key, values) ->
                        if (key.equals("User-Agent", ignoreCase = true)) hasUa = true
                        if (key.equals("Accept-Language", ignoreCase = true)) hasLang = true
                        if (key.equals("Cookie", ignoreCase = true)) hasCookie = true
                        values.forEach { builder.addHeader(key, it) }
                    }
                    if (!hasUa) builder.header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    if (!hasLang) builder.header("Accept-Language", "en-US,en;q=0.9")
                    if (!hasCookie && req.url().contains("youtube.com", ignoreCase = true)) {
                        builder.header("Cookie", cookieHeader)
                    }
                    if (req.httpMethod() == "POST") {
                        builder.post((req.dataToSend() ?: ByteArray(0)).toRequestBody())
                    }
                    TurboNetwork.playbackClient.newCall(builder.build()).execute().use { resp ->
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

    fun extractVideoId(ytUrl: String): String? {
        val regex = Regex("(?:v=|youtu\\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})")
        return regex.find(ytUrl)?.groupValues?.getOrNull(1)
    }

    /**
     * Generates YouTube's required SAPISIDHASH Authorization header when Google cookies are present
     * so authenticated Innertube playback works cleanly instead of returning LOGIN_REQUIRED.
     */
    private fun buildSapisidHash(cookies: String, origin: String = "https://www.youtube.com"): String? {
        val sapisid = Regex("(?:^|;\\s*)(?:SAPISID|__Secure-3PAPISID)=([^;]+)")
            .find(cookies)?.groupValues?.getOrNull(1)?.trim()
            ?: return null
        val ts = System.currentTimeMillis() / 1000L
        val raw = "$ts $sapisid $origin"
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${ts}_${hex}"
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
                val vid = extractVideoId(item.url).orEmpty()
                MediaEntry(
                    title = item.name ?: "Untitled",
                    subtitle = item.uploaderName ?: if (isMusic) "YT Music" else "YouTube",
                    url = item.url,
                    sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                    thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/hqdefault.jpg" else ""
                )
            }
    }

    private suspend fun fetchViaInnertube(
        videoId: String,
        audioOnly: Boolean,
        cookies: String,
        isMusicOrigin: Boolean
    ): YtPlayableStream? {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val origin = if (isMusicOrigin) "https://music.youtube.com" else "https://www.youtube.com"
        val authHeader = if (cookies.isNotBlank()) buildSapisidHash(cookies, origin) else null

        for (c in clients) {
            try {
                val clientJson = JSONObject().apply {
                    put("clientName", c.name)
                    put("clientVersion", c.version)
                    put("hl", "en")
                    put("gl", "IN")
                    c.androidSdkVersion?.let { put("androidSdkVersion", it) }
                    c.deviceMake?.let { put("deviceMake", it) }
                    c.deviceModel?.let { put("deviceModel", it) }
                    c.osName?.let { put("osName", it) }
                    c.osVersion?.let { put("osVersion", it) }
                }
                val payload = JSONObject().apply {
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                    put("context", JSONObject().apply {
                        put("client", clientJson)
                        if (c.isEmbedded) {
                            put("thirdParty", JSONObject().apply { put("embedUrl", "https://www.youtube.com/") })
                        }
                    })
                }
                val reqBuilder = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", c.userAgent)
                    .header("Content-Type", "application/json")
                    .header("X-YouTube-Client-Name", c.id)
                    .header("X-YouTube-Client-Version", c.version)
                    .header("Origin", origin)
                    .header("Referer", "$origin/watch?v=$videoId")
                    .post(payload.toString().toRequestBody(mediaType))

                // Only attach cookies on web/embedded clients or when SAPISIDHASH is valid
                if (cookies.isNotBlank() && authHeader != null && (c.isEmbedded || c.name == "ANDROID_CREATOR")) {
                    reqBuilder.header("Cookie", cookies)
                    reqBuilder.header("Authorization", authHeader)
                    reqBuilder.header("X-Origin", origin)
                }

                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, reqBuilder.build())
                respObj.use { resp ->
                    if (!resp.isSuccessful) return@use
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val status = root.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
                    if (status != "OK" && status.isNotBlank()) return@use
                    val streaming = root.optJSONObject("streamingData") ?: return@use

                    val streamHeaders = mapOf(
                        "User-Agent" to c.userAgent,
                        "Origin" to origin,
                        "Referer" to "$origin/"
                    )

                    // Extract best adaptive audio (prefer mp4a / m4a for universal hardware decoding on Android 9)
                    var bestAudioUrl = ""
                    var bestAudioScore = -1
                    var bestVideoUrl = ""
                    var bestVideoScore = -1
                    val adaptive = streaming.optJSONArray("adaptiveFormats")
                    if (adaptive != null) {
                        for (i in 0 until adaptive.length()) {
                            val f = adaptive.getJSONObject(i)
                            val mime = f.optString("mimeType", "")
                            val u = f.optString("url", "")
                            if (u.isBlank()) continue
                            val br = f.optInt("bitrate", 0)
                            if (mime.startsWith("audio/")) {
                                val bonus = if (mime.contains("mp4")) 500_000 else 0
                                val score = br + bonus
                                if (score > bestAudioScore) {
                                    bestAudioScore = score
                                    bestAudioUrl = u
                                }
                            } else if (!audioOnly && mime.startsWith("video/")) {
                                val h = f.optInt("height", 0)
                                // Target 720p H.264/MP4 for buttery-smooth decoding on 1280x720 headunit
                                if (h in 360..1080) {
                                    val h264Bonus = if (mime.contains("avc1") || mime.contains("mp4")) 1000 else 0
                                    val resScore = (if (h == 720) 900 else if (h == 1080) 800 else h) + h264Bonus
                                    if (resScore > bestVideoScore) {
                                        bestVideoScore = resScore
                                        bestVideoUrl = u
                                    }
                                }
                            }
                        }
                    }

                    if (audioOnly) {
                        if (bestAudioUrl.isNotBlank()) {
                            return YtPlayableStream(
                                videoUrl = bestAudioUrl,
                                userAgent = c.userAgent,
                                headers = streamHeaders
                            )
                        }
                    } else {
                        // Prefer 720p/1080p adaptive video + best audio via MergingMediaSource
                        if (bestVideoUrl.isNotBlank() && bestAudioUrl.isNotBlank()) {
                            return YtPlayableStream(
                                videoUrl = bestVideoUrl,
                                audioUrl = bestAudioUrl,
                                userAgent = c.userAgent,
                                headers = streamHeaders
                            )
                        }
                    }

                    // Muxed formats fallback
                    val formats = streaming.optJSONArray("formats")
                    if (formats != null && formats.length() > 0) {
                        var bestMuxUrl = ""
                        var bestH = -1
                        for (i in 0 until formats.length()) {
                            val f = formats.getJSONObject(i)
                            val u = f.optString("url", "")
                            val h = f.optInt("height", 0)
                            if (u.isNotBlank() && h >= bestH) {
                                bestH = h
                                bestMuxUrl = u
                            }
                        }
                        if (bestMuxUrl.isNotBlank()) {
                            return YtPlayableStream(
                                videoUrl = bestMuxUrl,
                                userAgent = c.userAgent,
                                headers = streamHeaders
                            )
                        }
                    }

                    // HLS manifest fallback (Media3 HLS is enabled!)
                    val hls = streaming.optString("hlsManifestUrl", "")
                    if (hls.isNotBlank()) {
                        return YtPlayableStream(
                            videoUrl = hls,
                            userAgent = c.userAgent,
                            headers = streamHeaders,
                            isHls = true
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private suspend fun fetchViaPiped(videoId: String, audioOnly: Boolean): YtPlayableStream? {
        val blocks = pipedInstances.map { base ->
            suspend {
                val req = Request.Builder()
                    .url("$base/streams/$videoId")
                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val audioArr = json.optJSONArray("audioStreams")
                    var bestAudio = ""
                    var bestBr = -1
                    if (audioArr != null) {
                        for (i in 0 until audioArr.length()) {
                            val a = audioArr.getJSONObject(i)
                            val u = a.optString("url")
                            val br = a.optInt("bitrate", 0)
                            if (u.isNotBlank() && br > bestBr) {
                                bestBr = br
                                bestAudio = u
                            }
                        }
                    }
                    if (audioOnly && bestAudio.isNotBlank()) {
                        return@use YtPlayableStream(videoUrl = bestAudio)
                    }
                    val hls = json.optString("hls", "")
                    if (hls.isNotBlank()) {
                        return@use YtPlayableStream(videoUrl = hls, isHls = true)
                    }
                    val videoArr = json.optJSONArray("videoStreams")
                    if (videoArr != null) {
                        for (i in 0 until videoArr.length()) {
                            val v = videoArr.getJSONObject(i)
                            val u = v.optString("url")
                            val videoOnly = v.optBoolean("videoOnly", false)
                            if (u.isNotBlank() && !videoOnly) {
                                return@use YtPlayableStream(videoUrl = u)
                            }
                        }
                    }
                    null
                }
            }
        }
        return TurboNetwork.raceFirstNonNull(*blocks.toTypedArray())
    }

    suspend fun getPlayableStream(
        ctx: Context,
        ytUrl: String,
        audioOnly: Boolean
    ): YtPlayableStream? = withContext(Dispatchers.IO) {
        init(ctx)
        val cookies = AppConfig.getGoogleCookies(ctx)
        val videoId = extractVideoId(ytUrl)

        // Step 1: Fast direct Innertube clients (ANDROID_VR, IOS, TVHTML5, ANDROID_CREATOR)
        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(videoId, audioOnly, cookies, isMusicOrigin = audioOnly)?.let {
                return@withContext it
            }
        }

        // Step 2: Updated NewPipeExtractor v0.26.1 (handles 2026 n-sig & JS deciphering!)
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val bestAudio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }
                ?.content

            if (audioOnly) {
                if (!bestAudio.isNullOrBlank()) {
                    return@withContext YtPlayableStream(videoUrl = bestAudio)
                }
            } else {
                fun streamHeight(vs: org.schabi.newpipe.extractor.stream.VideoStream): Int {
                    if (vs.height > 0) return vs.height
                    return vs.resolution?.filter(Char::isDigit)?.toIntOrNull() ?: 0
                }
                val bestVideoOnly = info.videoOnlyStreams
                    .filter { !it.content.isNullOrBlank() && streamHeight(it) in 360..1080 }
                    .sortedByDescending {
                        val h = streamHeight(it)
                        val pref = if (h == 720) 1000 else if (h == 1080) 900 else h
                        pref + if (it.format?.mimeType?.contains("mp4") == true) 200 else 0
                    }
                    .firstOrNull()?.content
                if (!bestVideoOnly.isNullOrBlank() && !bestAudio.isNullOrBlank()) {
                    return@withContext YtPlayableStream(videoUrl = bestVideoOnly, audioUrl = bestAudio)
                }

                val muxed = info.videoStreams
                    .filter { !it.content.isNullOrBlank() }
                    .firstOrNull { it.resolution in listOf("720p", "480p", "360p") }?.content
                    ?: info.videoStreams.firstOrNull { !it.content.isNullOrBlank() }?.content
                if (!muxed.isNullOrBlank()) {
                    return@withContext YtPlayableStream(videoUrl = muxed)
                }
            }
        } catch (_: Exception) {
        }

        // Step 3: Parallel Piped API fallback (cancels slow/dead instances immediately)
        if (!videoId.isNullOrBlank()) {
            fetchViaPiped(videoId, audioOnly)?.let { return@withContext it }
        }

        null
    }
}
