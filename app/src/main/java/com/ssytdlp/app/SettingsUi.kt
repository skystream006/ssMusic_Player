@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.ssytdlp.app

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

@Composable
fun SettingsScreen(model: MusicViewModel, download: (String, String) -> Unit, onJobs: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentAccount by model.sessions.account.collectAsStateWithLifecycle()
    val offlineCacheSize by model.sessions.offlineCacheSize.collectAsStateWithLifecycle()
    val cacheVideos by model.sessions.cacheVideos.collectAsStateWithLifecycle()
    val lanPlayback by model.sessions.lanPlayback.collectAsStateWithLifecycle()
    val account = currentAccount ?: return
    val offlineCacheUsed by produceState<Long?>(null, lifecycle, account.origin, account.user.id, offlineCacheSize) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = try { model.sessions.audioCache.usedBytes() } catch (_: IOException) { null }
                delay(1_000)
            }
        }
    }
    val showJobsAndBackup = !account.user.isShared
    var logout by remember { mutableStateOf(false) }
    var schedule by remember { mutableStateOf(false) }
    var backupFormat by rememberSaveable { mutableStateOf("android") }
    var destination by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(lifecycle, account.origin, account.user.id, account.session) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            DebugLog.verbose(DebugEvent.SETTINGS_SCREEN_RESUMED)
            try {
                model.refreshSettings()
                while (true) {
                    delay(60_000)
                    model.refreshSettings(refreshDetails = false)
                }
            } finally {
                DebugLog.verbose(DebugEvent.SETTINGS_SCREEN_PAUSED)
            }
        }
    }
    val backupRunning = model.backup?.get("running")?.jsonPrimitive?.booleanOrNull == true
    LaunchedEffect(lifecycle, account.origin, account.user.id, account.session, showJobsAndBackup, backupRunning) {
        if (!showJobsAndBackup || !backupRunning) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(5_000)
                model.pollBackup()
            }
        }
    }
    SettingsLayout(primary = {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        UpdateSettings()
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(account.user.name, style = MaterialTheme.typography.titleMedium)
                Text(account.origin, style = MaterialTheme.typography.bodyMedium)
            }
            Text("Session expires ${account.session.expiresAt.substringBefore('T')}", Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
        }
        HorizontalDivider()
        CollapsibleSettingsSection("Appearance", defaultExpanded = false) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Blue Wave", "Server theme").forEachIndexed { index, label ->
                    SegmentedButton(selected = model.waveAppearance == (index == 0), onClick = { model.chooseWaveAppearance(index == 0) },
                        shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
                }
            }
            if (!model.waveAppearance) {
                val theme = model.preferences.effectiveTheme
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("midnight" to 0xFF5F7FF0, "royal-purple" to 0xFF7139C6,
                        "gold" to 0xFFA77A0A, "green" to 0xFF227452, "pink" to 0xFFBF3D78, "black" to 0xFF202124).forEach { (id, color) ->
                        Box(Modifier.size(48.dp).semantics { contentDescription = "$id theme"; selected = theme == id }
                            .clickable(enabled = !model.busy) { model.setTheme(theme = id) }.padding(6.dp)
                            .border(if (theme == id) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            .padding(5.dp).background(Color(color), CircleShape))
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Dark appearance", Modifier.weight(1f))
                    Switch(model.preferences.isDarkAppearance,
                        { model.setTheme(mode = if (it) "dark" else "light") }, enabled = !model.busy)
                }
            }
            SkinSetting(model.skinsEnabled, model.skin, model::chooseSkin, model::chooseSkins)
            EdgeLightingSetting(model.edgeLightingEnabled, model.edgeLightingStyle,
                model::chooseEdgeLightingStyle, model::chooseEdgeLighting)
        }
    }, secondary = {
        if (showJobsAndBackup) {
            HorizontalDivider()
            CollapsibleSettingsSection("Library backup", defaultExpanded = false) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("Android", "iTunes").forEachIndexed { index, label -> SegmentedButton(selected = backupFormat == if (index == 0) "android" else "itunes",
                        onClick = { backupFormat = if (index == 0) "android" else "itunes" }, shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) } }
                }
                if (backupFormat == "itunes") OutlinedTextField(destination, { destination = it }, label = { Text("iTunes extraction folder") }, modifier = Modifier.fillMaxWidth())
                val backup = model.backup
                val running = backup?.get("running")?.jsonPrimitive?.booleanOrNull == true
                if (running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    val progress = backup?.get("progress") as? JsonObject
                    Text("${progress?.get("stage")?.jsonPrimitive?.content ?: "Preparing"}: ${progress?.get("processedSongs")?.jsonPrimitive?.content ?: "0"} / ${progress?.get("totalSongs")?.jsonPrimitive?.content ?: "?"}")
                }
                val latest = backup?.get("latest") as? JsonObject
                if (latest != null) Text("Latest: ${latest["createdAt"]?.jsonPrimitive?.content?.substringBefore('T')}  /  ${latest["songCount"]?.jsonPrimitive?.content} songs")
                (backup?.get("error") as? JsonPrimitive)?.contentOrNull?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { model.startBackup(backupFormat, destination) }, enabled = !model.busy && !running && (backupFormat == "android" || destination.isNotBlank())) {
                        Icon(Icons.Rounded.Backup, null); Spacer(Modifier.width(8.dp)); Text("Back up")
                    }
                    ToolButton(Icons.Rounded.Download, "Save latest backup", enabled = latest != null && !model.busy) {
                        download("/api/library/export?source=latest", "ssMusic-${latest?.get("format")?.jsonPrimitive?.content ?: "android"}.zip")
                    }
                    ToolButton(Icons.Rounded.Schedule, "Backup schedule", enabled = !model.busy) { schedule = true }
                }
                backup?.get("nextRunAt")?.jsonPrimitive?.contentOrNull?.let { Text("Next backup: $it", style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
        }
        DeviceSettings()
        HorizontalDivider()
        CollapsibleSettingsSection("Server", defaultExpanded = false) {
            LanPlaybackSetting(lanPlayback?.origin, lanPlayback?.account?.user?.name, model.signingIn,
                model::configureLanPlayback, onSignIn = {
                    model.beginLanLogin()?.let { url ->
                        try { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url)) }
                        catch (_: Exception) {
                            model.cancelLogin()
                            model.message("Install a browser with passkey support to sign in.")
                        }
                    }
                }, onForget = model::forgetLanLogin,
                pending = model.lanLoginPending, onCancel = model::cancelLogin)
            ItemsPerPageSetting(model.library.pageSize, model::choosePageSize)
            OfflineCacheSetting(offlineCacheSize, offlineCacheUsed, model.sessions::chooseOfflineCacheSize)
            CacheVideosSetting(cacheVideos, model.sessions::chooseCacheVideos)
            if (showJobsAndBackup) JobsSetting(onJobs)
            val media = model.health?.get("media") as? JsonObject
            Text("Media files: ${media?.get("totalFiles")?.jsonPrimitive?.content ?: "Unavailable"}")
            ListItem(headlineContent = { Text(if (account.user.role == "admin") "Passkeys and administration" else "Passkeys and account") }, leadingContent = { Icon(Icons.Rounded.Key, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) }, modifier = Modifier.clickable {
                    runCatching { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse("${account.origin}/settings")) }
                        .onFailure { model.message("Unable to open the browser.") }
                })
            OutlinedButton(onClick = { logout = true }, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.AutoMirrored.Rounded.Logout, null); Spacer(Modifier.width(8.dp)); Text("Sign out")
            }
        }
        if (model.busy) TextButton(onClick = model::cancelOperation) { Text("Cancel current transfer") }
        HorizontalDivider()
        DebugLogSettings()
        Text("ssMusic Player ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(bottom = 20.dp))
    })
    if (logout) ConfirmDialog("Sign out?", "Playback will stop and this device's server session will be revoked.", { logout = false }) { logout = false; model.logout() }
    if (schedule && showJobsAndBackup) BackupScheduleDialog(model) { schedule = false }
}

