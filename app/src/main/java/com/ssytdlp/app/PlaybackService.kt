package com.ssytdlp.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.image.ImageDecoder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.DefaultMediaNotificationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.Track
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

internal const val PLAYBACK_CHECKPOINT_INTERVAL_MS = 30_000L

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var persistence: PlaybackPersistence? = null
    private var audioCache: AudioCache.Handle? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playing = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(R.drawable.ic_notification)
            }
        )
        val app = application as MusicApplication
        var owner = app.sessions.account.value
        var access = app.sessions.libraryAccess.value
        val callback = CarMediaSessionCallback(this, app.api, scope).apply { setAccount(owner) }
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val library = MediaLibrarySession.Builder(this, createPlayer(app, owner, callback), callback)
            .setSessionActivity(openApp).build()
        session = library
        callback.updateVideoAction(library)
        scope.launch {
            LauncherIcon.artworkChanges.filterNotNull().collect { callback.updateArtwork(library, it) }
        }
        scope.launch {
            playing.collectLatest { active ->
                if (!active) return@collectLatest
                while (true) {
                    delay(PLAYBACK_CHECKPOINT_INTERVAL_MS)
                    persistence?.save()
                }
            }
        }
        scope.launch {
            app.uiActivity.resumed.collectLatest { resumed -> if (!resumed) persistence?.save() }
        }
        scope.launch {
            combine(app.sessions.account.distinctUntilChangedBy { it.playbackIdentity() },
                app.sessions.libraryAccess) { account, revision -> account to revision }.collect { (next, revision) ->
                if (next.playbackIdentity() != owner.playbackIdentity() || revision != access) {
                    // A car can remain bound across phone sign-in/sign-out. Never reuse the old
                    // player's data-source factory or hand its in-flight work the new credentials.
                    callback.setAccount(next)
                    val previous = library.player
                    persistence?.close(save = revision == access)
                    persistence = null
                    if (revision != access) app.sessions.playback.clearPlayback()
                    previous.stop()
                    previous.clearMediaItems()
                    audioCache?.close()
                    playing.value = false
                    owner = next
                    access = revision
                    library.player = createPlayer(app, next, callback)
                    callback.updateVideoAction(library)
                    previous.release()
                    library.notifyChildrenChanged(carRoot.mediaId, Int.MAX_VALUE, null)
                    if (next == null) stopSelf()
                }
            }
        }
    }

    private fun createPlayer(app: MusicApplication, account: Account?, callback: CarMediaSessionCallback): ExoPlayer {
        val cache = account?.let { app.sessions.audioCache.acquire(it, app.api.playbackCalls(it)) }
        audioCache = cache
        val source = cache?.factory ?: DataSource.Factory {
            throw IllegalStateException("Sign in before playing music.")
        }
        val renderers = object : DefaultRenderersFactory(this) {
            override fun getImageDecoderFactory(): ImageDecoder.Factory = playerImageDecoderFactory()

            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(app.audioLevels)))
                    .build()
        }
        lateinit var player: ExoPlayer
        fun updateVideoInfo(update: (VideoPlaybackInfo) -> VideoPlaybackInfo) {
            val library = session?.takeIf { it.player === player } ?: return
            val item = player.currentMediaItem?.takeIf { it.asTrack()?.mediaType == "video" } ?: return
            val track = item.asTrack() ?: return
            val info = VideoPlaybackInfo.fromBundle(library.sessionExtras.getBundle(VIDEO_INFO_EXTRA), item.mediaId)
                ?: VideoPlaybackInfo(extension = videoFileExtension(track.name), qualityHeight = player.videoSize.qualityHeight)
            val next = update(info)
            if (next != info) library.setSessionExtras(Bundle(library.sessionExtras).apply {
                putBundle(VIDEO_INFO_EXTRA, next.toBundle(item.mediaId))
            })
        }
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(ServerMediaSourceFactory(source, app.api, account,
                videoSource = cache?.standaloneVideoFactory ?: source, cachedOriginal = cache,
                onVideoSource = { item, extension, fromCache ->
                    if (player.currentMediaItem?.mediaId == item.mediaId)
                        updateVideoInfo { it.copy(extension = extension ?: it.extension, fromCache = fromCache) }
                },
                onVideoPreparation = { item, phase, durationMs ->
                    session?.takeIf { it.player === player && player.currentMediaItem?.mediaId == item.mediaId }
                        ?.let { library -> library.setSessionExtras(Bundle(library.sessionExtras).apply {
                            putString(VIDEO_PREPARATION_MEDIA_ID_EXTRA, item.mediaId)
                            putString(VIDEO_PREPARATION_EXTRA, phase?.name)
                            durationMs?.let { putLong(VIDEO_SOURCE_DURATION_MS_EXTRA, it) }
                        }) }
                }))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                updateVideoInfo { it.copy(qualityHeight = videoSize.qualityHeight) }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                cache?.cacheCurrent(null)
                session?.takeIf { it.player === player }?.setSessionExtras(Bundle.EMPTY)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player.currentMediaItem?.asTrack()?.mediaType == "video") {
                    DebugLog.verbose(DebugEvent.VIDEO_PLAYBACK_STATE, status = playbackState)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player.currentMediaItem?.asTrack()?.mediaType == "video") {
                    logVideoFailure(DebugEvent.VIDEO_PLAYBACK_FAILED, error)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing.value = isPlaying
                if (isPlaying) cache?.cacheCurrent(player.cacheableUri(), retry = true,
                    video = player.currentMediaItem?.asTrack()?.mediaType == "video")
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)) {
                    session?.takeIf { it.player === player }?.let(callback::updateVideoAction)
                }
                if (player.playWhenReady && player.playbackState != Player.STATE_IDLE &&
                    (player.currentMediaItem?.asTrack()?.mediaType != "video" || player.playbackState == Player.STATE_READY)) {
                    cache?.cacheCurrent(player.cacheableUri(),
                        video = player.currentMediaItem?.asTrack()?.mediaType == "video")
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
                if (!wasCanceled && player.currentMediaItem?.asTrack()?.mediaType == "video")
                    logVideoFailure(DebugEvent.VIDEO_LOAD_FAILED, error)
            }
        })
        if (account != null) {
            persistence = PlaybackPersistence(player, app.sessions.playback, account, callback::playable)
        }
        return player
    }

    private fun Player.cacheableUri(): Uri? =
        if (currentManifest is androidx.media3.exoplayer.hls.HlsManifest) null else currentMediaItem?.localConfiguration?.uri

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistence?.save(synchronous = true)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        persistence?.close()
        persistence = null
        session?.run { player.release(); release() }
        audioCache?.close()
        audioCache = null
        (application as MusicApplication).audioLevels.clear()
        session = null
        super.onDestroy()
    }
}

