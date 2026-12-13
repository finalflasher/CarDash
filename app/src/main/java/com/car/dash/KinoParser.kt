package com.car.dash

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

data class KinoResolvedStream(
    val url: String,
    val isDash: Boolean,
    val dashManifestXml: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val sourceTag: String = ""
)

/**
 * Vektor v2.1.0 Hyper-Fast Kino Engine:
 * - Instant 0 ms cached library restore on tab open + silent background refresh.
 * - Isolated background OkHttpClient + Semaphore(2) title resolution (NEVER blocks movie taps!).
 * - Unified staggered stream race: DASH (=mm,dash-vm & =mm,dash) starts at 0ms for Hindi multi-audio,
 *   while progressive (=m37 1080p & =m22 720p) joins at 300ms so non-DASH items start instantly without stalling!
 * - Caches BOTH DASH & progressive winners in RAM (20 min TTL) + pre-warms top 12 movies in background.
 */
object KinoParser {

    private data class CachedStream(val stream: KinoResolvedStream, val cachedAtMs: Long)
    private val streamPrewarmCache = ConcurrentHashMap<String, CachedStream>()
    private val prewarmInFlight = ConcurrentHashMap.newKeySet<String>()
    private val titleResolveSemaphore = Semaphore(2)
    private const val STREAM_CACHE_TTL_MS = 20L * 60L * 1000L

    fun clearRamCache() {
        streamPrewarmCache.clear()
        prewarmInFlight.clear()
    }

