package com.ssytdlp.app

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.image.BitmapFactoryImageDecoder
import androidx.media3.exoplayer.image.ImageDecoder
import androidx.media3.exoplayer.image.ImageDecoderException
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SingleSampleExtractor
import androidx.media3.extractor.jpeg.JpegExtractor
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.ServerResource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal const val PHOTO_DURATION_MS = 10_000L
internal const val VIDEO_PREPARATION_EXTRA = "videoPreparation"
internal const val VIDEO_PREPARATION_MEDIA_ID_EXTRA = "videoPreparationMediaId"

enum class VideoPreparation(val label: String) {
    CHECKING("Checking video availability..."),
    TRANSCODING("Waiting for server video transcoding...")
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun logVideoFailure(event: DebugEvent, error: Throwable) {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    causes.forEachIndexed { index, cause ->
        val status = when (cause) {
            is PlaybackException -> cause.errorCode
            is HttpDataSource.InvalidResponseCodeException -> cause.responseCode
            is ApiException -> cause.status
            else -> null
        }
        DebugLog.verbose(if (index == 0) event else DebugEvent.VIDEO_FAILURE_CAUSE, status, cause)
    }
}

internal fun photoMimeType(name: String): String? = when (name.substringAfterLast('.').lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "avif" -> "image/avif"
    "bmp" -> "image/bmp"
    else -> null
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playerImageDecoderFactory(): ImageDecoder.Factory {
    val decoder = BitmapFactoryImageDecoder.Factory { data, length ->
        try {
            decodePhotoBitmap(if (length == data.size) data else data.copyOf(length))
                ?: throw ImageDecoderException("This photo could not be decoded or exceeds the photo memory limit.")
        } catch (failure: IOException) {
            throw ImageDecoderException(failure)
        }
    }
    return object : ImageDecoder.Factory {
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (format.sampleMimeType in setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif", "image/bmp"))
                C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun createImageDecoder(): ImageDecoder = decoder.createImageDecoder()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun defaultPlayerSources(source: DataSource.Factory): DefaultMediaSourceFactory {
    val extractors = DefaultExtractorsFactory().setJpegExtractorFlags(JpegExtractor.FLAG_READ_IMAGE)
    return DefaultMediaSourceFactory(source, ExtractorsFactory {
        // Media3 has still-image extractors for the other server photo formats, but not GIF.
        arrayOf(SingleSampleExtractor(0x4749, 2, "image/gif"), *extractors.createExtractors())
    })
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun playerDataSources(cached: DataSource.Factory, api: ServerApi, account: Account?): DataSource.Factory {
    if (account == null) return cached
    val network = OkHttpDataSource.Factory(api.playbackCalls(account))
    return DataSource.Factory {
        object : DataSource {
            private var source: DataSource? = null
            private val listeners = mutableListOf<TransferListener>()
            override fun addTransferListener(transferListener: TransferListener) { listeners.add(transferListener) }
            override fun open(dataSpec: DataSpec): Long {
                val uri = dataSpec.uri
                val asset = uri.getQueryParameter("asset")
                // Manifests can change at the same URL; segment URLs contain the server's content revision.
                val manifest = uri.getQueryParameter("format") == "hls" && (asset == null || asset.endsWith(".m3u8"))
                val opened = (if (manifest) network else cached).createDataSource()
                source = opened
                listeners.forEach(opened::addTransferListener)
                return opened.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                requireNotNull(source).read(buffer, offset, length)
            override fun getUri() = source?.uri
            override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()
            override fun close() { source?.close(); source = null }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class ServerMediaSourceFactory(
    source: DataSource.Factory,
    private val api: ServerApi,
    private val account: Account?,
    private val delegate: MediaSource.Factory = defaultPlayerSources(playerDataSources(source, api, account)),
    private val onVideoPreparation: (MediaItem, VideoPreparation?) -> Unit = { _, _ -> }
) : MediaSource.Factory by delegate {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        if (mediaItem.asTrack()?.mediaType == "video") ResolvedVideoSource(mediaItem, delegate) {
            api.resolveVideoPlayback(requireNotNull(account), requireNotNull(mediaItem.localConfiguration).uri.toString()) { phase ->
                withContext(Dispatchers.Main.immediate) { onVideoPreparation(mediaItem, phase) }
            }
        } else delegate.createMediaSource(mediaItem)
}

internal data class VideoPlayback(val url: String, val mimeType: String?)

internal class VideoPlaybackException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal suspend fun ServerApi.resolveVideoPlayback(owner: Account, stream: String,
    onPreparation: suspend (VideoPreparation?) -> Unit = {}): VideoPlayback = try {
    withContext(Dispatchers.IO) {
        DebugLog.verbose(DebugEvent.VIDEO_PREPARATION_STARTED)
        onPreparation(VideoPreparation.CHECKING)
        val original = ServerResource.resolve(owner.origin, stream)
        val adaptive = original.toHttpUrl().newBuilder().setQueryParameter("format", "hls").build()
        var waiting = false
        suspend fun waitingForTranscode() {
            if (!waiting) {
                waiting = true
                DebugLog.verbose(DebugEvent.VIDEO_TRANSCODING_WAIT)
                onPreparation(VideoPreparation.TRANSCODING)
            }
        }
        val playback = withTimeoutOrNull(60 * 60_000L) {
            var resolved: VideoPlayback? = null
            while (resolved == null) {
                requireActiveOwner(owner)
                resolved = playbackCalls(owner).newCall(Request.Builder().url(adaptive).build()).awaitResponse().use { response ->
                    DebugLog.verbose(DebugEvent.VIDEO_PREPARATION_RESPONSE, status = response.code)
                    if (response.code == 202) {
                        waitingForTranscode()
                        return@use null
                    }
                    val type = response.body?.contentType()?.let { "${it.type}/${it.subtype}" }
                    if (type == "application/json") {
                        val body = response.body ?: throw IOException("Empty video playback response.")
                        val input = body.source()
                        input.request(64 * 1024L + 1)
                        if (input.buffer.size > 64 * 1024) throw IOException("Video playback response is too large.")
                        val detail = ApiJson.parseToJsonElement(input.readUtf8()) as? JsonObject
                            ?: throw IOException("Invalid video playback response.")
                        if (!response.isSuccessful) throw ApiException(response.code,
                            detail["error"]?.jsonPrimitive?.content ?: "Video preparation failed (${response.code}).")
                        when (val status = detail["status"]?.jsonPrimitive?.content) {
                            "original", "disabled" -> {
                                val extension = original.toHttpUrl().encodedPath.substringAfterLast('.').lowercase()
                                if (extension in setOf("avi", "mkv", "mpg", "mpeg", "ogv")) {
                                    if (status == "original") {
                                        waitingForTranscode()
                                        return@use null
                                    }
                                    throw IOException("This video format requires video caching. Ask an administrator to enable it.")
                                }
                                val path = detail["streamUrl"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                                    ?: throw IOException("Missing video stream URL.")
                                VideoPlayback(ServerResource.resolve(owner.origin, path), null).also {
                                    DebugLog.verbose(DebugEvent.VIDEO_SOURCE_ORIGINAL)
                                }
                            }
                            else -> throw IOException("Invalid video playback status.")
                        }
                    } else {
                        if (!response.isSuccessful) throw ApiException(response.code, "Video preparation failed (${response.code}).")
                        if (type !in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl"))
                            throw IOException("The server did not return an adaptive video stream.")
                        VideoPlayback(adaptive.toString(), MimeTypes.APPLICATION_M3U8).also {
                            DebugLog.verbose(DebugEvent.VIDEO_SOURCE_HLS)
                        }
                    }
                }
                requireActiveOwner(owner)
                if (resolved == null) delay(2_000)
            }
            resolved
        } ?: throw IOException("Video preparation timed out. Retry playback.")
        onPreparation(null)
        playback
    }
} catch (error: CancellationException) {
    DebugLog.verbose(DebugEvent.VIDEO_PREPARATION_CANCELLED)
    throw error
} catch (error: IOException) {
    logVideoFailure(DebugEvent.VIDEO_PREPARATION_FAILED, error)
    throw error
} catch (error: IllegalArgumentException) {
    logVideoFailure(DebugEvent.VIDEO_PREPARATION_FAILED, error)
    throw error
}

@androidx.annotation.OptIn(UnstableApi::class)
private class ResolvedVideoSource(
    private val item: MediaItem,
    private val factory: MediaSource.Factory,
    private val resolve: suspend () -> VideoPlayback
) : CompositeMediaSource<Unit>() {
    private var scope: CoroutineScope? = null
    private var child: MediaSource? = null
    private var failure: IOException? = null

    override fun getMediaItem(): MediaItem = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        scope = CoroutineScope(Handler(requireNotNull(Looper.myLooper())).asCoroutineDispatcher()).also { worker ->
            worker.launch {
                try {
                    val playback = resolve()
                    val source = factory.createMediaSource(item.buildUpon().setUri(playback.url)
                        .setMimeType(playback.mimeType).build())
                    child = source
                    prepareChildSource(Unit, source)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IOException) {
                    failure = VideoPlaybackException(error.message ?: "Video preparation failed.", error)
                } catch (error: IllegalArgumentException) {
                    failure = VideoPlaybackException("The server returned an invalid video playback response.", error)
                }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        failure?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Unit, mediaSource: MediaSource, timeline: Timeline) {
        refreshSourceInfo(timeline)
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        requireNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = requireNotNull(child).releasePeriod(mediaPeriod)

    override fun releaseSourceInternal() {
        scope?.cancel()
        scope = null
        super.releaseSourceInternal()
        child = null
        failure = null
    }
}
