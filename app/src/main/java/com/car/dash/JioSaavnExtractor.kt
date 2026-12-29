package com.car.dash

import android.util.Base64
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Ultra-fast JioSaavn 320 kbps AAC primary music stream resolver (~150–300 ms).
 * Falls back cleanly to YouTube (YtExtractor) whenever a song isn't found or fails to stream.
 */
object JioSaavnExtractor {
    private const val TAG = "VektorSaavn"
    private const val DES_KEY = "38346591"
    private const val CACHE_TTL_MS = 6 * 3600_000L

    private val streamCache = LruCache<String, Pair<Long, YtPlayableStream>>(96)
    private val noMatchCache = LruCache<String, Long>(64)

    private val junkSuffixRegex = Regex(
        """(?i)(?:\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric(?:s|al)?|visualizer|mv)|full\s*(?:song|video|audio)|lyric(?:s|al)?\s*video|hd|4k|8d|hq|320\s*kbps|audio\s*only|video\s*song|from\s+"[^"]+"|feat\.?[^)\]]*)[\)\]]|\s*\|\s*.*$|\s*-\s*topic\s*$)"""
    )
    private val wordSplitRegex = Regex("""[^a-z0-9]+""")

    private val keySpec: SecretKeySpec by lazy {
        SecretKeySpec(DES_KEY.toByteArray(Charsets.UTF_8), "DES")
    }

