package com.ssytdlp.app

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.image.BitmapFactoryImageDecoder
import androidx.media3.exoplayer.image.ImageDecoder
import androidx.media3.exoplayer.image.ImageDecoderException
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ForwardingTimeline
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
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import kotlin.math.roundToLong

internal const val PHOTO_DURATION_MS = 10_000L
internal const val VIDEO_PREPARATION_EXTRA = "videoPreparation"
internal const val VIDEO_PREPARATION_MEDIA_ID_EXTRA = "videoPreparationMediaId"
internal const val VIDEO_SOURCE_DURATION_MS_EXTRA = "videoSourceDurationMs"
private const val VIDEO_PREPARATION_TIMEOUT_MS = 60 * 60_000L
private const val SERVER_HLS_SEGMENT_MS = 4_000L

enum class VideoPreparation(val label: String) {
    CHECKING("Checking video availability..."),
    TRANSCODING("Waiting for the first video segments..."),
    GROWING("Buffering video while the server transcodes...")
}

internal val Player.hasGrowingVideoPlaylist: Boolean
    get() = isCurrentMediaItemLive && isCurrentMediaItemDynamic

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
internal class ServerMediaSourceFactory(
    private val source: DataSource.Factory,
    private val api: ServerApi,
    private val account: Account?,
    private val delegate: MediaSource.Factory = defaultPlayerSources(source),
    private val onVideoPreparation: (MediaItem, VideoPreparation?, Long?) -> Unit = { _, _, _ -> },
    private val videoSource: DataSource.Factory = source,
    private val cachedOriginal: AudioCache.Handle? = null,
    private val onVideoSource: (MediaItem, String?, Boolean) -> Unit = { _, _, _ -> }
) : MediaSource.Factory by delegate {
    private fun hls(mediaItem: MediaItem, extension: String?): HlsMediaSource.Factory {
        val network = OkHttpDataSource.Factory(api.playbackCalls(requireNotNull(account)))
            .setCacheControl(CacheControl.FORCE_NETWORK)
        // Playlists stay fresh; revisioned TS segments and byte-range MP4 assets use the media cache.
        return HlsMediaSource.Factory(HlsDataSourceFactory { type ->
            (if (type == C.DATA_TYPE_MEDIA) observedVideoSource(videoSource, mediaItem, extension) else network).createDataSource()
        }).setPlaylistTrackerFactory { data, errors, parser, cmcd ->
            // A slow encoder is not a stuck live broadcast. HTTP/encoder failures still use the normal error policy.
            DefaultHlsPlaylistTracker(data, errors, parser, cmcd, VIDEO_PREPARATION_TIMEOUT_MS.toDouble() / SERVER_HLS_SEGMENT_MS)
        }
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        if (mediaItem.asTrack()?.mediaType == "video") createVideoSource(mediaItem) else delegate.createMediaSource(mediaItem)

    fun createVideoSource(mediaItem: MediaItem, cachedOriginal: AudioCache.Handle? = this.cachedOriginal): MediaSource =
        ResolvedVideoSource(mediaItem) {
            val owner = requireNotNull(account)
            val uri = requireNotNull(mediaItem.localConfiguration).uri
            api.requireActiveOwner(owner)
            val track = mediaItem.asTrack()
            val extension = if (track?.libraryHls == true) "m3u8" else track?.name?.let(::videoFileExtension)
                ?: videoFileExtension(uri.lastPathSegment.orEmpty())
            if (track?.libraryHls != true && cachedOriginal?.isFullyCached(uri) == true)
                return@ResolvedVideoSource defaultPlayerSources(observedVideoSource(source, mediaItem, extension)).createMediaSource(mediaItem)
            val playback = api.resolveVideoPlayback(owner, uri.toString()) { phase, durationMs ->
                withContext(Dispatchers.Main.immediate) { onVideoPreparation(mediaItem, phase, durationMs) }
            }
            val factory = if (playback.mimeType == MimeTypes.APPLICATION_M3U8) hls(mediaItem, extension ?: "m3u8")
                else defaultPlayerSources(observedVideoSource(source, mediaItem, extension))
            val resolved = mediaItem.buildUpon().setUri(playback.url).setMimeType(playback.mimeType)
            playback.sourceDurationMs?.let {
                resolved.setMediaMetadata(mediaItem.mediaMetadata.buildUpon().setDurationMs(it).build())
            }
            factory.createMediaSource(resolved.build())
        }

    private fun observedVideoSource(factory: DataSource.Factory, item: MediaItem, extension: String?) =
        DataSource.Factory {
            factory.createDataSource().apply {
                addTransferListener(object : TransferListener {
                    private var previous: Pair<String?, Boolean>? = null
                    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                        if (bytesTransferred <= 0 || previous?.second == !isNetwork) return
                        val type = source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }
                            ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
                        val format = extension ?: when (type) {
                            "video/mp4" -> "mp4"
                            "video/webm" -> "webm"
                            "video/quicktime" -> "mov"
                            "video/x-matroska" -> "mkv"
                            "video/mp2t" -> "ts"
                            else -> videoFileExtension(source.uri?.lastPathSegment.orEmpty())
                        }
                        val next = format to !isNetwork
                        if (previous != next) {
                            previous = next
                            Handler(Looper.getMainLooper()).post { onVideoSource(item, format, !isNetwork) }
                        }
                    }
                })
            }
        }
}

