package com.ssytdlp.app

import android.content.Context
import android.view.LayoutInflater
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.ui.PlayerView
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ServerResource
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PlayerDisplay(val label: String) {
    ALBUM_ART("Album art"), AUDIO_VISUALIZER("Audio visualizer"), VIDEO("Song video");

    companion object {
        fun fromPreference(value: String?, legacyVisualizer: Boolean = false): PlayerDisplay =
            entries.firstOrNull { it.name == value }
                ?: if (legacyVisualizer) AUDIO_VISUALIZER else ALBUM_ART
    }
}

internal data class VideoZoomState(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun transform(zoom: Float, pan: Offset, centroid: Offset, size: IntSize): VideoZoomState {
        val nextScale = (scale * zoom).coerceIn(1f, 5f)
        if (nextScale == 1f) return VideoZoomState()
        val focus = centroid - Offset(size.width / 2f, size.height / 2f)
        val nextOffset = (offset - focus) * (nextScale / scale) + focus + pan
        val limitX = size.width * (nextScale - 1f) / 2f
        val limitY = size.height * (nextScale - 1f) / 2f
        return VideoZoomState(nextScale, Offset(nextOffset.x.coerceIn(-limitX, limitX),
            nextOffset.y.coerceIn(-limitY, limitY)))
    }
}

internal typealias MediaFrame = @Composable BoxScope.(expanded: Boolean, zoom: VideoZoomState) -> Unit

internal fun Modifier.mediaZoom(zoom: VideoZoomState): Modifier = if (zoom.scale == 1f) this else graphicsLayer {
    scaleX = zoom.scale
    scaleY = zoom.scale
    translationX = zoom.offset.x
    translationY = zoom.offset.y
}

