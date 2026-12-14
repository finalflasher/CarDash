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
    val sourceLabel: String = ""
)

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
        val clientVer = if (isMusic) "1.20260708.01.00" else "2.20260708.01.00"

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
                    return@withContext null
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Auth browse $browseId error: ${e.message}")
            null
        }
    }

    /**
     * Fetches the signed-in Google account display name from YouTube account_menu API.
     */
    suspend fun fetchAccountName(ctx: Context): String? = withContext(Dispatchers.IO) {
        refreshAuth(ctx)
        if (activeGoogleCookies.isBlank() || activeSapisid.isBlank()) return@withContext null
        val origin = "https://www.youtube.com"
        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20260708.01.00")
                    put("hl", "en")
                    put("gl", "IN")
                })
            })
        }
        val req = Request.Builder()
            .url("$origin/youtubei/v1/account/account_menu?prettyPrint=false")
            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
            .header("Content-Type", "application/json")
            .header("Origin", origin)
            .header("Referer", "$origin/")
            .header("X-Origin", origin)
            .header("X-Goog-AuthUser", "0")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", "2.20260708.01.00")
            .header("Cookie", activeGoogleCookies)
            .header("Authorization", buildSapisidAuthHeader(activeGoogleCookies, activeSapisid, origin))
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        try {
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val root = JSONObject(resp.body?.string().orEmpty())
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
        val likedDef = async { postAuthenticatedBrowse(ctx, "VLLM", isMusic = true) }

        val tracks = mutableListOf<MediaEntry>()
        val playlists = mutableListOf<MediaPlaylist>()
        val seenVids = HashSet<String>()
        val seenBids = HashSet<String>()

        val plJson = playlistsDef.await()
        val libJson = libraryDef.await()
        val homeJson = homeDef.await()
        val likedJson = likedDef.await()

        val likedTracks = mutableListOf<MediaEntry>()
        val dummyLikedPl = mutableListOf<MediaPlaylist>()
        parseMusicEntriesAndPlaylists(likedJson, likedTracks, dummyLikedPl, HashSet(), HashSet())
        val likedThumb = likedTracks.firstOrNull()?.thumbUrl.orEmpty()
        val likedSub = if (likedTracks.isNotEmpty()) "${likedTracks.size}+ songs" else "Your Music"
        playlists.add(MediaPlaylist("Liked Songs", likedSub, "VLLM", likedThumb, isMusic = true))
        seenBids.add("VLLM")

        parseMusicEntriesAndPlaylists(plJson, tracks, playlists, seenVids, seenBids)
        parseMusicEntriesAndPlaylists(libJson, tracks, playlists, seenVids, seenBids)
        parseMusicEntriesAndPlaylists(homeJson, tracks, playlists, seenVids, seenBids)
        if (tracks.size < 10 && likedTracks.isNotEmpty()) {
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
        val authed = (plJson != null || libJson != null || homeJson != null || likedJson != null) &&
            (tracks.isNotEmpty() || playlists.size > 1 || likedTracks.isNotEmpty())
        PersonalizedFeed(playlists = playlists.take(24), items = tracks.take(32), isPersonalized = authed)
    }

    /**
     * Fetches the logged-in user's real YouTube Home Suggested Videos + Watch Later / Liked / Personal Playlists!
     */
    suspend fun fetchPersonalizedYouTubeFeed(ctx: Context): PersonalizedFeed = coroutineScope {
        val homeDef = async { postAuthenticatedBrowse(ctx, "FEwhat_to_watch", isMusic = false) }
        val libDef = async { postAuthenticatedBrowse(ctx, "FEplaylist_aggregation", isMusic = false) }
        val fLibDef = async { postAuthenticatedBrowse(ctx, "FElibrary", isMusic = false) }

        val videos = mutableListOf<MediaEntry>()
        val playlists = mutableListOf<MediaPlaylist>()
        val seenVids = HashSet<String>()
        val seenBids = HashSet<String>()

        playlists.add(MediaPlaylist("Watch Later", "Saved", "VLWL", isMusic = false))
        playlists.add(MediaPlaylist("Liked Videos", "Liked", "VLLL", isMusic = false))
        seenBids.add("VLWL")
        seenBids.add("VLLL")

        val homeJson = homeDef.await()
        val libJson = libDef.await()
        val fLibJson = fLibDef.await()

        parseYouTubeEntriesAndPlaylists(homeJson, videos, playlists, seenVids, seenBids)
        parseYouTubeEntriesAndPlaylists(libJson, videos, playlists, seenVids, seenBids)
        parseYouTubeEntriesAndPlaylists(fLibJson, videos, playlists, seenVids, seenBids)
        val authed = (homeJson != null || libJson != null || fLibJson != null) &&
            (videos.isNotEmpty() || playlists.size > 2)
        PersonalizedFeed(playlists = playlists.take(20), items = videos.take(32), isPersonalized = authed)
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
        return entries.take(50)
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
                val durMs = if (item.duration > 0L) item.duration * 1000L else 0L
                val durLbl = if (durMs > 0L) formatDurationShort(durMs) else ""
                val baseSub = item.uploaderName ?: if (isMusic) "Music" else "YouTube"
                MediaEntry(
                    title = item.name ?: "Untitled",
                    subtitle = if (durLbl.isNotBlank() && !isMusic) "$baseSub • $durLbl" else baseSub,
                    url = item.url,
                    sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                    thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else "",
                    durationMs = durMs,
                    durationLabel = durLbl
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
                        val durMs = if (item.duration > 0L) item.duration * 1000L else 0L
                        val durLbl = if (durMs > 0L) formatDurationShort(durMs) else ""
                        val baseSub = item.uploaderName ?: if (isMusic) "Music Radio" else "Up Next"
                        MediaEntry(
                            title = item.name ?: "Untitled",
                            subtitle = if (durLbl.isNotBlank() && !isMusic) "$baseSub • $durLbl" else baseSub,
                            url = item.url,
                            sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE,
                            thumbUrl = if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/sddefault.jpg" else "",
                            durationMs = durMs,
                            durationLabel = durLbl
                        )
                    }
            } catch (e: CancellationException) {
                throw e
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
        val bearer = activeBearerToken.ifBlank { AppConfig.getMicroGOAuthToken(ctx) }
        val cookies = activeGoogleCookies.ifBlank { AppConfig.getGoogleCookies(ctx) }
        val sapisid = activeSapisid.ifBlank { AppConfig.getGoogleSapisid(ctx) }
        val hasAnyAuth = bearer.isNotBlank() || (cookies.isNotBlank() && sapisid.isNotBlank())
        val orderedClients = clients.filter { !it.musicOnly || audioOnly }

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

        if (!videoId.isNullOrBlank()) {
            fetchViaInnertube(ctx, videoId, audioOnly, skipUrls)?.let { return@withContext it }
        }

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
