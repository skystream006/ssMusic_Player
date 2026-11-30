package com.ssytdlp.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ssytdlp.app.core.FolderPin

@Composable
internal fun ProtectedLibrarySettings(model: MusicViewModel, admin: Boolean) {
    var selectedAddress by remember { mutableStateOf<String?>(null) }
    var recovery by remember { mutableStateOf<FolderPin?>(null) }
    CollapsibleSettingsSection("Private library access", defaultExpanded = false) {
        Text("Private playlists are encrypted by the server and remain owner-only. " +
            "PIN folders must be unlocked on this phone; grants end when the app process closes. " +
            "Tertiary-only playlists require signing in at the tertiary address.")
        OutlinedButton(onClick = model::loadServerOrigins, enabled = !model.busy) { Text("Load server addresses") }
        model.serverOrigins?.let { origins ->
            listOf("Primary" to origins.primary, "Secondary" to origins.secondary, "Tertiary" to origins.tertiary)
                .forEach { (label, origin) ->
                    if (origin != null) {
                        Text("$label: $origin", style = MaterialTheme.typography.bodySmall)
                        if (origin != model.sessions.account.value?.origin) TextButton(
                            onClick = { selectedAddress = origin }, enabled = !model.busy) { Text("Use $label address") }
                    } else Text("$label: Not configured", style = MaterialTheme.typography.bodySmall)
                }
        }
        if (admin) {
            HorizontalDivider()
            Text("Forgotten folder PINs", style = MaterialTheme.typography.titleSmall)
            Text("Clearing a PIN does not decrypt media or remove nested locks or private playlist restrictions.")
            OutlinedButton(onClick = model::loadFolderPins, enabled = !model.busy) { Text("Load locked folders") }
            model.folderPins?.let { folders ->
                if (folders.isEmpty()) Text("No folder PINs are configured.")
                folders.forEach { folder ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${folder.ownerName}: ${folder.folderName}")
                        TextButton(onClick = { recovery = folder }, enabled = !model.busy) { Text("Clear folder PIN") }
                    }
                }
            }
        }
    }
    selectedAddress?.let { origin ->
        ConfirmDialog("Change server address?", "Sign out on this device and sign in again at $origin. " +
            "Your bearer token and folder grants will not be forwarded to the other address.",
            { selectedAddress = null }) { selectedAddress = null; model.useServerAddress(origin) }
    }
    recovery?.let { folder ->
        ConfirmDialog("Clear folder PIN?", "Remove the PIN for ${folder.ownerName}: ${folder.folderName}? " +
            "This cannot be undone. Playback, the queue, and local media cache will be cleared on this device.",
            { recovery = null }) { recovery = null; model.clearFolderPin(folder) }
    }
}
