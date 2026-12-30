package com.car.dash

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import java.util.Locale
import java.security.MessageDigest

enum class MediaSourceType { YT_MUSIC, YOUTUBE, KINO }

data class KinoVersion(
    var rawTitle: String,
    val url: String,
    val baseMediaUrl: String,
    var qualityLabel: String = "HD",
    var qualityRank: Int = 200,
    var fileSizeLabel: String = "",
    var durationMs: Long = 0L,
    var durationLabel: String = ""
)

data class MediaEntry(
    var title: String,
    var subtitle: String,
    val url: String,
    val sourceType: MediaSourceType,
    var thumbUrl: String = "",
    val baseMediaUrl: String = "",
    var groupKey: String = "",
    var qualityBadge: String = "",
    var versions: List<KinoVersion> = emptyList(),
    var activeVersionIdx: Int = 0,
    var durationMs: Long = 0L,
    var durationLabel: String = "",
    var collectionItems: List<MediaEntry> = emptyList(),
    var isSeriesCollection: Boolean = false,
    var isMovieCollection: Boolean = false,
    var seasonNum: Int = 0,
    var episodeNum: Int = 0
)

data class MediaPlaylist(
    val title: String,
    val subtitle: String,
    val browseId: String,
    val thumbUrl: String = "",
    val isMusic: Boolean = true
)

data class PersonalizedFeed(
    val playlists: List<MediaPlaylist>,
    val items: List<MediaEntry>,
    val isPersonalized: Boolean = false
)

data class YtPlayableStream(
    val videoUrl: String,
    val audioUrl: String? = null,
    val userAgent: String = TurboNetwork.CHROME_DESKTOP_UA,
    val headers: Map<String, String> = emptyMap(),
    val isHls: Boolean = false,
    val sourceLabel: String = "",
    val selectedHeight: Int = 0,
    val videoVariants: Map<Int, String> = emptyMap()
)

/**
 * Multi-signal AI-Generated Music Blocker (Default ON in Settings -> Media).
 * Blocks Suno, Udio, Riffusion, RVC voice clones, AI Covers, and synthetic AI-music slop channels
 * while preserving genuine Hindi/Urdu/English songs (e.g. "Suno Na", "Arijit", "Kailash", "Naina").
 */
object AiMusicFilter {

    private fun safeRegex(pattern: String): Regex? = try {
        Regex(pattern)
    } catch (t: Throwable) {
        Log.w("VektorAI", "Regex compile skipped: ${t.message}")
        null
    }

    // Strictly Android ICU-safe regexes (lazy + defensive: zero \b inside [...], zero invalid escapes!)
    // Explicit AI generator tools & synthetic music tags (Hindi-safe: never matches bare "Suno Na"!)
    private val explicitAiToolOrTag: Regex? by lazy {
        safeRegex(
            """(?i)(?:""" +
                """\b(?:suno\s*ai|suno\.ai|suno\.com|suno\s*v[2-9](?:\.\d+)?|suno\s+(?:music|song|track|remix)|udio\s*ai|udio\.com|udio\s+(?:music|song)|riffusion|mubert|boomy\s*ai|aiva\s*ai|soundraw|loudly\s*ai|beatoven\.ai|stable\s*audio|musicgen|audiocraft|producer\.ai|elevenlabs?\s*music|weights\.gg|kits\.ai|lalals|jammable|voicify\.ai|musicfy)\b""" +
                """|\bmade\s+(?:with|by|in|using)\s+(?:suno|udio|ai|artificial\s+intelligence)\b""" +
                """|\b(?:created|generated|composed|produced|sung|covered)\s+(?:with|by|using)\s+(?:suno|udio|ai|artificial\s+intelligence)\b""" +
                """|\b(?:100%\s*ai|fully\s+ai|pure\s+ai)\s*(?:song|music|track|album|vocals?|generated)\b""" +
                """|\bai[\s-]+(?:generated(?:\s+(?:song|music|track|audio|vocals?))?|cover|version|remake|remix|song|music|singer|vocals?|voice|ghazal|qawwali|bhajan|rap|lofi|lo-fi|ballad|melody|mashup|duet|tribute|reimagined|original|ballads|beats|anthem|soundtrack)\b""" +
                """|\b(?:rvc\s*v?\d+|ai\s*rvc|so-vits-svc|voice\s*clone\s*(?:cover|song)?|deepfake\s*(?:song|cover|music|voice)|synthetic\s*(?:vocals?|music|song)|altered\s+or\s+synthetic\s+content)\b""" +
                """|[(\[|#]\s*(?:ai\s*cover|ai\s*song|ai\s*music|ai\s*version|ai\s*generated|ai\s*voice|suno\s*ai|suno|udio|rvc|ai)\s*(?:[)\]|]|\b|$)""" +
                """|#(?:sunoai|suno|udio|aimusic|aisong|aicover|aigeneratedmusic|aigeneratedsong)\b""" +
                """|(?:\|\s*ai|\s-\s*ai)\s*$""" +
                """)"""
        )
    }

    // Channel / artist names explicitly branding themselves as AI music factories
    private val aiChannelRegex: Regex? by lazy {
        safeRegex(
            """(?i)(?:""" +
                """\b(?:ai[\s-]+(?:music|songs?|beats?|tunes?|vibes?|records?|studio|studios|melodies?|melody|sounds?|audio|lofi|lo-fi|ghazals?|bhajans?|qawwali|covers?|singer|artist|band|collective|radio|jukebox|hits?|prod|productions?|labs?|symphony|harmonies|tracks?))\b""" +
                """|\b(?:music|songs?|beats?|lofi|ghazals?|melodies?|vibes?|covers?)\s+(?:by\s+)?ai\b""" +
                """|\b(?:suno\s*ai|udio\s*ai|synth\s*ai|neural\s*(?:music|beats|audio|sounds)|bot\s*music|prompt\s*music|ai\s*bollywood|bollywood\s*ai)\b""" +
                """|(?:^ai\s+|\s+ai$|\s*\(ai\)$|\.ai$)""" +
                """)"""
        )
    }

    // Major real-world labels & iconic verified catalogues (protected against heuristic over-blocking,
    // though explicit "AI Cover / Suno / Udio" in a video title still gets blocked!)
    private val trustedLabelRegex: Regex? by lazy {
        safeRegex(
            """(?i)\b(?:t-?series|sony\s*music|zee\s*music|tips\s*(?:official|music|films)|saregama|yrf|yash\s*raj|coke\s*studio|universal\s*music|warner\s*music|atlantic\s*records|vevo|speed\s*records|white\s*hill\s*music|desi\s*melodies|eros\s*now|shemaroo|times\s*music|aditya\s*music|lahari\s*music|think\s*music|junglee\s*music|kalamkaar|gully\s*gang|mass\s*appeal|ishtar\s*music|svf\s*music|panorama\s*music)\b"""
        )
    }

    // Secondary spam-slop phrasing common on AI-generated Bollywood/Ghazal/Lofi music farms
    private val slopTitleSignal: Regex? by lazy {
        safeRegex(
            """(?i)(?:\b(?:prompted|ai\s*mood|ai\s*vibe|ai\s*beats|ai\s*chill|ai\s*unplugged|ai\s*acoustic|ai\s*slowed|ai\s*reverb)\b)"""
        )
    }