@Composable
internal fun LanPlaybackSetting(
    origin: String?,
    signedInName: String?,
    signingIn: Boolean,
    onSave: (String) -> Boolean,
    onSignIn: () -> Unit,
    onForget: () -> Unit,
    pending: Boolean,
    onCancel: () -> Unit
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable(origin) { mutableStateOf(origin.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    ListItem(headlineContent = { Text("LAN-first playback") },
        supportingContent = { Text(origin ?: "Not configured") },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(enabled = !signingIn, role = Role.Button) {
            input = origin.orEmpty()
            error = null
            editing = true
        })
    if (origin != null) {
        Text(if (signedInName != null) "LAN signed in as ${signedInName.ifBlank { "listener" }}."
            else "Sign in on the LAN hostname with its own passkey to enable LAN playback.",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onSignIn, enabled = !signingIn) {
                Text(if (signingIn) "Signing in..." else if (signedInName == null) "Sign in to LAN" else "Renew LAN sign-in")
            }
            if (signedInName != null) TextButton(onClick = onForget, enabled = !signingIn) { Text("Forget LAN sign-in") }
        }
        if (pending && !signingIn) TextButton(onClick = onCancel) { Text("Cancel LAN sign-in") }
    }
    if (editing) {
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("LAN-first playback") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("On Wi-Fi or VPN, prefer this server for library browsing, folder PIN access, editing, audio, and song video. " +
                        "A valid LAN connection also provides tertiary-only access when this is the server's tertiary hostname. " +
                        "No separate tertiary address is needed. Both addresses must serve the same library and account.")
                    Text("Reads fall back to the primary server if LAN is unavailable. Changes are never automatically " +
                        "replayed at another address after a LAN attempt. Primary sign-in remains separate.")
                    OutlinedTextField(input, { input = it; error = null }, label = { Text("LAN HTTPS hostname") },
                        placeholder = { Text("https://music.home.example:8443") },
                        singleLine = true, isError = error != null, modifier = Modifier.fillMaxWidth())
                    Text("Use trusted HTTPS and a hostname registered for the LAN passkey, not a raw IP. " +
                        "Save, then sign in separately on that hostname. Leave blank to disable.",
                        style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        if (input.isNotBlank()) {
                            val trimmed = input.trim()
                            com.ssytdlp.app.core.AuthProtocol.normalizeOrigin(
                                if ("://" in trimmed) trimmed else "https://$trimmed")
                        }
                        if (onSave(input)) editing = false
                    } catch (failure: IllegalArgumentException) { error = failure.message }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun ItemsPerPageSetting(size: LibraryPageSize, onSizeChange: (LibraryPageSize) -> Unit) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Items per page") },
        supportingContent = { Text("${size.items} items per page") },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Choose items per page") {
            showPicker = true
        }
    )
    if (showPicker) {
        AlertDialog(onDismissRequest = { showPicker = false }, title = { Text("Items per page") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Saved on this device for library, playlist, folder, and search results. " +
                    "Changing the size returns to page one without changing playback.",
                    style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    LibraryPageSize.entries.forEach { option ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(size == option, role = Role.RadioButton, onClick = {
                                onSizeChange(option)
                                showPicker = false
                            }).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(size == option, onClick = null)
                            Text("${option.items}" + if (option == LibraryPageSize.DEFAULT) " (default)" else "")
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showPicker = false }) { Text("Close") } })
    }
}

