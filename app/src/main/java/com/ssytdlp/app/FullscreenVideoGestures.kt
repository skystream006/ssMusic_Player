package com.ssytdlp.app

import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.FullscreenVideoGestures(
    player: Player?,
    state: PlaybackState,
    zoom: MutableState<VideoZoomState>
) {
    val context = LocalContext.current
    val view = LocalView.current
    val window = (view.parent as DialogWindowProvider).window
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val latestState by rememberUpdatedState(state)
    var feedback by remember { mutableStateOf<String?>(null) }
    DisposableEffect(window) {
        val original = window.attributes.screenBrightness
        onDispose { window.attributes = window.attributes.apply { screenBrightness = original } }
    }
    Box(Modifier.matchParentSize().pointerInput(player, window, audio, zoom) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = down.position
            val startPosition = player?.currentPosition ?: latestState.position
            val brightness = window.attributes.screenBrightness.takeIf { it >= 0f }
                ?: (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
            val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            var distance = Offset.Zero
            var axis: Boolean? = null
            var transformed = false
            var target: Long? = null
            try {
                do {
                    val event = awaitPointerEvent()
                    val pan = event.calculatePan()
                    val scale = event.calculateZoom()
                    if (event.changes.count { it.pressed } > 1 || zoom.value.scale > 1f || transformed) {
                        transformed = true
                        target = null
                        feedback = null
                        if (pan != Offset.Zero || scale != 1f) {
                            zoom.value = zoom.value.transform(scale, pan, event.calculateCentroid(),
                                IntSize(size.width, size.height))
                            event.changes.forEach { it.consume() }
                        }
                    } else {
                        distance += pan
                        if (axis == null && distance.getDistance() > viewConfiguration.touchSlop) {
                            axis = abs(distance.x) > abs(distance.y)
                        }
                        if (axis != null) {
                            event.changes.forEach { it.consume() }
                            if (axis == true) {
                                latestState.seekableEndMs?.let { end ->
                                    target = (startPosition + (distance.x / size.width * 120_000).toLong())
                                        .coerceIn(0L, end)
                                    feedback = "Seek ${timestamp(requireNotNull(target))}"
                                }
                            } else if (start.x < size.width / 2f) {
                                val value = (brightness - distance.y / size.height).coerceIn(0.01f, 1f)
                                window.attributes = window.attributes.apply { screenBrightness = value }
                                feedback = "Brightness ${(value * 100).roundToInt()}%"
                            } else if (audio.isVolumeFixed) {
                                feedback = "Volume is fixed on this device."
                            } else {
                                val value = (startVolume - distance.y / size.height * maxVolume)
                                    .roundToInt().coerceIn(0, maxVolume)
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
                                feedback = "Volume ${if (maxVolume > 0) value * 100 / maxVolume else 0}%"
                            }
                        }
                    }
                } while (event.changes.any { it.pressed })
                target?.let { position ->
                    latestState.seekableEndMs?.let { end -> player?.seekTo(position.coerceIn(0L, end)) }
                }
            } finally {
                feedback = null
            }
        }
    })
    feedback?.let {
        Text(it, Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.7f)).padding(12.dp),
            color = Color.White)
    }
}