internal fun synchronizeSongVideo(video: Player, state: PlaybackState, audio: Player? = null, forceSeek: Boolean = false) {
    video.volume = 0f
    if (video.playerError != null || audio != null && audio.currentMediaItem?.asTrack()?.key != state.track?.key) {
        video.pause()
        return
    }
    val position = (audio?.currentPosition ?: state.position).coerceAtLeast(0)
    val playing = audio?.isPlaying ?: state.playing
    val buffering = audio?.let { it.playbackState == Player.STATE_BUFFERING } ?: state.buffering
    val speed = audio?.playbackParameters?.speed ?: state.speed
    if (video.playbackParameters.speed != speed) video.setPlaybackSpeed(speed)
    val end = video.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
    // The audio can seek past the part of a linked video that the server has encoded so far.
    if (position >= end && video.hasGrowingVideoPlaylist) {
        video.playWhenReady = false
        return
    }
    val target = position.coerceAtMost(end)
    if (video.currentPosition != target && (forceSeek || !playing || abs(video.currentPosition - target) > 200)) {
        video.seekTo(target)
    }
    video.playWhenReady = playing && !buffering && state.error == null && position < end
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun createSongVideoPlayer(context: Context, cache: AudioCache.Handle, api: ServerApi, account: Account,
    streamUrl: String, onPreparation: (VideoPreparation?) -> Unit = {},
    onVideoSource: (String?, Boolean) -> Unit = { _, _ -> }): ExoPlayer {
    val url = ServerResource.resolve(account.origin, streamUrl)
    val sources = ServerMediaSourceFactory(cache.factory, api, account,
        onVideoPreparation = { _, phase, _ -> onPreparation(phase) },
        videoSource = cache.videoFactory, cachedOriginal = cache,
        onVideoSource = { _, extension, fromCache -> onVideoSource(extension, fromCache) })
    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(sources)
        .build().apply {
            val video = this
            addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    // Fill an original file, never the HLS entry point or an unresolved placeholder.
                    if (player.playWhenReady && player.playbackState == Player.STATE_READY && video.currentManifest !is HlsManifest) {
                        cache.cacheCurrent(player.currentMediaItem?.localConfiguration?.uri,
                            retry = player.isPlaying && events.contains(Player.EVENT_IS_PLAYING_CHANGED))
                    }
                }
            })
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            setMediaSource(sources.createVideoSource(MediaItem.fromUri(url), cachedOriginal = cache))
        }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun rememberLinkedVideoFrame(state: PlaybackState, api: ServerApi?, account: Account?, streamUrl: String,
    audio: Player?, cache: AudioCache, linkedVideoEnd: MutableState<Long?>): MediaFrame {
    if (api == null || account == null) {
        return { _, _ -> Text("Sign in to watch the song video.") }
    }
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val owner = remember(account.origin, account.user.id, account.session) { account }
    val trackKey = state.track?.key
    val latestState by rememberUpdatedState(state)
    var player by remember(api, owner, trackKey, streamUrl) { mutableStateOf<ExoPlayer?>(null) }
    var error by remember(api, owner, trackKey, streamUrl) { mutableStateOf<String?>(null) }
    var buffering by remember(api, owner, trackKey, streamUrl) { mutableStateOf(true) }
    var preparation by remember(api, owner, trackKey, streamUrl) { mutableStateOf<VideoPreparation?>(null) }
    var growingDuration by remember(api, owner, trackKey, streamUrl) { mutableLongStateOf(C.TIME_UNSET) }
    var attempt by remember(api, owner, trackKey, streamUrl) { mutableIntStateOf(0) }
    var info by remember(api, owner, trackKey, streamUrl) { mutableStateOf(VideoPlaybackInfo()) }
    DisposableEffect(context, api, owner, trackKey, streamUrl, audio, cache, resumed, attempt) {
        if (!resumed) onDispose {}
        else {
            DebugLog.verbose(DebugEvent.VIDEO_LINKED_STARTED)
            error = null
            buffering = true
            preparation = null
            growingDuration = C.TIME_UNSET
            info = VideoPlaybackInfo()
            linkedVideoEnd.value = 0L
            val videoCache = cache.acquire(owner, api.playbackCalls(owner))
            var active = true
            val instance = try {
                createSongVideoPlayer(context, videoCache, api, owner, streamUrl,
                    onPreparation = { preparation = it },
                    onVideoSource = { extension, fromCache ->
                        if (active) info = info.copy(extension = extension ?: info.extension, fromCache = fromCache)
                    })
            } catch (failure: IllegalArgumentException) {
                videoCache.close()
                DebugLog.event(DebugEvent.PLAYBACK_FAILURE, error = failure)
                logVideoFailure(DebugEvent.VIDEO_PLAYBACK_FAILED, failure)
                error = "The server returned an invalid song video stream. Song audio is unchanged."
                null
            }
            val audioListener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    instance?.let {
                        synchronizeSongVideo(it, latestState, audio, events.contains(Player.EVENT_POSITION_DISCONTINUITY))
                    }
                }
            }
            val videoListener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    info = info.copy(qualityHeight = videoSize.qualityHeight)
                }
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    growingDuration = instance?.takeIf { it.hasGrowingVideoPlaylist }?.duration ?: C.TIME_UNSET
                    linkedVideoEnd.value = instance?.takeIf { it.isCurrentMediaItemSeekable }?.duration?.coerceAtLeast(0L) ?: 0L
                    instance?.let { synchronizeSongVideo(it, latestState, audio) }
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    DebugLog.verbose(DebugEvent.VIDEO_PLAYBACK_STATE, status = playbackState)
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) instance?.let { synchronizeSongVideo(it, latestState, audio) }
                }
                override fun onPlayerError(failure: PlaybackException) {
                    DebugLog.event(DebugEvent.PLAYBACK_FAILURE, status = failure.errorCode, error = failure)
                    logVideoFailure(DebugEvent.VIDEO_PLAYBACK_FAILED, failure)
                    linkedVideoEnd.value = 0L
                    error = "The song video could not be played. Song audio is unchanged."
                    instance?.pause()
                }
            }
            player = instance
            instance?.let {
                it.addAnalyticsListener(object : AnalyticsListener {
                    override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
                        if (!wasCanceled) logVideoFailure(DebugEvent.VIDEO_LOAD_FAILED, error)
                    }
                })
                it.addListener(videoListener)
                audio?.addListener(audioListener)
                synchronizeSongVideo(it, latestState, audio, forceSeek = true)
                it.prepare()
            }
            onDispose {
                active = false
                DebugLog.verbose(DebugEvent.VIDEO_LINKED_STOPPED)
                linkedVideoEnd.value = null
                audio?.removeListener(audioListener)
                instance?.removeListener(videoListener)
                player = null
                try {
                    instance?.release()
                } finally {
                    videoCache.close()
                }
            }
        }
    }
    SideEffect { player?.let { synchronizeSongVideo(it, state, audio) } }
    return { expanded, zoom ->
        VideoFrame(player, expanded, zoom)
        VideoInfoOverlay(info, expanded)
        if (resumed && error == null) {
            if (growingDuration > 0 && state.position >= growingDuration) VideoLoadingIndicator("Waiting for more video segments...")
            else if (buffering) VideoLoadingIndicator(preparation?.label ?:
                if (growingDuration > 0) VideoPreparation.GROWING.label else "Buffering song video...")
        }
        error?.let {
            Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { attempt++ }) { Text("Retry video") }
            }
        }
    }
}