    fun isLikelyAiMusic(title: String, subtitle: String): Boolean {
        val cleanTitle = title.trim()
        val cleanSub = subtitle.trim()
        if (cleanTitle.isEmpty() && cleanSub.isEmpty()) return false

        // 1. Explicit AI tools / tags / AI Cover in title or channel -> always block
        if (explicitAiToolOrTag?.containsMatchIn(cleanTitle) == true) return true
        if (explicitAiToolOrTag?.containsMatchIn(cleanSub) == true) return true

        // 2. Trusted major label -> never falsely block on channel heuristics
        if (trustedLabelRegex?.containsMatchIn(cleanSub) == true) return false

        // 3. AI music factory channel name
        if (aiChannelRegex?.containsMatchIn(cleanSub) == true) return true

        // 4. Secondary AI slop signals in title
        if (slopTitleSignal?.containsMatchIn(cleanTitle) == true) return true

        return false
    }

    fun filterEntries(ctx: Context, entries: List<MediaEntry>, isMusic: Boolean): List<MediaEntry> {
        if (!isMusic || entries.isEmpty() || !AppConfig.isBlockAiMusicEnabled(ctx)) return entries
        val kept = entries.filterNot { isLikelyAiMusic(it.title, it.subtitle) }
        val blocked = entries.size - kept.size
        if (blocked > 0) {
            Log.i("VektorAI", "Blocked $blocked AI-generated music track(s) out of ${entries.size}")
        }
        return kept
    }
}

object YtExtractor {

    private const val TAG = "VektorYT"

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
        InnertubeClient(
            name = "VISIONOS", id = "101", version = "1.02", userAgent = UA_VISIONOS,
            deviceMake = "Apple", deviceModel = "RealityDevice17,1",
            osName = "visionOS", osVersion = "26.5.23O471",
            preferHlsFirst = false
        ),
        InnertubeClient(
            name = "IOS_PRODUCER", id = "92", version = "0.147.945", userAgent = UA_IOS_PRODUCER,
            deviceMake = "Apple", deviceModel = "iPhone16,2",
            osName = "iPhone", osVersion = "18.3.2.22D82"
        ),
        InnertubeClient(
            name = "WEB_EMBEDDED_PLAYER", id = "56", version = "1.20260708.01.00",
            userAgent = TurboNetwork.CHROME_DESKTOP_UA,
            embedUrl = "https://www.youtube.com/"
        ),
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
    @Volatile private var activeGoogleCookies = ""
    @Volatile private var activeSapisid = ""
    @Volatile private var cachedVisitorData = ""
    @Volatile private var visitorFetchedAtMs = 0L

    fun refreshAuth(ctx: Context) {
        activeBearerToken = AppConfig.getMicroGOAuthToken(ctx)
        activeGoogleCookies = AppConfig.getGoogleCookies(ctx)
        activeSapisid = AppConfig.getGoogleSapisid(ctx)
    }

