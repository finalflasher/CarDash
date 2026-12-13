package com.car.dash

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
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
 * Ported Kino v4.5.2 Ultra-Fast Streaming Engine for CarDash:
 * - Probes MPEG-DASH (=mm,dash-vm vs =mm,dash) FIRST via true cancelling raceFirstNonNull (<300ms!).
 * - Keeps RAM pre-warm cache (20 min TTL) so tapped movies launch in <1s just like the Kino app.
 * - Uses IPv4-first DNS + ALPN HTTP/2 + 15s pingInterval + bounded 1.5 MB manifest read guard.
 * - Instant progressive fallback race (=m37 1080p vs =m22 720p vs =dv original) if DASH isn't ready yet.
 */
object KinoParser {

    private data class CachedDash(val stream: KinoResolvedStream, val cachedAtMs: Long)
    private val dashPrewarmCache = ConcurrentHashMap<String, CachedDash>()
    private val dashPrewarmInFlight = ConcurrentHashMap.newKeySet<String>()
    private const val DASH_CACHE_TTL_MS = 20L * 60L * 1000L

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

    fun getPrewarmedDash(baseKey: String): KinoResolvedStream? {
        val entry = dashPrewarmCache[baseKey] ?: return null
        if (System.currentTimeMillis() - entry.cachedAtMs > DASH_CACHE_TTL_MS) {
            dashPrewarmCache.remove(baseKey)
            return null
        }
        return entry.stream
    }

    /**
     * Fast initial album parse using IPv4-first OkHttp (no blocking HEAD requests).
     * Stores canonical FIFE baseMediaUrl so DASH & progressive resolvers can race cleanly.
     */
    suspend fun loadFromLink(inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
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

            val inlineTitle = fileTitleRegex.find(window)?.groupValues?.getOrNull(1)?.let { cleanMovieTitle(it) }

            results.add(
                MediaEntry(
                    title = inlineTitle?.takeIf { it.isNotBlank() } ?: "Kino Movie #${results.size + 1}",
                    subtitle = "Kino Turbo DASH • Hindi Priority",
                    url = directVideo ?: "$baseUrl=m37",
                    sourceType = MediaSourceType.KINO,
                    thumbUrl = "$baseUrl=w400-h225-no",
                    baseMediaUrl = baseUrl
                )
            )
        }

