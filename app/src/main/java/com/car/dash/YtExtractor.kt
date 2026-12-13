package com.car.dash

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpReq
import org.schabi.newpipe.extractor.downloader.Response as NpRes
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

enum class MediaSourceType { YT_MUSIC, YOUTUBE, KINO }

data class MediaEntry(
    val title: String,
    val subtitle: String,
    val url: String,
    val sourceType: MediaSourceType
)

object YtExtractor {
    private val client = OkHttpClient()
    @Volatile
    private var initialized = false

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(object : Downloader() {
                override fun execute(req: NpReq): NpRes {
                    val builder = Request.Builder().url(req.url())
                    req.headers().forEach { (key, values) ->
                        values.forEach { builder.addHeader(key, it) }
                    }
                    if (req.httpMethod() == "POST") {
                        builder.post((req.dataToSend() ?: ByteArray(0)).toRequestBody())
                    }
                    client.newCall(builder.build()).execute().use { resp ->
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

    suspend fun search(query: String, isMusic: Boolean): List<MediaEntry> = withContext(Dispatchers.IO) {
        init()
        val filter = if (isMusic) listOf("music_songs") else listOf("videos")
        val extractor = ServiceList.YouTube.getSearchExtractor(query, filter, "")
        extractor.fetchPage()
        extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .take(15)
            .map { item ->
                MediaEntry(
                    title = item.name ?: "Untitled",
                    subtitle = item.uploaderName ?: if (isMusic) "YT Music" else "YouTube",
                    url = item.url,
                    sourceType = if (isMusic) MediaSourceType.YT_MUSIC else MediaSourceType.YOUTUBE
                )
            }
    }

    suspend fun getPlayableUrl(ytUrl: String, audioOnly: Boolean): String? = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, ytUrl)
        if (audioOnly) {
            info.audioStreams.maxByOrNull { it.averageBitrate }?.content
        } else {
            info.videoStreams.firstOrNull { it.resolution in listOf("720p", "480p", "360p") }?.content
                ?: info.videoStreams.firstOrNull()?.content
        }
    }
}
