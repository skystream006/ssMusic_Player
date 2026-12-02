package com.ssytdlp.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackSort
import kotlin.math.roundToInt

@Composable
internal fun rememberQueuePage(state: PlaybackState, size: LibraryPageSize): MutableIntState {
    val playingPage = state.index.coerceAtLeast(0) / size.items + 1
    return rememberSaveable(playingPage, size) { mutableIntStateOf(playingPage) }
}

@Composable
internal fun QueueContent(state: PlaybackState, library: LibraryState, modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit, onMove: (Int, Int) -> Unit, onRemove: (Int) -> Unit,
    onRating: (Track) -> Unit = {}, artwork: @Composable (Track) -> ImageBitmap? = { null },
    onSort: ((TrackSort) -> Unit)? = null,
    onLongClick: ((Track, Int) -> Unit)? = null,
    page: MutableIntState = rememberQueuePage(state, library.pageSize),
    trackActions: @Composable (Track, Int) -> Unit = { _, _ -> }) {
    val pageSize = library.pageSize.items
    val totalPages = ((state.queue.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    val currentPage = page.intValue.coerceIn(1, totalPages)
    val playingIndex = state.index.takeIf { state.track != null && it in state.queue.indices }
    val nextIndex = when {
        playingIndex == null || state.shuffle || state.repeat == Player.REPEAT_MODE_ONE -> null
        playingIndex < state.queue.lastIndex -> playingIndex + 1
        state.repeat == Player.REPEAT_MODE_ALL && state.queue.size > 1 -> 0
        else -> null
    }
    val listState = key(currentPage, pageSize) {
        val pageStart = (currentPage - 1) * pageSize
        val initialIndex = if (state.index in pageStart until minOf(pageStart + pageSize, state.queue.size))
            state.index - pageStart else 0
        rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    }
    LaunchedEffect(totalPages) { page.intValue = page.intValue.coerceIn(1, totalPages) }
    Column(modifier) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface) {
            Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(
                lerp(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.primary, 0.12f),
                lerp(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.secondary, 0.18f),
                lerp(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.tertiary, 0.24f))))
                .testTag("playback-queue-header").heightIn(min = 56.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(24.dp))
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text("Playback queue", Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${state.queue.size} ${if (state.queue.size == 1) "song" else "songs"}",
                        style = MaterialTheme.typography.labelSmall)
                }
                if (onSort != null) TrackSortMenu("Sort queue",
                    enabled = state.connected && state.queue.size > 1, onSort = onSort)
            }
        }
        // Indices identify occurrences, not songs: a queue may contain the same song more than once.
        // A new queue snapshot cancels in-flight gestures rather than applying stale indices.
        key(state.queue, currentPage, pageSize) {
            val keys = remember(state.queue, currentPage, pageSize) {
                val start = (currentPage - 1) * pageSize
                (start until minOf(start + pageSize, state.queue.size)).map(Int::toString)
            }
            val reorder = rememberSongReorderState(listState, keys, state.connected) { source, target, after ->
                val from = source.toInt()
                val targetIndex = target.toInt()
                val to = targetIndex + (if (after) 1 else 0) - (if (from < targetIndex) 1 else 0)
                onMove(from, to)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().background(Color.Black.copy(alpha = 0.2f))
                .testTag("queue-tracks"), state = listState) {
                if (state.queue.isEmpty()) item {
                    Text("Your queue is empty.", Modifier.padding(16.dp))
                }
                items(reorder.keys, key = { it }) { key ->
                    val index = key.toInt()
                    val track = state.queue[index]
                    val active = index == playingIndex
                    val accent = MaterialTheme.colorScheme.tertiary
                    val shape = RoundedCornerShape(8.dp)
                    Box(Modifier.songReorderItem(reorder, key).testTag("queue-row-$index")) {
                        QueueSwipeToRemove(state.connected, { onRemove(index) }) {
                          Box(Modifier.padding(horizontal = 8.dp, vertical = 3.dp).clip(shape)
                            .background(if (reorder.isDragging(key)) MaterialTheme.colorScheme.surface
                                else accent.copy(alpha = if (active) 0.16f else 0.05f))
                            .border(1.dp, if (active) accent else MaterialTheme.colorScheme.outlineVariant, shape)
                            .drawBehind {
                                if (active) drawRect(accent, size = Size(3.dp.toPx(), size.height))
                            }) {
                            TrackRow(track.copy(rating = library.rating(track)), active = active,
                                enabled = state.connected, transcription = library.transcription(track),
                                queueLabel = when (index) {
                                    playingIndex -> "Now playing"
                                    nextIndex -> "Up next"
                                    else -> "Queue #${index + 1}"
                                },
                                artwork = { artwork(track.copy(artworkUrl = library.artworkUrl(track))) },
                                showCompactArtwork = true,
                                dragHandle = { SongDragHandle(reorder, key, track.displayTitle, enabled = state.connected) },
                                onRatingClick = { onRating(track) },
                                onLongClick = onLongClick?.let { { it(track, index) } }, onClick = { onSelect(index) }) {
                                trackActions(track, index)
                            }
                          }
                        }
                    }
                }
            }
        }
        if (totalPages > 1) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ToolButton(Icons.AutoMirrored.Rounded.ArrowBack, "Previous queue page", enabled = currentPage > 1) {
                page.intValue = currentPage - 1
            }
            Text("Page $currentPage / $totalPages", style = MaterialTheme.typography.labelLarge)
            ToolButton(Icons.AutoMirrored.Rounded.ArrowForward, "Next queue page", enabled = currentPage < totalPages) {
                page.intValue = currentPage + 1
            }
        }
    }
}

@Composable
private fun QueueSwipeToRemove(enabled: Boolean, onRemove: () -> Unit, content: @Composable () -> Unit) {
    val remove by rememberUpdatedState(onRemove)
    var distance by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 80.dp.toPx() }
    val offset by animateFloatAsState(distance, if (distance == 0f) spring() else snap(), label = "Queue swipe")
    Box(Modifier.fillMaxWidth().clipToBounds().then(if (!enabled) Modifier else Modifier.pointerInput(threshold) {
        try {
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragCancel = { distance = 0f },
                onDragEnd = {
                    val dismiss = distance <= -threshold
                    distance = 0f
                    if (dismiss) remove()
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    distance = (distance + amount).coerceIn(-size.width.toFloat(), 0f)
                })
        } finally {
            distance = 0f
        }
    })) {
        if (offset < 0f) Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.errorContainer)) {
            Icon(Icons.Rounded.DeleteOutline, null,
                Modifier.align(AbsoluteAlignment.CenterRight).padding(20.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer)
        }
        Box(Modifier.absoluteOffset { IntOffset(offset.roundToInt(), 0) }
            .background(if (offset == 0f) Color.Transparent else MaterialTheme.colorScheme.surface)) { content() }
    }
}
