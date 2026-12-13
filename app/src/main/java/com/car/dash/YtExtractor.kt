package com.car.dash

import android.content.Context
import android.util.Log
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
 * 100% Deep Pre-Flight Verified Native ExoPlayer Stream descriptor.
 * Every returned stream has passed BOTH an exact ExoPlayer-style GET probe AND a 128KB-deep
 * range probe (or actual HLS media segment probe) so ExoPlayer never hits HTTP 403!
 */
data class YtPlayableStream(
    val videoUrl: String,
    val audioUrl: String? = null,
    val userAgent: String = TurboNetwork.CHROME_DESKTOP_UA,
    val headers: Map<String, String> = emptyMap(),
    val isHls: Boolean = false,
    val sourceLabel: String = ""
)

object YtExtractor {

    private const val TAG = "VektorYT"

    // Dec 2026 yt-dlp verified PO-Token-free & JS-cipher-free clients
    private const val UA_VISIONOS =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    private const val UA_IOS_PRODUCER =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val UA_ANDROID_VR_165 =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_ANDROID_VR_143 =
        "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 10; Quest Build/QP1A.190711.020) gzip"
    private const val UA_ANDROID_MUSIC =
        "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip"
    private const val UA_IOS =
        "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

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
        val embedUrl: String? = null,
        val preferHlsFirst: Boolean = false
    )

    private val clients = listOf(
        // #1: VISIONOS 1.02 (yt-dlp late-2026 default: NO PO-Token, NO JS cipher on residential IPs!)
        InnertubeClient(
            name = "VISIONOS", id = "101", version = "1.02", userAgent = UA_VISIONOS,
            deviceMake = "Apple", deviceModel = "RealityDevice17,1",
            osName = "visionOS", osVersion = "26.5.23O471",
            preferHlsFirst = false
        ),
        // #2: IOS_PRODUCER 0.147.945 (yt-dlp Nov 2026 PR #17866: direct H.264/MP4A, NO PO-Token!)
        InnertubeClient(
            name = "IOS_PRODUCER", id = "92", version = "0.147.945", userAgent = UA_IOS_PRODUCER,
            deviceMake = "Apple", deviceModel = "iPhone16,2",
            osName = "iPhone", osVersion = "18.3.2.22D82"
        ),
        // #3: WEB_EMBEDDED_PLAYER (NO PO-Token on embeddable videos)
        InnertubeClient(
            name = "WEB_EMBEDDED_PLAYER", id = "56", version = "1.20260708.01.00",
            userAgent = TurboNetwork.CHROME_DESKTOP_UA,
            embedUrl = "https://www.youtube.com/"
        ),
        // #4: Backups (strictly gated by Deep 2-Range Pre-Flight Probe so fake-206 403s never pass!)
        InnertubeClient(
            name = "ANDROID_VR", id = "28", version = "1.65.10", userAgent = UA_ANDROID_VR_165,
            androidSdkVersion = 32, deviceMake = "Oculus", deviceModel = "Quest 3", osName = "Android", osVersion = "12L"
        ),
        InnertubeClient(
            name = "ANDROID_VR", id = "28", version = "1.43.32", userAgent = UA_ANDROID_VR_143,
            androidSdkVersion = 29, deviceMake = "Oculus", deviceModel = "Quest", osName = "Android", osVersion = "10"
        ),
        InnertubeClient(
            name = "ANDROID_MUSIC", id = "21", version = "7.29.52", userAgent = UA_ANDROID_MUSIC,
            androidSdkVersion = 34, osName = "Android", osVersion = "14", musicOnly = true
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

    private fun inferUserAgentForUrl(url: String): String {
        val cParam = Regex("[?&]c=([A-Z0-9_]+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.uppercase().orEmpty()
        return when {
            cParam.contains("VISIONOS") -> UA_VISIONOS
            cParam.contains("IOS_PRODUCER") -> UA_IOS_PRODUCER
            cParam.contains("ANDROID_VR") -> UA_ANDROID_VR_165
            cParam.contains("IOS") -> UA_IOS
            cParam.contains("ANDROID_MUSIC") -> UA_ANDROID_MUSIC
            cParam.startsWith("ANDROID") -> "com.google.android.youtube/21.26.364 (Linux; U; Android 14) gzip"
            else -> TurboNetwork.CHROME_DESKTOP_UA
        }
    }

    /**
     * Exact OkHttpDataSource.open() probe + 128KB-deep second-range probe:
     * Rejects broken clients (like ANDROID_VR 1.65.10) that return 206 on bytes=0-63
     * and then return HTTP 403 when ExoPlayer opens the full stream or second range!
     */
    private suspend fun probeDirectByteUrl(url: String, userAgent: String): Boolean {
        if (url.isBlank()) return false
        return try {
            // Probe 1: Exact ExoPlayer ProgressiveMediaPeriod initial open (unbounded GET + Accept-Encoding: identity)
            val req1 = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .build()
            val (call1, resp1) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, req1)
            val ok1 = resp1.use { r ->
                val good = r.code == 200 || r.code == 206
                if (good) {
                    try {
                        val buf = ByteArray(256)
                        r.body?.byteStream()?.read(buf)
                    } catch (_: Exception) {}
                } else {
                    Log.w(TAG, "Probe1 rejected HTTP ${r.code} url=${url.take(90)}")
                }
                try { call1.cancel() } catch (_: Exception) {}
                good
            }
            if (!ok1) return false

            // Probe 2: Deeper range check (128KB offset) catches second-range 403 walls
            val req2 = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=131072-132095")
                .build()
            val (call2, resp2) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, req2)
            resp2.use { r ->
                val good = r.code == 200 || r.code == 206 || r.code == 416
                if (!good) Log.w(TAG, "Probe2 (128KB) rejected HTTP ${r.code} url=${url.take(90)}")
                try { call2.cancel() } catch (_: Exception) {}
                good
            }
        } catch (e: Exception) {
            Log.w(TAG, "Direct probe exception: ${e.message}")
            false
        }
    }

    /**
     * Deep HLS probe: fetches master .m3u8 -> follows first media playlist -> probes an ACTUAL media segment
     * so PO-Token-blocked HLS manifests (where .m3u8 is 200 OK but media segments are 403!) are rejected!
     */
    private suspend fun probeHlsManifestAndSegment(masterUrl: String, userAgent: String): Boolean {
        if (masterUrl.isBlank()) return false
        return try {
            val reqM = Request.Builder().url(masterUrl).header("User-Agent", userAgent).build()
            val (callM, respM) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqM)
            val m3u8 = respM.use { r ->
                if (r.code != 200) {
                    Log.w(TAG, "HLS master rejected HTTP ${r.code}")
                    return false
                }
                TurboNetwork.readBoundedString(r, callM, maxBytes = 128_000)
            }
            if (!m3u8.contains("#EXTM3U")) return false

            val firstChild = m3u8.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                ?: return false

            // If child is a sub-playlist (.m3u8 or manifest.googlevideo.com), drill 1 level to an actual media segment
            val segmentUrl = if (firstChild.contains(".m3u8") || firstChild.contains("manifest.googlevideo.com")) {
                val reqC = Request.Builder().url(firstChild).header("User-Agent", userAgent).build()
                val (callC, respC) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqC)
                val subText = respC.use { r ->
                    if (r.code != 200) {
                        Log.w(TAG, "HLS sub-playlist rejected HTTP ${r.code}")
                        return false
                    }
                    TurboNetwork.readBoundedString(r, callC, maxBytes = 128_000)
                }
                subText.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                    ?: return false
            } else {
                firstChild
            }

            // Verify actual media segment responds HTTP 200/206!
            val reqS = Request.Builder()
                .url(segmentUrl)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .build()
            val (callS, respS) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqS)
            respS.use { r ->
                val ok = r.code == 200 || r.code == 206
                if (!ok) Log.w(TAG, "HLS media segment rejected HTTP ${r.code}")
                try { callS.cancel() } catch (_: Exception) {}
                ok
            }
        } catch (e: Exception) {
            Log.w(TAG, "HLS probe exception: ${e.message}")
            false
        }
    }

    private suspend fun verifyStream(stream: YtPlayableStream, skipUrls: Set<String>): YtPlayableStream? {
        if (stream.videoUrl in skipUrls) return null
        val mainOk = if (stream.isHls) {
            probeHlsManifestAndSegment(stream.videoUrl, stream.userAgent)
        } else {
            probeDirectByteUrl(stream.videoUrl, stream.userAgent)
        }
        if (!mainOk) return null

        if (!stream.audioUrl.isNullOrBlank()) {
            if (stream.audioUrl in skipUrls) return null
            if (!probeDirectByteUrl(stream.audioUrl, stream.userAgent)) return null
        }
        Log.i(TAG, "VERIFIED OK [${stream.sourceLabel}] hls=${stream.isHls} dual=${stream.audioUrl != null}")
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
            val body = """{"context":{"client":{"clientName":"VISIONOS","clientVersion":"1.02","hl":"en","gl":"IN"}}}"""
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .header("User-Agent", UA_VISIONOS)
                .header("X-YouTube-Client-Name", "101")
                .header("X-YouTube-Client-Version", "1.02")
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
            // VISIONOS & IOS_PRODUCER work best unauthenticated first (cookies/auth can trigger attestation gates);
            // still try auth as fallback if user has microG Premium!
            val authModes = when {
                bearer.isBlank() -> listOf(false)
                c.name == "VISIONOS" || c.name == "IOS_PRODUCER" -> listOf(false, true)
                else -> listOf(true, false)
            }
            for (useAuth in authModes) {
                try {
                    val clientJson = JSONObject().apply {
                        put("clientName", c.name)
                        put("clientVersion", c.version)
                        put("userAgent", c.userAgent)
                        put("hl", "en")
                        put("gl", "IN")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                        c.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        c.deviceMake?.let { put("deviceMake", it) }
                        c.deviceModel?.let { put("deviceModel", it) }
                        c.osName?.let { put("osName", it) }
                        c.osVersion?.let { put("osVersion", it) }
                    }
                    val ctxJson = JSONObject().apply {
                        put("client", clientJson)
                        if (!c.embedUrl.isNullOrBlank()) {
                            put("thirdParty", JSONObject().apply { put("embedUrl", c.embedUrl) })
                        }
                    }
                    val payload = JSONObject().apply {
                        put("videoId", videoId)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                        put("context", ctxJson)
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
                        if (!resp.isSuccessful) {
                            Log.w(TAG, "${c.name} (auth=$useAuth) HTTP ${resp.code}")
                            return@use
                        }
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val status = root.optJSONObject("playabilityStatus")?.optString("status", "") ?: ""
                        if (status != "OK" && status.isNotBlank()) {
                            Log.w(TAG, "${c.name} (auth=$useAuth) playability=$status")
                            return@use
                        }
                        val streaming = root.optJSONObject("streamingData") ?: return@use

                        val hls = streaming.optString("hlsManifestUrl", "")
                        if (c.preferHlsFirst && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, isHls = true, sourceLabel = "${c.name}:HLS"))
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
                            candidates.add(YtPlayableStream(videoUrl = bestAudioUrl, userAgent = c.userAgent, sourceLabel = "${c.name}:Audio"))
                        } else if (!audioOnly && bestVideoUrl.isNotBlank() && bestAudioUrl.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = bestVideoUrl, audioUrl = bestAudioUrl, userAgent = c.userAgent, sourceLabel = "${c.name}:Adaptive"))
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
                                candidates.add(YtPlayableStream(videoUrl = bestMuxUrl, userAgent = c.userAgent, sourceLabel = "${c.name}:Muxed"))
                            }
                        }

                        if (!c.preferHlsFirst && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, isHls = true, sourceLabel = "${c.name}:HLS"))
                        }
                    }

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
                } catch (e: Exception) {
                    Log.w(TAG, "${c.name} error: ${e.message}")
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
                        return@use YtPlayableStream(videoUrl = bestAudio, userAgent = inferUserAgentForUrl(bestAudio), sourceLabel = "Piped:Audio")
                    }
                    val hls = json.optString("hls", "")
                    if (hls.isNotBlank()) return@use YtPlayableStream(videoUrl = hls, isHls = true, sourceLabel = "Piped:HLS")
                    val videoArr = json.optJSONArray("videoStreams")
                    if (videoArr != null) {
                        for (i in 0 until videoArr.length()) {
                            val v = videoArr.getJSONObject(i)
                            val u = v.optString("url")
                            if (u.isNotBlank() && !v.optBoolean("videoOnly", false)) {
                                return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u), sourceLabel = "Piped:Video")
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
                    if (!audioOnly && hls.isNotBlank()) return@use YtPlayableStream(videoUrl = hls, isHls = true, sourceLabel = "Invidious:HLS")
                    val af = json.optJSONArray("adaptiveFormats")
                    if (audioOnly && af != null) {
                        for (i in 0 until af.length()) {
                            val f = af.getJSONObject(i)
                            val u = f.optString("url")
                            val type = f.optString("type")
                            if (u.isNotBlank() && type.startsWith("audio/")) {
                                return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u), sourceLabel = "Invidious:Audio")
                            }
                        }
                    }
                    val fs = json.optJSONArray("formatStreams")
                    if (fs != null && fs.length() > 0) {
                        val u = fs.getJSONObject(0).optString("url")
                        if (u.isNotBlank()) return@use YtPlayableStream(videoUrl = u, userAgent = inferUserAgentForUrl(u), sourceLabel = "Invidious:Video")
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
        Log.i(TAG, "Resolving videoId=$videoId audioOnly=$audioOnly skipCount=${skipUrls.size}")

        // Step 1: Verified Dec-2026 Native Innertube (VISIONOS -> IOS_PRODUCER -> WEB_EMBEDDED -> backups)
        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(ctx, videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

        // Step 2: NewPipeExtractor v0.26.4 with exact matched `c=` User-Agent + Deep 2-Range Pre-Flight Probe
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val npCandidates = mutableListOf<YtPlayableStream>()

            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) {
                val ua = inferUserAgentForUrl(hls)
                npCandidates.add(YtPlayableStream(videoUrl = hls, userAgent = ua, isHls = true, sourceLabel = "NPE:HLS"))
            }

            val bestAudio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate + if (it.format?.mimeType?.contains("mp4") == true) 500_000 else 0 }
                ?.content

            if (audioOnly) {
                if (!bestAudio.isNullOrBlank()) {
                    val ua = inferUserAgentForUrl(bestAudio)
                    npCandidates.add(0, YtPlayableStream(videoUrl = bestAudio, userAgent = ua, sourceLabel = "NPE:Audio"))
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
                    npCandidates.add(0, YtPlayableStream(videoUrl = bestVideoOnly, audioUrl = bestAudio, userAgent = ua, sourceLabel = "NPE:Adaptive"))
                }

                val muxed = info.videoStreams
                    .filter { !it.content.isNullOrBlank() }
                    .firstOrNull { it.resolution in listOf("720p", "480p", "360p") }?.content
                    ?: info.videoStreams.firstOrNull { !it.content.isNullOrBlank() }?.content
                if (!muxed.isNullOrBlank()) {
                    val ua = inferUserAgentForUrl(muxed)
                    npCandidates.add(YtPlayableStream(videoUrl = muxed, userAgent = ua, sourceLabel = "NPE:Muxed"))
                }
            }

            for (cand in npCandidates) {
                verifyStream(cand, skipUrls)?.let { return@withContext it }
            }
        } catch (e: Exception) {
            Log.w(TAG, "NPE fallback error: ${e.message}")
        }

        // Step 3: Parallel Deep-Verified Piped + Invidious race
        if (!videoId.isNullOrBlank()) {
            fetchViaPipedAndInvidious(videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

        Log.e(TAG, "All stream sources failed for videoId=$videoId")
        null
    }
}
