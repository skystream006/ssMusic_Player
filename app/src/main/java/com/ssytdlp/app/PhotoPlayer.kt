package com.ssytdlp.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ServerResource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhotoPlayer(state: PlaybackState, api: ServerApi?, account: Account?, cache: AudioCache?,
    controller: Player?, modifier: Modifier = Modifier) {
    val stream = state.track?.streamUrl
    key(api, account?.origin, account?.user?.id, account?.session, state.track?.key, stream, cache) {
        var image by remember { mutableStateOf<ImageBitmap?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val available = api != null && account != null && cache != null && stream != null
        var lease by remember { mutableStateOf<AudioCache.Handle?>(null) }
        DisposableEffect(resumed, attempt) {
            val handle = if (resumed && available) cache.acquire(account, api.playbackCalls(account)) else null
            lease = handle
            onDispose { handle?.close() }
        }
        LaunchedEffect(lease) {
            val handle = lease ?: return@LaunchedEffect
            error = null
            try {
                image = withContext(Dispatchers.IO) {
                    val url = ServerResource.resolve(requireNotNull(account).origin, requireNotNull(stream))
                    DataSourceInputStream(handle.factory.createDataSource(), DataSpec.Builder().setUri(url).build()).use { input ->
                        input.source().buffer().use { source ->
                            source.request(32 * 1024 * 1024L + 1)
                            if (source.buffer.size > 32 * 1024 * 1024) throw IOException("This photo exceeds the 32 MiB viewing limit.")
                            decodeArtworkBitmap(source.readByteArray(), maxBytes = 32 * 1024 * 1024)?.asImageBitmap()
                                ?: throw IOException("This photo could not be decoded or exceeds the photo memory limit.")
                        }
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: IOException) {
                DebugLog.event(DebugEvent.PLAYBACK_FAILURE, error = failure)
                error = failure.message ?: "This photo could not be displayed."
            } catch (failure: IllegalArgumentException) {
                DebugLog.event(DebugEvent.PLAYBACK_FAILURE, error = failure)
                error = "The server returned an invalid photo stream."
            }
        }
        // MediaController forwards video surfaces, but not ExoPlayer's ImageOutput callbacks.
        VideoPlayerSurface(null, state, modifier, controls = controller, image = image) {
            when {
                !available -> Text("Sign in to view this photo.", color = androidx.compose.ui.graphics.Color.White)
                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(requireNotNull(error), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { attempt++ }) { Text("Retry photo") }
                }
                image == null && resumed -> CircularProgressIndicator(Modifier.size(32.dp))
            }
        }
    }
}