    private fun sha1Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildSapisidAuthHeader(cookies: String, fallbackSapisid: String, origin: String): String {
        val map = LinkedHashMap<String, String>()
        cookies.split(";").forEach { part ->
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
        }
        val ts = System.currentTimeMillis() / 1000L
        val s0 = map["SAPISID"] ?: map["__Secure-3PAPISID"] ?: fallbackSapisid
        val s1 = map["__Secure-1PAPISID"]
        val s3 = map["__Secure-3PAPISID"]
        val parts = mutableListOf<String>()
        if (s0.isNotBlank()) parts.add("SAPISIDHASH ${ts}_${sha1Hex("$ts $s0 $origin")}")
        if (!s1.isNullOrBlank()) parts.add("SAPISID1PHASH ${ts}_${sha1Hex("$ts $s1 $origin")}")
        if (!s3.isNullOrBlank()) parts.add("SAPISID3PHASH ${ts}_${sha1Hex("$ts $s3 $origin")}")
        return parts.joinToString(" ")
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "").trim()
        if (simple.isNotBlank()) return simple
        val content = obj.optString("content", "").trim()
        if (content.isNotBlank()) return content
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            val t = runs.optJSONObject(i)?.optString("text", "").orEmpty()
            sb.append(t)
        }
        return sb.toString().trim()
    }

    private fun extractBestThumb(obj: JSONObject?): String {
        if (obj == null) return ""
        val arr = obj.optJSONArray("thumbnails")
            ?: obj.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: obj.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: obj.optJSONObject("croppedSquareThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: return ""
        var best = ""
        for (i in 0 until arr.length()) {
            val u = arr.optJSONObject(i)?.optString("url", "").orEmpty()
            if (u.isNotBlank()) best = u
        }
        return if (best.startsWith("//")) "https:$best" else best
    }

    private fun isResponseLoggedOut(root: JSONObject?): Boolean {
        if (root == null) return true
        val rc = root.optJSONObject("responseContext") ?: return false
        val mainWeb = rc.optJSONObject("mainAppWebResponseContext")
        if (mainWeb != null && mainWeb.has("loggedOut") && mainWeb.optBoolean("loggedOut", false)) {
            return true
        }
        val stp = rc.optJSONArray("serviceTrackingParams")
        if (stp != null) {
            for (i in 0 until stp.length()) {
                val params = stp.optJSONObject(i)?.optJSONArray("params") ?: continue
                for (j in 0 until params.length()) {
                    val kv = params.optJSONObject(j) ?: continue
                    if (kv.optString("key") == "logged_in" && kv.optString("value") == "0") {
                        return true
                    }
                }
            }
        }
        return false
    }

    private suspend fun postAuthenticatedBrowse(
        ctx: Context,
        browseId: String,
        isMusic: Boolean
    ): JSONObject? = withContext(Dispatchers.IO) {
        refreshAuth(ctx)
        val cookies = activeGoogleCookies
        val sapisid = activeSapisid
        if (cookies.isBlank() || sapisid.isBlank()) return@withContext null

        val origin = if (isMusic) "https://music.youtube.com" else "https://www.youtube.com"
        val clientName = if (isMusic) "WEB_REMIX" else "WEB"
        val clientId = if (isMusic) "67" else "1"
        val clientVer = if (isMusic) "1.20250305.01.00" else "2.20250305.01.00"

        val payload = JSONObject().apply {
            put("browseId", browseId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", clientName)
                    put("clientVersion", clientVer)
                    put("hl", "en")
                    put("gl", "IN")
                })
            })
        }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val req = Request.Builder()
            .url("$origin/youtubei/v1/browse?prettyPrint=false")
            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Content-Type", "application/json")
            .header("Origin", origin)
            .header("Referer", "$origin/")
            .header("X-Origin", origin)
            .header("X-Goog-AuthUser", "0")
            .header("X-YouTube-Client-Name", clientId)
            .header("X-YouTube-Client-Version", clientVer)
            .header("Cookie", cookies)
            .header("Authorization", buildSapisidAuthHeader(cookies, sapisid, origin))
            .post(payload.toString().toRequestBody(mediaType))
            .build()

        try {
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Auth browse $browseId (music=$isMusic) HTTP ${resp.code}")
                    if (resp.code == 401 || resp.code == 403) {
                        AppConfig.setGoogleAuthVerified(ctx, false)
                    }
                    return@withContext null
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                if (isResponseLoggedOut(root)) {
                    Log.w(TAG, "Auth browse $browseId (music=$isMusic) rejected: YouTube returned loggedOut=true")
                    AppConfig.setGoogleAuthVerified(ctx, false)
                    return@withContext null
                }
                AppConfig.setGoogleAuthVerified(ctx, true)
                root
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Auth browse $browseId error: ${e.message}")
            null
        }
    }

    /**
     * Fetches and verifies the signed-in Google account display name from YouTube account_menu API.
     */
    suspend fun fetchAccountName(ctx: Context): String? = withContext(Dispatchers.IO) {
        refreshAuth(ctx)
        if (activeGoogleCookies.isBlank() || activeSapisid.isBlank()) return@withContext null

        suspend fun queryEndpoint(isMusic: Boolean): String? {
            val origin = if (isMusic) "https://music.youtube.com" else "https://www.youtube.com"
            val clientName = if (isMusic) "WEB_REMIX" else "WEB"
            val clientId = if (isMusic) "67" else "1"
            val clientVer = if (isMusic) "1.20250305.01.00" else "2.20250305.01.00"
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", clientName)
                        put("clientVersion", clientVer)
                        put("hl", "en")
                        put("gl", "IN")
                    })
                })
            }
            val req = Request.Builder()
                .url("$origin/youtubei/v1/account/account_menu?prettyPrint=false")
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Content-Type", "application/json")
                .header("Origin", origin)
                .header("Referer", "$origin/")
                .header("X-Origin", origin)
                .header("X-Goog-AuthUser", "0")
                .header("X-YouTube-Client-Name", clientId)
                .header("X-YouTube-Client-Version", clientVer)
                .header("Cookie", activeGoogleCookies)
                .header("Authorization", buildSapisidAuthHeader(activeGoogleCookies, activeSapisid, origin))
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            return try {
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
                respObj.use { resp ->
                    if (!resp.isSuccessful) return null
                    val root = JSONObject(resp.body?.string().orEmpty())
                    if (isResponseLoggedOut(root)) return null
                    var foundName: String? = null
                    fun scan(node: Any?) {
                        if (foundName != null || node == null) return
                        when (node) {
                            is JSONObject -> {
                                node.optJSONObject("activeAccountHeaderRenderer")?.let { hdr ->
                                    val name = extractRunsText(hdr.optJSONObject("accountName"))
                                    val handle = extractRunsText(hdr.optJSONObject("channelHandle"))
                                    val email = extractRunsText(hdr.optJSONObject("email"))
                                    foundName = listOf(name, handle, email).firstOrNull { it.isNotBlank() }
                                    return
                                }
                                val keys = node.keys()
                                while (keys.hasNext()) scan(node.opt(keys.next()))
                            }
                            is JSONArray -> {
                                for (i in 0 until node.length()) scan(node.opt(i))
                            }
                        }
                    }
                    scan(root)
                    foundName
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

        val name = queryEndpoint(isMusic = false) ?: queryEndpoint(isMusic = true)
        if (!name.isNullOrBlank()) {
            AppConfig.setGoogleAuthVerified(ctx, true)
        } else {
            AppConfig.setGoogleAuthVerified(ctx, false)
        }
        name
    }

    private fun parseMusicEntriesAndPlaylists(
        root: JSONObject?,
        outTracks: MutableList<MediaEntry>,
        outPlaylists: MutableList<MediaPlaylist>,
        seenVids: MutableSet<String>,
        seenBids: MutableSet<String>
    ) {
        if (root == null) return

        fun extractFlexColText(cols: JSONArray?, idx: Int): String {
            val col = cols?.optJSONObject(idx) ?: return ""
            return extractRunsText(col.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
        }

        fun scan(node: Any?) {
            if (node == null) return
            when (node) {
                is JSONObject -> {
                    // 1. Music track list item
                    node.optJSONObject("musicResponsiveListItemRenderer")?.let { r ->
                        val vid = r.optJSONObject("playlistItemData")?.optString("videoId", "").orEmpty()
                            .ifBlank {
                                r.optJSONObject("overlay")
                                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                                    ?.optJSONObject("content")
                                    ?.optJSONObject("musicPlayButtonRenderer")
                                    ?.optJSONObject("playNavigationEndpoint")
                                    ?.optJSONObject("watchEndpoint")
                                    ?.optString("videoId", "").orEmpty()
                            }
                            .ifBlank {
                                val cols = r.optJSONArray("flexColumns")
                                cols?.optJSONObject(0)
                                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                    ?.optJSONObject("text")
                                    ?.optJSONArray("runs")
                                    ?.optJSONObject(0)
                                    ?.optJSONObject("navigationEndpoint")
                                    ?.optJSONObject("watchEndpoint")
                                    ?.optString("videoId", "").orEmpty()
                            }
                        val cols = r.optJSONArray("flexColumns")
                        val title = extractFlexColText(cols, 0)
                        val sub = extractFlexColText(cols, 1).ifBlank { "YouTube Music" }
                        val thumb = extractBestThumb(r.optJSONObject("thumbnail"))
                        if (vid.length == 11 && title.isNotBlank() && seenVids.add(vid)) {
                            outTracks.add(
                                MediaEntry(
                                    title = title,
                                    subtitle = sub,
                                    url = "https://music.youtube.com/watch?v=$vid",
                                    sourceType = MediaSourceType.YT_MUSIC,
                                    thumbUrl = thumb.ifBlank { "https://i.ytimg.com/vi/$vid/sddefault.jpg" }
                                )
                            )
                        } else {
                            val rawBid = r.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("browseEndpoint")
                                ?.optString("browseId", "").orEmpty()
                                .ifBlank {
                                    r.optJSONObject("overlay")
                                        ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                                        ?.optJSONObject("content")
                                        ?.optJSONObject("musicPlayButtonRenderer")
                                        ?.optJSONObject("playNavigationEndpoint")
                                        ?.optJSONObject("watchPlaylistEndpoint")
                                        ?.optString("playlistId", "").orEmpty()
                                }
                            val bId = when {
                                rawBid == "LM" || rawBid == "FEmusic_liked_videos" -> "VLLM"
                                rawBid.startsWith("PL") || rawBid.startsWith("OLAK") || rawBid.startsWith("RDCLAK") -> "VL$rawBid"
                                else -> rawBid
                            }
                            if ((bId.startsWith("VL") || bId.startsWith("MPRE")) && title.isNotBlank() && seenBids.add(bId)) {
                                outPlaylists.add(MediaPlaylist(title, sub, bId, thumb, isMusic = true))
                            }
                        }
                        Unit
                    }

                    // 2. Music card item (Quick Picks / Playlists / Albums)
                    node.optJSONObject("musicTwoRowItemRenderer")?.let { r ->
                        val title = extractRunsText(r.optJSONObject("title"))
                        val sub = extractRunsText(r.optJSONObject("subtitle")).ifBlank { "YouTube Music" }
                        val thumb = extractBestThumb(r.optJSONObject("thumbnailRenderer"))
                        val nav = r.optJSONObject("navigationEndpoint")
                        val vid = nav?.optJSONObject("watchEndpoint")?.optString("videoId", "").orEmpty()
                        val rawBid = nav?.optJSONObject("browseEndpoint")?.optString("browseId", "").orEmpty()
                            .ifBlank { nav?.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId", "").orEmpty() }
                            .ifBlank {
                                r.optJSONObject("thumbnailOverlay")
                                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                                    ?.optJSONObject("content")
                                    ?.optJSONObject("musicPlayButtonRenderer")
                                    ?.optJSONObject("playNavigationEndpoint")
                                    ?.optJSONObject("watchPlaylistEndpoint")
                                    ?.optString("playlistId", "").orEmpty()
                            }
                        val bId = when {
                            rawBid == "LM" || rawBid == "FEmusic_liked_videos" -> "VLLM"
                            rawBid.startsWith("PL") || rawBid.startsWith("OLAK") || rawBid.startsWith("RDCLAK") -> "VL$rawBid"
                            else -> rawBid
                        }
                        if (vid.length == 11 && title.isNotBlank() && seenVids.add(vid)) {
                            outTracks.add(
                                MediaEntry(
                                    title = title,
                                    subtitle = sub,
                                    url = "https://music.youtube.com/watch?v=$vid",
                                    sourceType = MediaSourceType.YT_MUSIC,
                                    thumbUrl = thumb.ifBlank { "https://i.ytimg.com/vi/$vid/sddefault.jpg" }
                                )
                            )
                        } else if ((bId.startsWith("VL") || bId.startsWith("MPRE")) &&
                            title.isNotBlank() && seenBids.add(bId)
                        ) {
                            outPlaylists.add(MediaPlaylist(title, sub, bId, thumb, isMusic = true))
                        }
                        Unit
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k != "musicResponsiveListItemRenderer" && k != "musicTwoRowItemRenderer") {
                            scan(node.opt(k))
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) scan(node.opt(i))
                }
            }
        }
        scan(root)
    }

    fun parseClockDurationMs(raw: String): Long {
        val clean = raw.trim()
        if (clean.isBlank() || !clean.contains(":")) return 0L
        val parts = clean.split(":").mapNotNull { it.trim().toLongOrNull() }
        if (parts.size < 2 || parts.size > 3) return 0L
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    fun formatDurationShort(ms: Long): String {
        if (ms < 1000L) return ""
        val totalMin = ((ms + 30_000L) / 60_000L).toInt()
        if (totalMin < 1) return "${(ms / 1000L).coerceAtLeast(1L)}s"
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun extractLockupDurationText(lv: JSONObject): String {
        try {
            val overlays = lv.optJSONObject("contentImage")
                ?.optJSONObject("thumbnailViewModel")
                ?.optJSONArray("overlays") ?: return ""
            for (i in 0 until overlays.length()) {
                val badges = overlays.optJSONObject(i)
                    ?.optJSONObject("thumbnailOverlayBadgeViewModel")
                    ?.optJSONArray("thumbnailBadges") ?: continue
                for (j in 0 until badges.length()) {
                    val txt = badges.optJSONObject(j)
                        ?.optJSONObject("thumbnailBadgeViewModel")
                        ?.optString("text", "").orEmpty().trim()
                    if (txt.contains(":")) return txt
                }
            }
        } catch (_: Exception) {
        }
        return ""
    }

    private fun parseYouTubeEntriesAndPlaylists(
        root: JSONObject?,
        outVideos: MutableList<MediaEntry>,
        outPlaylists: MutableList<MediaPlaylist>,
        seenVids: MutableSet<String>,
        seenBids: MutableSet<String>
    ) {
        if (root == null) return

        fun scan(node: Any?) {
            if (node == null) return
            when (node) {
                is JSONObject -> {
                    // Standard videoRenderer / compactVideoRenderer / playlistVideoRenderer / gridVideoRenderer
                    val vidObj = node.optJSONObject("videoRenderer")
                        ?: node.optJSONObject("playlistVideoRenderer")
                        ?: node.optJSONObject("gridVideoRenderer")
                        ?: node.optJSONObject("compactVideoRenderer")
                    if (vidObj != null) {
                        val vid = vidObj.optString("videoId", "")
                        val title = extractRunsText(vidObj.optJSONObject("title"))
                        val chan = extractRunsText(vidObj.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vidObj.optJSONObject("shortBylineText")) }
                            .ifBlank { extractRunsText(vidObj.optJSONObject("longBylineText")) }
                            .ifBlank { "YouTube" }
                        val len = extractRunsText(vidObj.optJSONObject("lengthText"))
                        val durMs = parseClockDurationMs(len)
                        val durLbl = if (durMs > 0L) formatDurationShort(durMs) else len
                        val sub = if (len.isNotBlank()) "$chan • $len" else chan
                        if (vid.length == 11 && title.isNotBlank() && seenVids.add(vid)) {
                            outVideos.add(
                                MediaEntry(
                                    title = title,
                                    subtitle = sub,
                                    url = "https://www.youtube.com/watch?v=$vid",
                                    sourceType = MediaSourceType.YOUTUBE,
                                    thumbUrl = "https://i.ytimg.com/vi/$vid/sddefault.jpg",
                                    durationMs = durMs,
                                    durationLabel = durLbl
                                )
                            )
                        }
                    }

                    // Newer 2025-2026 YouTube Home lockupViewModel (videos & playlists!)
                    node.optJSONObject("lockupViewModel")?.let { lv ->
                        val contentType = lv.optString("contentType", "")
                        val contentId = lv.optString("contentId", "")
                        val meta = lv.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        val title = extractRunsText(meta?.optJSONObject("title"))
                        val subRows = meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
                        val sub = subRows?.optJSONObject(0)?.optJSONArray("metadataParts")
                            ?.optJSONObject(0)?.optJSONObject("text")?.optString("content", "").orEmpty()
                            .ifBlank { "YouTube" }
                        if (contentType.contains("VIDEO", ignoreCase = true) && contentId.length == 11 && title.isNotBlank() && seenVids.add(contentId)) {
                            val lvLen = extractLockupDurationText(lv)
                            val lvDurMs = parseClockDurationMs(lvLen)
                            val lvDurLbl = if (lvDurMs > 0L) formatDurationShort(lvDurMs) else lvLen
                            val finalSub = if (lvLen.isNotBlank() && !sub.contains(lvLen)) "$sub • $lvLen" else sub
                            outVideos.add(
                                MediaEntry(
                                    title = title,
                                    subtitle = finalSub,
                                    url = "https://www.youtube.com/watch?v=$contentId",
                                    sourceType = MediaSourceType.YOUTUBE,
                                    thumbUrl = "https://i.ytimg.com/vi/$contentId/sddefault.jpg",
                                    durationMs = lvDurMs,
                                    durationLabel = lvDurLbl
                                )
                            )
                        } else if (contentType.contains("PLAYLIST", ignoreCase = true) && contentId.isNotBlank() && title.isNotBlank()) {
                            val bId = if (contentId.startsWith("VL")) contentId else "VL$contentId"
                            val pThumb = extractBestThumb(
                                lv.optJSONObject("contentImage")
                                    ?.optJSONObject("collectionThumbnailViewModel")
                                    ?.optJSONObject("primaryThumbnail")
                                    ?.optJSONObject("thumbnailViewModel")
                                    ?.optJSONObject("image")
                            ).ifBlank {
                                extractBestThumb(lv.optJSONObject("contentImage")?.optJSONObject("thumbnailViewModel")?.optJSONObject("image"))
                            }
                            if (seenBids.add(bId)) {
                                outPlaylists.add(MediaPlaylist(title, sub, bId, pThumb, isMusic = false))
                            }
                        }
                        Unit
                    }

                    // Playlist renderers (gridPlaylistRenderer / playlistRenderer)
                    val plObj = node.optJSONObject("gridPlaylistRenderer") ?: node.optJSONObject("playlistRenderer")
                    if (plObj != null) {
                        val pid = plObj.optString("playlistId", "")
                        val title = extractRunsText(plObj.optJSONObject("title"))
                        val count = extractRunsText(plObj.optJSONObject("videoCountText")).ifBlank { "Playlist" }
                        if (pid.isNotBlank() && title.isNotBlank()) {
                            val bId = if (pid.startsWith("VL")) pid else "VL$pid"
                            val pThumb = extractBestThumb(plObj.optJSONObject("thumbnail"))
                            if (seenBids.add(bId)) {
                                outPlaylists.add(MediaPlaylist(title, count, bId, pThumb, isMusic = false))
                            }
                        }
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k !in listOf("videoRenderer", "playlistVideoRenderer", "gridVideoRenderer", "compactVideoRenderer", "lockupViewModel", "gridPlaylistRenderer", "playlistRenderer")) {
                            scan(node.opt(k))
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) scan(node.opt(i))
                }
            }
        }
        scan(root)
    }

    /**
     * Fetches the logged-in user's real YouTube Music Playlists, Liked Songs, Library, and Personalized Home Picks!
     */
    suspend fun fetchPersonalizedMusicFeed(ctx: Context): PersonalizedFeed = coroutineScope {
        val playlistsDef = async { postAuthenticatedBrowse(ctx, "FEmusic_liked_playlists", isMusic = true) }
        val libraryDef = async { postAuthenticatedBrowse(ctx, "FEmusic_library_landing", isMusic = true) }
        val homeDef = async { postAuthenticatedBrowse(ctx, "FEmusic_home", isMusic = true) }
        val histDef = async { postAuthenticatedBrowse(ctx, "FEmusic_history", isMusic = true) }
        val likedDef = async { postAuthenticatedBrowse(ctx, "VLLM", isMusic = true) }

        val tracks = mutableListOf<MediaEntry>()
        val playlists = mutableListOf<MediaPlaylist>()
        val seenVids = HashSet<String>()
        val seenBids = HashSet<String>()

        val plJson = playlistsDef.await()
        val libJson = libraryDef.await()
        val homeJson = homeDef.await()
        val histJson = histDef.await()
        val likedJson = likedDef.await()

        val hasRealSession = (plJson != null || libJson != null || homeJson != null || histJson != null || likedJson != null)
        if (!hasRealSession) {
            return@coroutineScope PersonalizedFeed(playlists = emptyList(), items = emptyList(), isPersonalized = false)
        }

        val likedTracks = mutableListOf<MediaEntry>()
        parseMusicEntriesAndPlaylists(likedJson, likedTracks, mutableListOf(), HashSet(), HashSet())
        likedTracks.forEach { t ->
            if (t.url.isNotBlank() && AppConfig.getTrackReaction(ctx, t.url) == 0) {
                AppConfig.setTrackReaction(ctx, t.url, 1)
            }
        }
        val likedThumb = likedTracks.firstOrNull()?.thumbUrl.orEmpty()
        val likedSub = if (likedTracks.isNotEmpty()) "${likedTracks.size}+ songs" else "Your Music"
        playlists.add(MediaPlaylist("Liked Songs", likedSub, "VLLM", likedThumb, isMusic = true))
        seenBids.add("VLLM")

        // Prioritize user's actual listening history + personalized home picks + library!
        parseMusicEntriesAndPlaylists(histJson, tracks, playlists, seenVids, seenBids)
        parseMusicEntriesAndPlaylists(homeJson, tracks, playlists, seenVids, seenBids)
        parseMusicEntriesAndPlaylists(plJson, tracks, playlists, seenVids, seenBids)
        parseMusicEntriesAndPlaylists(libJson, tracks, playlists, seenVids, seenBids)
        if (tracks.size < 12 && likedTracks.isNotEmpty()) {
            for (t in likedTracks) {
                val vid = extractVideoId(t.url) ?: continue
                if (seenVids.add(vid)) tracks.add(t)
            }
        }
        // Fallback: also pull user's personal YouTube playlists if YouTube Music playlist tab returned few
        if (playlists.size <= 2) {
            val ytPlJson = postAuthenticatedBrowse(ctx, "FEplaylist_aggregation", isMusic = false)
            val ytPlList = mutableListOf<MediaPlaylist>()
            parseYouTubeEntriesAndPlaylists(ytPlJson, mutableListOf(), ytPlList, HashSet(), HashSet())
            ytPlList.forEach { p ->
                if (seenBids.add(p.browseId)) {
                    playlists.add(p.copy(isMusic = true))
                }
            }
        }
        val cleanTracks = AiMusicFilter.filterEntries(ctx, tracks, isMusic = true)
        PersonalizedFeed(playlists = playlists.take(24), items = cleanTracks.take(36), isPersonalized = true)
    }

    /**
     * Fetches the logged-in user's real YouTube Home Suggested Videos + History / Watch Later / Liked / Personal Playlists!
     */
    suspend fun fetchPersonalizedYouTubeFeed(ctx: Context): PersonalizedFeed = coroutineScope {
        val homeDef = async { postAuthenticatedBrowse(ctx, "FEwhat_to_watch", isMusic = false) }
        val libDef = async { postAuthenticatedBrowse(ctx, "FEplaylist_aggregation", isMusic = false) }
        val fLibDef = async { postAuthenticatedBrowse(ctx, "FElibrary", isMusic = false) }

        val videos = mutableListOf<MediaEntry>()
        val playlists = mutableListOf<MediaPlaylist>()
        val seenVids = HashSet<String>()
        val seenBids = HashSet<String>()

        val homeJson = homeDef.await()
        val libJson = libDef.await()
        val fLibJson = fLibDef.await()

        val hasRealSession = (homeJson != null || libJson != null || fLibJson != null)
        if (!hasRealSession) {
            return@coroutineScope PersonalizedFeed(playlists = emptyList(), items = emptyList(), isPersonalized = false)
        }

        playlists.add(MediaPlaylist("History", "Watched", "FEhistory", isMusic = false))
        playlists.add(MediaPlaylist("Watch Later", "Saved", "VLWL", isMusic = false))
        playlists.add(MediaPlaylist("Liked Videos", "Liked", "VLLL", isMusic = false))
        seenBids.add("FEhistory")
        seenBids.add("VLWL")
        seenBids.add("VLLL")

        parseYouTubeEntriesAndPlaylists(homeJson, videos, playlists, seenVids, seenBids)
        parseYouTubeEntriesAndPlaylists(libJson, videos, playlists, seenVids, seenBids)
        parseYouTubeEntriesAndPlaylists(fLibJson, videos, playlists, seenVids, seenBids)
        PersonalizedFeed(playlists = playlists.take(20), items = videos.take(36), isPersonalized = true)
    }

    /**
     * Loads tracks/videos inside any user playlist (`VLLM`, `VLWL`, `VLLL`, or personal `VLPL...`).
     */
    suspend fun fetchPlaylistItems(ctx: Context, browseId: String, isMusic: Boolean): List<MediaEntry> {
        val json = postAuthenticatedBrowse(ctx, browseId, isMusic = isMusic) ?: return emptyList()
        val entries = mutableListOf<MediaEntry>()
        val dummyPl = mutableListOf<MediaPlaylist>()
        val seenVids = HashSet<String>()
        val seenBids = HashSet<String>()
        if (isMusic) {
            parseMusicEntriesAndPlaylists(json, entries, dummyPl, seenVids, seenBids)
            if (entries.isEmpty()) {
                val ytFallback = postAuthenticatedBrowse(ctx, browseId, isMusic = false)
                parseYouTubeEntriesAndPlaylists(ytFallback, entries, dummyPl, seenVids, seenBids)
                entries.replaceAll { it.copy(sourceType = MediaSourceType.YT_MUSIC) }
            }
        } else {
            parseYouTubeEntriesAndPlaylists(json, entries, dummyPl, seenVids, seenBids)
        }
        val filtered = AiMusicFilter.filterEntries(ctx, entries, isMusic = isMusic)
        return filtered.take(50)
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

    private suspend fun probeDirectByteUrl(url: String, userAgent: String): Boolean {
        if (url.isBlank()) return false
        return try {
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Direct probe exception: ${e.message}")
            false
        }
    }

    private suspend fun probeHlsManifestAndSegment(masterUrl: String, userAgent: String): Boolean {
        if (masterUrl.isBlank()) return false
        return try {
            val reqM = Request.Builder().url(masterUrl).header("User-Agent", userAgent).build()
            val (callM, respM) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqM)
            val m3u8 = respM.use { r ->
                if (r.code != 200) return false
                TurboNetwork.readBoundedString(r, callM, maxBytes = 128_000)
            }
            if (!m3u8.contains("#EXTM3U")) return false

            val firstChild = m3u8.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                ?: return false

            val segmentUrl = if (firstChild.contains(".m3u8") || firstChild.contains("manifest.googlevideo.com")) {
                val reqC = Request.Builder().url(firstChild).header("User-Agent", userAgent).build()
                val (callC, respC) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqC)
                val subText = respC.use { r ->
                    if (r.code != 200) return false
                    TurboNetwork.readBoundedString(r, callC, maxBytes = 128_000)
                }
                subText.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                    ?: return false
            } else {
                firstChild
            }

            val reqS = Request.Builder()
                .url(segmentUrl)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .build()
            val (callS, respS) = TurboNetwork.executeCancellable(TurboNetwork.mediaClient, reqS)
            respS.use { r ->
                val ok = r.code == 200 || r.code == 206
                try { callS.cancel() } catch (_: Exception) {}
                ok
            }
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            cachedVisitorData
        }
    }

    private val VIDEO_MUSIC_REGEX = Regex(
        """\b(full\s*video|official\s*video|music\s*video|video\s*song|lyrical\s*video|4k\s*video|hd\s*video|8k\s*video|teaser|trailer|behind\s*the\s*scenes|making\s*of|status\s*video|whatsapp\s*status|jukebox|mashup\s*video|shorts)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun prioritizePureMusicTracks(entries: List<MediaEntry>): List<MediaEntry> {
        if (entries.isEmpty()) return entries
        val pureTracks = entries.filter { e ->
            val hay = "${e.title} ${e.subtitle}"
            !VIDEO_MUSIC_REGEX.containsMatchIn(hay)
        }.sortedByDescending { e ->
            // Prefer official Topic / audio tracks and typical song durations (1.5m - 9m)
            var s = 0
            if (e.subtitle.contains("Topic", ignoreCase = true)) s += 4
            if (e.url.contains("music.youtube.com", ignoreCase = true)) s += 2
            if (e.durationMs in 75_000L..540_000L) s += 2
            s
        }
        return if (pureTracks.isNotEmpty()) pureTracks else entries
    }

    suspend fun search(ctx: Context, query: String, isMusic: Boolean): List<MediaEntry> = withContext(Dispatchers.IO) {
        init(ctx)
        fun mapStreams(items: List<StreamInfoItem>): List<MediaEntry> = items.take(30).map { item ->
            val vid = extractVideoId(item.url).orEmpty()
            val durMs = if (item.duration > 0L) item.duration * 1000L else 0L
            val durLbl = if (durMs > 0L) formatDurationShort(durMs) else ""
            val baseSub = item.uploaderName ?: if (isMusic) "Music" else "YouTube"
            MediaEntry(
                title = item.name ?: "Untitled",
                subtitle = if (durLbl.isNotBlank() && !isMusic) "$baseSub • $durLbl" else baseSub,
                url = if (isMusic && vid.isNotBlank()) "https://music.youtube.com/watch?v=$vid" else item.url,
                sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else "",
                durationMs = durMs,
                durationLabel = durLbl
            )
        }
        val filter = if (isMusic) listOf("music_songs") else listOf("videos")
        val extractor = ServiceList.YouTube.getSearchExtractor(query, filter, "")
        extractor.fetchPage()
        val rawResults = mapStreams(extractor.initialPage.items.filterIsInstance<StreamInfoItem>())
        val filtered = AiMusicFilter.filterEntries(ctx, rawResults, isMusic = isMusic)
        if (!isMusic) return@withContext filtered.take(18)

        // Highest priority: pure official music tracks only; fall back to video music tracks ONLY if zero music tracks exist
        val pureOnly = prioritizePureMusicTracks(filtered)
        if (pureOnly.isNotEmpty()) return@withContext pureOnly.take(18)

        // Last-resort fallback: music_videos if music_songs returned nothing at all
        try {
            val vidExt = ServiceList.YouTube.getSearchExtractor(query, listOf("music_videos"), "")
            vidExt.fetchPage()
            val vidRaw = mapStreams(vidExt.initialPage.items.filterIsInstance<StreamInfoItem>())
            AiMusicFilter.filterEntries(ctx, vidRaw, isMusic = true).take(14)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchRelatedSongs(ctx: Context, ytUrl: String, isMusic: Boolean): List<MediaEntry> =
        withContext(Dispatchers.IO) {
            init(ctx)
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
                val rawRelated = info.relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .take(26)
                    .map { item ->
                        val vid = extractVideoId(item.url).orEmpty()
                        val durMs = if (item.duration > 0L) item.duration * 1000L else 0L
                        val durLbl = if (durMs > 0L) formatDurationShort(durMs) else ""
                        val baseSub = item.uploaderName ?: if (isMusic) "Music Radio" else "Up Next"
                        MediaEntry(
                            title = item.name ?: "Untitled",
                            subtitle = if (durLbl.isNotBlank() && !isMusic) "$baseSub • $durLbl" else baseSub,
                            url = if (isMusic && vid.isNotBlank()) "https://music.youtube.com/watch?v=$vid" else item.url,
                            sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                            thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else "",
                            durationMs = durMs,
                            durationLabel = durLbl
                        )
                    }
                val filtered = AiMusicFilter.filterEntries(ctx, rawRelated, isMusic = isMusic)
                (if (isMusic) prioritizePureMusicTracks(filtered) else filtered).take(14)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }

    /**
     * Always selects the absolute highest-fidelity audio stream for music & video playback:
     * Priority: 256k Opus (itag 774) > 256k AAC (itag 141) > 160k Opus (itag 251) > 128k AAC (itag 140) > lower tiers.
     * Avoids artificial MP4 bias that previously caused 48k/128k AAC to beat 160k/256k Opus, and avoids DRC-compressed tracks.
     */
    private fun scoreAudioFormat(
        bitrateBps: Int,
        mimeType: String,
        itag: Int = 0,
        audioQuality: String = "",
        isDrc: Boolean = false
    ): Int {
        val m = mimeType.lowercase(Locale.US)
        val q = audioQuality.uppercase(Locale.US)
        var score = bitrateBps.coerceAtLeast(0)
        // Prefer Opus (48kHz transparent) over equivalent-bitrate AAC
        if (m.contains("opus") || m.contains("webm")) score += 22_000
        // Explicit studio/high-tier YouTube itag bonuses
        when (itag) {
            774 -> score += 120_000 // 256 kbps Opus (YT Music High)
            141 -> score += 100_000 // 256 kbps AAC-LC (YT Music High)
            251 -> score += 45_000  // 160 kbps Opus 48kHz (Highest Free Tier)
            258, 327, 328 -> score += 90_000 // 384k/256k surround AAC/EC-3
            140 -> score += 15_000  // 128 kbps AAC-LC
        }
        if (q.contains("HIGH")) score += 30_000
        else if (q.contains("MEDIUM")) score += 10_000
        // Keep full dynamic range on car audio: avoid DRC-squashed copies when non-DRC exists
        if (isDrc || m.contains("-drc")) score -= 40_000
        return score
    }

    private suspend fun fetchViaInnertube(
        ctx: Context,
        videoId: String,
        audioOnly: Boolean,
        skipUrls: Set<String>,
        maxHeight: Int = 720
    ): YtPlayableStream? {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val visitorData = getVisitorData()
        val bearer = activeBearerToken.ifBlank { AppConfig.getMicroGOAuthToken(ctx) }
        val cookies = activeGoogleCookies.ifBlank { AppConfig.getGoogleCookies(ctx) }
        val sapisid = activeSapisid.ifBlank { AppConfig.getGoogleSapisid(ctx) }
        val hasAnyAuth = bearer.isNotBlank() || (cookies.isNotBlank() && sapisid.isNotBlank())
        val baseClients = clients.filter { !it.musicOnly || audioOnly }
        // For Music: prioritize ANDROID_MUSIC (unlocks 256k Premium / 160k Opus) & ANDROID_VR (160k Opus) ahead of iOS AAC-only clients!
        val orderedClients = if (audioOnly) {
            baseClients.sortedBy { c ->
                when {
                    c.name == "ANDROID_MUSIC" && hasAnyAuth -> 0
                    c.name == "ANDROID_VR" -> 1
                    c.name == "ANDROID_MUSIC" -> 2
                    c.name == "WEB_EMBEDDED_PLAYER" -> 3
                    else -> 4
                }
            }
        } else {
            baseClients
        }

        for (c in orderedClients) {
            val authModes = when {
                !hasAnyAuth -> listOf(false)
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
                    val origin = if (c.musicOnly) "https://music.youtube.com" else "https://www.youtube.com"
                    val endpoint = "$origin/youtubei/v1/player?prettyPrint=false"
                    val reqBuilder = Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", c.userAgent)
                        .header("Content-Type", "application/json")
                        .header("X-YouTube-Client-Name", c.id)
                        .header("X-YouTube-Client-Version", c.version)
                        .post(payload.toString().toRequestBody(mediaType))

                    if (visitorData.isNotBlank()) reqBuilder.header("X-Goog-Visitor-Id", visitorData)
                    if (useAuth) {
                        if (cookies.isNotBlank() && sapisid.isNotBlank()) {
                            reqBuilder.header("Origin", origin)
                            reqBuilder.header("X-Origin", origin)
                            reqBuilder.header("X-Goog-AuthUser", "0")
                            reqBuilder.header("Cookie", cookies)
                            reqBuilder.header("Authorization", buildSapisidAuthHeader(cookies, sapisid, origin))
                        } else if (bearer.isNotBlank()) {
                            reqBuilder.header("Authorization", "Bearer $bearer")
                        }
                    }

                    val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, reqBuilder.build())
                    val candidates = mutableListOf<YtPlayableStream>()

                    respObj.use { resp ->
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
                        // Prefer adaptive HLS first for video playback so ExoPlayer dynamically adapts 360p/480p/720p/1080p seamlessly!
                        if (!audioOnly && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, isHls = true, sourceLabel = "${c.name}:HLS"))
                        }

                        var bestAudioUrl = ""
                        var bestAudioScore = Int.MIN_VALUE
                        var bestAudioTag = "HQ"
                        val variantsByHeight = LinkedHashMap<Int, Pair<Int, String>>() // height -> (codecScore, url)
                        val adaptive = streaming.optJSONArray("adaptiveFormats")
                        if (adaptive != null) {
                            for (i in 0 until adaptive.length()) {
                                val f = adaptive.getJSONObject(i)
                                val mime = f.optString("mimeType", "")
                                val u = f.optString("url", "")
                                if (u.isBlank()) continue
                                val br = maxOf(f.optInt("averageBitrate", 0), f.optInt("bitrate", 0))
                                if (mime.startsWith("audio/")) {
                                    val itag = f.optInt("itag", 0)
                                    val aq = f.optString("audioQuality", "")
                                    val isDrc = f.optBoolean("isDrc", false) || f.optJSONObject("audioTrack")?.optString("id", "")?.contains("drc", ignoreCase = true) == true
                                    val score = scoreAudioFormat(br, mime, itag, aq, isDrc)
                                    if (score > bestAudioScore) {
                                        bestAudioScore = score
                                        bestAudioUrl = u
                                        val kbps = (br / 1000).coerceAtLeast(0)
                                        val codec = if (mime.contains("opus", ignoreCase = true)) "Opus" else "AAC"
                                        bestAudioTag = "${kbps}k $codec"
                                    }
                                } else if (!audioOnly && mime.startsWith("video/")) {
                                    val h = f.optInt("height", 0)
                                    if (h in 240..1080) {
                                        val h264Score = (if (mime.contains("avc1") || mime.contains("mp4")) 10_000_000 else 0) + br
                                        val existing = variantsByHeight[h]
                                        if (existing == null || h264Score > existing.first) {
                                            variantsByHeight[h] = h264Score to u
                                        }
                                    }
                                }
                            }
                        }

                        val cleanVariants = variantsByHeight.mapValues { it.value.second }
                        val targetCap = maxHeight.coerceIn(360, 1080)
                        val chosenHeight = cleanVariants.keys.filter { it <= targetCap }.maxOrNull()
                            ?: cleanVariants.keys.minOrNull()
                            ?: 0
                        val bestVideoUrl = cleanVariants[chosenHeight].orEmpty()

                        if (audioOnly && bestAudioUrl.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = bestAudioUrl, userAgent = c.userAgent, sourceLabel = "${c.name}:Audio ($bestAudioTag)"))
                        } else if (!audioOnly && bestVideoUrl.isNotBlank() && bestAudioUrl.isNotBlank()) {
                            candidates.add(
                                YtPlayableStream(
                                    videoUrl = bestVideoUrl,
                                    audioUrl = bestAudioUrl,
                                    userAgent = c.userAgent,
                                    sourceLabel = "${c.name}:${chosenHeight}p",
                                    selectedHeight = chosenHeight,
                                    videoVariants = cleanVariants
                                )
                            )
                        }

                        val formats = streaming.optJSONArray("formats")
                        if (formats != null && formats.length() > 0) {
                            var bestMuxUrl = ""
                            var bestH = -1
                            var fallbackMuxUrl = ""
                            var fallbackH = Int.MAX_VALUE
                            for (i in 0 until formats.length()) {
                                val f = formats.getJSONObject(i)
                                val u = f.optString("url", "")
                                val h = f.optInt("height", 0)
                                if (u.isBlank()) continue
                                if (h in 1..targetCap && h >= bestH) {
                                    bestH = h
                                    bestMuxUrl = u
                                }
                                if (h > 0 && h < fallbackH) {
                                    fallbackH = h
                                    fallbackMuxUrl = u
                                }
                            }
                            val pickedMux = bestMuxUrl.ifBlank { fallbackMuxUrl }
                            val pickedH = if (bestMuxUrl.isNotBlank()) bestH else if (fallbackH < Int.MAX_VALUE) fallbackH else 0
                            if (pickedMux.isNotBlank()) {
                                candidates.add(
                                    YtPlayableStream(
                                        videoUrl = pickedMux,
                                        userAgent = c.userAgent,
                                        sourceLabel = "${c.name}:Muxed${if (pickedH > 0) " ${pickedH}p" else ""}",
                                        selectedHeight = pickedH
                                    )
                                )
                            }
                        }

                        if (audioOnly && hls.isNotBlank()) {
                            candidates.add(YtPlayableStream(videoUrl = hls, userAgent = c.userAgent, isHls = true, sourceLabel = "${c.name}:HLS"))
                        }
                    }

                    for (cand in candidates) {
                        verifyStream(cand, skipUrls)?.let { return it }
                    }
                } catch (e: CancellationException) {
                    throw e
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
                    var bestScore = Int.MIN_VALUE
                    if (audioArr != null) {
                        for (i in 0 until audioArr.length()) {
                            val a = audioArr.getJSONObject(i)
                            val u = a.optString("url")
                            val br = a.optInt("bitrate", 0)
                            val mime = a.optString("mimeType", "") + " " + a.optString("codec", "")
                            val itag = a.optInt("itag", 0)
                            val qual = a.optString("quality", "")
                            val sc = scoreAudioFormat(br, mime, itag, qual)
                            if (u.isNotBlank() && sc > bestScore) {
                                bestScore = sc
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
                        var bestInvUrl = ""
                        var bestInvScore = Int.MIN_VALUE
                        for (i in 0 until af.length()) {
                            val f = af.getJSONObject(i)
                            val u = f.optString("url")
                            val type = f.optString("type")
                            if (u.isNotBlank() && type.startsWith("audio/")) {
                                val br = f.optString("bitrate").toIntOrNull() ?: f.optInt("bitrate", 0)
                                val itag = f.optString("itag").toIntOrNull() ?: f.optInt("itag", 0)
                                val aq = f.optString("audioQuality", "")
                                val sc = scoreAudioFormat(br, type, itag, aq)
                                if (sc > bestInvScore) {
                                    bestInvScore = sc
                                    bestInvUrl = u
                                }
                            }
                        }
                        if (bestInvUrl.isNotBlank()) {
                            return@use YtPlayableStream(videoUrl = bestInvUrl, userAgent = inferUserAgentForUrl(bestInvUrl), sourceLabel = "Invidious:Audio HQ")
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

    /**
     * Strictly resolves a pure AUDIO-ONLY downloadable stream (audio/mp4 m4a or audio/webm opus).
     * NEVER returns a muxed video stream (itag 18/22) or HLS (.m3u8) playlist.
     */
    suspend fun getStrictAudioDownloadStream(
        ctx: Context,
        ytUrl: String
    ): YtPlayableStream? = withContext(Dispatchers.IO) {
        val primary = getPlayableStream(ctx, ytUrl, audioOnly = true, maxHeight = 360)
        if (primary != null && !primary.isHls && !primary.sourceLabel.contains("Muxed", ignoreCase = true)) {
            val u = primary.videoUrl
            if (u.isNotBlank() && !u.contains(".m3u8", ignoreCase = true) && !u.contains("mime=video", ignoreCase = true)) {
                return@withContext primary
            }
        }
        // Fallback: NewPipe pure audioStreams only (preferring audio/mp4 M4A or high-bitrate Opus)
        try {
            init(ctx)
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val itagRe = Regex("[?&]itag=(\\d+)")
            val best = info.audioStreams
                .filter { st ->
                    val u = st.content.orEmpty()
                    val m = st.format?.mimeType.orEmpty().lowercase(Locale.US)
                    u.isNotBlank() && !u.contains(".m3u8", ignoreCase = true) && (m.startsWith("audio/") || u.contains("mime=audio", ignoreCase = true))
                }
                .maxByOrNull { st ->
                    val bps = if (st.averageBitrate in 1..2000) st.averageBitrate * 1000 else st.averageBitrate
                    val mime = st.format?.mimeType.orEmpty()
                    val itag = itagRe.find(st.content.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    scoreAudioFormat(bps, mime, itag)
                }
                ?.content
            if (!best.isNullOrBlank()) {
                return@withContext YtPlayableStream(
                    videoUrl = best,
                    userAgent = inferUserAgentForUrl(best),
                    isHls = false,
                    sourceLabel = "NPE:StrictAudio"
                )
            }
        } catch (_: Exception) {}
        null
    }

    suspend fun getPlayableStream(
        ctx: Context,
        ytUrl: String,
        audioOnly: Boolean,
        skipUrls: Set<String> = emptySet(),
        maxHeight: Int = 720
    ): YtPlayableStream? = withContext(Dispatchers.IO) {
        init(ctx)
        val videoId = extractVideoId(ytUrl)
        val capH = maxHeight.coerceIn(360, 1080)
        Log.i(TAG, "Resolving videoId=$videoId audioOnly=$audioOnly maxHeight=${capH}p skipCount=${skipUrls.size}")

        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(ctx, videoId, audioOnly, skipUrls, capH)?.let { return@withContext it }
        }

        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
            val npCandidates = mutableListOf<YtPlayableStream>()

            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) {
                val ua = inferUserAgentForUrl(hls)
                npCandidates.add(YtPlayableStream(videoUrl = hls, userAgent = ua, isHls = true, sourceLabel = "NPE:HLS"))
            }

            val itagRe = Regex("[?&]itag=(\\d+)")
            val bestAudio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { st ->
                    val bps = if (st.averageBitrate in 1..2000) st.averageBitrate * 1000 else st.averageBitrate
                    val mime = st.format?.mimeType.orEmpty()
                    val itag = itagRe.find(st.content.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    scoreAudioFormat(bps, mime, itag)
                }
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
                val npeVariants = LinkedHashMap<Int, Pair<Int, String>>()
                info.videoOnlyStreams.forEach { vs ->
                    val u = vs.content
                    val h = streamHeight(vs)
                    if (!u.isNullOrBlank() && h in 240..1080) {
                        val score = (if (vs.format?.mimeType?.contains("mp4") == true) 10_000_000 else 0) + vs.bitrate
                        val cur = npeVariants[h]
                        if (cur == null || score > cur.first) npeVariants[h] = score to u
                    }
                }
                val npeMap = npeVariants.mapValues { it.value.second }
                val npeH = npeMap.keys.filter { it <= capH }.maxOrNull() ?: npeMap.keys.minOrNull() ?: 0
                val bestVideoOnly = npeMap[npeH]
                if (!bestVideoOnly.isNullOrBlank() && !bestAudio.isNullOrBlank()) {
                    val ua = inferUserAgentForUrl(bestVideoOnly)
                    npCandidates.add(
                        YtPlayableStream(
                            videoUrl = bestVideoOnly,
                            audioUrl = bestAudio,
                            userAgent = ua,
                            sourceLabel = "NPE:${npeH}p",
                            selectedHeight = npeH,
                            videoVariants = npeMap
                        )
                    )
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "NPE fallback error: ${e.message}")
        }

        if (!videoId.isNullOrBlank()) {
            fetchViaPipedAndInvidious(videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

        Log.e(TAG, "All stream sources failed for videoId=$videoId")
        null
    }
}
