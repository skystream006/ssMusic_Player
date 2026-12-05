package com.ssytdlp.app

import android.os.Bundle
import androidx.media3.common.VideoSize
import java.util.Locale

internal const val VIDEO_INFO_EXTRA = "videoPlaybackInfo"

data class VideoPlaybackInfo(
    val extension: String? = null,
    val qualityHeight: Int? = null,
    val fromCache: Boolean? = null
) {
    internal val label: String get() = listOf(
        extension?.uppercase(Locale.ROOT) ?: "Unknown format",
        qualityHeight?.let { "${it}p" } ?: "Unknown quality",
        when (fromCache) {
            true -> "Playing from local cache"
            false -> "Streaming from server"
            null -> "Checking playback source..."
        }
    ).joinToString(" | ")

    internal fun toBundle(mediaId: String) = Bundle().apply {
        putString("mediaId", mediaId)
        putString("extension", extension)
        qualityHeight?.let { putInt("qualityHeight", it) }
        fromCache?.let { putBoolean("fromCache", it) }
    }

    companion object {
        internal fun fromBundle(bundle: Bundle?, mediaId: String?): VideoPlaybackInfo? =
            bundle?.takeIf { mediaId != null && it.getString("mediaId") == mediaId }?.let {
                VideoPlaybackInfo(it.getString("extension"),
                    it.getInt("qualityHeight").takeIf { height -> height > 0 },
                    if (it.containsKey("fromCache")) it.getBoolean("fromCache") else null)
            }
    }
}

internal fun videoFileExtension(name: String): String? =
    name.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
        .takeIf { it in setOf("mp4", "m4v", "webm", "mov", "ogv", "mkv", "avi", "mpg", "mpeg", "m3u8", "ts") }

internal val VideoSize.qualityHeight: Int?
    get() = minOf(width, height).takeIf { it > 0 }
