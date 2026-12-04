package com.ssytdlp.app

import android.content.Context
import androidx.media3.common.Player
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.Library
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.privacy
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal fun Library.isPublicSelection(id: String?): Boolean {
    if (id == null) return true
    val playlist = playlists.find { it.id == id }
    if (playlist?.isPrivate == true || playlist?.tertiaryOnly == true ||
        jobs.any { (it.id == id || it.id == playlist?.jobId) && it.isPrivate }) return false
    val byId = entries.associateBy { it.id }
    var entry = byId[id] ?: return false
    val visited = mutableSetOf<String>()
    while (visited.add(entry.id)) {
        if (entry.isPrivate || entry.locked || entry.tertiaryOnly) return false
        val parent = entry.parentId ?: return true
        entry = byId[parent] ?: return false
    }
    return false
}

@Serializable
data class SavedPlayback(
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val position: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF
) {
    val hasPrivateCurrent: Boolean
        get() = queue.getOrNull(index.coerceIn(0, queue.lastIndex.coerceAtLeast(0)))?.let {
            it.privatePlayback || it.privacy().isPrivate
        } == true
}

class PlaybackStore(context: Context) {
    private val preferences = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    @Synchronized fun setAccount(account: Account?) {
        val owner = account?.playbackOwner()
        if (owner == null || preferences.getString("owner", null) != owner) {
            preferences.edit().clear().putString("owner", owner).apply()
        }
    }

    @Synchronized fun selectedLibrary(account: Account): String? =
        if (owns(account)) preferences.getString("selected_library", null) else null

    @Synchronized fun saveSelectedLibrary(account: Account, selectedId: String?) {
        if (owns(account)) preferences.edit().putString("selected_library", selectedId).apply()
    }

    @Synchronized fun playback(account: Account): SavedPlayback? {
        if (!owns(account)) return null
        val saved = preferences.getString("snapshot", null) ?: return null
        val snapshot = runCatching { ApiJson.decodeFromString<SavedPlayback>(saved) }.getOrElse {
            preferences.edit().remove("snapshot").apply()
            null
        }
        if (snapshot?.hasPrivateCurrent == true) {
            clearPlayback()
            return null
        }
        return snapshot
    }

    @Synchronized internal fun clearPlayback() {
        check(preferences.edit().remove("snapshot").commit()) { "Unable to clear saved playback." }
    }

    @Synchronized fun savePlayback(account: Account, snapshot: SavedPlayback, synchronous: Boolean = false) {
        if (!owns(account)) return
        if (snapshot.hasPrivateCurrent) {
            clearPlayback()
            return
        }
        val encoded = ApiJson.encodeToString(snapshot)
        if (!synchronous && preferences.getString("snapshot", null) == encoded) return
        val edit = preferences.edit().putString("snapshot", encoded)
        if (synchronous) edit.commit() else edit.apply()
    }

    private fun owns(account: Account) = preferences.getString("owner", null) == account.playbackOwner()
    private fun Account.playbackOwner() = ApiJson.encodeToString(listOf(origin, user.id))
}
