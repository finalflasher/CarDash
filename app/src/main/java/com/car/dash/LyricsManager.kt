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

data class LyricLine(val timeMs: Long, val text: String)

data class LyricsResult(
    val synced: List<LyricLine>,
    val plain: String,
    val source: String
)

/**
 * Universal Multi-Source Synced Lyrics Engine:
 * 1. Persistent disk cache (filesDir/vektor_lyrics_cache)
 * 2. LRCLIB exact & smart fuzzy search (synced LRC + plain — massive Bollywood, Punjabi & global DB)
 * 3. YouTube TimedText captions (exact videoId fallback for Hindi/English songs)
 * 4. Lyrics.ovh REST fallback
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

    private fun cacheFile(ctx: Context, key: String): File {
        val dir = File(ctx.filesDir, "vektor_lyrics_cache").apply { mkdirs() }
        val md = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        val hex = md.joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.json")
    }

    private fun cleanTitleAndArtist(rawTitle: String, rawArtist: String): Pair<String, String> {
        var t = rawTitle
            .replace(NOISE_REGEX, " ")
            .replace(PIPE_TAIL_REGEX, "")
            .replace(Regex("""\s*-\s*(full\s*video|official|lyrical|audio|song).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        var a = rawArtist
            .replace(LABEL_REGEX, "")
            .replace("•", " ")
            .replace(Regex("""\b(song|video|views|ago|music)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\d+[KMBkmb]?\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', ',', '•', '|')

        // Handle "Artist - Song" or "Song - Artist" format in title
        if (t.contains(" - ")) {
            val parts = t.split(" - ", limit = 2).map { it.trim() }
            if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                if (a.isBlank()) {
                    t = parts[0]
                    a = parts[1]
                } else {
                    t = parts[0]
                }
            }
        }
        return t.trim() to a.trim()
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
        videoUrl: String = ""
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val (title, artist) = cleanTitleAndArtist(rawTitle, rawArtist)
        if (title.isBlank()) return@withContext null

        val key = "${title.lowercase()}|${artist.lowercase()}"
        val cFile = cacheFile(ctx, key)
        readCache(cFile)?.let { return@withContext it }

        val encT = URLEncoder.encode(title, "UTF-8")
        val encA = URLEncoder.encode(artist, "UTF-8")
        var bestPlain: LyricsResult? = null

        // Stage 1: LRCLIB Exact Get (return immediately ONLY if vocal-synced LRC is present)
        if (artist.isNotBlank()) {
            fetchUrlText("https://lrclib.net/api/get?track_name=$encT&artist_name=$encA")?.let { body ->
                try {
                    parseLrcLibItem(JSONObject(body))?.let { res ->
                        if (res.synced.isNotEmpty()) {
                            writeCache(cFile, res)
                            return@withContext res
                        }
                        if (bestPlain == null) bestPlain = res
                    }
                } catch (_: Exception) {}
            }
        }

        // Stage 2: LRCLIB Smart Search — scan all queries for vocal-synced LRC FIRST
        val queries = buildList {
            if (artist.isNotBlank()) add("$title $artist")
            add(title)
            val shortTitle = title.split(" ").take(4).joinToString(" ")
            if (shortTitle != title && shortTitle.length >= 4) add(shortTitle)
        }
        for (q in queries) {
            val encQ = URLEncoder.encode(q, "UTF-8")
            val body = fetchUrlText("https://lrclib.net/api/search?q=$encQ") ?: continue
            try {
                val arr = JSONArray(body)
                for (i in 0 until minOf(arr.length(), 8)) {
                    val item = arr.optJSONObject(i) ?: continue
                    val parsed = parseLrcLibItem(item) ?: continue
                    if (parsed.synced.isNotEmpty()) {
                        writeCache(cFile, parsed)
                        return@withContext parsed
                    }
                    if (bestPlain == null) bestPlain = parsed
                }
            } catch (_: Exception) {}
        }

        // Stage 3: Aggressive Bollywood/YouTube stripped title search on LRCLIB for vocal-synced LRC
        val coreTitle = title
            .replace(Regex("""\b(full|video|audio|song|lyrical|lyrics|hd|4k|official|remix|slowed|reverb|cover|unplugged|lofi|female|male|version)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (coreTitle.length >= 3 && coreTitle.lowercase() != title.lowercase()) {
            val encCore = URLEncoder.encode(coreTitle, "UTF-8")
            fetchUrlText("https://lrclib.net/api/search?q=$encCore")?.let { body ->
                try {
                    val arr = JSONArray(body)
                    for (i in 0 until minOf(arr.length(), 6)) {
                        val parsed = parseLrcLibItem(arr.optJSONObject(i) ?: continue) ?: continue
                        if (parsed.synced.isNotEmpty()) {
                            writeCache(cFile, parsed)
                            return@withContext parsed
                        }
                        if (bestPlain == null) bestPlain = parsed
                    }
                } catch (_: Exception) {}
            }
        }

        // Stage 4: YouTube TimedText captions (vocal-timed fallback when videoId present)
        val vid = YtExtractor.extractVideoId(videoUrl).orEmpty()
        if (vid.isNotBlank()) {
            fetchYouTubeTimedText(vid)?.let { res ->
                writeCache(cFile, res)
                return@withContext res
            }
        }

        // If we already found clean plain lyrics from LRCLIB, return now
        bestPlain?.let {
            writeCache(cFile, it)
            return@withContext it
        }

        // Stage 5: Lyrics.ovh fallback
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

        // Stage 6: Lyrist (Genius + Musixmatch JSON proxy — great coverage for Bollywood/Punjabi/Indie)
        val lyristQueries = buildList {
            if (artist.isNotBlank()) add("${URLEncoder.encode(title, "UTF-8").replace("+", "%20")}/${URLEncoder.encode(artist, "UTF-8").replace("+", "%20")}")
            add(URLEncoder.encode(title, "UTF-8").replace("+", "%20"))
        }
        for (lq in lyristQueries) {
            fetchUrlText("https://lyrist.vercel.app/api/$lq")?.let { body ->
                try {
                    val lyr = JSONObject(body).optString("lyrics").trim()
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