@Composable
internal fun OfflineCacheSetting(size: OfflineCacheSize, usedBytes: Long?, onSizeChange: (OfflineCacheSize) -> Unit) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Offline cache size") },
        supportingContent = { Text(if (usedBytes == null) "Usage unavailable (${size.label} selected)"
            else "${formatOfflineCacheBytes(usedBytes)} of ${size.label} used") },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Choose offline cache size") {
            showPicker = true
        }
    )
    if (showPicker) {
        AlertDialog(onDismissRequest = { showPicker = false }, title = { Text("Offline cache size") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Stored on this device. Reducing the size evicts least recently used media. " +
                    "Caching is best effort, not guaranteed offline playback.",
                    style = MaterialTheme.typography.bodySmall)
                Column(Modifier.selectableGroup()) {
                    OfflineCacheSize.entries.forEach { option ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(size == option, role = Role.RadioButton, onClick = {
                                onSizeChange(option)
                                showPicker = false
                            }).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(size == option, onClick = null)
                            Text(option.label + if (option == OfflineCacheSize.DEFAULT) " (default)" else "")
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showPicker = false }) { Text("Close") } })
    }
}

@Composable
internal fun CacheVideosSetting(enabled: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text("Cache videos") },
        supportingContent = { Text("Store standalone videos on this device as they play. Uses the shared offline cache limit.") },
        trailingContent = { Switch(enabled, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = enabled, role = Role.Switch, onValueChange = onChange)
    )
}

@Composable
private fun SettingsLayout(
    primary: @Composable ColumnScope.() -> Unit,
    secondary: @Composable ColumnScope.() -> Unit
) {
    if (isLandscape()) {
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).fillMaxHeight().testTag("settings-left-pane")
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = primary
            )
            Column(
                Modifier.weight(1f).fillMaxHeight().testTag("settings-right-pane")
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = secondary
            )
        }
    } else {
        Column(
            Modifier.fillMaxSize().testTag("settings-portrait-pane")
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            primary()
            secondary()
        }
    }
}

@Composable
internal fun SkinSetting(
    enabled: Boolean,
    skin: AppSkin,
    onSkinChange: (AppSkin) -> Unit,
    onEnabledChange: (Boolean) -> Unit
) {
    var showSkinPicker by rememberSaveable(enabled) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Choose skin") { showSkinPicker = true }
            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Skins")
                Text(skin.label, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (enabled) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
        Switch(enabled, onEnabledChange, modifier = Modifier.semantics { contentDescription = "Skins" })
    }
    if (enabled && showSkinPicker) {
        SkinPickerDialog(skin, onSkinChange = {
            onSkinChange(it)
            showSkinPicker = false
        }, dismiss = { showSkinPicker = false })
    }
}