@Composable
private fun BoxScope.VideoInfoOverlay(info: VideoPlaybackInfo, expanded: Boolean) {
    Text(info.label, Modifier.align(if (expanded) Alignment.TopCenter else Alignment.BottomStart)
        .then(if (expanded) Modifier.safeDrawingPadding().padding(top = 64.dp, start = 12.dp, end = 12.dp)
            else Modifier.padding(8.dp))
        .background(Color.Black.copy(alpha = 0.7f), MaterialTheme.shapes.small)
        .padding(horizontal = 8.dp, vertical = 4.dp).testTag("video-playback-info"),
        color = Color.White, style = MaterialTheme.typography.labelSmall)
}

@Composable
internal fun VideoLoadingIndicator(message: String) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(32.dp))
        Text(message, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun BoxScope.VideoFrame(player: Player?, expanded: Boolean, zoom: VideoZoomState) {
    AndroidView(factory = {
        if (expanded) LayoutInflater.from(it).inflate(R.layout.fullscreen_video_player, null) as PlayerView
        else PlayerView(it).apply { useController = false }
    }, update = {
        it.player = player
        it.scaleX = zoom.scale
        it.scaleY = zoom.scale
        it.translationX = zoom.offset.x
        it.translationY = zoom.offset.y
    }, onRelease = { it.player = null }, modifier = Modifier.matchParentSize())
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlayerMediaSurface(controls: Player?, state: PlaybackState, modifier: Modifier = Modifier,
    artwork: String? = null, visualizerStyle: AudioVisualizerStyle? = null, linkedStream: String? = null,
    api: ServerApi? = null, account: Account? = null, cache: AudioCache? = null,
    linkedVideoEnd: MutableState<Long?> = remember { mutableStateOf(null) }) {
    val track = state.track ?: return
    val media = when {
        track.mediaType == "image" -> "photo"
        track.mediaType == "video" || linkedStream != null -> "video"
        else -> "album art"
    }
    val description = "${media.replaceFirstChar { it.uppercaseChar() }} for ${track.displayTitle}"
    val canExpand = visualizerStyle == null && (linkedStream == null || account != null && api != null)
    var fullscreen by rememberSaveable(api, account?.origin, account?.user?.id, account?.session) { mutableStateOf(false) }
    val zoomState = remember(fullscreen, track.key, track.streamUrl, linkedStream, state.index) { mutableStateOf(VideoZoomState()) }
    var zoom by zoomState
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    // Keep media resources outside the dialog so expanding or dismissing it only moves the picture.
    val frame: MediaFrame = when {
        track.mediaType == "image" -> rememberPhotoFrame(state, api, account, cache)
        track.mediaType == "video" -> { expanded, scale ->
            VideoFrame(controls, expanded, scale)
            VideoInfoOverlay(state.videoInfo ?: VideoPlaybackInfo(extension = videoFileExtension(track.name)), expanded)
            if (state.buffering && state.error == null)
                VideoLoadingIndicator(state.videoPreparation?.label ?: "Buffering video...")
        }
        linkedStream != null -> rememberLinkedVideoFrame(state, api, account, linkedStream, controls, requireNotNull(cache), linkedVideoEnd)
        else -> { expanded, scale ->
            if (!expanded && visualizerStyle != null) key(track.key) {
                PlaybackAudioVisualizer(state.playing && !state.buffering && state.error == null,
                    visualizerStyle, Modifier.matchParentSize())
            } else AlbumArtwork(artwork, Modifier.matchParentSize().mediaZoom(scale), framed = !expanded)
        }
    }
    val content: @Composable BoxScope.(Boolean) -> Unit = { expanded ->
        Box(Modifier.matchParentSize().then(if (expanded)
            Modifier.testTag("video-zoom-surface").then(if (media == "video") Modifier else Modifier.pointerInput(zoomState) {
                detectTransformGestures { centroid, pan, scale, _ ->
                    zoom = zoom.transform(scale, pan, centroid, viewportSize)
                }
            }) else Modifier), contentAlignment = Alignment.Center) {
            frame(expanded, zoom)
            if (expanded && media == "video") FullscreenVideoGestures(controls, state, zoomState)
        }
        if (expanded && controls != null) {
            Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)) {
                Box(Modifier.safeDrawingPadding().testTag("fullscreen-video-controls")) {
                    PlayerTransport(state, controls::seekTo, controls::seekToPrevious, {
                        if (controls.playWhenReady) controls.pause()
                        else {
                            if (controls.playerError != null || controls.playbackState == Player.STATE_IDLE) controls.prepare()
                            controls.play()
                        }
                    }, controls::seekToNextMediaItem,
                        { controls.shuffleModeEnabled = !controls.shuffleModeEnabled },
                        { controls.repeatMode = (controls.repeatMode + 1) % 3 }, compact = isLandscape(),
                        videoReadyEndMs = linkedVideoEnd.value, videoSeeking = media == "video",
                        seekWhileDragging = media == "video")
                }
            }
        }
        if (expanded) {
            Row(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(8.dp)
                .background(Color.Black.copy(alpha = 0.65f), CircleShape),
                verticalAlignment = Alignment.CenterVertically) {
                fun zoomBy(factor: Float) {
                    zoom = zoom.transform(factor, Offset.Zero,
                        Offset(viewportSize.width / 2f, viewportSize.height / 2f), viewportSize)
                }
                IconButton(onClick = { zoomBy(0.8f) }, enabled = zoom.scale > 1f) {
                    Icon(Icons.Rounded.ZoomOut, "Zoom out $media", tint = Color.White)
                }
                TextButton(onClick = { zoom = VideoZoomState() },
                    modifier = Modifier.semantics { contentDescription = "Reset $media zoom" }) {
                    Text("${(zoom.scale * 100).roundToInt()}%", color = Color.White)
                }
                IconButton(onClick = { zoomBy(1.25f) }, enabled = zoom.scale < 5f) {
                    Icon(Icons.Rounded.ZoomIn, "Zoom in $media", tint = Color.White)
                }
            }
        }
        if (expanded || canExpand) {
            IconButton(onClick = { fullscreen = !expanded },
                modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.65f), CircleShape)) {
                Icon(if (expanded) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    if (expanded) "Exit full screen $media" else "Expand $media to full screen", tint = Color.White)
            }
        }
    }
    Box(modifier.then(if (linkedStream != null) Modifier.testTag("linked-song-video") else Modifier)
        .then(if (media == "album art") Modifier else Modifier.background(Color.Black))
        .semantics { if (!fullscreen && visualizerStyle == null) contentDescription = description },
        contentAlignment = Alignment.Center) {
        if (!fullscreen) content(false)
    }
    if (fullscreen) Dialog(onDismissRequest = { fullscreen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        LaunchedEffect(view) {
            val window = (view.parent as DialogWindowProvider).window
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds().testTag("fullscreen-video")
            .onSizeChanged {
                viewportSize = it
                zoom = zoom.transform(1f, Offset.Zero, Offset.Zero, it)
            }.semantics {
                contentDescription = description
                stateDescription = "Zoom ${(zoom.scale * 100).roundToInt()}%"
            }, contentAlignment = Alignment.Center) {
            content(true)
        }
    }
}