private fun Account?.playbackIdentity() = this?.let { Triple(it.origin, it.user.id, it.session.token) }

internal fun Track.playbackMetadata(): MediaMetadata.Builder = MediaMetadata.Builder()
    .setTitle(displayTitle).setArtist(displayArtist).setAlbumTitle(album).setIsPlayable(true).setIsBrowsable(false)
    .setMediaType(if (mediaType == "video") MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)

@androidx.annotation.OptIn(UnstableApi::class)
fun Track.toMediaItem(api: ServerApi, artworkUri: Uri? = null): MediaItem = MediaItem.Builder()
    .setMediaId(key).setUri(api.url(requireNotNull(streamUrl) { "This file is not playable." }))
    .apply {
        if (mediaType == "image") {
            setMimeType(requireNotNull(photoMimeType(name)) { "Unsupported photo format." })
            setImageDurationMs(PHOTO_DURATION_MS)
        }
    }
    .setMediaMetadata(playbackMetadata().setArtworkUri(artworkUri)
        .setExtras(Bundle().apply { putString("track", ApiJson.encodeToString(this@toMediaItem)) }).build()).build()

fun MediaItem.asTrack(): Track? = mediaMetadata.extras?.getString("track")?.let {
    runCatching { ApiJson.decodeFromString<Track>(it) }.getOrNull()
}
