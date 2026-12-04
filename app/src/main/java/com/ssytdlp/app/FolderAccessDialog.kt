package com.ssytdlp.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FolderAccessEditor(model: MusicViewModel) {
    val target = model.folderAccessTarget ?: return
    val account by model.sessions.account.collectAsStateWithLifecycle()
    if (account?.let(::MetadataOwner) != MetadataOwner(target.account)) {
        LaunchedEffect(target) { model.closeFolderAccess() }
        return
    }
    key(target) {
        var name by remember { mutableStateOf(target.entry?.name.orEmpty()) }
        var isPrivate by remember { mutableStateOf(target.entry?.isPrivate == true) }
        var tertiaryOnly by remember { mutableStateOf(target.entry?.tertiaryOnly == true) }
        // PINs are not saved into instance state, preferences, or diagnostics.
        var pin by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        val needsPin = target.unlock || isPrivate && (target.entry?.isPrivate != true || pin.isNotEmpty())
        val valid = (!needsPin || isValidFolderPin(pin)) &&
            (target.unlock || isValidPlaylistTitle(name) && (!needsPin || pin == confirmation))
        AlertDialog(onDismissRequest = model::closeFolderAccess,
            title = { Text(if (target.unlock) "Unlock folder" else if (target.entry == null) "New folder" else "Folder access") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (target.unlock) Text(target.entry?.name.orEmpty()) else {
                        OutlinedTextField(name, { name = it.take(200) }, label = { Text("Folder name") },
                            singleLine = true, enabled = !model.busy, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(isPrivate, { isPrivate = it; pin = ""; confirmation = "" }, enabled = !model.busy,
                                modifier = Modifier.testTag("folder-pin-required"))
                            Text("Require folder PIN")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(tertiaryOnly, { tertiaryOnly = it }, enabled = !model.busy,
                                modifier = Modifier.testTag("folder-tertiary"))
                            Text("Tertiary Access Only")
                        }
                        if (tertiaryOnly) Text("The server must have a tertiary address configured. This folder and its " +
                            "descendants are hidden at other addresses, independently of the folder PIN. " +
                            "A valid LAN-first connection to the tertiary address can access them.")
                        Text("A folder PIN hides its contents for this session; it does not encrypt media. " +
                            "Private playlists are encrypted separately by the server.")
                        Text("Changing a PIN, its requirement, or tertiary access stops playback and clears the queue and local media cache.")
                    }
                    if (target.unlock || isPrivate) {
                        OutlinedTextField(pin, { pin = it.take(12) },
                            label = { Text(if (!target.unlock && target.entry?.isPrivate == true) "New PIN (optional)" else "PIN") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true, enabled = !model.busy, modifier = Modifier.fillMaxWidth())
                        Text("Use 6 to 12 digits. Five wrong attempts lock access for 15 minutes.")
                        if (!target.unlock && needsPin) OutlinedTextField(confirmation, { confirmation = it.take(12) },
                            label = { Text("Confirm PIN") }, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true, enabled = !model.busy, modifier = Modifier.fillMaxWidth())
                        if (!target.unlock && target.entry?.isPrivate == true) Text("Leave the new PIN blank to keep the current PIN.")
                    }
                    model.folderAccessError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = { model.saveFolderAccess(name, isPrivate, pin, tertiaryOnly) },
                    enabled = valid && !model.busy) { Text(if (target.unlock) "Unlock" else "Save folder") }
            },
            dismissButton = { TextButton(onClick = model::closeFolderAccess, enabled = !model.busy) { Text("Cancel") } })
    }
}