internal data class VideoPlayback(val url: String, val mimeType: String?, val sourceDurationMs: Long? = null)

private fun Response.sourceDurationMs(): Long? {
    val header = header("X-Media-Duration") ?: return null
    val ms = header.toDoubleOrNull()?.times(1_000)
    if (ms != null && ms >= 1 && ms < Long.MAX_VALUE.toDouble()) return ms.roundToLong()
    DebugLog.verbose(DebugEvent.API_INVALID_RESPONSE)
    return null
}

internal class VideoPlaybackException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal suspend fun ServerApi.resolveVideoPlayback(owner: Account, stream: String,
    onPreparation: suspend (VideoPreparation?, Long?) -> Unit = { _, _ -> }): VideoPlayback = try {
    withContext(Dispatchers.IO) {
        DebugLog.verbose(DebugEvent.VIDEO_PREPARATION_STARTED)
        onPreparation(VideoPreparation.CHECKING, null)
        val original = ServerResource.resolve(owner.origin, stream)
        val adaptive = original.toHttpUrl().newBuilder().setQueryParameter("format", "hls").build()
        var sourceDurationMs: Long? = null
        var waiting = false
        val playback = withTimeoutOrNull(VIDEO_PREPARATION_TIMEOUT_MS) {
            var resolved: VideoPlayback? = null
            while (resolved == null) {
                requireActiveOwner(owner)
                var retryMs = 2_000L
                val previousDurationMs = sourceDurationMs
                val request = Request.Builder().url(adaptive).cacheControl(CacheControl.FORCE_NETWORK).build()
                resolved = playbackCalls(owner).newCall(request).awaitResponse().use { response ->
                    DebugLog.verbose(DebugEvent.VIDEO_PREPARATION_RESPONSE, status = response.code)
                    if (response.code == 202) {
                        response.sourceDurationMs()?.let { sourceDurationMs = it }
                        response.header("Retry-After")?.toLongOrNull()?.let {
                            retryMs = it.coerceIn(1, VIDEO_PREPARATION_TIMEOUT_MS / 1_000) * 1_000
                        }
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
                                    if (status == "original") return@use null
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
                        VideoPlayback(adaptive.toString(), MimeTypes.APPLICATION_M3U8, response.sourceDurationMs() ?: sourceDurationMs).also {
                            DebugLog.verbose(DebugEvent.VIDEO_SOURCE_HLS)
                        }
                    }
                }
                requireActiveOwner(owner)
                if (resolved == null) {
                    if (!waiting) DebugLog.verbose(DebugEvent.VIDEO_TRANSCODING_WAIT)
                    if (!waiting || previousDurationMs != sourceDurationMs)
                        onPreparation(VideoPreparation.TRANSCODING, sourceDurationMs)
                    waiting = true
                    delay(retryMs)
                }
            }
            resolved
        } ?: throw IOException("Video preparation timed out. Retry playback.")
        onPreparation(null, playback.sourceDurationMs)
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
    private val resolve: suspend () -> MediaSource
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
                    val source = resolve()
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
        refreshSourceInfo(object : ForwardingTimeline(timeline) {
            override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window {
                super.getWindow(windowIndex, window, defaultPositionProjectionUs)
                // This is a library file, not a broadcast. ENDLIST drops the server's zero start offset.
                if ((window.manifest as? HlsManifest)?.mediaPlaylist?.playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_EVENT)
                    window.defaultPositionUs = 0
                return window
            }
        })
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
