package com.ssytdlp.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackPage
import com.ssytdlp.app.core.TrackSort
import com.ssytdlp.app.core.Transcription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp")
class SongListGesturesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val first = Track("job", "first.mp3", playlistId = "playlist")
    private val second = Track("job", "second.mp3", playlistId = "playlist")
    private val third = Track("job", "third.mp3", playlistId = "playlist")

    @Test fun queueLabelsFollowTheCurrentOccurrenceAndRespectShuffleAndRepeat() {
        val state = mutableStateOf(PlaybackState(connected = true, queue = listOf(first, second, first),
            track = first, index = 0))
        compose.setContent {
            MusicTheme {
                QueueContent(state.value, LibraryState(), onSelect = {},
                    onMove = { _, _ -> }, onRemove = {})
            }
        }
        fun labelInRow(index: Int, label: String) =
            compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("queue-row-$index"))).assertIsDisplayed()
        compose.onNodeWithText("Playback queue").assertIsDisplayed()
        compose.onNodeWithText("3 songs").assertIsDisplayed()
        labelInRow(0, "Now playing")
        labelInRow(1, "Up next")
        labelInRow(2, "Queue #3")
        compose.runOnIdle { state.value = state.value.copy(index = 2) }
        labelInRow(0, "Queue #1")
        labelInRow(2, "Now playing")
        compose.onNodeWithText("Up next").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(repeat = Player.REPEAT_MODE_ALL) }
        labelInRow(0, "Up next")
        compose.runOnIdle { state.value = state.value.copy(shuffle = true) }
        compose.onNodeWithText("Up next").assertDoesNotExist()
        labelInRow(2, "Now playing")
        compose.runOnIdle { state.value = state.value.copy(index = 0, shuffle = false, repeat = Player.REPEAT_MODE_ONE) }
        compose.onNodeWithText("Up next").assertDoesNotExist()
        labelInRow(1, "Queue #2")
        compose.runOnIdle { state.value = state.value.copy(track = null) }
        compose.onNodeWithText("Now playing").assertDoesNotExist()
        compose.onNodeWithText("Up next").assertDoesNotExist()
    }

    @Test fun queuePagesBrowseIndependentlyAndFollowPlaybackOnlyAcrossPageBoundaries() {
        val tracks = List(500) { first.copy(name = "$it.mp3") }
        val state = mutableStateOf(PlaybackState(connected = true, queue = tracks, index = 49,
            track = tracks[49], position = 12_345, playing = true))
        val selected = mutableListOf<Int>()
        compose.setContent {
            MusicTheme {
                QueueContent(state.value, LibraryState(), onSelect = { selected += it },
                    onMove = { _, _ -> error("Unexpected move") }, onRemove = { error("Unexpected removal") })
            }
        }
        compose.onNodeWithText("Page 1 / 10").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous queue page").assertIsNotEnabled()
        compose.onNodeWithTag("queue-row-49").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-50").assertDoesNotExist()
        compose.onNodeWithContentDescription("Next queue page").performClick()
        compose.onNodeWithText("Page 2 / 10").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-50").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(50), selected)
            assertEquals(49, state.value.index)
            assertEquals(12_345L, state.value.position)
            assertTrue(state.value.playing)
            assertEquals(tracks, state.value.queue)
            state.value = state.value.copy(index = 48, track = tracks[48])
        }
        compose.onNodeWithText("Page 2 / 10").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next queue page").performClick()
        compose.onNodeWithText("Page 3 / 10").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(index = 50, track = tracks[50]) }
        compose.onNodeWithText("Page 2 / 10").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-50").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(index = 499, track = tracks[499], shuffle = true) }
        compose.onNodeWithText("Page 10 / 10").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-499").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next queue page").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(index = 0, track = tracks[0]) }
        compose.onNodeWithText("Page 1 / 10").assertIsDisplayed()
    }

    @Test fun pagedQueueGesturesAndMenusUseAbsoluteOccurrenceIndices() {
        val tracks = List(103) { first.copy(name = "$it.mp3") }
        val removed = mutableListOf<Int>()
        val moves = mutableListOf<Pair<Int, Int>>()
        val actions = mutableListOf<Int>()
        compose.setContent {
            MusicTheme {
                QueueContent(PlaybackState(connected = true, queue = tracks, index = 100), LibraryState(),
                    onSelect = { error("Unexpected selection") },
                    onMove = { from, to -> moves += from to to }, onRemove = { removed += it }) { _, index ->
                    ToolButton(Icons.Rounded.MoreVert, "Actions for $index") { actions += index }
                }
            }
        }
        compose.onNodeWithText("Page 3 / 3").assertIsDisplayed()
        drag("100", "102")
        compose.onNodeWithContentDescription("Actions for 101").performClick()
        compose.onNodeWithTag("queue-row-102").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(listOf(100 to 102), moves)
            assertEquals(listOf(101), actions)
            assertEquals(listOf(102), removed)
        }
    }

    @Test fun queueBrowsingSurvivesRecreationAndClampsAfterRemovalsAndPageSizeChanges() {
        val restoration = StateRestorationTester(compose)
        val state = mutableStateOf(PlaybackState(connected = true, queue = List(101) { first.copy(name = "$it.mp3") }))
        val library = mutableStateOf(LibraryState())
        restoration.setContent {
            MusicTheme {
                QueueContent(state.value, library.value, onSelect = {}, onMove = { _, _ -> }, onRemove = {})
            }
        }
        repeat(2) { compose.onNodeWithContentDescription("Next queue page").performClick() }
        compose.onNodeWithText("Page 3 / 3").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Page 3 / 3").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-100").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(queue = state.value.queue.dropLast(1)) }
        compose.onNodeWithText("Page 2 / 2").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-50").assertIsDisplayed()
        compose.runOnIdle { library.value = library.value.withPageSize(LibraryPageSize.ITEMS_100) }
        compose.onNodeWithContentDescription("Next queue page").assertDoesNotExist()
        compose.onNodeWithTag("queue-row-0").assertIsDisplayed()
    }

    @Test fun queueSortMenuUsesLocalOrderAndKeepsSelectionAndRemovalIndicesAligned() {
        val queue = mutableStateOf(listOf(third, first, second))
        val connected = mutableStateOf(true)
        val sorts = mutableListOf<TrackSort>()
        val played = mutableListOf<Int>()
        val removed = mutableListOf<Int>()
        compose.setContent {
            MusicTheme {
                QueueContent(PlaybackState(connected = connected.value, queue = queue.value), LibraryState(),
                    onSelect = { played += it }, onMove = { _, _ -> error("Unexpected move") },
                    onRemove = { removed += it }, onSort = { sort ->
                        sorts += sort
                        queue.value = sort.indices(queue.value).map { queue.value[it] }
                    })
            }
        }
        compose.onNodeWithContentDescription("Sort queue").performClick()
        compose.onNodeWithText("Order number").assertDoesNotExist()
        compose.onNodeWithText("Name (A–Z)").performClick()
        compose.onNodeWithText("first").performClick()
        compose.onNodeWithTag("queue-row-2").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(listOf(first, second, third), queue.value)
            assertEquals(listOf(0), played)
            assertEquals(listOf(2), removed)
            assertEquals(listOf(TrackSort.NAME), sorts)
        }
        compose.onNodeWithContentDescription("Sort queue").performClick()
        compose.onNodeWithText("Rating (highest first)").performClick()
        compose.runOnIdle {
            assertEquals(listOf(TrackSort.NAME, TrackSort.RATING), sorts)
            connected.value = false
        }
        compose.onNodeWithContentDescription("Sort queue").assertIsNotEnabled()
        compose.runOnIdle { connected.value = true; queue.value = listOf(first) }
        compose.onNodeWithContentDescription("Sort queue").assertIsNotEnabled()
    }

    @Test fun playlistDragUsesServerKeysAndKeepsPlaybackIndicesInRawOrder() {
        val instrumental = first.copy(name = "[NoVocals]/first.mp3")
        val files = listOf(instrumental, first, second, third)
        val moves = mutableListOf<Triple<Track, Track, Boolean>>()
        val played = mutableListOf<Int>()
        compose.setContent {
            MusicTheme {
                LibraryContent(LibraryState(tracks = TrackPage(files = files, totalPages = 2), selectedId = "playlist"),
                    PlaybackState(connected = true), onPlay = { played += it }, onPage = {},
                    onReorder = { source, target, after -> moves += Triple(source, target, after) }) { _, _ -> }
            }
        }
        drag("first", "third")
        compose.runOnIdle {
            assertEquals(listOf(Triple(first, third, true)), moves)
            assertTrue(played.isEmpty())
        }
        compose.onNodeWithText("second").performClick()
        compose.runOnIdle { assertEquals(listOf(2), played) }
        drag("third", "first")
        compose.runOnIdle { assertEquals(Triple(third, first, false), moves.last()) }
    }

    @Test fun playlistDragDoesNotCrossNoVocalsHeaderAndSwipingDoesNotRemoveSongs() {
        val instrumental = third.copy(name = "[NoVocals]/instrumental.mp3")
        val files = listOf(first, second, instrumental)
        val moves = mutableListOf<Triple<Track, Track, Boolean>>()
        compose.setContent {
            MusicTheme {
                LibraryContent(LibraryState(tracks = TrackPage(files = files), selectedId = "playlist"),
                    PlaybackState(connected = true), onPlay = {}, onPage = {},
                    onReorder = { source, target, after -> moves += Triple(source, target, after) }) { _, _ -> }
            }
        }
        compose.onNodeWithContentDescription("Expand NoVocals").performClick()
        drag("second", "instrumental")
        compose.runOnIdle { assertTrue(moves.isEmpty()) }
        compose.onNodeWithText("first").performTouchInput { swipeLeft() }
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.onNodeWithText("second").assertIsDisplayed()
        compose.runOnIdle { assertTrue(moves.isEmpty()) }
    }

    @Test fun libraryDoesNotOfferReorderingOutsideAnUnfilteredPlaylist() {
        val library = mutableStateOf(LibraryState(tracks = TrackPage(files = listOf(first, second))))
        compose.setContent {
            MusicTheme {
                LibraryContent(library.value, PlaybackState(connected = true), onPlay = {}, onPage = {},
                    onReorder = { _, _, _ -> error("Unexpected reorder") }) { _, _ -> }
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder first").assertDoesNotExist()
        compose.runOnIdle { library.value = library.value.copy(selectedId = "playlist", search = "first") }
        compose.onNodeWithContentDescription("Drag to reorder first").assertDoesNotExist()
        compose.runOnIdle { library.value = library.value.copy(search = "", loading = true) }
        compose.onNodeWithContentDescription("Drag to reorder first").assertIsNotEnabled()
    }

    @Test fun queueDragMovesOnlyTheSelectedDuplicateOccurrenceAndDoesNotPlayOrRemove() {
        val moves = mutableListOf<Pair<Int, Int>>()
        val removed = mutableListOf<Int>()
        val played = mutableListOf<Int>()
        compose.setContent {
            MusicTheme {
                QueueContent(PlaybackState(connected = true, queue = listOf(first, second, first), index = 2),
                    LibraryState(), onSelect = { played += it }, onMove = { from, to -> moves += from to to },
                    onRemove = { removed += it })
            }
        }
        val from = compose.onAllNodesWithContentDescription("Drag to reorder first")[1]
        val to = compose.onAllNodesWithContentDescription("Drag to reorder first")[0]
        val distance = to.fetchSemanticsNode().boundsInRoot.center.y - from.fetchSemanticsNode().boundsInRoot.center.y
        from.performTouchInput {
            down(center)
            moveBy(Offset(0f, distance - height / 2f))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(2 to 0), moves)
            assertTrue(removed.isEmpty())
            assertTrue(played.isEmpty())
        }
    }

    @Test fun queueOnlyRemovesOnCompletedLeftSwipeAndUsesTheOccurrenceIndex() {
        val removed = mutableListOf<Int>()
        val queue = mutableStateOf(listOf(first, second, first))
        compose.setContent {
            MusicTheme {
                QueueContent(PlaybackState(connected = true, queue = queue.value), LibraryState(),
                    onSelect = { error("Swipe must not select") }, onMove = { _, _ -> error("Swipe must not reorder") },
                    onRemove = { index -> removed += index; queue.value = queue.value.filterIndexed { i, _ -> i != index } })
            }
        }
        compose.onNodeWithTag("queue-row-1").performTouchInput { swipeRight() }
        compose.onNodeWithTag("queue-row-1").performTouchInput {
            swipe(center, center - Offset(50f, 0f), 300)
        }
        compose.onNodeWithTag("queue-row-1").performTouchInput {
            down(centerRight - Offset(2f, 0f))
            moveBy(Offset(-width * 0.7f, 0f))
            cancel()
        }
        compose.runOnIdle { assertTrue(removed.isEmpty()) }
        compose.onNodeWithTag("queue-row-2").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(listOf(2), removed)
            assertEquals(listOf(first, second), queue.value)
        }
        compose.onNodeWithTag("queue-row-1").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("queue-row-0").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(listOf(2, 1, 0), removed)
            assertTrue(queue.value.isEmpty())
        }
    }

    @Test fun disconnectedQueueIgnoresReorderAndSwipe() {
        compose.setContent {
            MusicTheme {
                QueueContent(PlaybackState(queue = listOf(first, second)), LibraryState(), onSelect = {},
                    onMove = { _, _ -> error("Disconnected reorder") }, onRemove = { error("Disconnected removal") })
            }
        }
        compose.onNodeWithContentDescription("Drag to reorder first").assertIsNotEnabled()
        compose.onNodeWithTag("queue-row-0").performTouchInput { swipeLeft() }
        compose.onNodeWithText("first").assertIsDisplayed()
    }

    @Test fun narrowQueueKeepsSongTextAndFullSizeActionsWithTranscriptionStatus() {
        val track = first.copy(title = "A title that stays visible", transcription = Transcription(status = "transcribed"))
        compose.setContent {
            MusicTheme {
                Box(Modifier.width(280.dp)) {
                    QueueContent(PlaybackState(connected = true, queue = listOf(track, second)), LibraryState(),
                        onSelect = {}, onMove = { _, _ -> }, onRemove = {}) { _, _ ->
                        ToolButton(Icons.Rounded.MoreVert, "Song options") {}
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(track.title).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().getLineEnd(0) > 5)
        compose.onNodeWithContentDescription("Drag to reorder ${track.title}").assertWidthIsAtLeast(48.dp)
        val actionWidth = compose.onAllNodesWithContentDescription("Song options")[0]
            .fetchSemanticsNode().touchBoundsInRoot.width
        assertTrue(actionWidth >= with(compose.density) { 48.dp.toPx() })
    }

    private fun drag(source: String, target: String) {
        val from = compose.onNodeWithContentDescription("Drag to reorder $source")
        val to = compose.onNodeWithContentDescription("Drag to reorder $target")
        val distance = to.fetchSemanticsNode().boundsInRoot.center.y - from.fetchSemanticsNode().boundsInRoot.center.y
        from.performTouchInput {
            down(center)
            moveBy(Offset(0f, distance + if (distance > 0) height / 2f else -height / 2f))
            up()
        }
    }
}
