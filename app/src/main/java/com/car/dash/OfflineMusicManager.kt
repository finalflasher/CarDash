package com.car.dash

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class StorageInfo(
    val usedBytes: Long,
    val freeBytes: Long,
    val count: Int
)

object OfflineMusicManager {
    private fun musicDir(ctx: Context): File =
        File(ctx.filesDir, "offline_music").apply { if (!exists()) mkdirs() }

    private fun indexFile(ctx: Context): File =
        File(musicDir(ctx), "offline_music_index.json")

    private fun safeKey(id: String): String =
        id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64).ifBlank { "track_${id.hashCode()}" }

    fun getLocalFile(ctx: Context, videoId: String): File? {
        if (videoId.isBlank()) return null
        val f = File(musicDir(ctx), "${safeKey(videoId)}.m4a")
        return if (f.exists() && f.length() > 16_384L) f else null
    }

    fun isDownloaded(ctx: Context, videoId: String): Boolean = getLocalFile(ctx, videoId) != null

    fun getStorageInfo(ctx: Context): StorageInfo {
        val dir = musicDir(ctx)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".m4a") }.orEmpty()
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
                        subtitle = o.optString("subtitle", "Offline") + " • Offline (${formatBytes(localF.length())})",
                        url = o.optString("origUrl", localF.absolutePath),
                        sourceType = MediaSourceType.YT_MUSIC,
                        thumbUrl = o.optString("thumbUrl", ""),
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
        idxF.writeText(newArr.toString())
    }

    @Synchronized
    fun deleteDownload(ctx: Context, videoId: String) {
        getLocalFile(ctx, videoId)?.delete()
        val idxF = indexFile(ctx)
        if (!idxF.exists()) return
        try {
            val arr = JSONArray(idxF.readText())
            val newArr = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("videoId") != videoId) newArr.put(o)
            }
            idxF.writeText(newArr.toString())
        } catch (_: Exception) {}
    }

    suspend fun downloadEntry(
        ctx: Context,
        entry: MediaEntry,
        streamUrl: String
    ): Boolean = withContext(Dispatchers.IO) {
        val vid = keyFor(entry)
        if (vid.isBlank() || streamUrl.isBlank()) return@withContext false
        val target = File(musicDir(ctx), "${safeKey(vid)}.m4a")
        val tmp = File(musicDir(ctx), "${safeKey(vid)}.part")
        try {
            val req = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", TurboNetwork.CHROME_MOBILE_UA)
                .build()
            TurboNetwork.playbackClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val body = resp.body ?: return@withContext false
                FileOutputStream(tmp).use { fos ->
                    body.byteStream().copyTo(fos, 16_384)
                }
            }
            if (tmp.length() > 16_384L) {
                if (target.exists()) target.delete()
                tmp.renameTo(target)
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
