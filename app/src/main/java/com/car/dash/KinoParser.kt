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
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class KinoResolvedStream(
    val url: String,
    val isDash: Boolean,
    val dashManifestXml: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val sourceTag: String = ""
)

data class ParsedKinoMeta(
    val displayTitle: String,
    val cleanTitle: String,
    val year: String,
    val seasonEp: String,
    val resolution: String,
    val qualityLabel: String,
    val qualityRank: Int,
    val groupKey: String,
    val isUnresolvedNoise: Boolean
)

/**
 * Vektor v2.4.0 Kino v4.6.0-Class Engine:
 * - Exact Kino Multi-Version Grouper: merges 4K Remux / 1080p / 720p / Extended copies of the same
 *   movie or episode into ONE single poster card with shared Continue Watching & instant switching.
 * - 4-Source HD Movie & Show Poster Waterfall (IMDb Suggestion API -> TVMaze -> Apple iTunes IN/US -> Wikipedia)
 *   with permanent disk caching (completely replaces black 00:00 Google Photos video frames!).
 * - HEAD Content-Disposition + Content-Length extraction for real filenames & file sizes (e.g. 62.4 GB).
 * - Staggered Turbo DASH (=mm,dash-vm / =mm,dash) + Progressive (=m37 / =m22) stream race.
 */
object KinoParser {

    private data class CachedStream(val stream: KinoResolvedStream, val cachedAtMs: Long)
    private val streamPrewarmCache = ConcurrentHashMap<String, CachedStream>()
    private val prewarmInFlight = ConcurrentHashMap.newKeySet<String>()
    private val titleResolveSemaphore = Semaphore(3)
    private val posterResolveSemaphore = Semaphore(4)
    private const val STREAM_CACHE_TTL_MS = 20L * 60L * 1000L

    fun clearRamCache() {
        streamPrewarmCache.clear()
        prewarmInFlight.clear()
    }

