package com.car.dash

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpReq
import org.schabi.newpipe.extractor.downloader.Response as NpRes
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.URLEncoder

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
 * 100% Pre-Flight Verified Native ExoPlayer Stream descriptor.
 * Every returned stream has passed a fast HTTP 200/206 probe with its exact User-Agent
 * so ExoPlayer never hits HTTP 403 (ERROR_CODE_IO_BAD_HTTP_STATUS)!
 */
data class YtPlayableStream(
    val videoUrl: String,
    val audioUrl: String? = null,
    val userAgent: String = TurboNetwork.CHROME_DESKTOP_UA,
    val headers: Map<String, String> = emptyMap(),
    val isHls: Boolean = false
)

object YtExtractor {

    private const val UA_ANDROID_VR_165 =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_ANDROID_VR_143 =
        "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 10; Quest Build/QP1A.190711.020) gzip"
    private const val UA_IOS =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val UA_ANDROID_MUSIC =
        "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip"
    private const val UA_ANDROID_CREATOR =
        "com.google.android.apps.youtube.creator/24.47.100 (Linux; U; Android 14) gzip"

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
        val musicOnly: Boolean = false,
        val preferHlsFirst: Boolean = false
    )

    private val clients = listOf(
        InnertubeClient(
            name = "ANDROID_VR", id = "28", version = "1.65.10", userAgent = UA_ANDROID_VR_165,
            androidSdkVersion = 32, deviceMake = "Oculus", deviceModel = "Quest 3", osName = "Android", osVersion = "12L"
        ),
        InnertubeClient(
            name = "ANDROID_VR", id = "28", version = "1.43.32", userAgent = UA_ANDROID_VR_143,
            androidSdkVersion = 29, deviceMake = "Oculus", deviceModel = "Quest", osName = "Android", osVersion = "10"
        ),
        // IOS HLS manifest works cleanly without PO Token even on music/VEVO videos where IOS adaptive URLs return 403!
        InnertubeClient(
            name = "IOS", id = "5", version = "20.10.4", userAgent = UA_IOS,
            deviceMake = "Apple", deviceModel = "iPhone16,2", osName = "iPhone", osVersion = "18.3.2.22D82",
            preferHlsFirst = true
        ),
        InnertubeClient(
            name = "ANDROID_MUSIC", id = "21", version = "7.29.52", userAgent = UA_ANDROID_MUSIC,
            androidSdkVersion = 34, osName = "Android", osVersion = "14", musicOnly = true
        ),
        InnertubeClient(
            name = "ANDROID_CREATOR", id = "14", version = "24.47.100", userAgent = UA_ANDROID_CREATOR,
            androidSdkVersion = 34, osName = "Android", osVersion = "14"
        )
    )

    private val pipedInstances = listOf(
        "https://pipedapi.kavin.rocks",
        "https://api.piped.private.coffee",
        "https://pipedapi.adminforge.de",
        "https://pipedapi.leptons.xyz"
    )

    private val invidiousInstances = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yewtu.be"
    )

    @Volatile private var initialized = false
    @Volatile private var activeBearerToken = ""
    @Volatile private var cachedVisitorData = ""
    @Volatile private var visitorFetchedAtMs = 0L

    fun refreshAuth(ctx: Context) {
        activeBearerToken = AppConfig.getMicroGOAuthToken(ctx)
    }

    fun init(ctx: Context? = null) {
        if (ctx != null) refreshAuth(ctx)
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(object : Downloader() {
                override fun execute(req: NpReq): NpRes {
                    val builder = Request.Builder().url(req.url())
                    var hasUa = false
                    var hasLang = false
                    req.headers().forEach { (key, values) ->
                        if (key.equals("User-Agent", ignoreCase = true)) hasUa = true
                        if (key.equals("Accept-Language", ignoreCase = true)) hasLang = true
                        values.forEach { builder.addHeader(key, it) }
                    }
                    if (!hasUa) builder.header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    if (!hasLang) builder.header("Accept-Language", "en-US,en;q=0.9")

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
     * Infers the exact matching client User-Agent from a googlevideo.com stream URL's `c=` parameter
     * so NewPipeExtractor streams never fail with HTTP 403 due to UA mismatch!
     */
    private fun inferUserAgentForUrl(url: String): String {
        val cParam = Regex("[?&]c=([A-Z0-9_]+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.uppercase().orEmpty()
        return when {
            cParam.contains("ANDROID_VR") -> UA_ANDROID_VR_165
            cParam.contains("IOS") -> UA_IOS
            cParam.contains("ANDROID_MUSIC") -> UA_ANDROID_MUSIC
            cParam.contains("ANDROID_CREATOR") -> UA_ANDROID_CREATOR
            cParam.startsWith("ANDROID") -> "com.google.android.youtube/19.45.38 (Linux; U; Android 14) gzip"
            else -> TurboNetwork.CHROME_DESKTOP_UA
        }
    }

    /**
     * Fast 100ms pre-flight HTTP 200/206 check: rejects HTTP 403 PO-Token-blocked URLs BEFORE ExoPlayer touches them!
     */
    private suspend fun verifyUrlPlayable(url: String, userAgent: String, isHls: Boolean): Boolean {
        if (url.isBlank()) return false
        return try {
            val rb = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
            if (!isHls) rb.header("Range", "bytes=0-63")
            val (call, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, rb.build())
            respObj.use { resp ->
                val ok = resp.code == 200 || resp.code == 206
                if (ok && isHls) {
                    val snippet = TurboNetwork.readBoundedString(resp, call, maxBytes = 64_000)
                    snippet.contains("#EXTM3U")
                } else {
                    try { call.cancel() } catch (_: Exception) {}
                    ok
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun verifyStream(stream: YtPlayableStream, skipUrls: Set<String>): YtPlayableStream? {
        if (stream.videoUrl in skipUrls) return null
        if (!verifyUrlPlayable(stream.videoUrl, stream.userAgent, stream.isHls)) return null
        if (!stream.audioUrl.isNullOrBlank()) {
            if (stream.audioUrl in skipUrls) return null
            if (!verifyUrlPlayable(stream.audioUrl, stream.userAgent, isHls = false)) return null
        }
        return stream
    }

    suspend fun fetchSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        try {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded"
            val req = Request.Builder().url(url).header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA).build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty()).optJSONArray(1) ?: return@withContext emptyList()
                val out = ArrayList<String>(minOf(arr.length(), 6))
                for (i in 0 until minOf(arr.length(), 6)) {
                    val s = arr.optString(i).trim()
                    if (s.isNotBlank()) out.add(s)
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun getVisitorData(): String {
        val now = System.currentTimeMillis()
        if (cachedVisitorData.isNotBlank() && now - visitorFetchedAtMs < 30L * 60L * 1000L) {
            return cachedVisitorData
        }
        return try {
            val body = """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.65.10","hl":"en","gl":"IN"}}}"""
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .header("User-Agent", UA_ANDROID_VR_165)
                .header("X-YouTube-Client-Name", "28")
                .header("X-YouTube-Client-Version", "1.65.10")
                .post(body)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (resp.isSuccessful) {
                    val vd = JSONObject(resp.body?.string().orEmpty())
                        .optJSONObject("responseContext")?.optString("visitorData", "").orEmpty()
                    if (vd.isNotBlank()) {
                        cachedVisitorData = vd
                        visitorFetchedAtMs = now
                    }
                }
            }
            cachedVisitorData
        } catch (_: Exception) {
            cachedVisitorData
        }
    }

    suspend fun search(ctx: Context, query: String, isMusic: Boolean): List<MediaEntry> = withContext(Dispatchers.IO) {
        init(ctx)
        val filter = if (isMusic) listOf("music_songs") else listOf("videos")
        val extractor = ServiceList.YouTube.getSearchExtractor(query, filter, "")
        extractor.fetchPage()
        extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .take(18)
            .map { item ->
                val vid = extractVideoId(item.url).orEmpty()
                MediaEntry(
                    title = item.name ?: "Untitled",
                    subtitle = item.uploaderName ?: if (isMusic) "Music" else "YouTube",
                    url = item.url,
                    sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                    thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else ""
                )
            }
    }

    suspend fun fetchRelatedSongs(ctx: Context, ytUrl: String, isMusic: Boolean): List<MediaEntry> =
        withContext(Dispatchers.IO) {
            init(ctx)
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
                info.relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .take(12)
                    .map { item ->
                        val vid = extractVideoId(item.url).orEmpty()
                        MediaEntry(
                            title = item.name ?: "Untitled",
                            subtitle = item.uploaderName ?: if (isMusic) "Music Radio" else "Up Next",
                            url = item.url,
                            sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                            thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else ""
                        )
                    }
            } catch (_: Exception) {
                emptyList()
            }
        }

    private suspend fun fetchViaInnertube(
        ctx: Context,
        videoId: String,
        audioOnly: Boolean,
        skipUrls: Set<String>
    ): YtPlayableStream? {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val visitorData = getVisitorData()
        var bearer = activeBearerToken.ifBlank { AppConfig.getMicroGOAuthToken(ctx) }
        val orderedClients = clients.filter { !it.musicOnly || audioOnly }

        for (c in orderedClients) {
            val authModes = if (bearer.isNotBlank()) listOf(true, false) else listOf(false)
            for (useAuth in authModes) {
                try {
                    val clientJson = JSONObject().apply {
                        put("clientName", c.name)
                        put("clientVersion", c.version)
                        put("hl", "en")
                        put("gl", "IN")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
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
                        put("context", JSONObject().apply { put("client", clientJson) })
                    }
                    val endpoint = if (c.musicOnly) {
                        "https://music.youtube.com/youtubei/v1/player?prettyPrint=false"
                    } else {
                        "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
                    }
                    val reqBuilder = Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", c.userAgent)
                        .header("Content-Type", "application/json")
                        .header("X-YouTube-Client-Name", c.id)
                        .header("X-YouTube-Client-Version", c.version)
                        .post(payload.toString().toRequestBody(mediaType))

                    if (visitorData.isNotBlank()) reqBuilder.header("X-Goog-Visitor-Id", visitorData)
                    if (useAuth && bearer.isNotBlank()) reqBuilder.header("Authorization", "Bearer $bearer")

                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, reqBuilder.build())
                    var tokenExpired = false
                    val candidates = mutableListOf<YtPlayableStream>()

                    respObj.use { resp ->
                        if (resp.code == 401 && useAuth) {
                            tokenExpired = true
                            return@use
                        }
                        if (!resp.isSuccessful) return@use
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val status = root.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
                        if (status != "OK" && status.isNotBlank()) return@use
                        val streaming = root.optJSONObject("streamingData") ?: return@use

                        val streamHeaders = mapOf("User-Agent" to c.userAgent)
                        val hls = streaming.optString("hlsManifestUrl", "")

                        // On IOS, prefer HLS FIRST because IOS adaptive URLs often 403 without PO Token!
                        if (c.preferHlsFirst && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, headers = streamHeaders, isHls = true))
                        }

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
                                    if (br + bonus > bestAudioScore) {
                                        bestAudioScore = br + bonus
                                        bestAudioUrl = u
                                    }
                                } else if (!audioOnly && mime.startsWith("video/")) {
                                    val h = f.optInt("height", 0)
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

                        if (audioOnly && bestAudioUrl.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = bestAudioUrl, userAgent = c.userAgent, headers = streamHeaders))
                        } else if (!audioOnly && bestVideoUrl.isNotBlank() && bestAudioUrl.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = bestVideoUrl, audioUrl = bestAudioUrl, userAgent = c.userAgent, headers = streamHeaders))
                        }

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
                                candidates.add(YtPlayableStream(videoUrl = bestMuxUrl, userAgent = c.userAgent, headers = streamHeaders))
                            }
                        }

                        if (!c.preferHlsFirst && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, headers = streamHeaders, isHls = true))
                        }
                    }

                    // Live pre-flight check: return ONLY a candidate that actually responds HTTP 200/206!
                    for (cand in candidates) {
                        verifyStream(cand, skipUrls)?.let { return it }
                    }

                    if (tokenExpired) {
                        val fresh = GoogleAuthManager.refreshOAuthTokenBlocking(ctx)
                        if (!fresh.isNullOrBlank()) {
                            bearer = fresh
                            activeBearerToken = fresh
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private suspend fun fetchViaPipedAndInvidious(
        videoId: String,
        audioOnly: Boolean,
        skipUrls: Set<String>
    ): YtPlayableStream? {
        val blocks = mutableListOf<suspend () -> YtPlayableStream?>()

        pipedInstances.forEach { base ->
            blocks.add {
                val req = Request.Builder().url("$base/streams/$videoId").header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA).build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                val cand: YtPlayableStream? = respObj.use { resp ->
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
                        return@use YtPlayableStream(videoUrl = bestAudio, userAgent = inferUserAgentForUrl(bestAudio))
                    }
                    val hls = json.optString("hls", "")
                    if (hls.isNotBlank()) return@use YtPlayableStream(videoUrl = hls, isHls = true)
                    val videoArr = json.optJSONArray("videoStreams")
                    if (videoArr != null) {
                        for (i in 0 until videoArr.length()) {
                            val v = videoArr.getJSONObject(i)
                            val u = v.optString("url")
                            if (u.isNotBlank() && !v.optBoolean("videoOnly", false)) {
                                return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u))
                            }
                        }
                    }
                    null
                }
                if (cand != null) verifyStream(cand, skipUrls) else null
            }
        }

        invidiousInstances.forEach { base ->
            blocks.add {
                val req = Request.Builder().url("$base/api/v1/videos/$videoId").header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA).build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                val cand: YtPlayableStream? = respObj.use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val hls = json.optString("hlsUrl", "")
                    if (!audioOnly && hls.isNotBlank()) return@use YtPlayableStream(videoUrl = hls, isHls = true)
                    val af = json.optJSONArray("adaptiveFormats")
                    if (audioOnly && af != null) {
                        for (i in 0 until af.length()) {
                            val f = af.getJSONObject(i)
                            val u = f.optString("url")
                            val type = f.optString("type")
                            if (u.isNotBlank() && type.startsWith("audio/")) {
                                return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u))
                            }
                        }
                    }
                    val fs = json.optJSONArray("formatStreams")
                    if (fs != null && fs.length() > 0) {
                        val u = fs.getJSONObject(0).optString("url")
                        if (u.isNotBlank()) return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u))
                    }
                    null
                }
                if (cand != null) verifyStream(cand, skipUrls) else null
            }
        }

        return TurboNetwork.raceFirstNonNull(*blocks.toTypedArray())
    }

    suspend fun getPlayableStream(
        ctx: Context,
        ytUrl: String,
        audioOnly: Boolean,
        skipUrls: Set<String> = emptySet()
    ): YtPlayableStream? = withContext(Dispatchers.IO) {
        init(ctx)
        val videoId = extractVideoId(ytUrl)

        // Step 1: Verified Native Innertube (ANDROID_VR, IOS HLS-first, ANDROID_MUSIC, ANDROID_CREATOR)
        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(ctx, videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

        // Step 2: NewPipeExtractor v0.26.1 with exact matched `c=` User-Agent + HTTP 200/206 pre-flight check!
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val npCandidates = mutableListOf<YtPlayableStream>()

            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) {
                val ua = inferUserAgentForUrl(hls)
                npCandidates.add(YtPlayableStream(videoUrl = hls, userAgent = ua, headers = mapOf("User-Agent" to ua), isHls = true))
            }

            val bestAudio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate + if (it.format?.mimeType?.contains("mp4") == true) 500_000 else 0 }
                ?.content

            if (audioOnly) {
                if (!bestAudio.isNullOrBlank()) {
                    val ua = inferUserAgentForUrl(bestAudio)
                    npCandidates.add(0, YtPlayableStream(videoUrl = bestAudio, userAgent = ua, headers = mapOf("User-Agent" to ua)))
                }
            } else {
                fun streamHeight(vs: VideoStream): Int {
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
                    val ua = inferUserAgentForUrl(bestVideoOnly)
                    npCandidates.add(0, YtPlayableStream(videoUrl = bestVideoOnly, audioUrl = bestAudio, userAgent = ua, headers = mapOf("User-Agent" to ua)))
                }

                val muxed = info.videoStreams
                    .filter { !it.content.isNullOrBlank() }
                    .firstOrNull { it.resolution in listOf("720p", "480p", "360p") }?.content
                    ?: info.videoStreams.firstOrNull { !it.content.isNullOrBlank() }?.content
                if (!muxed.isNullOrBlank()) {
                    val ua = inferUserAgentForUrl(muxed)
                    npCandidates.add(YtPlayableStream(videoUrl = muxed, userAgent = ua, headers = mapOf("User-Agent" to ua)))
                }
            }

            for (cand in npCandidates) {
                verifyStream(cand, skipUrls)?.let { return@withContext it }
            }
        } catch (_: Exception) {
        }

        // Step 3: Parallel pre-flight-verified Piped + Invidious race
        if (!videoId.isNullOrBlank()) {
            fetchViaPipedAndInvidious(videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

        null
    }
}
