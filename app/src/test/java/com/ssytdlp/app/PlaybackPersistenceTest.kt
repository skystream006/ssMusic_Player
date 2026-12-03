package com.ssytdlp.app

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.Library
import com.ssytdlp.app.core.LibraryEntry
import com.ssytdlp.app.core.LibraryPlaylist
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackPage
import com.ssytdlp.app.core.TrackSort
import com.ssytdlp.app.core.User
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackPersistenceTest {
    private lateinit var context: Context
    private lateinit var store: PlaybackStore
    private lateinit var player: ExoPlayer
    private var persistence: PlaybackPersistence? = null
    private val account = Account("https://music.example", User(id = "listener"),
        Session("T".repeat(43), "2100-01-01T00:00:00Z"))
    private val api = ServerApi({ account }, {})
    private val first = Track(jobId = "job", name = "first.mp3", streamUrl = "/api/stream/first.mp3")
    private val second = Track(jobId = "job", name = "second.mp4", streamUrl = "/api/stream/second.mp4",
        mediaType = "video")

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().clear().commit()
        store = PlaybackStore(context).apply { setAccount(account) }
        player = ExoPlayer.Builder(context).build()
    }

    @After fun teardown() {
        persistence?.close()
        player.release()
    }

    @Test fun `restores the exact queue item and timestamp paused without requesting media`() {
        val saved = SavedPlayback(listOf(first, second, first), 2, 87_654, true, Player.REPEAT_MODE_ONE)
        store.savePlayback(account, saved)
        attach()

        assertEquals(saved.queue, (0 until player.mediaItemCount).map { player.getMediaItemAt(it).asTrack() })
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(87_654L, player.currentPosition)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertFalse(player.playWhenReady)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
    }

    @Test fun `full 500 song selection advances across pages shuffles globally and restores paused`() {
        val tracks = (0 until 500).map {
            first.copy(name = "$it.mp3", title = it.toString().padStart(3, '0'), streamUrl = "/api/stream/$it.mp3")
        }
        val library = LibraryState(selectedId = "playlist")
            .withAllTracks(TrackPage(files = tracks)).copy(page = 7, sort = TrackSort.NAME)
        attach()
        assertEquals(50, library.orderedTracks.size)
        assertTrue(player.setPlaybackQueue(library.orderedSelection, library.pageOffset + 49, api))
        assertEquals(500, player.mediaItemCount)
        assertEquals(tracks[349], player.currentMediaItem!!.asTrack())
        player.seekToNextMediaItem()
        assertEquals(tracks[350], player.currentMediaItem!!.asTrack())

        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder((499 downTo 0).toList().toIntArray(), 0L))
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        val visited = mutableSetOf<Int>()
        repeat(500) {
            visited += player.currentMediaItemIndex
            player.seekToNextMediaItem()
        }
        assertEquals((0 until 500).toSet(), visited)
        player.seekTo(499, 87_654)
        flushEvents()
        persistence!!.close()
        persistence = null
        player.release()

        store = PlaybackStore(context).apply { setAccount(account) }
        player = ExoPlayer.Builder(context).build()
        attach()
        assertEquals(tracks, store.playback(account)!!.queue)
        assertEquals(500, player.mediaItemCount)
        assertEquals(499, player.currentMediaItemIndex)
        assertEquals(87_654L, player.currentPosition)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertFalse(player.playWhenReady)
    }

    @Test fun `starting an off-page duplicate preserves its occurrence after filtering unplayable files`() {
        val tracks = List(101) { first }.toMutableList().apply {
            this[1] = second.copy(isPlayable = false)
            this[2] = second.copy(streamUrl = null)
        }
        assertTrue(player.setPlaybackQueue(tracks, 100, api))
        assertEquals(99, player.mediaItemCount)
        assertEquals(98, player.currentMediaItemIndex)
        assertFalse(player.setPlaybackQueue(tracks, 1, api))
        assertFalse(player.setPlaybackQueue(tracks, -1, api))
        assertFalse(player.setPlaybackQueue(tracks, 101, api))
        assertEquals(98, player.currentMediaItemIndex)
        assertEquals(99, player.mediaItemCount)
    }

    @Test fun `regular playback excludes NoVocals across pages and preserves the selected duplicate`() {
        val instrumental = first.copy(name = "[NoVocals]/first.mp3")
        val tracks = List(105) { first }.toMutableList().apply {
            this[0] = instrumental
            this[49] = instrumental.copy(name = "[novocals]/other.mp3")
            this[50] = second
            this[51] = second.copy(isPlayable = false)
            this[52] = first.copy(streamUrl = null)
            this[104] = instrumental
        }.toList()
        val library = LibraryState().withAllTracks(TrackPage(files = tracks)).copy(page = 3)
        val expected = tracks.filter { it.isPlayable && it.streamUrl != null &&
            !it.name.startsWith("[NoVocals]/", ignoreCase = true) }
        attach()

        assertTrue(player.setPlaybackQueue(library.orderedSelection, library.pageOffset + 3, api))
        assertTrue(player.matchesQueue(expected))
        assertEquals(99, player.currentMediaItemIndex)
        assertEquals(first, player.currentMediaItem!!.asTrack())
        flushEvents()
        assertEquals(expected, store.playback(account)!!.queue)
        assertEquals(tracks, library.tracks.files)
        assertEquals(105, library.tracks.total)

        assertTrue(player.setPlaybackQueue(tracks, 48, api))
        player.seekToNextMediaItem()
        assertEquals(second, player.currentMediaItem!!.asTrack())
        player.seekToPreviousMediaItem()
        assertEquals(first, player.currentMediaItem!!.asTrack())
    }

    @Test fun `NoVocals selection includes the full queue and regular selection switches back`() {
        val instrumental = first.copy(name = "[novocals]/first.mp3")
        val tracks = listOf(instrumental, first, second.copy(isPlayable = false), second, instrumental)
        val playable = listOf(instrumental, first, second, instrumental)

        assertTrue(player.setPlaybackQueue(tracks, 4, api))
        assertTrue(player.matchesQueue(playable))
        assertEquals(3, player.currentMediaItemIndex)
        assertTrue(player.setPlaybackQueue(tracks, 1, api))
        assertTrue(player.matchesQueue(listOf(first, second)))
        assertEquals(0, player.currentMediaItemIndex)
        assertTrue(player.setPlaybackQueue(tracks, 0, api))
        assertTrue(player.matchesQueue(playable))
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test fun `NoVocals-only selections and explicitly appended companions remain playable`() {
        val instrumental = first.copy(name = "[NoVocals]/first.mp3")
        assertTrue(player.setPlaybackQueue(listOf(instrumental), 0, api))
        assertTrue(player.matchesQueue(listOf(instrumental)))
        assertTrue(player.setPlaybackQueue(listOf(first), 0, api))
        player.addMediaItem(instrumental.toMediaItem(api))
        assertTrue(player.matchesQueue(listOf(first, instrumental)))
        player.seekToNextMediaItem()
        assertEquals(instrumental, player.currentMediaItem!!.asTrack())
    }

    @Test fun `play next inserts after the playing duplicate preserves playback and persists explicit order`() {
        attach()
        val queue = listOf(first, second, first, second)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 2, 42_000)
        player.playWhenReady = true
        player.shuffleModeEnabled = true
        val next = first.copy(name = "[NoVocals]/first.mp3")

        assertTrue(player.insertNext(next, api))
        flushEvents()

        val expected = listOf(first, second, first, next, second)
        assertTrue(player.matchesQueue(expected))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(expected, store.playback(account)!!.queue)
        player.seekToNextMediaItem()
        assertEquals(next, player.currentMediaItem!!.asTrack())
    }

    @Test fun `play next supports empty queues the last item and repeated additions without starting playback`() {
        assertTrue(player.insertNext(first, api))
        assertTrue(player.matchesQueue(listOf(first)))
        assertFalse(player.playWhenReady)
        assertTrue(player.insertNext(second, api))
        assertTrue(player.insertNext(first, api))
        assertTrue(player.matchesQueue(listOf(first, first, second)))
        player.seekTo(2, 12_345)
        assertTrue(player.insertNext(second, api))
        assertTrue(player.matchesQueue(listOf(first, first, second, second)))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(12_345L, player.currentPosition)
        assertFalse(player.playWhenReady)
    }

    @Test fun `play next rejects unplayable tracks without changing queue position or shuffle`() {
        player.setMediaItems(listOf(first.toMediaItem(api)), 0, 12_345)
        player.shuffleModeEnabled = true
        assertFalse(player.insertNext(second.copy(isPlayable = false), api))
        assertFalse(player.insertNext(second.copy(streamUrl = null), api))
        assertTrue(player.matchesQueue(listOf(first)))
        assertEquals(12_345L, player.currentPosition)
        assertTrue(player.shuffleModeEnabled)
    }

    @Test fun `seek queue edits transitions and playback modes are saved by player events`() {
        attach()
        player.setMediaItems(listOf(first, second).map { it.toMediaItem(api) }, 1, 32_100)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        flushEvents()
        assertEquals(SavedPlayback(listOf(first, second), 1, 32_100, true, Player.REPEAT_MODE_ALL),
            store.playback(account))

        player.seekTo(45_678)
        player.addMediaItem(first.toMediaItem(api))
        player.moveMediaItem(2, 0)
        player.removeMediaItem(1)
        flushEvents()
        assertEquals(SavedPlayback(listOf(first, second), 1, 45_678, true, Player.REPEAT_MODE_ALL),
            store.playback(account))

        player.seekTo(0, 12_345)
        flushEvents()
        assertEquals(0, store.playback(account)!!.index)
        assertEquals(12_345L, store.playback(account)!!.position)
    }

    @Test fun `shutdown checkpoints before release and survives a new player`() {
        attach()
        player.setMediaItems(listOf(first, second).map { it.toMediaItem(api) }, 1, 76_543)
        persistence!!.close()
        persistence = null
        player.release()

        store = PlaybackStore(context).apply { setAccount(account) }
        player = ExoPlayer.Builder(context).build()
        attach()
        assertEquals(second, player.currentMediaItem!!.asTrack())
        assertEquals(76_543L, player.currentPosition)
        assertFalse(player.playWhenReady)
    }

    @Test fun `moving a playing duplicate preserves its position and rejects stale queue snapshots`() {
        attach()
        val queue = listOf(first, second, first)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 2, 42_000)
        player.playWhenReady = true
        player.shuffleModeEnabled = true
        assertTrue(player.matchesQueue(queue))

        assertTrue(player.moveQueueItem(2, 0, queue))
        flushEvents()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(listOf(first, first, second), store.playback(account)!!.queue)
        assertFalse(player.matchesQueue(queue))
        assertTrue(player.matchesQueue(listOf(first, first, second)))
    }

    @Test fun `queue sorts preserve the playing duplicate position modes and persisted order without loading media`() {
        attach()
        val a = first.copy(title = "Alpha", rating = 5)
        val z = second.copy(title = "Zulu", rating = 1)
        val queue = listOf(z, a, z, a)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 2, 42_000)
        player.playWhenReady = true
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL

        assertTrue(player.sortQueue(TrackSort.NAME, queue) { it.rating })
        flushEvents()
        val alphabetical = listOf(a, a, z, z)
        assertTrue(player.matchesQueue(alphabetical))
        assertEquals(3, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertFalse(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(SavedPlayback(alphabetical, 3, 42_000, repeat = Player.REPEAT_MODE_ALL),
            store.playback(account))

        player.pause()
        val library = LibraryState(ratings = mapOf(a.key to 0, z.key to 5))
        assertTrue(player.sortQueue(TrackSort.RATING, alphabetical, library::rating))
        flushEvents()
        val rated = listOf(z, z, a, a)
        assertTrue(player.matchesQueue(rated))
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertFalse(player.playWhenReady)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(rated, store.playback(account)!!.queue)
        player.seekToNextMediaItem()
        assertEquals(a, player.currentMediaItem!!.asTrack())
        assertEquals(listOf(z, a, z, a), queue)
    }

    @Test fun `queue sorting rejects stale snapshots and default order but explicit sorting disables shuffle`() {
        val queue = listOf(first, second)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 1, 42_000)
        player.shuffleModeEnabled = true
        assertFalse(player.sortQueue(TrackSort.NAME, queue.reversed()) { it.rating })
        assertFalse(player.sortQueue(TrackSort.ORDER, queue) { it.rating })
        assertTrue(player.shuffleModeEnabled)
        assertTrue(player.matchesQueue(queue))
        assertTrue(player.sortQueue(TrackSort.NAME, queue) { it.rating })
        assertFalse(player.shuffleModeEnabled)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        player.clearMediaItems()
        assertFalse(player.sortQueue(TrackSort.RATING, emptyList()) { it.rating })
        player.setMediaItem(first.toMediaItem(api))
        assertFalse(player.sortQueue(TrackSort.NAME, listOf(first)) { it.rating })
    }

    @Test fun `moving a song in a new queue makes playback follow the displayed order`() {
        attach()
        player.setMediaItems(listOf(second.toMediaItem(api)))
        player.shuffleModeEnabled = true
        val third = first.copy(name = "third.mp3", streamUrl = "/api/stream/third.mp3")
        val fourth = first.copy(name = "fourth.mp3", streamUrl = "/api/stream/fourth.mp3")
        val playlist = listOf(first, second, third, fourth)
        player.setMediaItems(playlist.map { it.toMediaItem(api) }, 0, 42_000)
        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(0, 2, 1, 3), 0L))
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.playWhenReady = true

        assertTrue(player.moveQueueItem(3, 1, playlist))
        flushEvents()
        val reordered = listOf(first, fourth, second, third)
        assertTrue(player.matchesQueue(reordered))
        assertEquals(first, player.currentMediaItem!!.asTrack())
        assertEquals(42_000L, player.currentPosition)
        assertTrue(player.playWhenReady)
        for (index in 1..3) {
            assertEquals(index, player.currentTimeline.getNextWindowIndex(
                player.currentMediaItemIndex, player.repeatMode, player.shuffleModeEnabled))
            player.seekToNextMediaItem()
            assertEquals(reordered[index], player.currentMediaItem!!.asTrack())
        }
        player.seekToPreviousMediaItem()
        assertEquals(second, player.currentMediaItem!!.asTrack())
        assertFalse(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        flushEvents()
        assertEquals(reordered, store.playback(account)!!.queue)
        assertFalse(store.playback(account)!!.shuffle)
    }

    @Test fun `moving an upcoming song down changes next track without changing the source playlist`() {
        val third = first.copy(name = "third.mp3", streamUrl = "/api/stream/third.mp3")
        val playlist = listOf(first, second, third)
        player.setMediaItems(playlist.map { it.toMediaItem(api) }, 0, 42_000)

        assertTrue(player.moveQueueItem(1, 2, playlist))
        assertEquals(listOf(first, second, third), playlist)
        assertTrue(player.matchesQueue(listOf(first, third, second)))
        assertEquals(42_000L, player.currentPosition)
        player.seekToNextMediaItem()
        assertEquals(third, player.currentMediaItem!!.asTrack())
        player.seekToNextMediaItem()
        assertEquals(second, player.currentMediaItem!!.asTrack())
    }

    @Test fun `queue moves keep the selected duplicate and position without resuming playback`() {
        attach()
        val queue = listOf(first, second, first)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 2, 42_000)
        player.repeatMode = Player.REPEAT_MODE_ONE

        assertTrue(player.moveQueueItem(2, 0, queue))
        flushEvents()
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertFalse(player.playWhenReady)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
        assertEquals(SavedPlayback(listOf(first, first, second), 0, 42_000,
            repeat = Player.REPEAT_MODE_ONE), store.playback(account))
    }

    @Test fun `stale invalid and unchanged queue moves leave playback and shuffle alone`() {
        val queue = listOf(first, second, first)
        player.setMediaItems(queue.map { it.toMediaItem(api) }, 2, 42_000)
        player.shuffleModeEnabled = true

        assertFalse(player.moveQueueItem(2, 0, listOf(first, first, second)))
        assertFalse(player.moveQueueItem(-1, 0, queue))
        assertFalse(player.moveQueueItem(0, queue.size, queue))
        assertFalse(player.moveQueueItem(2, 2, queue))
        assertTrue(player.matchesQueue(queue))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(42_000L, player.currentPosition)
        assertTrue(player.shuffleModeEnabled)
    }

    @Test fun `reconnection never replaces or rewinds a live queue`() {
        store.savePlayback(account, SavedPlayback(listOf(first), position = 10_000))
        player.setMediaItems(listOf(second.toMediaItem(api)), 0, 55_555)
        player.playWhenReady = true
        attach()
        assertEquals(second, player.currentMediaItem!!.asTrack())
        assertEquals(55_555L, player.currentPosition)
        assertTrue(player.playWhenReady)
    }

    @Test fun `private playlist playback clears checkpoints and shutdown without changing live media`() {
        store.savePlayback(account, SavedPlayback(listOf(first), position = 10_000))
        attach()
        val library = Library(entries = listOf(LibraryEntry("mix", "playlist", isPrivate = true)),
            playlists = listOf(LibraryPlaylist("mix", isPrivate = true)))
        val privateTrack = second.withPlaybackPrivacy(library, "mix")
        player.setMediaItems(listOf(first, privateTrack).map { it.toMediaItem(api) }, 1, 55_555)
        player.playWhenReady = true
        flushEvents()
        persistence!!.save()
        persistence!!.close()
        persistence = null

        assertNull(PlaybackStore(context).apply { setAccount(account) }.playback(account))
        assertEquals(privateTrack, player.currentMediaItem!!.asTrack())
        assertEquals(55_555L, player.currentPosition)
        assertTrue(player.playWhenReady)

        player.release()
        player = ExoPlayer.Builder(context).build()
        attach()
        assertEquals(0, player.mediaItemCount)
        assertFalse(player.playWhenReady)
    }

    @Test fun `private queued occurrence keeps its provenance across public restoration and clears when selected`() {
        val library = Library(playlists = listOf(LibraryPlaylist("mix", isPrivate = true)))
        val privateTrack = first.withPlaybackPrivacy(library, "mix")
        attach()
        player.setMediaItems(listOf(first, privateTrack).map { it.toMediaItem(api) }, 0, 12_345)
        flushEvents()
        persistence!!.close()
        persistence = null
        player.release()
        player = ExoPlayer.Builder(context).build()
        attach()
        assertEquals(first, player.currentMediaItem!!.asTrack())
        assertEquals(12_345L, player.currentPosition)

        player.seekTo(1, 42_000)
        flushEvents()
        assertNull(store.playback(account))

        player.seekTo(0, 20_000)
        flushEvents()
        assertEquals(20_000L, store.playback(account)!!.position)
        assertEquals(0, store.playback(account)!!.index)
    }

    @Test fun `private playlist provenance survives instrumental selection and file replacement`() {
        val instrumental = first.copy(name = "[NoVocals]/first.mp3")
        val library = Library(playlists = listOf(LibraryPlaylist("mix", isPrivate = true)))
        val privateTrack = first.copy(noVocalsVersion = instrumental).withPlaybackPrivacy(library, "mix")
        assertFalse(privateTrack.isPrivate)
        assertTrue(privateTrack.noVocalsVersion!!.privatePlayback)
        attach()
        player.setMediaItem(privateTrack.toMediaItem(api))
        player.replaceSongFile(first.copy(streamUrl = "/api/stream/first.mp3?v=2",
            noVocalsVersion = instrumental), api)
        flushEvents()
        assertTrue(player.currentMediaItem!!.asTrack()!!.privatePlayback)
        assertTrue(player.currentMediaItem!!.asTrack()!!.noVocalsVersion!!.privatePlayback)
        assertNull(store.playback(account))
    }

    @Test fun `unplayable and foreign resources are skipped while retaining the selected item position`() {
        val foreign = first.copy(streamUrl = "https://other.example/api/stream/first.mp3")
        store.savePlayback(account, SavedPlayback(listOf(first.copy(streamUrl = null), foreign, second),
            2, 9_876))
        attach()
        assertEquals(listOf(second), store.playback(account)!!.queue)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(9_876L, player.currentPosition)
    }

    @Test fun `invalid current item falls forward without applying its timestamp to another track`() {
        store.savePlayback(account, SavedPlayback(listOf(first.copy(isPlayable = false), second), 0, 9_876))
        attach()
        assertEquals(second, player.currentMediaItem!!.asTrack())
        assertEquals(0L, player.currentPosition)
    }

    @Test fun `invalid indices positions and repeat modes are normalized`() {
        store.savePlayback(account, SavedPlayback(listOf(first, second), 100, -1, repeat = 99))
        attach()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(0L, player.currentPosition)
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
    }

    @Test fun `empty and wholly invalid queues remain empty`() {
        store.savePlayback(account, SavedPlayback(listOf(first.copy(streamUrl = null)), 100, 9_876))
        attach()
        assertEquals(0, player.mediaItemCount)
        assertTrue(store.playback(account)!!.queue.isEmpty())
    }

    @Test fun `removing all media persists an empty queue`() {
        store.savePlayback(account, SavedPlayback(listOf(first), position = 9_876))
        attach()
        player.clearMediaItems()
        flushEvents()
        assertTrue(store.playback(account)!!.queue.isEmpty())
    }

    @Test fun `sign out prevents late checkpoints from restoring private playback`() {
        store.savePlayback(account, SavedPlayback(listOf(first), position = 9_876))
        attach()
        store.setAccount(null)
        persistence!!.save(synchronous = true)
        player.clearMediaItems()
        flushEvents()
        store.setAccount(account)
        assertNull(store.playback(account))
    }

    @Test fun `pause and shutdown save position without waiting for the coarse checkpoint`() {
        assertTrue(PLAYBACK_CHECKPOINT_INTERVAL_MS >= 30_000L)
        attach()
        player.setMediaItems(listOf(first.toMediaItem(api)), 0, 15_000)
        player.playWhenReady = true
        flushEvents()
        player.seekTo(17_500)
        player.pause()
        flushEvents()
        assertEquals(17_500L, store.playback(account)!!.position)
        persistence!!.close()
        persistence = null
        assertEquals(17_500L, PlaybackStore(context).apply { setAccount(account) }.playback(account)!!.position)
    }

    @Test fun `replacement refreshes every queued copy and persistence without resuming paused playback`() {
        attach()
        player.setMediaItems(listOf(first, second, first).map { it.toMediaItem(api) }, 2, 12_345)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        val replacement = first.copy(title = "Replacement", streamUrl = "/api/stream/first.mp3?v=2")
        player.replaceSongFile(replacement, api)
        flushEvents()
        assertEquals(listOf(replacement, second, replacement),
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).asTrack() })
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(0L, player.currentPosition)
        assertFalse(player.playWhenReady)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertEquals(api.url(replacement.streamUrl!!), player.currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(listOf(replacement, second, replacement), store.playback(account)!!.queue)
    }

    @Test fun `replacing another song preserves current position and playback intent`() {
        player.setMediaItems(listOf(first, second).map { it.toMediaItem(api) }, 1, 12_345)
        player.playWhenReady = true
        player.replaceSongFile(first.copy(streamUrl = "/api/stream/first.mp3?v=2"), api)
        assertEquals(second, player.currentMediaItem!!.asTrack())
        assertEquals(12_345L, player.currentPosition)
        assertTrue(player.playWhenReady)
    }

    @Test fun `replacement keeps the selected duplicate with repeat one enabled`() {
        player.setMediaItems(listOf(second, first, first).map { it.toMediaItem(api) }, 2, 12_345)
        player.repeatMode = Player.REPEAT_MODE_ONE
        val replacement = first.copy(streamUrl = "/api/stream/first.mp3?v=2")
        player.replaceSongFile(replacement, api)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(replacement, player.currentMediaItem!!.asTrack())
        assertEquals(0L, player.currentPosition)
        assertFalse(player.playWhenReady)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
    }

    @Test fun `replacing current audio preserves play intent and refreshing nested karaoke does not rewind`() {
        val instrumental = first.copy(name = "[NoVocals]/first.mp3", streamUrl = "/api/stream/karaoke?v=1")
        player.setMediaItems(listOf(first.copy(noVocalsVersion = instrumental).toMediaItem(api)), 0, 12_345)
        player.playWhenReady = true
        val karaoke = instrumental.copy(streamUrl = "/api/stream/karaoke?v=2")
        player.replaceSongFile(karaoke, api)
        assertEquals(karaoke, player.currentMediaItem!!.asTrack()!!.noVocalsVersion)
        assertEquals(12_345L, player.currentPosition)
        player.replaceSongFile(first.copy(streamUrl = "/api/stream/first.mp3?v=2"), api)
        assertEquals(0L, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertEquals(karaoke, player.currentMediaItem!!.asTrack()!!.noVocalsVersion)
    }

    private fun attach() {
        persistence = PlaybackPersistence(player, store, account) { it.toMediaItem(api) }
    }

    private fun flushEvents() { shadowOf(Looper.getMainLooper()).idle() }
}