    private fun cleanRawFilename(raw: String): String {
        val decoded = try { URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { raw }
        return decoded
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\\"", "\"")
            .replace(Regex("\\.(mp4|mkv|mov|webm|avi|m4v|ts)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^(?:www\\.[a-z0-9.-]+\\s*[-–_]\\s*)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[._]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format(Locale.US, "%.1f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.0f MB", mb)
    }

    /**
     * Exact Kino v4.6.0 filename parser: extracts clean title, year, SxxExx, resolution,
     * HDR/Remux/Cut label, numeric quality rank, and collision-safe multi-version groupKey.
     */
    fun parseKinoMeta(rawTitle: String, fallbackId: String = ""): ParsedKinoMeta {
        val raw = cleanRawFilename(rawTitle)
        if (raw.isBlank() || raw.startsWith("Kino Movie #", ignoreCase = true)) {
            val safeKey = "unresolved_${(fallbackId.ifBlank { raw }).hashCode()}"
            return ParsedKinoMeta(
                displayTitle = raw.ifBlank { "Kino Movie" },
                cleanTitle = "",
                year = "",
                seasonEp = "",
                resolution = "HD",
                qualityLabel = "HD",
                qualityRank = 180,
                groupKey = safeKey,
                isUnresolvedNoise = true
            )
        }

        val lower = raw.lowercase(Locale.US)

        // Detect Season/Episode (S01E02, 1x02)
        val seMatch = Regex("\\bS(\\d{1,2})[ ._-]?E(\\d{1,2})\\b", RegexOption.IGNORE_CASE).find(raw)
        val seasonEp = if (seMatch != null) {
            val s = seMatch.groupValues[1].padStart(2, '0')
            val e = seMatch.groupValues[2].padStart(2, '0')
            "S${s}E${e}"
        } else ""

        // Extract release year (1930..2035) avoiding 2160/1080/720/2049-title traps by taking last plausible year
        val yearMatches = Regex("(?:\\(|\\b)((?:19[3-9]\\d|20[0-3]\\d))(?:\\)|\\b)").findAll(raw).toList()
        val year = yearMatches.lastOrNull()?.groupValues?.getOrNull(1).orEmpty()

        // Resolution & source/HDR/cut classification
        val is4k = Regex("\\b(2160p|4k|uhd)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        val is1080 = Regex("\\b(1080p|1080i|fhd)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        val is720 = Regex("\\b720p\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        val is480 = Regex("\\b(480p|576p|sd)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)

        val isRemux = lower.contains("remux")
        val isBluray = lower.contains("bluray") || lower.contains("blu-ray") || lower.contains("brrip") || lower.contains("bdrip")
        val isWebDl = lower.contains("web-dl") || lower.contains("webdl") || lower.contains("webrip")
        val isDv = Regex("\\b(dv|dovi|dolby[ .]?vision|visionplus)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        val isHdr = lower.contains("hdr")
        val isExtended = lower.contains("extended") || lower.contains("director") || lower.contains("imax") || lower.contains("uncut") || lower.contains("regrade")

        val resolution = when {
            is4k -> "4K"
            is1080 -> "1080p"
            is720 -> "720p"
            is480 -> "480p"
            else -> "HD"
        }

        var rank = when {
            is4k -> 400
            is1080 -> 300
            is720 -> 200
            is480 -> 100
            else -> 220
        }
        if (isRemux) rank += 50
        else if (isBluray) rank += 25
        else if (isWebDl) rank += 15
        if (isDv) rank += 12
        else if (isHdr) rank += 8
        if (isExtended) rank += 4

        val tags = mutableListOf(resolution)
        when {
            isRemux -> tags.add("Remux")
            isDv -> tags.add("DV")
            isHdr -> tags.add("HDR")
            isBluray -> tags.add("BluRay")
            isWebDl -> tags.add("WEB-DL")
        }
        if (lower.contains("imax")) tags.add("IMAX")
        else if (lower.contains("extended")) tags.add("Extended")
        else if (lower.contains("regrade")) tags.add("Re-Grade")
        val qualityLabel = tags.distinct().joinToString(" ")

        // Strip technical clutter from title cleanly
        var stripped = raw
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\((?:19|20)\\d{2}\\)"), " ")
            .replace(Regex("\\bS\\d{1,2}[ ._-]?E\\d{1,2}\\b.*", RegexOption.IGNORE_CASE), " ")
            .replace(
                Regex(
                    "\\b(?:2160p|1080p|1080i|720p|576p|480p|4k|uhd|fhd|hdr10\\+?|hdr|dv|dovi|dolby|visionplus\\S*|hevc|av1|x265|x264|h264|h265|10bit|8bit|bluray|blu-ray|brrip|bdrip|web[- ]?dl|webrip|hdrip|remux|dual[- ]?audio|multi[- ]?audio|hindi|english|tamil|telugu|esub|esubs|ddp?5[ .]?1|dd5[ .]?1|truehd|dts[- ]?hd|aac|ac3|atmos|amzn|nf|dsnp|imax|extended|unrated|uncut|director'?s? cut|theatrical|re[- ]?grade|complete|proper|repack)\\b.*",
                    RegexOption.IGNORE_CASE
                ),
                " "
            )
        if (year.isNotBlank()) {
            // Strip year and trailing release group only if something meaningful precedes it
            val beforeYear = stripped.substringBefore(year).trim()
            if (beforeYear.length >= 2) stripped = beforeYear
        }
        val cleanTitle = stripped
            .replace(Regex("[^A-Za-z0-9'&: -]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', ':')

        val norm = cleanTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        val isNoise = norm.length < 2
        val displayTitle = when {
            isNoise -> raw
            seasonEp.isNotBlank() -> "$cleanTitle • $seasonEp"
            year.isNotBlank() -> "$cleanTitle ($year)"
            else -> cleanTitle
        }
        val groupKey = if (isNoise) {
            "raw_${(fallbackId.ifBlank { raw }).hashCode()}"
        } else {
            "$norm|$year|$seasonEp"
        }

        return ParsedKinoMeta(
            displayTitle = displayTitle,
            cleanTitle = cleanTitle,
            year = year,
            seasonEp = seasonEp,
            resolution = resolution,
            qualityLabel = qualityLabel,
            qualityRank = rank,
            groupKey = groupKey,
            isUnresolvedNoise = isNoise
        )
    }

    /**
     * Exact Kino v4.6.0 MultiVersionGrouper:
     * Merges all formats/resolutions/cuts of the exact same movie or episode into 1 poster card,
     * sorting highest quality first and preserving clean `4K • 3` multi-version badges.
     */
    fun groupMultiVersions(ctx: Context, rawEntries: List<MediaEntry>): List<MediaEntry> {
        if (rawEntries.isEmpty()) return emptyList()

        // Flatten any already-grouped entries so re-grouping after title resolution stays idempotent
        val flat = ArrayList<Triple<KinoVersion, String, ParsedKinoMeta>>(rawEntries.size)
        val seenBases = HashSet<String>()

        for (e in rawEntries) {
            val sourceVersions = if (e.versions.isNotEmpty()) {
                e.versions
            } else {
                listOf(KinoVersion(rawTitle = e.title, url = e.url, baseMediaUrl = e.baseMediaUrl))
            }
            for (v in sourceVersions) {
                val baseKey = v.baseMediaUrl.substringBefore("=").ifBlank { v.url }
                if (!seenBases.add(baseKey)) continue
                val cachedTitle = AppConfig.getKinoCachedTitle(ctx, baseKey)
                val bestRawTitle = if (!cachedTitle.isNullOrBlank()) cachedTitle else v.rawTitle
                val cachedSize = AppConfig.getKinoCachedSize(ctx, baseKey).ifBlank { v.fileSizeLabel }
                val meta = parseKinoMeta(bestRawTitle, fallbackId = baseKey)
                val enriched = KinoVersion(
                    rawTitle = bestRawTitle,
                    url = v.url,
                    baseMediaUrl = v.baseMediaUrl,
                    qualityLabel = meta.qualityLabel,
                    qualityRank = meta.qualityRank,
                    fileSizeLabel = cachedSize
                )
                flat.add(Triple(enriched, e.thumbUrl, meta))
            }
        }

        val grouped = LinkedHashMap<String, MutableList<Triple<KinoVersion, String, ParsedKinoMeta>>>()
        for (item in flat) {
            grouped.getOrPut(item.third.groupKey) { mutableListOf() }.add(item)
        }

        val result = ArrayList<MediaEntry>(grouped.size)
        for ((groupKey, bucket) in grouped) {
            // Highest quality first (4K Remux -> 4K HDR -> 1080p -> 720p)
            bucket.sortByDescending { it.first.qualityRank }
            val primary = bucket.first()
            val meta = primary.third
            val versions = bucket.map { it.first }
            val topRes = meta.resolution
            val badge = if (versions.size >= 2) "$topRes • ${versions.size}" else topRes

            val cachedPoster = AppConfig.getKinoCachedPoster(ctx, groupKey)
                ?: (if (meta.cleanTitle.length >= 2) AppConfig.getKinoCachedPoster(ctx, meta.cleanTitle) else null)

            // Prefer any already-resolved HD poster from bucket, else cachedPoster, else fallback frame
            val existingHd = bucket.firstOrNull { isHdPosterUrl(it.second) }?.second
            val baseThumb = primary.first.baseMediaUrl.substringBefore("=").let { b ->
                if (b.startsWith("https://lh3.googleusercontent.com")) "$b=w480-h720-no" else primary.second
            }
            val finalThumb = cachedPoster ?: existingHd ?: baseThumb

            val subLabel = if (versions.size >= 2) {
                "${versions.size} Formats • ${versions.joinToString(" / ") { it.qualityLabel.substringBefore(" ") }.take(28)}"
            } else {
                val sz = primary.first.fileSizeLabel
                if (sz.isNotBlank()) "${primary.first.qualityLabel} • $sz" else "${primary.first.qualityLabel} • Hindi DASH"
            }

            result.add(
                MediaEntry(
                    title = meta.displayTitle,
                    subtitle = subLabel,
                    url = primary.first.url,
                    sourceType = MediaSourceType.KINO,
                    thumbUrl = finalThumb,
                    baseMediaUrl = primary.first.baseMediaUrl,
                    groupKey = groupKey,
                    qualityBadge = badge,
                    versions = versions,
                    activeVersionIdx = 0
                )
            )
        }
        return result
    }

    fun isHdPosterUrl(url: String): Boolean {
        if (url.isBlank()) return false
        return url.contains("media-amazon.com") ||
            url.contains("imdb.com") ||
            url.contains("mzstatic.com") ||
            url.contains("tvmaze.com") ||
            url.contains("tmdb.org") ||
            url.contains("wikimedia.org")
    }

    /**
     * 4-Source Kino HD Poster Waterfall (zero API key required):
     * 1. IMDb Official Suggestion API (covers 99.9% Hollywood + Bollywood + Hindi + Anime + Shows)
     * 2. TVMaze API (TV Shows / Episodes)
     * 3. Apple iTunes Search API (India + Global)
     * 4. Wikipedia REST Summary thumbnail fallback
     */
    suspend fun resolveHdPoster(ctx: Context, entry: MediaEntry): String? = withContext(Dispatchers.IO) {
        val meta = parseKinoMeta(entry.versions.firstOrNull()?.rawTitle ?: entry.title, entry.baseMediaUrl)
        if (meta.isUnresolvedNoise || meta.cleanTitle.length < 2) return@withContext null

        val gKey = entry.groupKey.ifBlank { meta.groupKey }
        AppConfig.getKinoCachedPoster(ctx, gKey)?.let { return@withContext it }
        AppConfig.getKinoCachedPoster(ctx, meta.cleanTitle)?.let { cached ->
            AppConfig.saveKinoCachedPoster(ctx, gKey, cached)
            return@withContext cached
        }

        posterResolveSemaphore.withPermit {
            try {
                // 1. IMDb Suggestion API (fastest + best Bollywood/Hollywood/TV coverage!)
                val imdbPoster = fetchImdbSuggestionPoster(meta.cleanTitle, meta.year, isSeries = meta.seasonEp.isNotBlank())
                if (!imdbPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, imdbPoster)
                    AppConfig.saveKinoCachedPoster(ctx, meta.cleanTitle, imdbPoster)
                    return@withPermit imdbPoster
                }

                // 2. TVMaze for series/episodes
                if (meta.seasonEp.isNotBlank()) {
                    val tvPoster = fetchTvMazePoster(meta.cleanTitle)
                    if (!tvPoster.isNullOrBlank()) {
                        AppConfig.saveKinoCachedPoster(ctx, gKey, tvPoster)
                        AppConfig.saveKinoCachedPoster(ctx, meta.cleanTitle, tvPoster)
                        return@withPermit tvPoster
                    }
                }

                // 3. Apple iTunes Search API (India first, then US)
                val itunesPoster = fetchItunesPoster(meta.cleanTitle, "IN")
                    ?: fetchItunesPoster(meta.cleanTitle, "US")
                if (!itunesPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, itunesPoster)
                    AppConfig.saveKinoCachedPoster(ctx, meta.cleanTitle, itunesPoster)
                    return@withPermit itunesPoster
                }

                // 4. Wikipedia PageImages fallback
                val wikiPoster = fetchWikipediaPoster(meta.cleanTitle, meta.year)
                if (!wikiPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, wikiPoster)
                    AppConfig.saveKinoCachedPoster(ctx, meta.cleanTitle, wikiPoster)
                    return@withPermit wikiPoster
                }

                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun fetchImdbSuggestionPoster(cleanTitle: String, year: String, isSeries: Boolean): String? {
        val queries = linkedSetOf(
            if (year.isNotBlank()) "$cleanTitle $year" else cleanTitle,
            cleanTitle
        )
        for (q in queries) {
            try {
                val slug = URLEncoder.encode(q.lowercase(Locale.US).trim().take(50), "UTF-8").replace("+", "%20")
                val firstChar = q.lowercase(Locale.US).firstOrNull { it in 'a'..'z' || it in '0'..'9' } ?: 'x'
                val url = "https://v3.sg.media-imdb.com/suggestion/$firstChar/$slug.json"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    .header("Accept", "application/json")
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
                val found = respObj.use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("d") ?: return@use null
                    var bestUrl: String? = null
                    var bestScore = Int.MIN_VALUE
                    val targetNorm = cleanTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val imgUrl = item.optJSONObject("i")?.optString("imageUrl", "").orEmpty().trim()
                        if (imgUrl.isBlank()) continue
                        val id = item.optString("id", "")
                        if (!id.startsWith("tt")) continue // Titles only (skip actors nm...)

                        var score = 100 - i * 8
                        val lTitle = item.optString("l", "")
                        val lNorm = lTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
                        if (lNorm == targetNorm) score += 80
                        else if (lNorm.contains(targetNorm) || targetNorm.contains(lNorm)) score += 35

                        val itemYear = item.optInt("y", 0).toString()
                        if (year.isNotBlank() && itemYear == year) score += 60

                        val qid = item.optString("qid", "").lowercase(Locale.US)
                        if (isSeries && qid.contains("tv")) score += 25
                        if (!isSeries && (qid == "movie" || qid == "feature")) score += 25

                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = imgUrl
                        }
                    }
                    bestUrl?.let { rawImg ->
                        // Rewrite Amazon/IMDb full-res 4000px URL to crisp fast 540px poster!
                        rawImg.replace(Regex("_V1_.*\\.jpg$", RegexOption.IGNORE_CASE), "_V1_SX540.jpg")
                    }
                }
                if (!found.isNullOrBlank()) return found
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return null
    }

    private suspend fun fetchTvMazePoster(cleanTitle: String): String? {
        return try {
            val encoded = URLEncoder.encode(cleanTitle.take(50), "UTF-8")
            val req = Request.Builder()
                .url("https://api.tvmaze.com/singlesearch/shows?q=$encoded")
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@use null
                val img = JSONObject(resp.body?.string().orEmpty()).optJSONObject("image") ?: return@use null
                img.optString("medium", "").ifBlank { img.optString("original", "") }.ifBlank { null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchItunesPoster(cleanTitle: String, country: String): String? {
        return try {
            val encoded = URLEncoder.encode(cleanTitle.take(50), "UTF-8")
            val url = "https://itunes.apple.com/search?term=$encoded&media=movie&entity=movie&country=$country&limit=3"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@use null
                val results = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results") ?: return@use null
                if (results.length() == 0) return@use null
                val art = results.getJSONObject(0).optString("artworkUrl100", "").trim()
                if (art.isBlank()) return@use null
                art.replace("100x100bb", "600x600bb").replace("100x100", "600x600")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchWikipediaPoster(cleanTitle: String, year: String): String? {
        return try {
            val q = if (year.isNotBlank()) "$cleanTitle ($year film)" else cleanTitle
            val encoded = URLEncoder.encode(q.replace(' ', '_'), "UTF-8")
            val req = Request.Builder()
                .url("https://en.wikipedia.org/api/rest_v1/page/summary/$encoded")
                .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = JSONObject(resp.body?.string().orEmpty())
                obj.optJSONObject("thumbnail")?.optString("source", "")?.ifBlank { null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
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
            val rawList = ArrayList<MediaEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val base = o.optString("b")
                val cachedTitle = AppConfig.getKinoCachedTitle(ctx, base) ?: o.optString("t")
                val finalTitle = cachedTitle.ifBlank { "Kino Movie #${i + 1}" }
                rawList.add(
                    MediaEntry(
                        title = finalTitle,
                        subtitle = "Kino Turbo • Hindi Priority",
                        url = o.optString("u"),
                        sourceType = MediaSourceType.KINO,
                        thumbUrl = o.optString("th"),
                        baseMediaUrl = base
                    )
                )
            }
            groupMultiVersions(ctx, rawList)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCachedRawLibrary(ctx: Context, albumUrl: String, rawEntries: List<MediaEntry>) {
        try {
            val arr = JSONArray()
            rawEntries.forEach { e ->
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

    suspend fun loadFromLink(ctx: Context, inputUrl: String): List<MediaEntry> = withContext(Dispatchers.IO) {
        val clean = inputUrl.trim()
        if (clean.endsWith(".mpd", true) || clean.endsWith(".mp4", true) || clean.endsWith(".mkv", true)) {
            val name = cleanRawFilename(clean.substringAfterLast("/").ifBlank { "Kino Stream" })
            val single = MediaEntry(
                title = name,
                subtitle = "Direct / DASH • Hindi Priority",
                url = clean,
                sourceType = MediaSourceType.KINO,
                baseMediaUrl = clean
            )
            return@withContext groupMultiVersions(ctx, listOf(single))
        }

        val req = Request.Builder()
            .url(clean)
            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
            .build()

        val (_, resp) = TurboNetwork.executeFastWithRetry(TurboNetwork.playbackClient, req, maxAttempts = 2)
        val html = resp.use { it.body?.string().orEmpty() }

        val lh3Regex = Regex("https://lh3\\.googleusercontent\\.com/pw/[A-Za-z0-9_\\-]+")
        val seenUrls = LinkedHashSet<String>()
        val rawResults = mutableListOf<MediaEntry>()
        val fileTitleRegex = Regex("\"([^\"\\\\]{2,140}\\.(?:mp4|mkv|mov|webm|avi|m4v))\"", RegexOption.IGNORE_CASE)

        for (match in lh3Regex.findAll(html)) {
            val baseUrl = match.value
            if (!seenUrls.add(baseUrl)) continue

            val start = (match.range.first - 400).coerceAtLeast(0)
            val end = (match.range.last + 2200).coerceAtMost(html.length)
            val window = html.substring(start, end)

            val directVideo = Regex("https://video-downloads\\.googleusercontent\\.com/[A-Za-z0-9_\\-=%&?/.]+")
                .find(window)?.value

            val savedTitle = AppConfig.getKinoCachedTitle(ctx, baseUrl)
            val inlineTitle = savedTitle
                ?: fileTitleRegex.find(window)?.groupValues?.getOrNull(1)?.let { cleanRawFilename(it) }

            if (!inlineTitle.isNullOrBlank() && savedTitle == null) {
                AppConfig.saveKinoCachedTitle(ctx, baseUrl, inlineTitle)
            }

            val finalTitle = inlineTitle?.takeIf { it.isNotBlank() } ?: "Kino Movie #${rawResults.size + 1}"
            rawResults.add(
                MediaEntry(
                    title = finalTitle,
                    subtitle = "Kino Turbo • Hindi Priority",
                    url = directVideo ?: "$baseUrl=m37",
                    sourceType = MediaSourceType.KINO,
                    thumbUrl = "$baseUrl=w480-h720-no",
                    baseMediaUrl = baseUrl
                )
            )
        }

        if (rawResults.isNotEmpty()) saveCachedRawLibrary(ctx, clean, rawResults)
        groupMultiVersions(ctx, rawResults)
    }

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
                        } catch (e: CancellationException) {
                            throw e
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

    suspend fun resolveFastStream(url: String, baseMediaUrl: String, cookie: String = ""): KinoResolvedStream =
        withContext(Dispatchers.IO) {
            val direct = url.trim()
            if (direct.endsWith(".mpd", true)) {
                return@withContext KinoResolvedStream(
                    url = direct,
                    isDash = true,
                    headers = defaultPhotoHeaders(cookie),
                    sourceTag = "direct-mpd"
                )
            }

            val baseClean = baseMediaUrl.substringBefore("=").trim()
            if (baseClean.startsWith("https://lh3.googleusercontent.com")) {
                getPrewarmedStream(baseClean)?.let { return@withContext it }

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

    suspend fun resolveFastStream(entry: MediaEntry, cookie: String = ""): KinoResolvedStream {
        val activeVer = entry.versions.getOrNull(entry.activeVersionIdx) ?: entry.versions.firstOrNull()
        val u = activeVer?.url ?: entry.url
        val b = activeVer?.baseMediaUrl ?: entry.baseMediaUrl
        return resolveFastStream(u, b, cookie)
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
     * Resolves real Google Photos filename (Content-Disposition) AND file size (Content-Length) via HEAD =dv.
     */
    suspend fun resolveRealTitleAndSize(ctx: Context, baseMediaUrl: String, fallbackUrl: String): Pair<String?, String> =
        withContext(Dispatchers.IO) {
            val base = baseMediaUrl.substringBefore("=").trim()
            val cachedTitle = AppConfig.getKinoCachedTitle(ctx, base)
            val cachedSize = AppConfig.getKinoCachedSize(ctx, base)
            if (!cachedTitle.isNullOrBlank() && cachedSize.isNotBlank()) {
                return@withContext cachedTitle to cachedSize
            }

            titleResolveSemaphore.withPermit {
                try {
                    val probeUrl = if (base.startsWith("https://lh3.googleusercontent.com")) "$base=dv" else fallbackUrl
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
                        val cleaned = if (!raw.isNullOrBlank()) cleanRawFilename(raw) else cachedTitle
                        if (!cleaned.isNullOrBlank()) {
                            AppConfig.saveKinoCachedTitle(ctx, base, cleaned)
                        }
                        val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                        val sizeLbl = if (len > 0L) formatFileSize(len) else cachedSize
                        if (sizeLbl.isNotBlank()) {
                            AppConfig.saveKinoCachedSize(ctx, base, sizeLbl)
                        }
                        cleaned to sizeLbl
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    cachedTitle to cachedSize
                }
            }
        }
}
