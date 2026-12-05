package com.ssytdlp.app

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackSort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class PlaybackState(
    val connected: Boolean = false, val track: Track? = null, val queue: List<Track> = emptyList(),
    val index: Int = 0, val playing: Boolean = false, val buffering: Boolean = false,
    val position: Long = 0, val duration: Long = 0, val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF, val error: String? = null,
    val speed: Float = 1f, val videoPreparation: VideoPreparation? = null,
    val isSeekable: Boolean = duration > 0, val sourceDurationMs: Long? = null,
    val videoInfo: VideoPlaybackInfo? = null
) {
    // Media3 seek positions are relative to the current window, not the locally buffered portion.
    internal val seekableEndMs: Long? get() = duration.takeIf { track != null && isSeekable && it > 0 }
    internal val seekBarDurationMs: Long get() = maxOf(duration, sourceDurationMs ?: 0L)
}

private val Player.allowsPositionSeek: Boolean
    get() = isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && isCurrentMediaItemSeekable

class PlaybackConnection(
    private val context: Context,
    private val api: ServerApi,
    private val scope: CoroutineScope,
    private val uiResumed: StateFlow<Boolean> =
        (context.applicationContext as? MusicApplication)?.uiActivity?.resumed ?: MutableStateFlow(true)
) {
    private val mutableState = MutableStateFlow(PlaybackState())
    val state = mutableState.asStateFlow()
    var controller: MediaController? = null
        private set
    private var future: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var positionJob: Job? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { snapshot() }
        override fun onPlayerError(error: PlaybackException) {
            DebugLog.event(DebugEvent.PLAYBACK_FAILURE, status = error.errorCode, error = error)
            mutableState.value = mutableState.value.copy(error = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<VideoPlaybackException>().firstOrNull()?.message
                ?: "Playback failed. Check your connection or sign in again, then retry.")
        }
    }

    fun connect() {
        if (future != null) return
        DebugLog.event(DebugEvent.PLAYBACK_CONNECTING)
        val connection = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (this@PlaybackConnection.controller === controller) snapshot()
                }
                override fun onDisconnected(controller: MediaController) {
                    DebugLog.event(DebugEvent.PLAYBACK_DISCONNECTED)
                    if (this@PlaybackConnection.controller !== controller) return
                    positionJob?.cancel()
                    this@PlaybackConnection.controller = null
                    future = null
                    mutableState.value = PlaybackState()
                }
            }).buildAsync()
        future = connection
        connection.addListener({
            if (future !== connection) return@addListener
            try {
                controller = connection.get()
                DebugLog.event(DebugEvent.PLAYBACK_CONNECTED)
                controller?.addListener(listener)
                snapshot()
                positionJob = scope.launch {
                    pollPlaybackPosition(uiResumed) {
                        controller?.let { player ->
                            mutableState.value = mutableState.value.copy(position = player.currentPosition.coerceAtLeast(0),
                                duration = player.duration.coerceAtLeast(0), isSeekable = player.allowsPositionSeek)
                        }
                    }
                }
            } catch (error: Exception) {
                DebugLog.event(DebugEvent.PLAYBACK_FAILURE, error = error)
                future = null
                mutableState.value = mutableState.value.copy(error = "Could not connect to the playback service. Try again.")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun play(tracks: List<Track>, index: Int = 0) {
        val selected = tracks.getOrNull(index) ?: return
        if (!selected.isPlayable || selected.streamUrl == null) return
        val player = controller ?: run { connect(); return }
        if (!player.setPlaybackQueue(tracks, index, api)) return
        mutableState.value = mutableState.value.copy(error = null)
        player.prepare()
        player.play()
    }

    fun enqueue(track: Track) {
        controller?.let { player ->
            player.addMediaItem(track.toMediaItem(api))
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
    }
    fun playNext(track: Track) {
        controller?.let { player ->
            if (!player.insertNext(track, api)) return
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
    }
    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else { if (it.playerError != null || it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } } }
    fun seek(position: Long) { controller?.seekTo(position.coerceAtLeast(0)) }
    fun next() { controller?.seekToNextMediaItem() }
    fun previous() { controller?.seekToPrevious() }
    fun previousTrack() { controller?.seekToPreviousMediaItem() }
    fun shuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun repeat() { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3 } }
    fun select(index: Int) { controller?.let { it.seekToDefaultPosition(index); if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    fun remove(index: Int, expectedQueue: List<Track> = state.value.queue) {
        controller?.let { player ->
            if (index in expectedQueue.indices && player.matchesQueue(expectedQueue)) {
                player.removeMediaItem(index)
                snapshot()
            }
        }
    }
    fun move(from: Int, to: Int, expectedQueue: List<Track> = state.value.queue) {
        controller?.let { player ->
            if (player.moveQueueItem(from, to, expectedQueue)) snapshot()
        }
    }
    fun sort(sort: TrackSort, library: LibraryState, expectedQueue: List<Track> = state.value.queue) {
        controller?.let { player ->
            if (player.sortQueue(sort, expectedQueue, library::rating)) snapshot()
        }
    }
    fun replaceFile(file: Track) {
        controller?.let { player ->
            player.replaceSongFile(file, api)
            snapshot()
        }
    }
    fun disconnect(stop: Boolean = false) {
        DebugLog.event(DebugEvent.PLAYBACK_DISCONNECTED)
        positionJob?.cancel()
        controller?.let { if (stop) { it.stop(); it.clearMediaItems() }; it.removeListener(listener) }
        future?.let(MediaController::releaseFuture)
        future = null
        controller = null
        mutableState.value = PlaybackState()
    }

    private fun snapshot() {
        val player = controller ?: return
        val item = player.currentMediaItem
        val track = item?.asTrack()
        val duration = player.duration.coerceAtLeast(0)
        val growingVideo = track?.mediaType == "video" && player.hasGrowingVideoPlaylist
        val preparation = player.sessionExtras.takeIf { item != null && it.getString(VIDEO_PREPARATION_MEDIA_ID_EXTRA) == item.mediaId }
        mutableState.value = PlaybackState(true, track,
            (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).asTrack() },
            player.currentMediaItemIndex, player.isPlaying, player.playbackState == Player.STATE_BUFFERING,
            player.currentPosition.coerceAtLeast(0), duration, player.shuffleModeEnabled,
            player.repeatMode, if (player.playerError != null) mutableState.value.error else null,
            player.playbackParameters.speed,
            preparation?.getString(VIDEO_PREPARATION_EXTRA)?.let { phase ->
                VideoPreparation.entries.firstOrNull { it.name == phase }
            } ?: VideoPreparation.GROWING.takeIf { growingVideo },
            isSeekable = player.allowsPositionSeek,
            sourceDurationMs = if (track?.mediaType == "video" && player.playerError == null && (duration == 0L || growingVideo))
                preparation?.getLong(VIDEO_SOURCE_DURATION_MS_EXTRA)?.takeIf { it > 0 } ?: item.mediaMetadata.durationMs
                else null,
            videoInfo = VideoPlaybackInfo.fromBundle(player.sessionExtras.getBundle(VIDEO_INFO_EXTRA), item?.mediaId)
                .takeIf { track?.mediaType == "video" })
    }
}

internal fun Player.setPlaybackQueue(tracks: List<Track>, index: Int, api: ServerApi): Boolean {
    val selected = tracks.getOrNull(index) ?: return false
    if (!selected.isPlayable || selected.streamUrl == null) return false
    val playable = tracks.queueFor(selected)
    // Keep the selected occurrence even when the same song appears on several pages.
    val selectedIndex = playable.indexOfFirst { it.index == index }
    setMediaItems(playable.map { it.value.toMediaItem(api) }, selectedIndex, 0)
    return true
}

internal fun List<Track>.queueFor(selected: Track): List<IndexedValue<Track>> {
    val includeNoVocals = selected.name.startsWith("[NoVocals]/", ignoreCase = true)
    return withIndex().filter {
        it.value.isPlayable && it.value.streamUrl != null &&
            (includeNoVocals || !it.value.name.startsWith("[NoVocals]/", ignoreCase = true))
    }
}

internal fun Player.matchesQueue(queue: List<Track>): Boolean =
    mediaItemCount == queue.size && queue.indices.all { getMediaItemAt(it).asTrack() == queue[it] }

internal fun Player.insertNext(track: Track, api: ServerApi): Boolean {
    if (!track.isPlayable || track.streamUrl == null) return false
    // Explicit queue placement takes precedence over Media3's separate shuffle order.
    shuffleModeEnabled = false
    val index = if (mediaItemCount == 0) 0 else currentMediaItemIndex + 1
    addMediaItem(index, track.toMediaItem(api))
    return true
}

internal fun Player.moveQueueItem(from: Int, to: Int, expectedQueue: List<Track>): Boolean {
    if (from == to || from !in expectedQueue.indices || to !in expectedQueue.indices || !matchesQueue(expectedQueue)) return false
    // Manual ordering takes precedence over Media3's separate shuffle order.
    shuffleModeEnabled = false
    moveMediaItem(from, to)
    return true
}

internal fun Player.sortQueue(sort: TrackSort, expectedQueue: List<Track>, rating: (Track) -> Int): Boolean {
    if (sort == TrackSort.ORDER || expectedQueue.size < 2 || !matchesQueue(expectedQueue)) return false
    val order = sort.indices(expectedQueue, rating)
    val current = expectedQueue.indices.toMutableList()
    shuffleModeEnabled = false
    // Move occurrences in place so the playing item, position and buffered audio survive sorting.
    order.forEachIndexed { target, original ->
        val from = current.indexOf(original)
        if (from != target) {
            moveMediaItem(from, target)
            current.add(target, current.removeAt(from))
        }
    }
    return true
}

internal fun Player.replaceSongFile(file: Track, api: ServerApi) {
    val current = currentMediaItem?.asTrack()
    val currentIndex = currentMediaItemIndex
    val position = currentPosition
    for (index in 0 until mediaItemCount) {
        val track = getMediaItemAt(index).asTrack() ?: continue
        val updated = track.withReplacedFile(file)
        if (updated != track) replaceMediaItem(index, updated.toMediaItem(api))
    }
    val reload = current?.key == file.key && current.streamUrl != file.streamUrl
    if (reload || currentMediaItemIndex != currentIndex) seekTo(currentIndex, if (reload) 0 else position)
}
