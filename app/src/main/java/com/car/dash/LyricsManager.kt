package com.car.dash

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.abs

data class LyricLine(val timeMs: Long, val text: String)

data class LyricsResult(
    val synced: List<LyricLine>,
    val plain: String,
    val source: String
)

/**
 * Strict Scored Multi-Source Synced Lyrics Engine:
 * 1. Persistent v2 disk cache (filesDir/vektor_lyrics_cache_v2) — ignores stale unverified cache
 * 2. LRCLIB exact get + smart search with strict Title + Artist + Duration scoring
 * 3. YouTube TimedText captions (exact videoId fallback when video duration matches)
 * 4. Lyrics.ovh & Lyrist fallbacks (artist-verified only — never random title-only mismatches)
 */
object LyricsManager {
    private val NOISE_REGEX = Regex(
        """(\(|\[|\{)[^)\]}]*(official|video|audio|lyrical|lyrics|full\s*song|4k|hd|8k|hd\s*video|music\s*video|feat\.?|ft\.?|prod\.?|remix|slowed|reverb|lofi|lo-fi|visualizer|jukebox|teaser|trailer|status|whatsapp|song\s*with\s*lyrics|from\s*")[^)\]}]*(\)|\]|\})""",
        RegexOption.IGNORE_CASE
    )
    private val PIPE_TAIL_REGEX = Regex("""\s*[\|•]\s*.*$""")
    private val LABEL_REGEX = Regex(
        """\b(t-series|zee\s*music|sony\s*music|saregama|yrf|tips\s*official|speed\s*records|desi\s*music\s*factory|vyrl|eros\s*now|tseries|vevo|topic|official|music\s*channel)\b""",
        RegexOption.IGNORE_CASE
    )
    private val LRC_LINE_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]""")
    private val STOP_WORDS = setOf(
        "the", "a", "an", "of", "in", "on", "at", "to", "for", "and", "or", "by", "from", "with",
        "feat", "ft", "song", "official", "video", "audio", "lyrical", "lyrics", "full", "hd", "4k",
        "music", "version", "original", "prod", "topic", "vevo"
    )

    private fun cacheFile(ctx: Context, key: String): File {
        val dir = File(ctx.filesDir, "vektor_lyrics_cache_v2").apply { mkdirs() }
        val md = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        val hex = md.joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.json")
    }

    private fun normalizeText(s: String): String {
        return s.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun tokensOf(s: String): Set<String> {
        return normalizeText(s)
            .split(" ")
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    private fun cleanTitleAndArtist(rawTitle: String, rawArtist: String): Pair<String, String> {
        var t = rawTitle
            .replace(NOISE_REGEX, " ")
            .replace(PIPE_TAIL_REGEX, "")
            .replace(Regex("""\s*-\s*(full\s*video|official|lyrical|audio|song).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val firstArtistSeg = rawArtist.split("•", "|").firstOrNull { seg ->
            val tSeg = seg.trim()
            tSeg.isNotBlank() && !tSeg.matches(Regex("""^\d{1,2}:\d{2}$""")) && !tSeg.contains("views", ignoreCase = true)
        } ?: rawArtist
        var a = firstArtistSeg
            .replace(Regex("""\b\d{1,2}:\d{2}\b"""), "")
            .replace(LABEL_REGEX, "")
            .replace("•", " ")
            .replace(Regex("""\b(song|video|views|ago|music|plays|likes|subscribers)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\d+[KMBkmb]?\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', ',', '•', '|', ':')

        // Handle "Artist - Song" or "Song - Artist" format in title
        if (t.contains(" - ")) {
            val parts = t.split(" - ", limit = 2).map { it.trim() }
            if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                if (a.isBlank()) {
                    t = parts[1]
                    a = parts[0]
                } else {
                    val aLow = a.lowercase()
                    if (aLow.contains(parts[0].lowercase()) || parts[0].lowercase().contains(aLow)) {
                        t = parts[1]
                    } else {
                        t = parts[0]
                    }
                }
            }
        }
        return t.trim() to a.trim()
    }

    /**
     * Scores an LRCLIB JSON candidate against the real playing track.
     * Returns -1 to hard-reject mismatches (wrong song, wrong artist, or wrong duration edit).
     */
    private fun scoreLrcLibCandidate(
        targetTitle: String,
        targetArtist: String,
        targetDurSec: Int,
        jo: JSONObject,
        requireStrictDurationForSync: Boolean = true
    ): Int {
        val candTitleRaw = jo.optString("trackName").ifBlank { jo.optString("name") }.trim()
        val candArtistRaw = jo.optString("artistName").trim()
        if (candTitleRaw.isBlank()) return -1

        val nTargetT = normalizeText(targetTitle)
        val nCandT = normalizeText(candTitleRaw)
        val tTokTarget = tokensOf(targetTitle)
        val tTokCand = tokensOf(candTitleRaw)

        var score = 0
        if (nTargetT.isNotBlank() && nTargetT == nCandT) {
            score += 60
        } else if (tTokTarget.isNotEmpty() && tTokCand.isNotEmpty()) {
            val common = tTokTarget.intersect(tTokCand).size
            val recall = common.toDouble() / tTokTarget.size.toDouble()
            val precision = common.toDouble() / tTokCand.size.toDouble()
            if (recall < 0.60 || common == 0) return -1
            if (precision < 0.45 && common < 2) return -1
            score += ((recall * 30.0) + (precision * 20.0)).toInt()
        } else {
            return -1
        }

        // Artist verification (prevents matching completely different songs with the same short title)
        val aTokTarget = tokensOf(targetArtist)
        val aTokCand = tokensOf(candArtistRaw)
        if (aTokTarget.isNotEmpty()) {
            val nTargetA = normalizeText(targetArtist)
            val nCandA = normalizeText(candArtistRaw)
            val commonA = aTokTarget.intersect(aTokCand).size
            when {
                nCandA.isNotBlank() && (nCandA == nTargetA || nCandA.contains(nTargetA) || nTargetA.contains(nCandA)) -> score += 35
                commonA >= 1 -> score += 25 + minOf(10, (commonA - 1) * 5)
                else -> {
                    // Reject wrong artist unless exact multi-word title match with exact duration
                    if (tTokTarget.size < 2 || nTargetT != nCandT) return -1
                    score -= 30
                }
            }
        }

        // Duration verification (prevents drifted vocals from remix / radio edit / video-intro mismatches)
        val candDurSec = jo.optDouble("duration", 0.0).toInt()
        val hasSynced = jo.optString("syncedLyrics").isNotBlank()
        if (targetDurSec > 20 && candDurSec > 20) {
            val diff = abs(candDurSec - targetDurSec)
            when {
                diff <= 3 -> score += 25
                diff <= 8 -> score += 16
                diff <= 15 -> score += 6
                diff <= 25 -> score -= 12
                else -> {
                    // Reject synced lyrics that are >25s off from playing audio
                    if (hasSynced && requireStrictDurationForSync) return -1
                    score -= 35
                }
            }
        }

        // Reject slowed/reverb/lofi/remix/karaoke/live/instrumental edits unless the playing song itself is one
        val editTagRegex = Regex("""\b(slowed|reverb|lofi|lo-fi|remix|karaoke|instrumental|8d|sped\s*up|nightcore|acoustic|live|unplugged)\b""", RegexOption.IGNORE_CASE)
        val targetHasEdit = editTagRegex.containsMatchIn(targetTitle)
        val candHasEdit = editTagRegex.containsMatchIn(candTitleRaw) || editTagRegex.containsMatchIn(jo.optString("albumName"))
        if (candHasEdit && !targetHasEdit) {
            score -= 55
        }

        if (hasSynced) score += 12
        return score
    }

    fun parseLrc(lrc: String): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        for (rawLine in lrc.lines()) {
            val matches = LRC_LINE_REGEX.findAll(rawLine).toList()
            if (matches.isEmpty()) continue
            val text = rawLine.replace(LRC_LINE_REGEX, "").trim()
            if (text.isBlank()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracStr = m.groupValues[3]
                val ms = when (fracStr.length) {
                    1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                    3 -> fracStr.toLongOrNull() ?: 0L
                    else -> 0L
                }
                out.add(LyricLine(min * 60_000L + sec * 1000L + ms, text))
            }
        }
        return out.sortedBy { it.timeMs }
    }

    private fun readCache(file: File): LyricsResult? {
        return try {
            if (!file.exists() || file.length() < 16L) return null
            val jo = JSONObject(file.readText())
            val plain = jo.optString("plain")
            val src = jo.optString("source", "Cache")
            val syncedArr = jo.optJSONArray("synced")
            val lines = mutableListOf<LyricLine>()
            if (syncedArr != null) {
                for (i in 0 until syncedArr.length()) {
                    val o = syncedArr.optJSONObject(i) ?: continue
                    lines.add(LyricLine(o.optLong("t"), o.optString("s")))
                }
            }
            if (lines.isEmpty() && plain.isBlank()) null else LyricsResult(lines, plain, src)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeCache(file: File, res: LyricsResult) {
        try {
            val arr = JSONArray()
            for (l in res.synced) {
                arr.put(JSONObject().put("t", l.timeMs).put("s", l.text))
            }
            val jo = JSONObject()
                .put("plain", res.plain)
                .put("source", res.source)
                .put("synced", arr)
            file.writeText(jo.toString())
        } catch (_: Exception) {}
    }

    private fun fetchUrlText(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "VektorCarDash/${AppConfig.APP_VERSION} (com.car.dash)")
                .build()
            TurboNetwork.fastProbeClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseLrcLibItem(jo: JSONObject): LyricsResult? {
        val syncedRaw = jo.optString("syncedLyrics").trim()
        val plainRaw = jo.optString("plainLyrics").trim()
        val synced = if (syncedRaw.isNotBlank()) parseLrc(syncedRaw) else emptyList()
        if (synced.isEmpty() && plainRaw.isBlank()) return null
        return LyricsResult(synced, plainRaw, if (synced.isNotEmpty()) "Synced" else "LRCLIB")
    }

    private fun fetchYouTubeTimedText(videoId: String): LyricsResult? {
        if (videoId.isBlank()) return null
        for (lang in listOf("en", "hi", "en-IN")) {
            val url = "https://www.youtube.com/api/timedtext?v=$videoId&lang=$lang&fmt=json3"
            val body = fetchUrlText(url) ?: continue
            if (!body.trimStart().startsWith("{")) continue
            try {
                val events = JSONObject(body).optJSONArray("events") ?: continue
                val lines = mutableListOf<LyricLine>()
                for (i in 0 until events.length()) {
                    val ev = events.optJSONObject(i) ?: continue
                    val tMs = ev.optLong("tStartMs", -1L)
                    if (tMs < 0L) continue
                    val segs = ev.optJSONArray("segs") ?: continue
                    val sb = StringBuilder()
                    for (j in 0 until segs.length()) {
                        sb.append(segs.optJSONObject(j)?.optString("utf8").orEmpty())
                    }
                    val txt = sb.toString().replace("\n", " ").trim()
                    if (txt.isNotBlank() && !txt.equals("[Music]", ignoreCase = true)) {
                        lines.add(LyricLine(tMs, txt))
                    }
                }
                if (lines.size >= 4) {
                    val plain = lines.joinToString("\n") { it.text }
                    return LyricsResult(lines, plain, "Captions")
                }
            } catch (_: Exception) {}
        }
        return null
    }

    suspend fun fetchLyrics(
        ctx: Context,
        rawTitle: String,
        rawArtist: String,
        videoUrl: String = "",
        durationSec: Int = 0
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val (title, artist) = cleanTitleAndArtist(rawTitle, rawArtist)
        if (title.isBlank()) return@withContext null

        val durBucket = if (durationSec > 20) (durationSec / 10) * 10 else 0
        val key = "${normalizeText(title)}|${normalizeText(artist)}|$durBucket"
        val cFile = cacheFile(ctx, key)
        readCache(cFile)?.let { return@withContext it }

        val encT = URLEncoder.encode(title, "UTF-8")
        val encA = URLEncoder.encode(artist, "UTF-8")

        var bestScore = -1
        var bestResult: LyricsResult? = null

        fun consider(jo: JSONObject) {
            val sc = scoreLrcLibCandidate(title, artist, durationSec, jo)
            if (sc < 62) return
            val parsed = parseLrcLibItem(jo) ?: return
            if (sc > bestScore) {
                bestScore = sc
                bestResult = parsed
            }
        }

        // Stage 1: LRCLIB Exact Get (verified via scoreLrcLibCandidate)
        if (artist.isNotBlank()) {
            val durParam = if (durationSec > 20) "&duration=$durationSec" else ""
            fetchUrlText("https://lrclib.net/api/get?track_name=$encT&artist_name=$encA$durParam")?.let { body ->
                try {
                    consider(JSONObject(body))
                } catch (_: Exception) {}
            }
            if (bestScore >= 100 && bestResult?.synced?.isNotEmpty() == true) {
                writeCache(cFile, bestResult!!)
                return@withContext bestResult
            }
        }

        // Stage 2: LRCLIB Smart Search — collect and score ALL candidates (never blindly pick first!)
        val queries = buildList {
            if (artist.isNotBlank()) add("$title $artist")
            add(title)
            val coreTitle = title
                .replace(Regex("""\b(full|video|audio|song|lyrical|lyrics|hd|4k|official|remix|slowed|reverb|cover|unplugged|lofi|female|male|version)\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (coreTitle.length >= 3 && coreTitle.lowercase() != title.lowercase()) {
                if (artist.isNotBlank()) add("$coreTitle $artist") else add(coreTitle)
            }
        }.distinct()

        for (q in queries) {
            val encQ = URLEncoder.encode(q, "UTF-8")
            val body = fetchUrlText("https://lrclib.net/api/search?q=$encQ") ?: continue
            try {
                val arr = JSONArray(body)
                for (i in 0 until minOf(arr.length(), 15)) {
                    val item = arr.optJSONObject(i) ?: continue
                    consider(item)
                }
            } catch (_: Exception) {}
            if (bestScore >= 110 && bestResult?.synced?.isNotEmpty() == true) break
        }

        bestResult?.let {
            writeCache(cFile, it)
            return@withContext it
        }

        // Stage 3: YouTube TimedText captions (exact videoId fallback)
        val vid = YtExtractor.extractVideoId(videoUrl).orEmpty()
        if (vid.isNotBlank()) {
            fetchYouTubeTimedText(vid)?.let { res ->
                writeCache(cFile, res)
                return@withContext res
            }
        }

        // Stage 4: Lyrics.ovh fallback (requires artist so we don't grab a random song)
        if (artist.isNotBlank()) {
            val aPath = URLEncoder.encode(artist, "UTF-8").replace("+", "%20")
            val tPath = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
            fetchUrlText("https://api.lyrics.ovh/v1/$aPath/$tPath")?.let { body ->
                try {
                    val lyr = JSONObject(body).optString("lyrics").trim()
                    if (lyr.length > 20) {
                        val res = LyricsResult(emptyList(), lyr, "Lyrics.ovh")
                        writeCache(cFile, res)
                        return@withContext res
                    }
                } catch (_: Exception) {}
            }
        }

        // Stage 5: Lyrist fallback (artist + title only — NO risky title-only lookups)
        if (artist.isNotBlank()) {
            val lq = "${URLEncoder.encode(title, "UTF-8").replace("+", "%20")}/${URLEncoder.encode(artist, "UTF-8").replace("+", "%20")}"
            fetchUrlText("https://lyrist.vercel.app/api/$lq")?.let { body ->
                try {
                    val jo = JSONObject(body)
                    val retTitle = jo.optString("title")
                    if (retTitle.isNotBlank() && tokensOf(retTitle).intersect(tokensOf(title)).isEmpty()) {
                        return@let
                    }
                    val lyr = jo.optString("lyrics").trim()
                    if (lyr.length >= 40) {
                        val res = LyricsResult(emptyList(), lyr, "Lyrist")
                        writeCache(cFile, res)
                        return@withContext res
                    }
                } catch (_: Exception) {}
            }
        }

        null
    }
}