@Composable
private fun SkinPickerDialog(skin: AppSkin, onSkinChange: (AppSkin) -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Choose skin") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Background images • Your color theme stays the same", style = MaterialTheme.typography.bodySmall)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppSkin.entries.forEach { option ->
                    val selected = skin == option
                    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            MaterialTheme.shapes.medium)
                        .selectable(selected, role = Role.RadioButton, onClick = { onSkinChange(option) })
                        .padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(painterResource(option.drawable), contentDescription = null,
                            modifier = Modifier.size(width = 64.dp, height = 112.dp).clip(MaterialTheme.shapes.small),
                            contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f)) {
                            Text(option.label, style = MaterialTheme.typography.titleSmall)
                            Text(option.description, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        RadioButton(selected, onClick = null)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("Close") } })
}

@Composable
internal fun JobsSetting(onJobs: () -> Unit) {
    ListItem(headlineContent = { Text("Jobs") },
        supportingContent = { Text("Add downloads and manage server jobs") },
        leadingContent = { Icon(Icons.Rounded.Download, null) },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(onClick = onJobs))
}

@Composable
internal fun EdgeLightingSetting(
    enabled: Boolean,
    style: EdgeLightingStyle = EdgeLightingStyle.CIRCULATING_WAVEFORM,
    onStyleChange: (EdgeLightingStyle) -> Unit = {},
    onEnabledChange: (Boolean) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Edge lighting", Modifier.weight(1f))
            Switch(enabled, onEnabledChange,
                modifier = Modifier.semantics { contentDescription = "Edge lighting" })
        }
        if (enabled) {
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EdgeLightingStyle.entries.sortedBy { it.label }.forEach { option ->
                    FilterChip(selected = style == option, onClick = { onStyleChange(option) },
                        label = { Text(option.label) })
                }
            }
        }
    }
}

@Composable
internal fun CollapsibleSettingsSection(
    title: String,
    defaultExpanded: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    var manualExpansion by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val expanded = manualExpansion ?: defaultExpanded
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse $title" else "Expand $title") {
                    manualExpansion = !expanded
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        if (expanded) content()
    }
}

@Composable
internal fun DeviceSettings() {
    val context = LocalContext.current
    CollapsibleSettingsSection("Device Permissions", defaultExpanded = false) {
        ListItem(headlineContent = { Text("Notifications") }, leadingContent = { Icon(Icons.Rounded.Notifications, null) }, trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
            modifier = Modifier.clickable {
                runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
            })
        ListItem(headlineContent = { Text("Battery and background activity") }, leadingContent = { Icon(Icons.Rounded.BatteryChargingFull, null) }, trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
            modifier = Modifier.clickable { runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) } })
    }
}

@Composable
fun BackupScheduleDialog(model: MusicViewModel, dismiss: () -> Unit) {
    val schedule = model.backup?.get("schedule") as? JsonObject
    var enabled by rememberSaveable { mutableStateOf(schedule?.get("enabled")?.jsonPrimitive?.booleanOrNull == true) }
    var frequency by rememberSaveable { mutableStateOf(schedule?.get("frequency")?.jsonPrimitive?.content ?: "daily") }
    var time by rememberSaveable { mutableStateOf(schedule?.get("time")?.jsonPrimitive?.content ?: "03:00") }
    var weekday by rememberSaveable { mutableIntStateOf(schedule?.get("weekday")?.jsonPrimitive?.intOrNull ?: 0) }
    var format by rememberSaveable { mutableStateOf(schedule?.get("format")?.jsonPrimitive?.content ?: "android") }
    var destination by rememberSaveable { mutableStateOf(schedule?.get("destination")?.jsonPrimitive?.content ?: "") }
    val days = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    AlertDialog(onDismissRequest = dismiss, title = { Text("Backup schedule") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Enabled", Modifier.weight(1f)); Switch(enabled, { enabled = it }) }
            ChoiceField("Frequency", frequency, listOf("daily", "weekly"), enabled) { frequency = it }
            if (frequency == "weekly") ChoiceField("Weekday", days[weekday], days, enabled) { weekday = days.indexOf(it) }
            OutlinedTextField(time, { time = it.take(5) }, label = { Text("Time (HH:mm UTC)") }, singleLine = true, enabled = enabled)
            ChoiceField("Format", format, listOf("android", "itunes"), enabled) { format = it }
            if (format == "itunes") OutlinedTextField(destination, { destination = it }, label = { Text("iTunes extraction folder") }, enabled = enabled)
        }
    }, confirmButton = { TextButton(onClick = { model.backupSchedule(enabled, frequency, time, weekday, format, destination); dismiss() },
        enabled = !model.busy && (!enabled || (Regex("(?:[01]\\d|2[0-3]):[0-5]\\d").matches(time) && (format == "android" || destination.isNotBlank())))) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}