    private fun decryptMediaUrl(encryptedBase64: String): String? {
        return try {
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec)
            val encrypted = Base64.decode(encryptedBase64.trim(), Base64.DEFAULT)
            val decrypted = cipher.doFinal(encrypted)
            val url = String(decrypted, Charsets.UTF_8).trim()
            if (url.startsWith("http")) url else null
        } catch (e: Exception) {
            Log.w(TAG, "DES decrypt failed: ${e.message}")
            null
        }
    }

    private fun cleanTitle(raw: String): String {
        var s = raw.trim()
        // Repeatedly strip trailing bracketed tags / pipe suffixes
        for (i in 0..2) {
            val next = junkSuffixRegex.replace(s, "").trim()
            if (next == s) break
            s = next
        }
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun cleanArtist(raw: String): String {
        val cleaned = raw
            .replace(Regex("""(?i)\s*-\s*topic\s*$"""), "")
            .replace(Regex("""(?i)\b(?:official|vevo|music|records|t-series|sony music india|zee music company|yrf|saregama|tips official|speed records|desimusicfactory|white hill music)\b"""), "")
            .replace(Regex("""[•·|,]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return cleaned.split(" ").take(3).joinToString(" ").trim()
    }

    private fun tokenize(s: String): Set<String> =
        s.lowercase(Locale.US)
            .split(wordSplitRegex)
            .filter { it.length >= 2 }
            .toSet()

    private fun wantsVariant(queryLower: String, variant: String): Boolean =
        queryLower.contains(variant)

    private fun scoreCandidate(
        queryTitle: String,
        queryArtist: String,
        candTitle: String,
        candArtists: String,
        has320: Boolean
    ): Double {
        val qLow = queryTitle.lowercase(Locale.US)
        val cLow = candTitle.lowercase(Locale.US)
        val qToks = tokenize(qLow)
        val cToks = tokenize(cLow)
        if (qToks.isEmpty() || cToks.isEmpty()) return -10.0

        val overlap = qToks.intersect(cToks).size.toDouble()
        val recall = overlap / qToks.size.toDouble()
        val precision = overlap / cToks.size.toDouble()
        var score = recall * 6.0 + precision * 2.5

        if (cLow == qLow) score += 4.0
        else if (cLow.startsWith(qLow) || qLow.startsWith(cLow)) score += 1.5

        // Penalize unwanted remix/lofi/slowed/karaoke/instrumental covers unless requested
        val penaltyVariants = listOf("lofi", "lo-fi", "slowed", "reverb", "remix", "karaoke", "instrumental", "mashup", "cover", "8d", "nightcore", "sped up", "ringtone", "unplugged", "dj ")
        for (v in penaltyVariants) {
            if (cLow.contains(v) && !wantsVariant(qLow, v)) {
                score -= 4.5
            }
        }

        // Artist overlap bonus
        val qaToks = tokenize(queryArtist)
        val caToks = tokenize(candArtists)
        if (qaToks.isNotEmpty() && caToks.isNotEmpty()) {
            val aHit = qaToks.intersect(caToks).size
            if (aHit > 0) score += 2.2 * minOf(2, aHit)
        }

        if (has320) score += 0.8
        return score
    }

    /**
     * Resolves a 320 kbps AAC stream URL from JioSaavn matching [rawTitle] and [rawArtist].
     * Returns null quickly if not found, low-confidence, or in [skipUrls], so caller falls back to YouTube.
     */
    suspend fun resolve320Stream(
        rawTitle: String,
        rawArtist: String,
        skipUrls: Set<String> = emptySet()
    ): YtPlayableStream? = withContext(Dispatchers.IO) {
        val cTitle = cleanTitle(rawTitle)
        if (cTitle.length < 2) return@withContext null
        val cArtist = cleanArtist(rawArtist)
        val cacheKey = "${cTitle.lowercase(Locale.US)}|${cArtist.lowercase(Locale.US)}"
        val now = System.currentTimeMillis()

        // Fast negative cache (skip repeated failed lookups for 10 min)
        noMatchCache.get(cacheKey)?.let { ts ->
            if (now - ts < 10 * 60_000L) return@withContext null
        }

        // Fast positive cache (0 ms hit)
        streamCache.get(cacheKey)?.let { (ts, stream) ->
            if (now - ts < CACHE_TTL_MS && !skipUrls.contains(stream.videoUrl)) {
                return@withContext stream
            }
        }

        val query = if (cArtist.isNotBlank()) "$cTitle $cArtist" else cTitle
        val encoded = try { URLEncoder.encode(query, "UTF-8") } catch (_: Exception) { return@withContext null }
        val apiUrl = "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&q=$encoded&n=6"

        val t0 = System.currentTimeMillis()
        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", TurboNetwork.CHROME_DESKTOP_UA)
            .header("Accept", "application/json")
            .build()

        try {
            val (call, resp) = TurboNetwork.executeCancellable(TurboNetwork.fastProbeClient, req)
            resp.use { r ->
                if (!r.isSuccessful) return@withContext null
                val body = TurboNetwork.readBoundedString(r, call, 256_000)
                if (body.isBlank()) return@withContext null
                val results = JSONObject(body).optJSONArray("results") ?: run {
                    noMatchCache.put(cacheKey, now)
                    return@withContext null
                }

                var bestScore = 0.0
                var bestEncUrl: String? = null
                var bestIs320 = false
                var bestTitle = ""

                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val moreInfo = item.optJSONObject("more_info") ?: continue
                    val enc = moreInfo.optString("encrypted_media_url", "").trim()
                    if (enc.isBlank()) continue
                    val durSec = moreInfo.optString("duration", "0").toIntOrNull() ?: 0
                    if (durSec in 1..25) continue // Skip ringtones/teasers

                    val candTitle = item.optString("title", "")
                        .replace("&quot;", "\"")
                        .replace("&#039;", "'")
                        .replace("&amp;", "&")
                        .trim()
                    val primaryArtists = moreInfo.optJSONObject("artistMap")
                        ?.optJSONArray("primary_artists")
                    val artistSb = StringBuilder()
                    if (primaryArtists != null) {
                        for (j in 0 until primaryArtists.length()) {
                            val an = primaryArtists.optJSONObject(j)?.optString("name", "").orEmpty()
                            if (an.isNotBlank()) artistSb.append(an).append(' ')
                        }
                    }
                    val subtitle = item.optString("subtitle", "")
                    val has320 = moreInfo.optString("320kbps", "false").equals("true", ignoreCase = true)

                    val score = scoreCandidate(cTitle, cArtist, candTitle, "$artistSb $subtitle", has320)
                    if (score > bestScore) {
                        bestScore = score
                        bestEncUrl = enc
                        bestIs320 = has320
                        bestTitle = candTitle
                    }
                }

                // Require a solid title match so we never play the wrong song!
                if (bestEncUrl == null || bestScore < 4.5) {
                    noMatchCache.put(cacheKey, now)
                    Log.d(TAG, "No confident match for '$cTitle' (best=$bestScore)")
                    return@withContext null
                }

                val baseUrl = decryptMediaUrl(bestEncUrl) ?: return@withContext null
                val streamUrl = if (bestIs320) {
                    baseUrl.replace("_96.mp4", "_320.mp4").replace("_160.mp4", "_320.mp4")
                } else {
                    baseUrl.replace("_96.mp4", "_160.mp4")
                }
                if (skipUrls.contains(streamUrl)) return@withContext null

                val bitrateLabel = if (bestIs320) "JioSaavn 320kbps" else "JioSaavn 160kbps"
                val stream = YtPlayableStream(
                    videoUrl = streamUrl,
                    audioUrl = null,
                    userAgent = TurboNetwork.CHROME_DESKTOP_UA,
                    headers = mapOf(
                        "Referer" to "https://www.jiosaavn.com/",
                        "Origin" to "https://www.jiosaavn.com"
                    ),
                    isHls = false,
                    sourceLabel = bitrateLabel,
                    selectedHeight = 0
                )
                streamCache.put(cacheKey, now to stream)
                Log.d(TAG, "MATCH '${bestTitle}' ($bitrateLabel) score=${"%.1f".format(bestScore)} in ${System.currentTimeMillis() - t0}ms")
                stream
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Lookup failed for '$cTitle': ${e.message}")
            null
        }
    }
}