    private fun cleanMovieTitle(raw: String): String {
        val decoded = try { URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { raw }
        return decoded
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\\"", "\"")
            .replace(Regex("\\.(mp4|mkv|mov|webm|avi)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[._]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun getPrewarmedStream(baseKey: String): KinoResolvedStream? {
        val entry = streamPrewarmCache[baseKey] ?: return null
        if (System.currentTimeMillis() - entry.cachedAtMs > STREAM_CACHE_TTL_MS) {
            streamPrewarmCache.remove(baseKey)
            return null
        }
        return entry.stream
    }

    fun loadCachedLibrary(ctx: Context, albumUrl: String): List<MediaEntry> {
        val raw = AppConfig.getKinoCachedLibraryJson(ctx, albumUrl)
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<MediaEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val base = o.optString("b")
                val cachedTitle = AppConfig.getKinoCachedTitle(ctx, base) ?: o.optString("t")
                out.add(
                    MediaEntry(
                        title = cachedTitle.ifBlank { "Kino Movie #${i + 1}" },
                        subtitle = "Kino Turbo • Hindi Priority",
                        url = o.optString("u"),
                        sourceType = MediaSourceType.KINO,
                        thumbUrl = o.optString("th"),
                        baseMediaUrl = base
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCachedLibrary(ctx: Context, albumUrl: String, entries: List<MediaEntry>) {
        try {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(JSONObject().apply {
                    put("t", e.title)
                    put("u", e.url)
                    put("th", e.thumbUrl)
                    put("b", e.baseMediaUrl)
                })
            }
            AppConfig.saveKinoCachedLibraryJson(ctx, albumUrl, arr.toString())
        } catch (_: Exception) {
        }
    }

    /**
     * Fast album parse using IPv4-first OkHttp + instant cached title restoration.
     */
    suspend fun loadFromLink(ctx: Context, inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
        val clean = inputUrl.trim()
        if (clean.endsWith(".mpd", true) || clean.endsWith(".mp4", true) || clean.endsWith(".mkv", true)) {
            val name = cleanMovieTitle(clean.substringAfterLast("/").ifBlank { "Kino Stream" })
            return@withContext listOf(
                MediaEntry(
                    title = name,
                    subtitle = "Direct / DASH • Hindi Priority",
                    url = clean,
                    sourceType = MediaSourceType.KINO,
                    baseMediaUrl = clean
                )
            )
        }

        val req = Request.Builder()
            .url(clean)
            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
            .build()

        val (_, resp) = TurboNetwork.executeFastWithRetry(TurboNetwork.playbackClient, req, maxAttempts = 2)
        val html = resp.use { it.body?.string().orEmpty() }

        val lh3Regex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val seenUrls = LinkedHashSet<String>()
        val results = mutableListOf<MediaEntry>()
        val fileTitleRegex = Regex("\"([^\"\\\\]{2,110}\\.(?:mp4|mkv|mov|webm|avi))\"", RegexOption.IGNORE_CASE)

        for (match in lh3Regex.findAll(html)) {
            val baseUrl = match.value
            if (!seenUrls.add(baseUrl)) continue

            val start = (match.range.first - 300).coerceAtLeast(0)
            val end = (match.range.last + 2000).coerceAtMost(html.length)
            val window = html.substring(start, end)

            val directVideo = Regex("https://video-downloads\\.googleusercontent\\.com/[A-Za-z0-9_\\-=%&?/.]+")
                .find(window)?.value

            val savedTitle = AppConfig.getKinoCachedTitle(ctx, baseUrl)
            val inlineTitle = savedTitle
                ?: fileTitleRegex.find(window)?.groupValues?.getOrNull(1)?.let { cleanMovieTitle(it) }

            if (!inlineTitle.isNullOrBlank() && savedTitle == null) {
                AppConfig.saveKinoCachedTitle(ctx, baseUrl, inlineTitle)
            }

            results.add(
                MediaEntry(
                    title = inlineTitle?.takeIf { it.isNotBlank() } ?: "Kino Movie #${results.size + 1}",
                    subtitle = "Kino Turbo • Hindi Priority",
                    url = directVideo ?: "$baseUrl=m37",
                    sourceType = MediaSourceType.KINO,
                    thumbUrl = "$baseUrl=w400-h225-no",
                    baseMediaUrl = baseUrl
                )
            )
        }

        if (results.isNotEmpty()) saveCachedLibrary(ctx, clean, results)
        results
    }

    /**
     * Background pre-warmer on isolated backgroundClient: silently resolves top 12 movies
     * (DASH first, fast progressive fallback) so tapping Play hits RAM cache in 0 ms!
     */
    suspend fun prewarmTopMovies(entries: List<MediaEntry>, cookie: String = "", limit: Int = 12) =
        withContext(Dispatchers.IO) {
            val sem = Semaphore(3)
            coroutineScope {
                entries.take(limit).forEach { entry ->
                    val baseClean = entry.baseMediaUrl.substringBefore("=").trim()
                    if (!baseClean.startsWith("https://lh3.googleusercontent.com")) return@forEach
                    if (getPrewarmedStream(baseClean) != null) return@forEach
                    if (!prewarmInFlight.add(baseClean)) return@forEach
                    launch {
                        try {
                            sem.withPermit {
                                val winner = TurboNetwork.raceFirstNonNull(
                                    { probeDashManifest("$baseClean=mm,dash-vm", cookie, "prewarm-dash-vm", TurboNetwork.backgroundClient) },
                                    { probeDashManifest("$baseClean=mm,dash", cookie, "prewarm-dash", TurboNetwork.backgroundClient) },
                                    {
                                        delay(450L)
                                        probeDirectPlayable("$baseClean=m37", cookie, "prewarm-m37")
                                    }
                                )
                                if (winner != null) cacheStream(baseClean, winner)
                            }
                        } catch (_: Exception) {
                        } finally {
                            prewarmInFlight.remove(baseClean)
                        }
                    }
                }
            }
        }

    private fun cacheStream(baseKey: String, stream: KinoResolvedStream) {
        if (streamPrewarmCache.size >= 36) {
            val oldest = streamPrewarmCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldest != null) streamPrewarmCache.remove(oldest)
        }
        streamPrewarmCache[baseKey] = CachedStream(stream, System.currentTimeMillis())
    }

    /**
     * Hyper-Fast Stream Resolver (sub-second launch):
     * 1. 0 ms RAM cache hit if already pre-warmed.
     * 2. Single unified staggered race on dedicated fastProbeClient:
     *    - t = 0 ms:   =mm,dash-vm & =mm,dash (Hindi multi-audio priority)
     *    - t = 300 ms: =m37 (1080p MP4) & =m22 (720p MP4) join in parallel!
     *    - First verified playable stream wins & immediately cancels all other sockets!
     */
    suspend fun resolveFastStream(entry: MediaEntry, cookie: String = ""): KinoResolvedStream =
        withContext(Dispatchers.IO) {
            val direct = entry.url.trim()
            if (direct.endsWith(".mpd", true)) {
                return@withContext KinoResolvedStream(
                    url = direct,
                    isDash = true,
                    headers = defaultPhotoHeaders(cookie),
                    sourceTag = "direct-mpd"
                )
            }

            val baseClean = entry.baseMediaUrl.substringBefore("=").trim()
            if (baseClean.startsWith("https://lh3.googleusercontent.com")) {
                // 0 ms RAM pre-warm hit
                getPrewarmedStream(baseClean)?.let { return@withContext it }

                // Unified staggered race: DASH gets 300ms priority head-start, then MP4 joins seamlessly
                val winner = TurboNetwork.raceFirstNonNull(
                    { probeDashManifest("$baseClean=mm,dash-vm", cookie, "dash-vm", TurboNetwork.fastProbeClient) },
                    { probeDashManifest("$baseClean=mm,dash", cookie, "dash", TurboNetwork.fastProbeClient) },
                    {
                        delay(300L)
                        probeDirectPlayable("$baseClean=m37", cookie, "mp4-1080")
                    },
                    {
                        delay(350L)
                        probeDirectPlayable("$baseClean=m22", cookie, "mp4-720")
                    }
                )
                if (winner != null) {
                    cacheStream(baseClean, winner)
                    return@withContext winner
                }

                // Final original fallback (=dv or direct download URL)
                val origWinner = TurboNetwork.raceFirstNonNull(
                    { probeDirectPlayable("$baseClean=dv", cookie, "orig-dv") },
                    { if (direct.startsWith("http")) probeDirectPlayable(direct, cookie, "orig-direct") else null }
                )
                if (origWinner != null) {
                    cacheStream(baseClean, origWinner)
                    return@withContext origWinner
                }
            }

            KinoResolvedStream(
                url = direct,
                isDash = false,
                headers = defaultPhotoHeaders(cookie),
                sourceTag = "raw-fallback"
            )
        }

    private fun defaultPhotoHeaders(cookie: String, extraCookie: String = ""): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = TurboNetwork.CHROME_DESKTOP_UA
        map["Origin"] = "https://photos.google.com"
        map["Referer"] = "https://photos.google.com/"
        val ck = listOf(cookie, extraCookie).filter { it.isNotBlank() }.joinToString("; ")
        if (ck.isNotBlank()) map["Cookie"] = ck
        return map
    }

    private suspend fun probeDashManifest(
        startUrl: String,
        cookie: String,
        sourceTag: String,
        client: OkHttpClient
    ): KinoResolvedStream? {
        var activeCall: Call? = null
        try {
            val rb = Request.Builder()
                .url(startUrl)
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .header("Origin", "https://photos.google.com")
                .header("Referer", "https://photos.google.com/")
            if (cookie.isNotBlank()) rb.header("Cookie", cookie)

            val (callObj, respObj) = TurboNetwork.executeCancellable(client, rb.build())
            activeCall = callObj
            respObj.use { resp ->
                val ct = (resp.header("Content-Type") ?: "").lowercase()
                val isBinaryOrPage = ct.startsWith("video/") || ct.startsWith("audio/") ||
                    ct.startsWith("image/") || ct.startsWith("application/octet-stream") ||
                    ct.startsWith("text/html")
                if (!resp.isSuccessful || isBinaryOrPage) {
                    try { callObj.cancel() } catch (_: Exception) {}
                    return null
                }
                val extraCk = resp.headers("Set-Cookie")
                    .map { it.substringBefore(";").trim() }
                    .filter { it.contains("=") }
                    .joinToString("; ")
                val bodyStr = TurboNetwork.readBoundedString(resp, callObj, maxBytes = 1_500_000)
                if (bodyStr.contains("<MPD", ignoreCase = true) &&
                    (bodyStr.contains("googlevideo.com", ignoreCase = true) || bodyStr.contains("<BaseURL", ignoreCase = true))
                ) {
                    return KinoResolvedStream(
                        url = resp.request.url.toString(),
                        isDash = true,
                        dashManifestXml = bodyStr,
                        headers = defaultPhotoHeaders(cookie, extraCk),
                        sourceTag = sourceTag
                    )
                }
            }
        } catch (e: CancellationException) {
            try { activeCall?.cancel() } catch (_: Exception) {}
            throw e
        } catch (_: Exception) {
            try { activeCall?.cancel() } catch (_: Exception) {}
        }
        return null
    }

    private suspend fun probeDirectPlayable(
        startUrl: String,
        cookie: String,
        sourceTag: String
    ): KinoResolvedStream? {
        var current = startUrl
        var hops = 0
        val redirectCookies = LinkedHashMap<String, String>()
        while (hops < 5) {
            val isFife = current.contains("lh3.googleusercontent.com") ||
                current.contains("photos.fife.usercontent.google.com") ||
                current.contains("photos.google.com")
            val isSelfSigned = current.contains("video-downloads.googleusercontent.com") ||
                current.contains("googlevideo.com")

            val rb = Request.Builder()
                .url(current)
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .header("Accept-Encoding", "identity")
            if (!isFife) rb.header("Range", "bytes=0-1023")
            if (!current.contains("video-downloads.googleusercontent.com")) {
                rb.header("Referer", "https://photos.google.com/")
                rb.header("Origin", "https://photos.google.com")
            }
            val extraCk = redirectCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val combinedCk = when {
                !isSelfSigned && cookie.isNotBlank() && extraCk.isNotBlank() -> "$cookie; $extraCk"
                !isSelfSigned && cookie.isNotBlank() -> cookie
                extraCk.isNotBlank() -> extraCk
                else -> ""
            }
            if (combinedCk.isNotBlank()) rb.header("Cookie", combinedCk)

            var activeCall: Call? = null
            try {
                val (callObj, respObj) = TurboNetwork.executeCancellable(
                    TurboNetwork.playbackNoRedirectClient,
                    rb.build()
                )
                activeCall = callObj
                respObj.use { resp ->
                    resp.headers("Set-Cookie").forEach { raw ->
                        val kv = raw.substringBefore(";").trim()
                        val eq = kv.indexOf('=')
                        if (eq > 0) redirectCookies[kv.substring(0, eq)] = kv.substring(eq + 1)
                    }
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location") ?: return null
                        current = if (loc.startsWith("http")) loc else resp.request.url.resolve(loc).toString()
                        hops++
                        return@use
                    }
                    val ct = (resp.header("Content-Type") ?: "").lowercase()
                    if (resp.code in listOf(200, 206) &&
                        (ct.startsWith("video/") || ct.startsWith("application/octet-stream"))
                    ) {
                        try { callObj.cancel() } catch (_: Exception) {}
                        return KinoResolvedStream(
                            url = current,
                            isDash = false,
                            headers = defaultPhotoHeaders(if (!isSelfSigned) cookie else "", extraCk),
                            sourceTag = sourceTag
                        )
                    }
                    try { callObj.cancel() } catch (_: Exception) {}
                    return null
                }
            } catch (e: CancellationException) {
                try { activeCall?.cancel() } catch (_: Exception) {}
                throw e
            } catch (_: Exception) {
                try { activeCall?.cancel() } catch (_: Exception) {}
                return null
            }
        }
        return null
    }

    /**
     * Throttled background title resolver on isolated backgroundClient + permanent SharedPrefs cache.
     * Never competes with active movie stream resolution!
     */
    suspend fun resolveRealTitle(ctx: Context, entry: MediaEntry): String? = withContext(Dispatchers.IO) {
        val base = entry.baseMediaUrl.substringBefore("=").trim()
        AppConfig.getKinoCachedTitle(ctx, base)?.let { return@withContext it }

        titleResolveSemaphore.withPermit {
            try {
                val probeUrl = if (base.startsWith("https://lh3.googleusercontent.com")) "$base=dv" else entry.url
                val req = Request.Builder()
                    .url(probeUrl)
                    .head()
                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
                respObj.use { resp ->
                    val cd = resp.header("Content-Disposition").orEmpty()
                    val m1 = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
                    val m2 = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
                    val raw = m1?.groupValues?.getOrNull(1) ?: m2?.groupValues?.getOrNull(1)
                    val cleaned = if (!raw.isNullOrBlank()) cleanMovieTitle(raw) else null
                    if (!cleaned.isNullOrBlank()) {
                        AppConfig.saveKinoCachedTitle(ctx, base, cleaned)
                    }
                    cleaned
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