        results
    }

    /**
     * Background pre-warmer: silently fetches ~6 KB MPEG-DASH MPD manifests for the top movies
     * right after library load so tapping Play hits RAM cache in 0 ms!
     */
    suspend fun prewarmTopMovies(entries: List<MediaEntry>, cookie: String = "", limit: Int = 6) =
        withContext(Dispatchers.IO) {
            val sem = Semaphore(2)
            coroutineScope {
                entries.take(limit).forEach { entry ->
                    val baseClean = entry.baseMediaUrl.substringBefore("=").trim()
                    if (!baseClean.startsWith("https://lh3.googleusercontent.com")) return@forEach
                    if (getPrewarmedDash(baseClean) != null) return@forEach
                    if (!dashPrewarmInFlight.add(baseClean)) return@forEach
                    launch {
                        try {
                            sem.withPermit {
                                val winner = TurboNetwork.raceFirstNonNull(
                                    { probeDashManifest("$baseClean=mm,dash-vm", cookie, "prewarm=mm,dash-vm") },
                                    { probeDashManifest("$baseClean=mm,dash", cookie, "prewarm=mm,dash") }
                                )
                                if (winner != null) {
                                    cacheDash(baseClean, winner)
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            dashPrewarmInFlight.remove(baseClean)
                        }
                    }
                }
            }
        }

    private fun cacheDash(baseKey: String, stream: KinoResolvedStream) {
        if (dashPrewarmCache.size >= 24) {
            val oldest = dashPrewarmCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldest != null) dashPrewarmCache.remove(oldest)
        }
        dashPrewarmCache[baseKey] = CachedDash(stream, System.currentTimeMillis())
    }

    /**
     * Ultra-fast stream resolver (Kino v4.5.2 architecture):
     * 1. RAM Pre-Warm Hit -> 0 ms instant playback!
     * 2. True first-winner cancelling DASH race (=mm,dash-vm vs =mm,dash) -> <300 ms!
     * 3. Fast progressive race (=m37 1080p vs =m22 720p vs =dv/direct) -> instant start fallback!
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
                getPrewarmedDash(baseClean)?.let { return@withContext it }

                // Step 1: Cancelling parallel race for Google Photos MPEG-DASH MPD
                val dashWinner = TurboNetwork.raceFirstNonNull(
                    { probeDashManifest("$baseClean=mm,dash-vm", cookie, "dash=mm,dash-vm") },
                    { probeDashManifest("$baseClean=mm,dash", cookie, "dash=mm,dash") }
                )
                if (dashWinner != null) {
                    cacheDash(baseClean, dashWinner)
                    return@withContext dashWinner
                }

                // Step 2: Cancelling parallel race for fast-start progressive streams (=m37 1080p / =m22 720p)
                val progressiveWinner = TurboNetwork.raceFirstNonNull(
                    { probeDirectPlayable("$baseClean=m37", cookie, "mp4=m37") },
                    { probeDirectPlayable("$baseClean=m22", cookie, "mp4=m22") }
                )
                if (progressiveWinner != null) {
                    return@withContext progressiveWinner
                }

                // Step 3: Original quality fallback (=dv or direct download URL)
                val origWinner = TurboNetwork.raceFirstNonNull(
                    { probeDirectPlayable("$baseClean=dv", cookie, "orig=dv") },
                    { if (direct.startsWith("http")) probeDirectPlayable(direct, cookie, "orig-direct") else null }
                )
                if (origWinner != null) {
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
        sourceTag: String
    ): KinoResolvedStream? {
        val cookieModes = if (cookie.isNotBlank()) listOf(false, true) else listOf(false)
        for (sendCookie in cookieModes) {
            var activeCall: Call? = null
            try {
                val rb = Request.Builder()
                    .url(startUrl)
                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    .header("Origin", "https://photos.google.com")
                    .header("Referer", "https://photos.google.com/")
                if (sendCookie && cookie.isNotBlank()) rb.header("Cookie", cookie)

                val (callObj, respObj) = TurboNetwork.executeFastWithRetry(
                    TurboNetwork.playbackClient,
                    rb.build(),
                    maxAttempts = 2
                )
                activeCall = callObj
                respObj.use { resp ->
                    val ct = (resp.header("Content-Type") ?: "").lowercase()
                    val isBinaryOrPage = ct.startsWith("video/") || ct.startsWith("audio/") ||
                        ct.startsWith("image/") || ct.startsWith("application/octet-stream") ||
                        ct.startsWith("text/html")
                    if (!resp.isSuccessful || isBinaryOrPage) {
                        try { callObj.cancel() } catch (_: Exception) {}
                        return@use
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
                            headers = defaultPhotoHeaders(if (sendCookie) cookie else "", extraCk),
                            sourceTag = sourceTag
                        )
                    }
                }
            } catch (e: CancellationException) {
                try { activeCall?.cancel() } catch (_: Exception) {}
                throw e
            } catch (_: Exception) {
                try { activeCall?.cancel() } catch (_: Exception) {}
                break
            }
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
        while (hops < 6) {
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
     * Background title resolver via Content-Disposition header (non-blocking, IPv4-first).
     */
    suspend fun resolveRealTitle(entry: MediaEntry): String? = withContext(Dispatchers.IO) {
        try {
            val base = entry.baseMediaUrl.substringBefore("=").trim()
            val probeUrl = if (base.startsWith("https://lh3.googleusercontent.com")) "$base=dv" else entry.url
            val req = Request.Builder()
                .url(probeUrl)
                .head()
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.playbackClient, req)
            respObj.use { resp ->
                val cd = resp.header("Content-Disposition").orEmpty()
                val m1 = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
                val m2 = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
                val raw = m1?.groupValues?.getOrNull(1) ?: m2?.groupValues?.getOrNull(1)
                if (!raw.isNullOrBlank()) cleanMovieTitle(raw) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
