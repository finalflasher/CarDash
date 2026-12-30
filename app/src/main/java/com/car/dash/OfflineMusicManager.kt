package com.car.dash

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

data class StorageInfo(
    val usedBytes: Long,
    val freeBytes: Long,
    val count: Int
)

object OfflineMusicManager {
    private const val MIN_VALID_AUDIO_BYTES = 48_000L
    private const val CHUNK_BYTES = 2 * 1024 * 1024L // 2 MB Range chunks to avoid YouTube throttling

    private fun musicDir(ctx: Context): File =
        File(ctx.filesDir, "offline_music").apply { if (!exists()) mkdirs() }

    private fun indexFile(ctx: Context): File =
        File(musicDir(ctx), "offline_music_index.json")

    private fun safeKey(id: String): String =
        id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64).ifBlank { "track_${id.hashCode()}" }

    /**
     * Validates that a downloaded file is a real MP4/M4A (`ftyp`) or WebM/Opus (`1A 45 DF A3`)
     * audio container and NOT an HTML error page, HLS `.m3u8` text playlist, or truncated stub.
     */
    private fun isValidAudioContainer(f: File): Boolean {
        if (!f.exists() || f.length() < MIN_VALID_AUDIO_BYTES) return false
        return try {
            val hdr = ByteArray(16)
            val n = FileInputStream(f).use { it.read(hdr) }
            if (n < 12) return false
            val isMp4 = hdr[4] == 'f'.code.toByte() && hdr[5] == 't'.code.toByte() &&
                hdr[6] == 'y'.code.toByte() && hdr[7] == 'p'.code.toByte()
            val isWebm = (hdr[0].toInt() and 0xFF) == 0x1A && (hdr[1].toInt() and 0xFF) == 0x45 &&
                (hdr[2].toInt() and 0xFF) == 0xDF && (hdr[3].toInt() and 0xFF) == 0xA3
            val isOgg = hdr[0] == 'O'.code.toByte() && hdr[1] == 'g'.code.toByte() &&
                hdr[2] == 'g'.code.toByte() && hdr[3] == 'S'.code.toByte()
            isMp4 || isWebm || isOgg
        } catch (_: Exception) {
            false
        }
    }

    fun getLocalFile(ctx: Context, videoId: String): File? {
        if (videoId.isBlank()) return null
        val key = safeKey(videoId)
        val dir = musicDir(ctx)
        for (ext in listOf("m4a", "webm")) {
            val f = File(dir, "$key.$ext")
            if (f.exists()) {
                if (isValidAudioContainer(f)) return f
                // Auto-purge corrupt / HTML / m3u8 / truncated files so they never break playback
                runCatching { f.delete() }
            }
        }
        return null
    }

    fun isDownloaded(ctx: Context, videoId: String): Boolean = getLocalFile(ctx, videoId) != null

    fun getLocalThumbFile(ctx: Context, videoId: String): File? {
        if (videoId.isBlank()) return null
        val f = File(musicDir(ctx), "${safeKey(videoId)}.jpg")
        return if (f.exists() && f.length() > 256L) f else null
    }

    fun saveLocalThumb(ctx: Context, videoId: String, thumbUrl: String): File? {
        if (videoId.isBlank()) return null
        val outF = File(musicDir(ctx), "${safeKey(videoId)}.jpg")
        if (outF.exists() && outF.length() > 256L) return outF
        val candidates = ArrayList<String>(2)
        if (thumbUrl.startsWith("http")) candidates.add(thumbUrl)
        if (videoId.length == 11 && videoId.matches(Regex("[a-zA-Z0-9_-]{11}"))) {
            candidates.add("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
        }
        for (u in candidates) {
            try {
                val req = Request.Builder().url(u).header("User-Agent", TurboNetwork.CHROME_MOBILE_UA).build()
                TurboNetwork.backgroundClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body ?: return@use
                        val maxThumbBytes = 2 * 1024 * 1024
                        val baos = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        body.byteStream().use { inp ->
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                total += r
                                if (total > maxThumbBytes) return@use
                                baos.write(buf, 0, r)
                            }
                        }
                        val bytes = baos.toByteArray()
                        val isJpg = bytes.size >= 3 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8
                        val isPng = bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0x89 && bytes[1].toInt() == 0x50 && bytes[2].toInt() == 0x4E && bytes[3].toInt() == 0x47
                        if (bytes.size > 256 && (isJpg || isPng)) {
                            outF.writeBytes(bytes)
                            return outF
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    fun getStorageInfo(ctx: Context): StorageInfo {
        val dir = musicDir(ctx)
        val files = dir.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".m4a") || it.name.endsWith(".webm")) && isValidAudioContainer(it)
        }.orEmpty()
        val used = files.sumOf { it.length() }
        val free = try {
            StatFs(ctx.filesDir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        return StorageInfo(used, free, files.size)
    }

    fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(Locale.US, "%.1f MB", mb)
    }

    @Synchronized
    fun listDownloadedEntries(ctx: Context): List<MediaEntry> {
        val idxF = indexFile(ctx)
        if (!idxF.exists()) return emptyList()
        return try {
            val arr = JSONArray(idxF.readText())
            val out = ArrayList<MediaEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val vid = o.optString("videoId")
                val localF = getLocalFile(ctx, vid) ?: continue
                out.add(
                    MediaEntry(
                        title = o.optString("title", "Downloaded Song"),
                        subtitle = o.optString("subtitle", "Offline") + " • Offline Audio (${formatBytes(localF.length())})",
                        url = o.optString("origUrl", localF.absolutePath),
                        sourceType = MediaSourceType.YT_MUSIC,
                        thumbUrl = getLocalThumbFile(ctx, vid)?.let { "file://${it.absolutePath}" }
                            ?: o.optString("thumbUrl", "").ifBlank {
                                if (vid.length == 11) "https://i.ytimg.com/vi/$vid/hqdefault.jpg" else ""
                            },
                        durationMs = o.optLong("durationMs", 0L),
                        durationLabel = o.optString("durationLabel", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun keyFor(entry: MediaEntry): String =
        YtExtractor.extractVideoId(entry.url) ?: entry.url

    @Synchronized
    private fun upsertIndex(ctx: Context, entry: MediaEntry) {
        val vid = keyFor(entry)
        val idxF = indexFile(ctx)
        val arr = try { if (idxF.exists()) JSONArray(idxF.readText()) else JSONArray() } catch (_: Exception) { JSONArray() }
        val newArr = JSONArray()
        newArr.put(JSONObject().apply {
            put("videoId", vid)
            put("origUrl", entry.url)
            put("title", entry.title)
            put("subtitle", entry.subtitle.substringBefore(" • Offline"))
            put("thumbUrl", entry.thumbUrl)
            put("durationLabel", entry.durationLabel)
            put("durationMs", entry.durationMs)
        })
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("videoId") != vid) newArr.put(o)
        }
        val tmpIdx = File(idxF.parentFile, "${idxF.name}.tmp")
        tmpIdx.writeText(newArr.toString())
        if (!tmpIdx.renameTo(idxF)) {
            tmpIdx.copyTo(idxF, overwrite = true)
            tmpIdx.delete()
        }
    }

    @Synchronized
    fun deleteDownload(ctx: Context, videoId: String) {
        val key = safeKey(videoId)
        val dir = musicDir(ctx)
        File(dir, "$key.m4a").delete()
        File(dir, "$key.webm").delete()
        File(dir, "$key.jpg").delete()
        val idxF = indexFile(ctx)
        if (!idxF.exists()) return
        try {
            val arr = JSONArray(idxF.readText())
            val newArr = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("videoId") != videoId) newArr.put(o)
            }
            val tmpIdx = File(idxF.parentFile, "${idxF.name}.tmp")
            tmpIdx.writeText(newArr.toString())
            if (!tmpIdx.renameTo(idxF)) {
                tmpIdx.copyTo(idxF, overwrite = true)
                tmpIdx.delete()
            }
        } catch (_: Exception) {}
    }

    /**
     * Strictly downloads pure AUDIO ONLY (never video/mp4 or HLS m3u8) using the exact
     * Innertube client User-Agent and 2 MB Range chunking to prevent YouTube throttling.
     */
    suspend fun downloadEntry(
        ctx: Context,
        entry: MediaEntry,
        streamUrl: String,
        userAgent: String = TurboNetwork.CHROME_MOBILE_UA
    ): Boolean = withContext(Dispatchers.IO) {
        val vid = keyFor(entry)
        if (vid.isBlank() || streamUrl.isBlank()) return@withContext false
        if (streamUrl.contains(".m3u8", ignoreCase = true)) return@withContext false

        val ua = userAgent.ifBlank { TurboNetwork.CHROME_MOBILE_UA }
        val key = safeKey(vid)
        val dir = musicDir(ctx)
        val tmp = File(dir, "$key.part")
        if (tmp.exists()) tmp.delete()

        try {
            // Probe first 2 MB chunk to inspect Content-Type & total size
            val firstReq = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", ua)
                .header("Range", "bytes=0-${CHUNK_BYTES - 1}")
                .build()

            var ext = if (streamUrl.contains("mime=audio%2Fwebm", ignoreCase = true) ||
                streamUrl.contains("itag=251") || streamUrl.contains("itag=250") || streamUrl.contains("itag=249")
            ) "webm" else "m4a"
            var totalLength = -1L
            var downloaded = 0L

            FileOutputStream(tmp).use { fos ->
                TurboNetwork.playbackClient.newCall(firstReq).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) return@withContext false
                    val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                    // HARD GUARD: Reject video streams, HTML pages, and HLS playlists!
                    if (ct.startsWith("video/") || ct.startsWith("text/") || ct.contains("mpegurl") || ct.contains("html")) {
                        return@withContext false
                    }
                    if (ct.contains("webm") || ct.contains("opus")) ext = "webm"
                    else if (ct.contains("mp4") || ct.contains("m4a") || ct.contains("aac")) ext = "m4a"

                    val cr = resp.header("Content-Range").orEmpty() // e.g. bytes 0-2097151/4523100
                    if (cr.contains("/")) {
                        totalLength = cr.substringAfter("/").trim().toLongOrNull() ?: -1L
                    } else if (resp.code == 200) {
                        totalLength = resp.body?.contentLength() ?: -1L
                    }

                    val body = resp.body ?: return@withContext false
                    val buf = ByteArray(16_384)
                    val inp = body.byteStream()
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        fos.write(buf, 0, r)
                        downloaded += r
                    }
                    // If server returned 200 (full file in one shot), we're already done!
                    if (resp.code == 200) totalLength = downloaded
                }

                // Fetch remaining 2 MB chunks cleanly until full audio track is saved
                while (totalLength > 0L && downloaded < totalLength) {
                    val end = (downloaded + CHUNK_BYTES - 1).coerceAtMost(totalLength - 1)
                    val chunkReq = Request.Builder()
                        .url(streamUrl)
                        .header("User-Agent", ua)
                        .header("Range", "bytes=$downloaded-$end")
                        .build()
                    var chunkBytes = 0L
                    TurboNetwork.playbackClient.newCall(chunkReq).execute().use { resp ->
                        if (resp.code != 206) { tmp.delete(); return@withContext false }
                        val body = resp.body ?: run { tmp.delete(); return@withContext false }
                        val buf = ByteArray(16_384)
                        val inp = body.byteStream()
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            downloaded += r
                            chunkBytes += r
                        }
                    }
                    if (chunkBytes <= 0L) break
                }
            }

            if (isValidAudioContainer(tmp) && totalLength > 0L && downloaded >= totalLength * 0.95) {
                // Remove any old file under the other extension
                File(dir, "$key.m4a").delete()
                File(dir, "$key.webm").delete()
                val target = File(dir, "$key.$ext")
                val moved = tmp.renameTo(target) || try {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                    target.exists()
                } catch (_: Exception) { false }
                if (!moved || !target.exists()) {
                    tmp.delete()
                    return@withContext false
                }
                saveLocalThumb(ctx, vid, entry.thumbUrl)
                upsertIndex(ctx, entry)
                true
            } else {
                tmp.delete()
                false
            }
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }
}
