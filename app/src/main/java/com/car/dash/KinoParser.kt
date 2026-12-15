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
    val sourceTag: String = "",
    val durationMs: Long = 0L
)

data class ParsedKinoMeta(
    val displayTitle: String,
    val cleanTitle: String,
    val year: String,
    val seasonEp: String,
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val resolution: String,
    val qualityLabel: String,
    val qualityRank: Int,
    val groupKey: String,
    val isUnresolvedNoise: Boolean
)

data class KinoEpisodeMeta(
    val title: String,
    val thumbUrl: String,
    val runtimeMin: Int = 0
)

data class KinoSeriesMeta(
    val showTitle: String,
    val showPoster: String,
    val seasonPosters: Map<Int, String>,
    val episodes: Map<String, KinoEpisodeMeta> // key: "S01E01"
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

    fun formatDurationLabel(ms: Long): String {
        if (ms < 30_000L) return ""
        val totalMin = ((ms + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    fun parseIso8601DurationMs(raw: String): Long {
        if (raw.isBlank()) return 0L
        val m = Regex("PT(?:(\\d+(?:\\.\\d+)?)H)?(?:(\\d+(?:\\.\\d+)?)M)?(?:(\\d+(?:\\.\\d+)?)S)?", RegexOption.IGNORE_CASE)
            .find(raw) ?: return 0L
        val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val sec = m.groupValues[3].toDoubleOrNull() ?: 0.0
        val totalMs = ((h * 3600.0 + min * 60.0 + sec) * 1000.0).toLong()
        return if (totalMs >= 30_000L) totalMs else 0L
    }

    private fun extractMpdDurationMs(xml: String): Long {
        val attr = Regex("mediaPresentationDuration\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.getOrNull(1)
            ?: Regex("<Period[^>]*\\bduration\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                .find(xml)?.groupValues?.getOrNull(1)
            ?: return 0L
        return parseIso8601DurationMs(attr)
    }

    private fun romanOrWordToInt(tok: String): Int {
        return when (tok.lowercase(Locale.US).trim()) {
            "1", "i", "one" -> 1
            "2", "ii", "two" -> 2
            "3", "iii", "three" -> 3
            "4", "iv", "four" -> 4
            "5", "v", "five" -> 5
            "6", "vi", "six" -> 6
            "7", "vii", "seven" -> 7
            "8", "viii", "eight" -> 8
            "9", "ix", "nine" -> 9
            "10", "x", "ten" -> 10
            else -> tok.toIntOrNull() ?: 0
        }
    }

    /**
     * Extracts canonical franchise base title & part index for clubbing movie parts
     * (e.g., "Harry Potter and the ..." -> "Harry Potter", "KGF Chapter 2" -> "KGF" part 2,
     * "Dune Part Two" -> "Dune" part 2, "John Wick: Chapter 4" -> "John Wick" part 4).
     */
    private fun extractFranchiseBase(cleanTitle: String): Pair<String, Int> {
        val t = cleanTitle.trim()
        if (t.length < 3) return t to 0

        // 1. Explicit "and the" franchise (Harry Potter and the..., Pirates of the Caribbean:..., Fantastic Beasts...)
        val andTheIdx = t.indexOf(" and the ", ignoreCase = true)
        if (andTheIdx >= 5) {
            val prefix = t.substring(0, andTheIdx).trim(' ', ':', '-')
            if (prefix.length >= 4) return prefix to 0
        }

        // 2. Colon or spaced-dash subtitle franchise ("Avengers: Endgame", "Lord of the Rings: ...", "Spider-Man: ...")
        val colonMatch = Regex("^(.{4,}?)(?::|\\s+-\\s+)(.+)$").find(t)
        if (colonMatch != null) {
            val left = colonMatch.groupValues[1].trim(' ', '-', ':')
            val right = colonMatch.groupValues[2].trim()
            val pMatch = Regex("\\b(?:part|chapter|vol\\.?|volume|episode|book)\\s+([0-9ivx]+|one|two|three|four|five)\\b", RegexOption.IGNORE_CASE)
                .find(right)
            val partNum = pMatch?.groupValues?.getOrNull(1)?.let { romanOrWordToInt(it) } ?: 0
            // Strip any trailing part number on left side too (e.g., "KGF Chapter 1: ...")
            val leftBase = left.replace(Regex("\\s+(?:part|chapter|vol\\.?|volume)\\s+([0-9ivx]+|one|two|three|four|five)$", RegexOption.IGNORE_CASE), "").trim()
            if (leftBase.length >= 3) return leftBase to partNum
        }

        // 3. Explicit Part / Chapter / Vol / Volume suffix
        val partSuffix = Regex("^(.{3,}?)\\s+(?:part|chapter|vol\\.?|volume|book)\\s+([0-9ivx]+|one|two|three|four|five)(?:\\b.*)?$", RegexOption.IGNORE_CASE)
            .find(t)
        if (partSuffix != null) {
            val base = partSuffix.groupValues[1].trim(' ', '-', ':')
            val num = romanOrWordToInt(partSuffix.groupValues[2])
            if (base.length >= 3) return base to num
        }

        // 4. Trailing sequel numeral (2..9 or II..VIII), avoiding standalone numbered titles like "Blade Runner 2049"
        val seqMatch = Regex("^(.{3,}?)\\s+([2-9]|ii|iii|iv|v|vi|vii|viii)$", RegexOption.IGNORE_CASE).find(t)
        if (seqMatch != null) {
            val base = seqMatch.groupValues[1].trim(' ', '-', ':')
            val num = romanOrWordToInt(seqMatch.groupValues[2])
            if (base.length >= 3) return base to num
        }

        return t to 1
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

        // Detect Season/Episode (S01E02, 1x02, Season 1 Episode 2, Ep 04)
        val seMatch1 = Regex("\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})\\b", RegexOption.IGNORE_CASE).find(raw)
        val seMatch2 = if (seMatch1 == null) Regex("\\bSeason[ ._-]?(\\d{1,2})[ ._-]*(?:Episode|Ep)[ ._-]?(\\d{1,3})\\b", RegexOption.IGNORE_CASE).find(raw) else null
        val seMatch3 = if (seMatch1 == null && seMatch2 == null) Regex("\\b(\\d{1,2})x(\\d{2,3})\\b", RegexOption.IGNORE_CASE).find(raw) else null
        val seMatch4 = if (seMatch1 == null && seMatch2 == null && seMatch3 == null) Regex("\\b(?:Episode|Ep)[ ._-]?(\\d{1,3})\\b", RegexOption.IGNORE_CASE).find(raw) else null
        val seasonNum = when {
            seMatch1 != null -> seMatch1.groupValues[1].toIntOrNull() ?: 1
            seMatch2 != null -> seMatch2.groupValues[1].toIntOrNull() ?: 1
            seMatch3 != null -> seMatch3.groupValues[1].toIntOrNull() ?: 1
            seMatch4 != null -> 1
            else -> 0
        }
        val episodeNum = when {
            seMatch1 != null -> seMatch1.groupValues[2].toIntOrNull() ?: 0
            seMatch2 != null -> seMatch2.groupValues[2].toIntOrNull() ?: 0
            seMatch3 != null -> seMatch3.groupValues[2].toIntOrNull() ?: 0
            seMatch4 != null -> seMatch4.groupValues[1].toIntOrNull() ?: 0
            else -> 0
        }
        val seasonEp = if (seasonNum > 0 && episodeNum > 0) {
            "S${seasonNum.toString().padStart(2, '0')}E${episodeNum.toString().padStart(2, '0')}"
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
            .replace(Regex("\\bS\\d{1,2}[ ._-]?E\\d{1,3}\\b.*", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\bSeason[ ._-]?\\d{1,2}[ ._-]*(?:Episode|Ep)[ ._-]?\\d{1,3}\\b.*", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b\\d{1,2}x\\d{2,3}\\b.*", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(?:Episode|Ep)[ ._-]?\\d{1,3}\\b.*", RegexOption.IGNORE_CASE), " ")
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
            seasonNum = seasonNum,
            episodeNum = episodeNum,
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
    fun flattenAllKinoItems(entries: List<MediaEntry>): List<MediaEntry> {
        val out = ArrayList<MediaEntry>(entries.size)
        for (e in entries) {
            if (e.collectionItems.isNotEmpty()) {
                out.addAll(flattenAllKinoItems(e.collectionItems))
            } else {
                out.add(e)
            }
        }
        return out
    }

    /**
     * Vektor v3.0.0 Kino Library Engine:
     * 1. Merges multi-version copies (4K / 1080p / 720p / HDR / Extended) of the same movie or episode.
     * 2. Shows video DURATION instead of file size on cards & version pickers.
     * 3. Clubs Web Series episodes (S01E01, S02E01...) into nested Show -> Season -> Episode cards.
     * 4. Clubs Multi-Part Movie Franchises (Harry Potter, KGF, Dune, Avengers...) into Collection cards!
     */
    fun groupMultiVersions(ctx: Context, rawEntries: List<MediaEntry>): List<MediaEntry> {
        if (rawEntries.isEmpty()) return emptyList()

        // Flatten any nested collections + multi-versions so re-grouping after metadata updates is 100% idempotent
        val flatEntries = flattenAllKinoItems(rawEntries)
        val flat = ArrayList<Triple<KinoVersion, String, ParsedKinoMeta>>(flatEntries.size)
        val seenBases = HashSet<String>()

        for (e in flatEntries) {
            val sourceVersions = if (e.versions.isNotEmpty()) {
                e.versions
            } else {
                listOf(
                    KinoVersion(
                        rawTitle = e.title,
                        url = e.url,
                        baseMediaUrl = e.baseMediaUrl,
                        durationMs = e.durationMs,
                        durationLabel = e.durationLabel
                    )
                )
            }
            for (v in sourceVersions) {
                val baseKey = v.baseMediaUrl.substringBefore("=").ifBlank { v.url }
                if (!seenBases.add(baseKey)) continue
                val cachedTitle = AppConfig.getKinoCachedTitle(ctx, baseKey)
                val bestRawTitle = if (!cachedTitle.isNullOrBlank()) cachedTitle else v.rawTitle
                val cachedSize = AppConfig.getKinoCachedSize(ctx, baseKey).ifBlank { v.fileSizeLabel }
                val cachedDur = maxOf(
                    AppConfig.getKinoCachedDurationMs(ctx, baseKey),
                    AppConfig.getResumeDuration(ctx, v.url),
                    v.durationMs,
                    e.durationMs
                )
                val durLabel = formatDurationLabel(cachedDur)
                val meta = parseKinoMeta(bestRawTitle, fallbackId = baseKey)
                val enriched = KinoVersion(
                    rawTitle = bestRawTitle,
                    url = v.url,
                    baseMediaUrl = v.baseMediaUrl,
                    qualityLabel = meta.qualityLabel,
                    qualityRank = meta.qualityRank,
                    fileSizeLabel = cachedSize,
                    durationMs = cachedDur,
                    durationLabel = durLabel
                )
                flat.add(Triple(enriched, e.thumbUrl, meta))
            }
        }

        val grouped = LinkedHashMap<String, MutableList<Triple<KinoVersion, String, ParsedKinoMeta>>>()
        for (item in flat) {
            grouped.getOrPut(item.third.groupKey) { mutableListOf() }.add(item)
        }

        val mergedItems = ArrayList<MediaEntry>(grouped.size)
        for ((groupKey, bucket) in grouped) {
            bucket.sortByDescending { it.first.qualityRank }
            val primary = bucket.first()
            val meta = primary.third
            val versions = bucket.map { it.first }
            val topRes = meta.resolution
            val bestDurMs = maxOf(
                versions.maxOfOrNull { it.durationMs } ?: 0L,
                AppConfig.getSharedResumeDuration(ctx, groupKey, versions.map { it.url })
            )
            val durLabel = formatDurationLabel(bestDurMs)
            // Keep duration synced on all versions of the same title
            if (bestDurMs >= 30_000L) {
                versions.forEach { ver ->
                    if (ver.durationMs < 30_000L) {
                        ver.durationMs = bestDurMs
                        ver.durationLabel = durLabel
                    }
                }
            }
            val badge = when {
                meta.seasonNum > 0 && meta.episodeNum > 0 -> String.format(Locale.US, "E%02d", meta.episodeNum)
                versions.size >= 2 -> "${versions.size} Versions"
                durLabel.isNotBlank() -> durLabel
                else -> ""
            }

            val cachedPoster = AppConfig.getKinoCachedPoster(ctx, groupKey)
                ?: (if (meta.cleanTitle.length >= 2) AppConfig.getKinoCachedPoster(ctx, meta.cleanTitle) else null)

            val existingHd = bucket.firstOrNull { isHdPosterUrl(it.second) }?.second
            val baseThumb = primary.first.baseMediaUrl.substringBefore("=").let { b ->
                if (b.startsWith("https://lh3.googleusercontent.com")) "$b=w480-h720-no" else primary.second
            }
            val finalThumb = cachedPoster ?: existingHd ?: baseThumb

            // Clean duration-only subtitle (zero WEB-DL / 1080p / codec clutter!)
            val subLabel = when {
                durLabel.isNotBlank() -> durLabel
                meta.year.isNotBlank() -> meta.year
                else -> ""
            }

            mergedItems.add(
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
                    activeVersionIdx = 0,
                    durationMs = bestDurMs,
                    durationLabel = durLabel,
                    seasonNum = meta.seasonNum,
                    episodeNum = meta.episodeNum
                )
            )
        }
        return clubCollectionsAndSeries(ctx, mergedItems)
    }

    private fun clubCollectionsAndSeries(ctx: Context, mergedItems: List<MediaEntry>): List<MediaEntry> {
        if (mergedItems.size <= 1) return mergedItems

        val seriesGroups = LinkedHashMap<String, MutableList<Pair<MediaEntry, ParsedKinoMeta>>>()
        val movieFranchiseGroups = LinkedHashMap<String, MutableList<Triple<MediaEntry, ParsedKinoMeta, Pair<String, Int>>>>()
        val orderedTokens = mutableListOf<Pair<String, String>>() // type ("series"/"movie"/"raw") to key
        val addedKeys = HashSet<String>()
        val rawPassthrough = LinkedHashMap<String, MediaEntry>()

        for (item in mergedItems) {
            val meta = parseKinoMeta(item.versions.firstOrNull()?.rawTitle ?: item.title, item.baseMediaUrl)
            if (meta.isUnresolvedNoise || meta.cleanTitle.length < 2) {
                val k = "raw_${item.groupKey.ifBlank { item.url }}"
                rawPassthrough[k] = item
                if (addedKeys.add(k)) orderedTokens.add("raw" to k)
                continue
            }
            if (meta.seasonNum > 0 && meta.episodeNum > 0) {
                val showKey = meta.cleanTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
                seriesGroups.getOrPut(showKey) { mutableListOf() }.add(item to meta)
                val tok = "series:$showKey"
                if (addedKeys.add(tok)) orderedTokens.add("series" to showKey)
            } else {
                val (baseTitle, partOrder) = extractFranchiseBase(meta.cleanTitle)
                val fKey = baseTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
                movieFranchiseGroups.getOrPut(fKey) { mutableListOf() }.add(Triple(item, meta, baseTitle to partOrder))
                val tok = "movie:$fKey"
                if (addedKeys.add(tok)) orderedTokens.add("movie" to fKey)
            }
        }

        // Second-pass franchise prefix merging: catches sequels without colons or numerals
        // (e.g. "Avatar" + "Avatar The Way of Water", "Baahubali" + "Baahubali The Conclusion", "Deadpool" + "Deadpool Wolverine")
        val franchiseKeys = movieFranchiseGroups.keys.toList()
        val mergeInto = HashMap<String, String>()
        val cleanByKey = HashMap<String, String>()
        for (fk in franchiseKeys) {
            val base = movieFranchiseGroups[fk]?.firstOrNull()?.third?.first?.trim().orEmpty()
            cleanByKey[fk] = base.lowercase(Locale.US).replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        }
        // Sort candidate base titles shortest-first so "avatar" claims "avatar the way of water"
        val sortedByLen = franchiseKeys.sortedBy { cleanByKey[it]?.length ?: 999 }
        val genericStop = setOf("the", "movie", "part", "film", "super", "dark", "black", "white", "last", "new", "good", "bad", "love", "life", "world", "story", "night", "king", "man", "girl", "boy", "house", "home", "war", "city")
        for (i in sortedByLen.indices) {
            val baseKey = sortedByLen[i]
            if (mergeInto.containsKey(baseKey)) continue
            val baseWords = cleanByKey[baseKey].orEmpty()
            if (baseWords.length < 4 || baseWords in genericStop) continue
            for (j in (i + 1) until sortedByLen.size) {
                val otherKey = sortedByLen[j]
                if (mergeInto.containsKey(otherKey)) continue
                val otherWords = cleanByKey[otherKey].orEmpty()
                if (otherWords.length > baseWords.length + 1 && otherWords.startsWith("$baseWords ")) {
                    mergeInto[otherKey] = baseKey
                }
            }
        }
        // Also merge 2-word shared franchise prefixes (e.g. "mission impossible ...", "fast furious ...", "harry potter ...", "john wick ...", "spider man ...", "iron man ...", "jurassic world ...")
        val remainingKeys = franchiseKeys.filter { !mergeInto.containsKey(it) }
        val twoWordBuckets = LinkedHashMap<String, MutableList<String>>()
        for (fk in remainingKeys) {
            val ws = cleanByKey[fk].orEmpty().split(" ").filter { it.isNotBlank() }
            if (ws.size >= 3) {
                val p2 = "${ws[0]} ${ws[1]}"
                if (ws[0] !in setOf("the", "a", "an", "my", "in", "of", "to") && p2.length >= 7) {
                    twoWordBuckets.getOrPut(p2) { mutableListOf() }.add(fk)
                }
            }
        }
        for ((_, bucketKeys) in twoWordBuckets) {
            if (bucketKeys.size >= 2) {
                val anchor = bucketKeys.first()
                for (other in bucketKeys.drop(1)) {
                    if (!mergeInto.containsKey(other)) mergeInto[other] = anchor
                }
            }
        }
        if (mergeInto.isNotEmpty()) {
            for ((srcKey, dstKey) in mergeInto) {
                val srcList = movieFranchiseGroups.remove(srcKey) ?: continue
                val dstList = movieFranchiseGroups[dstKey] ?: continue
                val dstTitle = dstList.firstOrNull()?.third?.first ?: srcList.first().third.first
                for (tr in srcList) {
                    val ord = if (tr.third.second <= 1) 2 else tr.third.second
                    dstList.add(Triple(tr.first, tr.second, dstTitle to ord))
                }
            }
            orderedTokens.removeAll { it.first == "movie" && mergeInto.containsKey(it.second) }
        }

        val out = ArrayList<MediaEntry>(orderedTokens.size)
        for ((kind, key) in orderedTokens) {
            when (kind) {
                "raw" -> rawPassthrough[key]?.let { out.add(it) }
                "series" -> {
                    val epsPairs = seriesGroups[key] ?: continue
                    val sortedPairs = epsPairs.sortedWith(compareBy({ it.second.seasonNum }, { it.second.episodeNum }, { it.first.title }))
                    val sortedEps = sortedPairs.map { it.first }
                    val showTitle = sortedPairs.first().second.cleanTitle
                    val seasons = sortedPairs.map { it.second.seasonNum }.distinct().sorted()
                    val firstEp = sortedEps.first()
                    val showPoster = sortedEps.firstOrNull { isHdPosterUrl(it.thumbUrl) }?.thumbUrl
                        ?: AppConfig.getKinoCachedPoster(ctx, showTitle)
                        ?: firstEp.thumbUrl
                    val avgDurMs = sortedEps.map { it.durationMs }.filter { it >= 30_000L }.let { ds ->
                        if (ds.isNotEmpty()) ds.average().toLong() else 0L
                    }
                    val avgLbl = formatDurationLabel(avgDurMs)
                    val sWord = if (seasons.size == 1) "1 Season" else "${seasons.size} Seasons"
                    val badge = if (seasons.size > 1) "${seasons.size} Seasons" else "${sortedEps.size} Episodes"
                    val sub = buildString {
                        append("$sWord • ${sortedEps.size} Episodes")
                        if (avgLbl.isNotBlank()) append(" • ~$avgLbl")
                    }
                    out.add(
                        MediaEntry(
                            title = showTitle,
                            subtitle = sub,
                            url = firstEp.url,
                            sourceType = MediaSourceType.KINO,
                            thumbUrl = showPoster,
                            baseMediaUrl = firstEp.baseMediaUrl,
                            groupKey = "series_$key",
                            qualityBadge = badge,
                            durationMs = avgDurMs,
                            durationLabel = avgLbl,
                            collectionItems = sortedEps,
                            isSeriesCollection = true
                        )
                    )
                }
                "movie" -> {
                    val mTriples = movieFranchiseGroups[key] ?: continue
                    if (mTriples.size == 1) {
                        out.add(mTriples.first().first)
                    } else {
                        val sortedTriples = mTriples.sortedWith(
                            compareBy(
                                { if (it.third.second > 0) it.third.second else 99 },
                                { it.second.year.toIntOrNull() ?: 9999 },
                                { it.first.title }
                            )
                        )
                        val sortedParts = sortedTriples.map { it.first }
                        val franchiseTitle = sortedTriples.first().third.first
                        val firstPart = sortedParts.first()
                        val colPoster = sortedParts.firstOrNull { isHdPosterUrl(it.thumbUrl) }?.thumbUrl
                            ?: AppConfig.getKinoCachedPoster(ctx, franchiseTitle)
                            ?: firstPart.thumbUrl
                        val totalDurMs = sortedParts.sumOf { it.durationMs }
                        val firstDurLbl = formatDurationLabel(firstPart.durationMs)
                        val sub = buildString {
                            append("${sortedParts.size} Movies")
                            if (firstDurLbl.isNotBlank()) append(" • ~$firstDurLbl")
                        }
                        out.add(
                            MediaEntry(
                                title = franchiseTitle,
                                subtitle = sub,
                                url = firstPart.url,
                                sourceType = MediaSourceType.KINO,
                                thumbUrl = colPoster,
                                baseMediaUrl = firstPart.baseMediaUrl,
                                groupKey = "collection_$key",
                                qualityBadge = "${sortedParts.size} Parts",
                                durationMs = if (totalDurMs > 0L) totalDurMs / sortedParts.size else 0L,
                                durationLabel = firstDurLbl,
                                collectionItems = sortedParts,
                                isMovieCollection = true
                            )
                        )
                    }
                }
            }
        }
        return out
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
        val cleanTitle = if (entry.isSeriesCollection || entry.isMovieCollection) {
            entry.title.trim()
        } else {
            meta.cleanTitle
        }
        if ((meta.isUnresolvedNoise && !entry.isSeriesCollection && !entry.isMovieCollection) || cleanTitle.length < 2) {
            return@withContext null
        }

        val isSeries = entry.isSeriesCollection || meta.seasonEp.isNotBlank() || entry.seasonNum > 0
        val gKey = entry.groupKey.ifBlank { meta.groupKey }
        AppConfig.getKinoCachedPoster(ctx, gKey)?.let { return@withContext it }
        AppConfig.getKinoCachedPoster(ctx, cleanTitle)?.let { cached ->
            AppConfig.saveKinoCachedPoster(ctx, gKey, cached)
            return@withContext cached
        }

        posterResolveSemaphore.withPermit {
            try {
                // 1. For Web Series: TVMaze first for rock-solid official show poster + season/episode metadata!
                if (isSeries) {
                    val sMeta = resolveSeriesMetadata(ctx, cleanTitle)
                    if (sMeta != null && sMeta.showPoster.isNotBlank()) {
                        AppConfig.saveKinoCachedPoster(ctx, gKey, sMeta.showPoster)
                        AppConfig.saveKinoCachedPoster(ctx, cleanTitle, sMeta.showPoster)
                        return@withPermit sMeta.showPoster
                    }
                }

                // 2. IMDb Suggestion API (best Hollywood + Bollywood + Anime + TV coverage!)
                val imdbPoster = fetchImdbSuggestionPoster(cleanTitle, meta.year, isSeries = isSeries)
                if (!imdbPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, imdbPoster)
                    AppConfig.saveKinoCachedPoster(ctx, cleanTitle, imdbPoster)
                    return@withPermit imdbPoster
                }

                // 3. TVMaze fallback if not tried yet
                if (!isSeries) {
                    val tvPoster = fetchTvMazePoster(cleanTitle)
                    if (!tvPoster.isNullOrBlank()) {
                        AppConfig.saveKinoCachedPoster(ctx, gKey, tvPoster)
                        AppConfig.saveKinoCachedPoster(ctx, cleanTitle, tvPoster)
                        return@withPermit tvPoster
                    }
                }

                // 4. Apple iTunes Search API (India first, then US)
                val itunesPoster = fetchItunesPoster(cleanTitle, "IN", isSeries)
                    ?: fetchItunesPoster(cleanTitle, "US", isSeries)
                if (!itunesPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, itunesPoster)
                    AppConfig.saveKinoCachedPoster(ctx, cleanTitle, itunesPoster)
                    return@withPermit itunesPoster
                }

                // 5. Kino TV v4.9.0 Wikipedia pilicense=any + Wikidata P345 -> IMDb ID Bridge!
                val wikiPoster = fetchWikipediaOrWikidataPoster(cleanTitle, meta.year, isSeries)
                if (!wikiPoster.isNullOrBlank()) {
                    AppConfig.saveKinoCachedPoster(ctx, gKey, wikiPoster)
                    AppConfig.saveKinoCachedPoster(ctx, cleanTitle, wikiPoster)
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

    /**
     * Ported from Kino TV v4.9.0:
     * Fetches & disk-caches official Show Poster, Season Posters (Vol 1/2/3/4...),
     * and Episode Titles + Episode Stills + Runtimes from TVMaze in a single embedded call!
     */
    suspend fun resolveSeriesMetadata(ctx: Context, rawShowTitle: String): KinoSeriesMeta? = withContext(Dispatchers.IO) {
        val cleanTitle = rawShowTitle.trim()
        if (cleanTitle.length < 2) return@withContext null

        // Check permanent disk cache first
        AppConfig.getKinoSeriesMetaJson(ctx, cleanTitle)?.let { cachedJson ->
            parseSeriesMetaJson(cachedJson)?.let { return@withContext it }
        }

        val candidates = linkedSetOf(
            cleanTitle,
            cleanTitle.replace("&", "and").replace("+", " ").replace(Regex("\\s+"), " ").trim(),
            cleanTitle.replace(Regex("[^A-Za-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        ).filter { it.length >= 2 }

        for (q in candidates) {
            try {
                val encoded = URLEncoder.encode(q.take(60), "UTF-8")
                val url = "https://api.tvmaze.com/singlesearch/shows?q=$encoded&embed[]=seasons&embed[]=episodes"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                    .header("Accept", "application/json")
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
                val parsed = respObj.use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use null
                    parseTvMazeShowObject(JSONObject(body), cleanTitle)
                }
                if (parsed != null) {
                    AppConfig.saveKinoSeriesMetaJson(ctx, cleanTitle, serializeSeriesMetaJson(parsed))
                    return@withContext parsed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        null
    }

    private fun parseTvMazeShowObject(root: JSONObject, fallbackTitle: String): KinoSeriesMeta? {
        val showTitle = root.optString("name", "").ifBlank { fallbackTitle }
        val showImg = root.optJSONObject("image")
        val showPoster = showImg?.optString("original", "").orEmpty()
            .ifBlank { showImg?.optString("medium", "").orEmpty() }
            .replace("http://", "https://")

        val embedded = root.optJSONObject("_embedded")
        val seasonPosters = LinkedHashMap<Int, String>()
        val seasonsArr = embedded?.optJSONArray("seasons")
        if (seasonsArr != null) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                val sNum = sObj.optInt("number", 0)
                if (sNum <= 0) continue
                val sImg = sObj.optJSONObject("image")
                val sUrl = sImg?.optString("original", "").orEmpty()
                    .ifBlank { sImg?.optString("medium", "").orEmpty() }
                    .replace("http://", "https://")
                if (sUrl.isNotBlank()) seasonPosters[sNum] = sUrl
            }
        }

        val episodesMap = LinkedHashMap<String, KinoEpisodeMeta>()
        val epsArr = embedded?.optJSONArray("episodes")
        if (epsArr != null) {
            for (i in 0 until epsArr.length()) {
                val eObj = epsArr.optJSONObject(i) ?: continue
                val sNum = eObj.optInt("season", 0)
                val eNum = eObj.optInt("number", 0)
                if (sNum <= 0 || eNum <= 0) continue
                val key = String.format(Locale.US, "S%02dE%02d", sNum, eNum)
                val eName = eObj.optString("name", "").trim()
                val eImg = eObj.optJSONObject("image")
                val eUrl = eImg?.optString("medium", "").orEmpty()
                    .ifBlank { eImg?.optString("original", "").orEmpty() }
                    .replace("http://", "https://")
                val runtime = eObj.optInt("runtime", 0)
                episodesMap[key] = KinoEpisodeMeta(eName, eUrl, runtime)
            }
        }

        if (showPoster.isBlank() && seasonPosters.isEmpty() && episodesMap.isEmpty()) return null
        return KinoSeriesMeta(showTitle, showPoster, seasonPosters, episodesMap)
    }

    private fun serializeSeriesMetaJson(meta: KinoSeriesMeta): String {
        val sp = JSONObject()
        meta.seasonPosters.forEach { (k, v) -> sp.put(k.toString(), v) }
        val eps = JSONObject()
        meta.episodes.forEach { (k, v) ->
            eps.put(k, JSONObject().apply {
                put("t", v.title)
                put("i", v.thumbUrl)
                put("r", v.runtimeMin)
            })
        }
        return JSONObject().apply {
            put("title", meta.showTitle)
            put("poster", meta.showPoster)
            put("seasons", sp)
            put("episodes", eps)
        }.toString()
    }

    private fun parseSeriesMetaJson(raw: String): KinoSeriesMeta? {
        return try {
            val o = JSONObject(raw)
            val sp = LinkedHashMap<Int, String>()
            val spObj = o.optJSONObject("seasons")
            if (spObj != null) {
                val keys = spObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val num = k.toIntOrNull() ?: continue
                    val u = spObj.optString(k, "")
                    if (u.isNotBlank()) sp[num] = u
                }
            }
            val eps = LinkedHashMap<String, KinoEpisodeMeta>()
            val epObj = o.optJSONObject("episodes")
            if (epObj != null) {
                val keys = epObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val eo = epObj.optJSONObject(k) ?: continue
                    eps[k] = KinoEpisodeMeta(
                        title = eo.optString("t", ""),
                        thumbUrl = eo.optString("i", ""),
                        runtimeMin = eo.optInt("r", 0)
                    )
                }
            }
            KinoSeriesMeta(
                showTitle = o.optString("title", ""),
                showPoster = o.optString("poster", ""),
                seasonPosters = sp,
                episodes = eps
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Extracts a clean episode title from raw filename if present (strips S01E01, 1080p, WEB-DL, codecs, etc.) */
    fun extractCleanEpisodeNameFromRaw(rawTitle: String, showTitle: String): String {
        val cleaned = cleanRawFilename(rawTitle)
        val m = Regex("(?i)\\b(?:S\\d{1,2}\\s*[._-]?\\s*E\\d{1,3}|\\d{1,2}x\\d{1,3}|Episode\\s*\\d{1,3}|Ep\\.?\\s*\\d{1,3})\\b").find(cleaned)
            ?: return ""
        var tail = cleaned.substring(m.range.last + 1).trim(' ', '-', '_', '.', '•', ':')
        val stopIdx = Regex(
            "(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr|hdr10|dv|dolby|web[- ]?dl|webrip|bluray|blu[- ]?ray|remux|brrip|hdtv|x264|x265|h264|h265|hevc|av1|aac|ddp|atmos|10bit|dual|hindi|english|eng|esub|msub|nf|amzn|dsnp|hmax|atvp)\\b"
        ).find(tail)?.range?.first
        if (stopIdx != null) tail = tail.substring(0, stopIdx)
        tail = tail.replace(Regex("[._]+"), " ").replace(Regex("\\s+"), " ").trim(' ', '-', ':', '•')
        if (tail.equals(showTitle, ignoreCase = true)) return ""
        return if (tail.length in 2..65) tail else ""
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

    private suspend fun fetchItunesPoster(cleanTitle: String, country: String, isSeries: Boolean = false): String? {
        return try {
            val encoded = URLEncoder.encode(cleanTitle.take(50), "UTF-8")
            val media = if (isSeries) "tvShow&entity=tvSeason" else "movie&entity=movie"
            val url = "https://itunes.apple.com/search?term=$encoded&media=$media&country=$country&limit=3"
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

    private suspend fun fetchImdbPosterById(ttId: String): String? {
        if (!ttId.startsWith("tt")) return null
        return try {
            val url = "https://v3.sg.media-imdb.com/suggestion/t/${URLEncoder.encode(ttId, "UTF-8")}.json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
                .header("Accept", "application/json")
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@use null
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("d") ?: return@use null
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optString("id") == ttId) {
                        val img = item.optJSONObject("i")?.optString("imageUrl", "").orEmpty().trim()
                        if (img.isNotBlank()) {
                            return@use img.replace(Regex("_V1_.*\\.jpg$", RegexOption.IGNORE_CASE), "_V1_SX540.jpg")
                        }
                    }
                }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchWikidataImdbId(qid: String): String? {
        if (!qid.startsWith("Q")) return null
        return try {
            val req = Request.Builder()
                .url("https://www.wikidata.org/wiki/Special:EntityData/$qid.json")
                .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                .build()
            val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
            respObj.use { resp ->
                if (!resp.isSuccessful) return@use null
                val ent = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("entities")?.optJSONObject(qid) ?: return@use null
                val p345 = ent.optJSONObject("claims")?.optJSONArray("P345") ?: return@use null
                val tt = p345.optJSONObject(0)
                    ?.optJSONObject("mainsnak")
                    ?.optJSONObject("datavalue")
                    ?.optString("value", "")
                    .orEmpty()
                if (tt.startsWith("tt")) tt else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Ported from Kino TV v4.9.0 MetadataClient:
     * Wikipedia `pilicense=any` theatrical poster + `pageprops` Wikidata QID -> P345 IMDb ID bridge
     * (handles dual-title / Indian festival releases cleanly).
     */
    private suspend fun fetchWikipediaOrWikidataPoster(cleanTitle: String, year: String, isSeries: Boolean): String? {
        val searchQueries = linkedSetOf(
            if (year.isNotBlank()) "$cleanTitle $year ${if (isSeries) "TV series" else "film"}" else "$cleanTitle ${if (isSeries) "TV series" else "film"}",
            cleanTitle
        )
        for (sq in searchQueries) {
            try {
                val enc = URLEncoder.encode(sq.take(70), "UTF-8")
                val url = "https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$enc&gsrlimit=3" +
                    "&prop=pageimages|pageprops&piprop=thumbnail&pithumbsize=540&pilicense=any&format=json"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Vektor/${AppConfig.APP_VERSION} (com.car.dash)")
                    .build()
                val (_, respObj) = TurboNetwork.executeCancellable(TurboNetwork.backgroundClient, req)
                var wikiThumbFallback: String? = null
                val qids = mutableListOf<String>()
                respObj.use { resp ->
                    if (!resp.isSuccessful) return@use
                    val pages = JSONObject(resp.body?.string().orEmpty())
                        .optJSONObject("query")?.optJSONObject("pages") ?: return@use
                    val keys = pages.keys()
                    while (keys.hasNext()) {
                        val page = pages.optJSONObject(keys.next()) ?: continue
                        val qid = page.optJSONObject("pageprops")?.optString("wikibase_item", "").orEmpty()
                        if (qid.startsWith("Q")) qids.add(qid)
                        if (wikiThumbFallback == null) {
                            val srcUrl = page.optJSONObject("thumbnail")?.optString("source", "").orEmpty()
                            if (srcUrl.isNotBlank()) wikiThumbFallback = srcUrl
                        }
                    }
                }
                for (qid in qids.take(2)) {
                    val ttId = fetchWikidataImdbId(qid)
                    if (!ttId.isNullOrBlank()) {
                        val imdbUrl = fetchImdbPosterById(ttId)
                        if (!imdbUrl.isNullOrBlank()) return imdbUrl
                    }
                }
                if (!wikiThumbFallback.isNullOrBlank()) return wikiThumbFallback
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return null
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
                        subtitle = "",
                        url = o.optString("u"),
                        sourceType = MediaSourceType.KINO,
                        thumbUrl = o.optString("th"),
                        baseMediaUrl = base,
                        durationMs = maxOf(o.optLong("d", 0L), AppConfig.getKinoCachedDurationMs(ctx, base)),
                        durationLabel = formatDurationLabel(maxOf(o.optLong("d", 0L), AppConfig.getKinoCachedDurationMs(ctx, base)))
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
                    put("d", e.durationMs)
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
                subtitle = "",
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

            val savedDur = AppConfig.getKinoCachedDurationMs(ctx, baseUrl)
            // Extract video duration in ms embedded near Google Photos video metadata block when present
            val inlineDur = if (savedDur >= 30_000L) savedDur else {
                val dMatch = Regex("\"76647426\"\\s*:\\s*\\[(\\d{5,8})\\b").find(window)
                    ?: Regex("\\[\\d{3,4},\\s*\\d{3,4}\\],\\s*(\\d{5,8})\\b").find(window)
                    ?: Regex("\"video/[a-z0-9+.-]+\"[^\\]]{0,120},(\\d{5,8})\\b", RegexOption.IGNORE_CASE).find(window)
                val parsed = dMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                if (parsed in 60_000L..21_600_000L) {
                    AppConfig.saveKinoCachedDurationMs(ctx, baseUrl, parsed)
                    parsed
                } else 0L
            }
            val finalTitle = inlineTitle?.takeIf { it.isNotBlank() } ?: "Kino Movie #${rawResults.size + 1}"
            rawResults.add(
                MediaEntry(
                    title = finalTitle,
                    subtitle = "",
                    url = directVideo ?: "$baseUrl=m37",
                    sourceType = MediaSourceType.KINO,
                    thumbUrl = "$baseUrl=w480-h720-no",
                    baseMediaUrl = baseUrl,
                    durationMs = inlineDur,
                    durationLabel = formatDurationLabel(inlineDur)
                )
            )
        }

        if (rawResults.isNotEmpty()) saveCachedRawLibrary(ctx, clean, rawResults)
        groupMultiVersions(ctx, rawResults)
    }

    suspend fun prewarmTopMovies(
        ctx: Context,
        entries: List<MediaEntry>,
        cookie: String = "",
        limit: Int = 36,
        onDurationDiscovered: ((baseKey: String, durMs: Long) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        val sem = Semaphore(4)
        val flatTargets = flattenAllKinoItems(entries).take(limit)
        coroutineScope {
            flatTargets.forEach { entry ->
                val baseClean = entry.baseMediaUrl.substringBefore("=").trim()
                if (!baseClean.startsWith("https://lh3.googleusercontent.com")) return@forEach
                val already = getPrewarmedStream(baseClean)
                if (already != null) {
                    if (already.durationMs >= 30_000L && AppConfig.getKinoCachedDurationMs(ctx, baseClean) < 30_000L) {
                        AppConfig.saveKinoCachedDurationMs(ctx, baseClean, already.durationMs)
                        onDurationDiscovered?.invoke(baseClean, already.durationMs)
                    }
                    return@forEach
                }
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
                            if (winner != null) {
                                cacheStream(baseClean, winner)
                                if (winner.durationMs >= 30_000L) {
                                    AppConfig.saveKinoCachedDurationMs(ctx, baseClean, winner.durationMs)
                                    onDurationDiscovered?.invoke(baseClean, winner.durationMs)
                                }
                            }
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
                    val mpdDurMs = extractMpdDurationMs(bodyStr)
                    return KinoResolvedStream(
                        url = resp.request.url.toString(),
                        isDash = true,
                        dashManifestXml = bodyStr,
                        headers = defaultPhotoHeaders(cookie, extraCk),
                        sourceTag = sourceTag,
                        durationMs = mpdDurMs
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
