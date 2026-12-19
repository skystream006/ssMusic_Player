# ssMusic Player for Android

A native Kotlin / Jetpack Compose client for the ssYTDLP server in the parent
repository. Android 8.0 (API 26) or newer; targets Android 16 (API 36). The server
still owns media storage, yt-dlp downloads, transcoding, transcription, and
backups. This is not a WebView wrapper or a replacement server.

The phone's library browser shows the server's playlist covers: collages of up to
four visible tracks. Folders keep their folder icon. If a cover is missing or
the server doesn't supply one, the playlist keeps its music-list icon.

Tap a folder's name or arrow to expand or collapse its contents without changing
the selection or closing the browser. PIN-locked folders prompt for unlocking
before expanding. To list available media in a folder and its subfolders, choose
**All music in this folder** from its menu. Folder results follow the server's
privacy visibility rules.

Settings returns to the player when it is still available; otherwise, both the
toolbar and system Back buttons return to the Library, including after signing in again.
The Library top bar uses the themed gradient, while the player top bar uses the
flat app background.
The six dark theme launcher icons use the same refreshed metallic artwork as
their Android Auto counterparts; light theme icons are unchanged.
On phones, the Library folder/playlist browser opens at full available height
rather than leaving a gap above the sheet. Swipe down or press Back to dismiss it.

Settings refreshes account, backup, and server health details when opened or
resumed. While Settings is visible, account permissions refresh once per minute;
backup status refreshes every five seconds only while a backup is running.
Diagnostic LAN-selection events record route changes rather than every request;
API status events still record individual responses.
Full debug logging also records Settings taps, navigation, screen resume/pause,
and refresh outcomes without recording account or library content.
When debug logging is enabled, the top toolbar shows a **View debug log** button
in the Library, player, Settings, and Jobs. In the viewer, **Clear log** removes
the saved entries without changing the logging setting. You can also refresh or
share a snapshot. Saved logs remain accessible from Settings when logging is off.

## Android Auto

While parked, configure the server and sign in on the phone. Connect the phone
to Android Auto, then select **ssMusic Player** in the car's app launcher.
**Folders and playlists** follows your server library. Folders have a folder icon;
playlists show the same server covers as the phone. On older servers, Android Auto
uses a song cover instead. Tracks in playlists, search and the queue show their
album art. Missing artwork uses your selected theme's launcher logo.
Large lists are split into numbered folders. Pick a track to start its queue,
or search the whole library by text or voice (for example, “Play My Mix on ssMusic Player”).
The phone, dashboard and steering-wheel transport controls share one player:
pause, resume, seek, or skip without opening the phone app. Connecting alone
does not start playback. Video files play their soundtrack. For a song with a
downloaded linked video, open the player actions and choose **Use video audio**;
**Use song audio** switches back without restarting the queue.
[Projected Android Auto media apps](https://developer.android.com/training/cars#supported-app-categories)
cannot display video pictures, even when parked. Watch video on the phone while
parked. Account setup and library editing also stay on the phone.

In landscape Now Playing, the cover is centered below the display-selection
buttons and grows to fill the available height above the rating and playback
controls, up to the pane's width. The visualizer and video use the same space.
The queue alongside the player shows a cover on each row, even in narrow panes.
The song title appears only in the top info bar; artist and album details remain scrollable.
Songs without a video link hide the Video display button. Linked videos that are
not yet available keep the button disabled without extra help text; queued and
active downloads still show their status.

Playlists can mix songs, videos, and photos. Video rows in the Library and queue
show the file extension and video length
instead of the artist. Length comes from the optional `durationSeconds` field in the
server's track JSON, in seconds (fractions are supported). Older servers or
videos without a positive, finite duration show **Unknown length**.
Audio and photo rows retain their artist subtitle.

JPG/JPEG, PNG, GIF, WebP, AVIF, and
BMP photos appear in the player with fullscreen viewing and pinch/button zoom.
Each photo displays for 10 seconds while playing; pause to keep it on screen or
use Previous/Next to browse. Animated images display their first frame.
Photos are downsampled to limit memory use; encoded files above 32 MiB cannot be viewed.
Photos retain their authored orientation, including camera EXIF orientation, rather
than being rotated to fit the screen.

Standalone and linked song videos can play while ssMusic_Server is still
transcoding. Once the first four-second H.264/AAC segments are ready, the player
starts at the beginning and refreshes the HLS playlist as more segments arrive.
Permanently converted library videos use the same authenticated HLS endpoint,
with completed VOD playlists and byte-range fragmented MP4 renditions. They play
without server playback caching or new transcoding, even when server video caching
is disabled. The optional `libraryHls` track flag keeps these videos on the adaptive
path instead of using a locally cached original. Phone-side video caching settings
still apply to rendition bytes; playlists are always fetched fresh.
In the mini-player, Now Playing, and fullscreen, the seek bar shows played time
in the accent color, extending continuously to the current-position marker.
A neutral band on the same bar marks the available range;
the dim remainder is not ready yet. For a standalone video still being transcoded,
the range grows as the server publishes segments, not as the phone buffers them.
When FFprobe can determine the full source duration, ssMusic_Server sends it in
seconds (including fractions) as `X-Media-Duration` on HLS master playlists and
`202` preparation responses. The player can show the total while waiting for the
first segment, but seeking stays disabled until the playlist is seekable. If the
duration is unknown, the growing bar spans the published portion with a faded end.
For a linked video, the band shows how much picture is ready on the song's
timeline. You can still seek the audio beyond it; the video catches up.

Embedded and fullscreen video show the file extension, active video quality
(for example, **480p**), and **Playing from local cache** or **Streaming from server**.
Quality follows the decoded picture's shorter dimension, including portrait video.
Unconverted standalone videos show their original file extension; permanent library
HLS and linked videos use the stream
format (for example, **M3U8** for HLS). Unknown format or quality is shown explicitly
until available. The source reflects actual media reads, not whether caching is
enabled; partially cached playback can switch between cache and server.

Fullscreen video supports vertical swipes on the left for window brightness
and on the right for media volume. At normal zoom, horizontal swipes seek
(a full-width swipe represents two minutes), bounded by the available seek range.
The video updates during both fullscreen swipe seeking and seek-bar dragging,
without waiting for the finger to lift.
Pinch to zoom; when zoomed, dragging pans instead. Brightness changes apply only
to the fullscreen window; media volume changes remain in effect after closing it.
Video controls include 10-second backward/forward buttons beside Play/Pause,
including when watching a linked song video.

If the server offers a compatible original (MP4, M4V, WebM, or MOV), playback
can start immediately without switching streams mid-track. OGV, MKV, AVI, MPG,
and MPEG require server video caching and FFmpeg. Older servers that only
publish completed HLS renditions still work. While buffering, the player explains
whether it is checking availability or waiting for video segments, including in
fullscreen; it does not display an estimated percentage.
For intermittent video failures, enable **Full** debug logging before retrying.
It records preparation and media-request HTTP statuses, LAN versus primary routing,
original versus adaptive stream selection, player states, and underlying exception
classes. Linked song videos also record buffering and load failures. Credentials,
addresses, media names, server error messages, and response bodies are not logged.

The phone needs access to the server to browse or search; the existing audio
cache still applies to playback. If your session expires, sign in again on the
phone while parked. If the launcher hides an APK installed from GitHub, check
**Customize launcher** in Android Auto settings. For a trusted sideloaded media
build, see Google's [Android Auto testing guide](https://developer.android.com/training/cars/testing#unknown-sources).

## Jobs

The Jobs list shows jobs you own or contribute to. Administrators default to the
same view and can filter by **My jobs (owned and contributing)**, **All users**,
or **Initiated by** a specific user, matching the server's job ownership filter.
Search applies within the selected filter. Other users cannot broaden the list.

## Appearance and launcher icons

The launcher icon keeps the original SS/music-note design. **Settings > Appearance >
Server theme** selects matching Midnight, Royal Purple, Gold, Green, Pink, or Black
artwork, with a light or dark background matching **Dark appearance**. Blue Wave
uses the default icon with embossed, metallic-silver SS letters, music note, and circular
ring, electric-blue/cyan accents, and a near-black background.
The same logo is the default album art in the player
and in library and queue thumbnails. Icons also follow preferences loaded from the server;
Android retains the selected launcher entry across restarts.
All thirteen phone launcher variants use adaptive icons with opaque, theme-matched
backgrounds, so phone and large-tablet launchers can apply their masks and sizes
without adding white padding. In-app album-art fallbacks retain the original images.

Android Auto's launcher and app-switcher icon follows the same theme and light/dark
appearance. Its adaptive artwork fills the car's icon bubble without a white border.
Blue Wave restores the original blue logo. Car entries share the existing playback
service, so changing appearance does not create a second player or stop the queue.
Android Auto may cache the old entry; reconnect while parked if it has not refreshed.

Some launchers cache icons, so a change may take a few seconds to appear. Switching
launcher entries, including the first upgrade to theme-aware icons, may require
re-adding an existing home-screen shortcut on some launchers. No additional
permission is required, and changing the icon does not stop playback.

To regenerate the twelve variants and all thirteen adaptive phone icons from the bundled icon, install Pillow in a
Python virtual environment and run `python scripts/render-launcher-icons.py`.
Then run `powershell -File scripts/render-car-icons.ps1` to regenerate the cropped
car artwork and adaptive icons from those launcher variants.

## Build and Install

Open this folder as a project in Android Studio, select a Java 17 Gradle JDK,
install Android SDK Platform 36, and let Gradle sync. Alternatively, with Java 17
on `JAVA_HOME` and the SDK on `ANDROID_HOME`:

Also install JDK 21 for app unit tests: the bundled AVIF decoder contains Java 21
bytecode. Gradle runs those tests on JDK 21 while compilation still targets Java 17.

```powershell
cd ssMusicPlayer
.\gradlew.bat :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On macOS/Linux use `sh ./gradlew` with the same tasks. The checked-in Gradle 8.13
wrapper verifies its distribution's SHA-256 checksum.

Build from a full Git checkout (`git fetch --unshallow` if needed). As in ssMusic,
versions advance with first-parent commits: version name `1.0.<commit count>` and
version code `<commit count> + 1`. Rebuilding the same commit keeps its version.

On Windows, install or update the JDKs with WinGet:

```powershell
winget install --id EclipseAdoptium.Temurin.26.JDK --exact --source winget
winget install --id EclipseAdoptium.Temurin.17.JDK --exact --source winget
winget install --id EclipseAdoptium.Temurin.21.JDK --exact --source winget
```

Keep `JAVA_HOME` and Android Studio's **Settings > Build, Execution, Deployment >
Build Tools > Gradle > Gradle JDK** pointed at JDK 26, not the Java 17 toolchain.
Restart Android Studio and terminals after changing environment variables.

The installable development APK is `app/build/outputs/apk/debug/app-debug.apk`.
Install it through Android Studio or, with a connected test device:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug build is signed with the repository's checked-in debug key
(`app/debug.keystore`), so every debug build — local, PR/CI, or otherwise —
shares the same signing certificate. `applicationId` is `com.ssytdlp.app`.
Changing it also requires updating the server's fixed app callback contract.

### APK updates

Like ssMusic, the player checks GitHub's latest release at startup and notifies
you when a newer version is available. Open **Updates and diagnostics** on the
server-setup or sign-in screen, or **Settings > App updates** after sign-in.
Select **Check for updates**, then **Download and install** and confirm the
download. No server connection or sign-in is required for updates.

The download shows progress and can be cancelled. The app checks the package,
version and signing certificate before handing the APK to Android. If prompted,
allow **Install unknown apps** for ssMusic Player, then return to the app to
confirm installation. Android still asks for final approval; a compatible update
preserves local settings and sign-in. If the process is killed, check and download
again rather than trusting an unfinished download.

For the first installation, download `ssMusic-Player-v<version>.apk` from this
repository's **Releases** and open it on the phone. Extract Actions artifact ZIPs
before opening an APK. On Samsung devices, device policy or Auto Blocker may
prevent sideloading even when the APK is valid; follow the phone's installation
message and your device administrator's policy.

### Publishing update-compatible releases

Run **Actions > Manual Android Release > Run workflow** to build latest `main`,
verify the signed APK, and publish one universal APK as the latest `v1.0.N`
release. The in-app updater reads this repository's latest release, not Actions
artifacts. Re-running a published version leaves its release unchanged; publish
a newer commit for a new update.

After a PR merges into `main`, **PR Release Reminder** posts a comment linking
to **Manual Android Release**. Follow the link and select **Run workflow** on
`main` when ready; the reminder does not start a release. Releases build the
latest `main`, which may include merges made after the reminder. Closed,
unmerged PRs receive no reminder, and re-running the reminder workflow does
not post a duplicate comment.

Like ssMusic, this project bundles a debug signing key
(`app/debug.keystore`, checked into the repository) that the release workflow
uses by default. Because the same key signs debug CI builds, manual releases,
and local `assembleDebug`/`assembleRelease` builds, any of those APKs can
update any other with no signing secrets to configure.

For a stronger production key instead of the bundled debug key, configure these
optional repository Actions secrets before running the release workflow:

| Secret | Value |
| --- | --- |
| `APK_SIGNING_KEYSTORE_BASE64` | Base64-encoded keystore containing the permanent app signing key |
| `APK_SIGNING_STORE_PASSWORD` | Keystore password |
| `APK_SIGNING_KEY_ALIAS` | Signing key alias |
| `APK_SIGNING_KEY_PASSWORD` | Signing key password |

Configure all four together, or leave all four unset to use the bundled debug
key; a partial set fails the workflow. Use the key that signed your existing
distributed APK, and keep a secure backup. Never commit a distribution
keystore or its passwords. The workflow verifies the APK signature before
uploading or publishing. Local release builds use the same configuration
through `APK_SIGNING_STORE_FILE` and the three password/alias environment
variables above; unset `APK_SIGNING_STORE_FILE` to build with the bundled
debug key instead.

Switching between the bundled debug key and a distribution key changes the
app's signing certificate. If an update reports a signature mismatch, obtain an
APK signed with the same key as the currently installed app; do not uninstall
to bypass it, as that removes local app data. Increasing the version alone
cannot fix a signing-key mismatch.

## Connect and Sign In

### Queue actions

Now Playing has a tinted playback header. Its **Playback queue** uses a separate
palette-tinted gradient header and rounded rows, with a stronger border and side stripe
on the current song. Row labels identify **Now playing**, **Up next**, and queue
positions without relying on color. **Up next** follows sequential playback
(including repeat-all wraparound); it is not shown during shuffle or repeat-one.
Library and playlist rows keep their existing styling.

Choose **List actions > Play next** from a song's three-dot menu to insert a new copy immediately
after the currently playing item, without restarting playback. An empty queue
receives the song as its first item. This explicit ordering turns shuffle off;
**Add to queue** still appends at the end. Hold a song row in Library or Queue to
open the same three-dot menu, or tap the row to play it.

### LAN-first playback

After primary sign-in, open **Settings > Server > LAN-first playback** and save
the LAN HTTPS hostname (an optional port is supported). Then select **Sign in to
LAN** and authenticate in the browser using the passkey registered on that LAN
hostname. This is a separate session: the primary server's token is never sent
to the LAN server, and LAN sign-in does not replace the primary account. Sign in
with the **same account** at both addresses.

On Wi-Fi or VPN (including a VPN over cellular), a valid LAN session is preferred for library browsing, folder PIN
access, playlist edits, artwork, lyrics, uploads, audio, song video, and cache
fills. If this LAN hostname is the server's tertiary origin, tertiary-only
playlists are available automatically; no separate tertiary address setting or
server switch is needed. Primary account refresh and logout still use the
primary session. The library refreshes after LAN sign-in or forgetting it.

LAN requests use a 1.5-second connection timeout; media reads also use a
3-second read timeout. Unreachable servers, expired LAN sessions, redirects,
and server failures fall back to primary for **reads**; failed routes are
skipped for 30 seconds. PIN/permission/validation errors from a reachable LAN
server are shown directly, not retried at primary. Mutations/uploads are never
automatically replayed at another address after a LAN attempt: if interrupted,
refresh before retrying. Media3 retries interrupted streams at their playback
offset. A different active Wi-Fi/VPN network or LAN configuration is reconsidered
immediately. Direct cellular connections without a VPN use primary. Refresh the library
after a network change to see the selections available at that address.

Both addresses must serve the same library with compatible media paths and
permissions. Use a hostname with a trusted HTTPS certificate (system-trusted or
trusted through an installed user CA); HTTP, raw IP addresses for passkey
sign-in, and TLS verification bypasses are not supported. The LAN hostname
must resolve to the server's LAN address on your Wi-Fi or through your VPN.
The VPN must provide a route to that address and DNS resolution for the hostname;
the phone does not need its own LAN-subnet IP address.

The LAN address and session are encrypted on-device and bound to the primary
account. An expired or rejected LAN session disables LAN playback until you
sign in to LAN again, without signing out the primary account. **Forget LAN
sign-in** removes only the local LAN credentials; leaving the hostname blank
disables the feature. Changing the LAN hostname discards its previous session,
and signing out of the primary account removes the LAN configuration too.

### Primary server sign-in

1. Start the existing ssYTDLP server. Its API and `/app-login` must be available
   on the same HTTPS origin, without an additional reverse-proxy login wall.
2. On first launch, enter your server's hostname (for example
   `music.example.com`) on the **Set up your server** screen. A bare hostname is
   promoted to an HTTPS origin automatically; you can also type a full
   `https://host[:port]` address. The value is validated and saved on-device;
   there is no build-time or bundled server address. Use **Change** on the
   sign-in screen to reset it and enter a different server.
3. Select **Sign in with passkey**. A browser Custom Tab opens the existing
   server login page and performs a fresh passkey confirmation. Registration and
   approval work exactly as in the web application.
4. The browser returns to the app. If automatic navigation is blocked, use
   **Return to app** on the server page. Closing the browser does not sign in;
   **Cancel sign-in** in the app discards the pending request.

The configured server address is stored only on the device that entered it;
only this one value is used by passkey sign-in. Rebuilding the app is never
required to change servers. Stored sessions and unfinished logins for other
origins are cleared automatically if the configured server changes.
The server's secondary web login remains available and unchanged.

Both Android and the browser must resolve the hostname and trust its HTTPS
certificate. The app accepts the system trust store and explicitly installed
user CA certificates to support private self-hosted servers. A private server
certificate must have the correct hostname/SAN and a usable trust chain. Never
bypass certificate validation. Nonstandard HTTPS ports are supported. An Android
IP such as `10.0.2.2` is not a valid passkey RP hostname; configure DNS instead.

No Digital Asset Links configuration or Android passkey registration is needed:
the existing web-origin passkey runs in the external browser, not in a WebView
or a different native credential namespace. A compatible browser and credential
provider with access to the existing passkey are required.

### Authentication Details

- Independent 32-byte random state and verifier values, S256 PKCE, and the exact
  callback `com.ssytdlp.app:/oauth/callback`.
- The verifier, state, original server, and timestamp survive process recreation
  in AES-GCM-encrypted private preferences using an Android Keystore key.
- Strict callback scheme, authority, raw path, fragment, state, age, duplicate
  parameter, and authorization-code checks. Valid callbacks consume the pending
  request before exchange; duplicate/replayed callbacks are not exchanged again.
- Code exchange only at the saved server's `/api/auth/app/token`. The verifier
  never goes in a browser URL. There is no password, PAT shortcut, or embedded
  browser login.
- Bearer sessions are encrypted, excluded from cloud/device-transfer backups,
  and never placed in URLs, log output, media metadata, or browser cookies.
- API requests, streams, imports, and exports use the same authenticated client.
  It refuses cross-origin resources, cleartext URLs, and HTTP redirects.
- Expired sessions and HTTP 401 clear the account and stop playback. There is no
  refresh token. Sign out revokes only the app session; it does not clear the
  independent browser login. Offline sign-out clears this device even if server
  revocation cannot finish.

The custom URI scheme can be claimed by other installed apps. PKCE prevents
another app from exchanging an intercepted code without the original verifier;
it does not prove an installed app's identity. Authorize only sign-ins you start.

## Native Features

Library and Queue rows, the mini-player, and the Now Playing top bar share one song menu.
**Current Media** contains metadata, linked playlists, and song privacy. **Other**
contains file replacement, saving, sharing, and transcription. **List actions**
contains playback and playlist membership commands. Actions depend on the file and
your permissions. Playlist, folder, and download-job menus remain alphabetical.

| Area | Implemented |
| --- | --- |
| Library | All Music, server-side search, configurable local pages (50 tracks by default) with name/rating sorting across the complete selection, folder navigation, playlist counts, linked tracks, cached 192px AVIF audio/video thumbnails in Library and Queue (including Android 8+, with legacy JPEG/PNG/WebP support) |
| Organization | Create/rename/remove/move folders, create empty playlists, move playlists, add/move/remove song memberships, drag to reorder songs within an unfiltered playlist page |
| Playback | Authenticated audio/video streams, song-linked video downloads, album art/visualizer/video display selection, persistent mini-player, full player, seek, next/previous, queue editing, shuffle, repeat, instrumental companions |
| Lyrics and tags | Album artwork, expandable full-screen SYLT/USLT lyrics, timestamp-highlighted seekable SYLT lyrics, plain USLT lyrics, editing both lyric formats and MP3 tags/ratings, transcription requests and locking |
| Jobs | Add audio/video YouTube jobs, metadata-only jobs, manual status refresh, search, owner filter, rerun, rename, delete, contributors, add existing files to playlists, save ZIPs |
| Import | Android document picker for media files or iTunes XML + ZIP; server-local XML + ZIP imports; server upload limits enforced while streaming |
| Backup | Android/iTunes exports, progress, download latest ZIP, daily/weekly UTC schedules |
| Settings | Updates at the top, Blue Wave appearance, edge-lighting toggle, optional server-synced theme and light/dark mode, account expiry, server media count, items per page and offline cache size under Server, collapsible device/debugging sections, browser account/admin access |

Library loading and refresh retrieve the complete selected playlist, folder, or
search result before displaying local pages. Name and rating sorts apply before
pagination; changing the sort or page does not request the server. **Order number**
restores the saved order. Library and Now Playing do not periodically reload tracks.
Tap **Refresh** to pick up server changes, including status changes for queued songs.
Jobs loads the list when opened or resumed; tap **Refresh** there for the latest job status.

Starting a song from Library or a playlist opens Now Playing on the **Player** tab.
Tap **Queue** to view the queue list.

The Library browser expands folders inline. Folders start collapsed except for
the path to the currently opened playlist, which is highlighted. Tap a folder
to expand or collapse its contents. Its menu includes **All music in this folder**
and **Create folder**; the toolbar creates folders at the library root.

**Settings > Server > Items per page** selects 50 (default), 100, 200, 500, or
1000 tracks per page, matching the server's choices. The selection is saved on this
device across restarts and sign-ins and applies to All Music, playlists, folders,
and search results. Changing it returns to page one immediately without another
server request or changing the active playback queue.

Drag the bottom mini-player's progress slider to seek without leaving Library.
Artwork, song information, and playback controls stay on one row even on narrow
foldable cover screens; long titles and artist names scroll automatically.
Its previous, play/pause, next, and repeat controls work without opening Now Playing.
Swipe left across the mini-player's song row for the next song, or right for the
previous song. Taps still open Now Playing or use the playback buttons; dragging
the separate progress slider only seeks within the song.
The shuffle button beside the mini-player's progress slider toggles random queue
playback without changing the current song. Shuffle and repeat are also available
in Now Playing. Tap repeat once from off to repeat the current song (the **1**
icon), again to repeat the entire queue, and again to turn repeat off.
Now Playing's three-dot **More song actions** menu offers **Edit metadata** and **Transcribe lyrics** for MP3
files you can edit, plus **Save file** to download the current song to a location
chosen with Android's document picker. **Transcribe lyrics** opens the same
transcription options as the Library menu, including no-vocals generation for
locked songs, and is disabled while the service is inactive or an action is busy.
These actions remain available on the Player, Lyrics, and Queue tabs.
Choose **Linked Playlists** from an audio or video file's three-dot menu in Library,
Queue, Now Playing, or the mini-player to see its playlist memberships. Tap a
playlist to open it on the server in your browser. Shared-library ownership and
visibility are resolved by the server; this requires
`GET /api/library/playlist-links` support.

For audio songs with a saved video URL, the owning user can choose **Other > Retrieve
song video** in Library, Queue, Now Playing, or the mini-player. Confirm **Download
video** to queue it on the server; it stays linked to the song without adding
playlist or queue entries. The dialog shows progress and errors, and failed or
stopped downloads can be retried. **Jobs > Stop download** stops a pending linked
video, including videos for imported songs. Shared accounts and other library
viewers cannot start downloads.

The full song metadata dialog shows the saved **Video URL** as read-only,
selectable information when available, including in the shared-account viewer.
It is omitted from rating-only dialogs and is not changed by metadata saves.

On the Player tab, select **Album art**, **Visualizer** (audio visualizer), or
**Video**. Video is enabled after the linked download completes. It stays muted
and follows the song's play/pause, seeking, and speed without replacing or
restarting the audio. Video playback is released when hidden or backgrounded;
the existing audio service keeps playing. Shared-library videos retain the
server's access controls. Display and visualizer-style choices persist on this
device; selecting Video falls back to album art for songs without a ready video.
Tap the expand button in the corner of a video, photo, or song's album art to
hide the surrounding player and system bars. Previous, Next, and automatic
track changes keep fullscreen open, even when the queue switches media types.
Songs show their album art (or the theme logo if no cover is available), unless
**Video** is selected and a linked video is ready. Tap the exit button or press
Back to return to the current track without restarting playback.
Fullscreen shows the same play/pause, previous/next, shuffle, repeat, seek bar,
and elapsed/total time controls as the player. For linked song videos, these
controls operate the song audio and queue; the muted video stays synchronized.
The controls remain fixed and usable while the picture is zoomed or panned.
Pinch to zoom from 100% to 500% and drag to pan the picture. The zoom buttons
also adjust zoom; tap the percentage to reset it. Leaving fullscreen or changing
tracks resets zoom without changing playback.
Linked song videos require the server's `/api/jobs/:id/files/:name/video` and
`/api/jobs/:id/video/:name` endpoints introduced in the linked-video update.

The mini-player has the same **More song actions** menu beside its progress slider,
including Replace file, Share Media, and read-only metadata for shared accounts
where permitted, without opening Now Playing or changing playback.
Audio track ratings remain visible even at zero; tap the star beside a track's menu
or queue controls to open **Rate song**. Shared accounts can update or clear MP3
ratings in their granted libraries without permission to edit other metadata.
Ratings are saved to the song and visible to everyone with access, not personal
ratings. Tap the selected star again to clear a rating, then **Save**.
On the Player tab, tap the stars above the progress bar to save a rating directly,
without a dialog. Tap the selected star again to clear it. These stars are read-only
for non-MP3 files or accounts without rating permission and disabled while a change
is saving. Video files do not show rating buttons in Library, Queue, or the Player tab.

Shared accounts can choose **View song metadata** (the info icon) from a Library
song's options or the Now Playing three-dot menu. For audio in their granted libraries,
including non-MP3 and `[NoVocals]/` files, the dialog displays title, artist, album,
genre, year, artwork, rating, and transcription-lock status read-only. It has a
**Close** button and no save, rating, artwork, or lock editing controls. Tapping a
track's rating instead opens **Rate song** for MP3 files; other formats remain
read-only. Other metadata editing permissions remain unchanged, and the server
still enforces library grants.

Choose **Other > Replace file** from the song menu
to upload one non-empty audio file in the same format, up to 512 MB. Selecting
a file does not upload it: confirm **Replace File** to overwrite the song.
Convert other formats first; renaming the extension does not convert the audio.
This requires a server with the replacement API and job owner, contributor, or
administrator permission; Shared accounts and active jobs cannot use it.

Replacement overwrites audio and embedded tags, artwork, ratings, and lyrics
in every linked playlist. The server filename, playlist membership/order,
transcription lock, and other files (including NoVocals versions) stay intact.
Library and queued copies refresh, old transcription status is cleared, and
the current song reloads from the beginning without resuming paused playback.
Keep the app open during upload. If interrupted, refresh before retrying:
the server may already have completed the replacement.

**Transcribe lyrics** opens the server-compatible **Transcribe Song** options:
auto-detect or a supported language, Multilingual, a no-vocals karaoke version,
Viet Lyrics Fallback (locks the language to Vietnamese), and optional supplied
lyrics in Prompt, Align (default), or Correct mode. All toggles start off; supplied lyrics
must be nonblank and at most 100,000 characters.
**Generate NoVocals Only** hides those options and sends the boolean
`NoVocalsOnly: true` without language or lyrics fields. It generates an
accompaniment without transcribing or replacing existing lyrics.

For non-Shared accounts, transcription is enabled only when the server reports
the service as Active. Hover or long-press the disabled action for the explanation;
use the app's Refresh button after the service becomes available. Shared accounts
remain read-only and do not query the health endpoint.

The lock/unlock button at the top right of **Transcribe Song** hides all transcription
options when changing the lock; confirm **Lock transcription** or **Unlock transcription**
to save without sending a transcription request. Locked songs retain **Transcribe lyrics**
and offer **Generate NoVocals Only**, preserving the lock unless you explicitly unlock.
You can also change the lock in **Edit metadata**, then **Save**. Locking does not
prevent manual lyric editing.

While viewing lyrics, permitted MP3 editors can choose **Edit lyrics** in the
**Now Playing** bar's three-dot menu to edit both SYLT timestamps/text and USLT text, including
clearing either format. This action is hidden on the Player and Queue tabs.
Saving updates the displayed lyrics; canceling leaves them unchanged.

Library and queue tracks show an icon-only transcription status to the left of
the rating: request sent, AI transcription, Lyrics included, failed, interrupted,
or unknown (an unrecognized server status). Tracks without a transcription record
show no status. AI transcription and Lyrics included share the subtitles icon.
The request-sent icon spins while the request is pending, including in Now Playing.
The Player tab hides the completed “No-vocals version generated” status; it remains
available in Library and Queue. Other statuses and the Instrumental version action are unchanged.
Tap the icon for the status label, request/finish times, saved language and options, and any error;
tap X or outside the popup to close it. Supplied lyrics are never shown in the
popup. Status is read from each server track and refreshes every 10 seconds
while Library or Now Playing is visible, including queued songs from other pages,
and after a transcription request.

Library mutations use the server's compact, version-checked endpoints. Conflicts
refresh the library and require retrying the intended action. Ownership and
contributor restrictions are preserved; the server remains authoritative.
Removing a last song link can delete the physical file, and deleting a job
deletes it for all users. Both require confirmation. When removing a link deletes
the file, the completion message names the deleted song.

Choosing a Library song queues the entire matching playlist, folder, or search
result in the selected sort order, starting at that song, not just its visible
page. Regular songs exclude `[NoVocals]/` tracks from that queue; starting from a
NoVocals track includes both originals and NoVocals tracks. Playing a job starts
with the first playable original and excludes NoVocals tracks.
Queueing reuses the already-loaded selection without another track-list
request. **Add to queue** appends an individual song, including NoVocals tracks.
The Queue has independent page controls using **Settings > Server > Items per
page**. Browsing queue or library pages does not seek, pause, or replace playback.
When playback crosses a queue-page boundary (including shuffle and repeat), the
Queue follows the playing song's page. Paging and advancing use the in-memory
queue without track-list requests; shuffle covers the entire queue.
**Play next** and, for eligible tracks, **Add to playlist** are available under
**List actions** in every song menu. Only Queue rows offer **Remove from queue**;
it removes that occurrence without changing playlist membership. Only Library
rows offer **Move to playlist**, **Remove from playlist**, and **Add to queue**.
Drag a song's handle up or down to reorder the current queue page or an unfiltered playlist
page in Library. Hold near the list's top or bottom to scroll while dragging.
Manually reordering the queue turns shuffle off so playback follows the displayed
order, without restarting the current song or changing the source playlist.
Library dragging stays within the song's regular or expanded NoVocals group;
it is unavailable in All Music, folders, search results, and read-only libraries.
The three-dot menus no longer contain **Move up** or **Move down**; accessible
reorder actions are available on the drag handle instead.
In Queue only, swipe a song left to remove that occurrence without deleting the
song or changing its playlist membership. Short, canceled, or rightward swipes
do not remove songs.

Only the expanded player's three-dot menu beside **Settings** has **Queue list actions**
above the song's sections.
Choose **Save As New Playlist**, enter a name, and choose a destination folder
(the library root by default). The entire queue is saved in its displayed order,
including tracks on other pages, with duplicate songs included only once.
Playback, the queue, and source files and playlists are unchanged. If saving fails
after creation, retry finishes saving to the same playlist rather than creating
another. Shared accounts cannot save queues. This requires the server's
`POST /api/library/playlists/:id/queue` endpoint.

The selected playlist or folder, full queue order, current song and playback position,
shuffle, and repeat are saved on this device. Reopening after the app has stopped
opens Now Playing's Queue tab when a saved queue is available, scrolled to the
current song, or Library when the queue is empty. In landscape, the queue remains
beside the Player and Lyrics tabs and opens at the current song.
The saved queue is restored paused; press Play to continue from the saved timestamp.
When the current song or video is private or was queued from a private playlist,
saved playback is cleared, so it will not load when the app restarts. This does not
stop live or background playback; playing a public item allows saving again.
Private playlist visits do not replace the last saved non-private playlist or folder.
After leaving private media, returning to the app opens that non-private selection,
or All Music if it is missing, private, or unavailable. Background playback is unchanged.
Back from a playlist's track list opens the Library browser.
Position is checkpointed every 30 seconds while playing and on seeks, pauses, queue
changes, leaving the foreground, and service shutdown. Reopening while background playback continues does
not interrupt it. Sign-out, session expiry, or switching accounts/servers clears
the saved state; a removed playlist falls back to All Music.

The current audio track is also cached on this device, with a background download filling
its remaining bytes once playback starts (not the rest of the queue). Reopening
reuses those bytes, including seeks; interrupted downloads fetch only missing
ranges. Linked song videos played as original files use the same persistent
cache. Enable **Settings → Server → Cache videos** to also cache standalone
videos (off by default). Original files fill in the background after playback
starts; HLS segments are saved as they are read. Linked videos also save HLS
segments. Cache reads take priority over network reads, including repeated seeks,
and fully cached originals reopen before making any server preparation request.
HLS playback still fetches fresh playlists so growing server transcodes remain
up to date; only missing media bytes are fetched. Disabling **Cache videos** stops
standalone background downloads and prevents new standalone cache writes, but
existing cached bytes remain readable. Closing the linked-video display or backgrounding the app
releases its player and cancels outstanding preparation.
Settings → Server → Offline cache size sets this device's
shared audio/video cache limit: 32 (default), 64, 128, 256, or 512 MiB, or
1, 5, 20, or 100 GiB. An older 2 GiB selection migrates to 1 GiB to avoid silently
increasing storage use. Large limits are ceilings, not reserved disk space;
cache writes are best effort if the device runs out of storage.
The setting shows the current account's used cache space out of the selected limit,
and updates while Settings is visible as media is cached or evicted.
The choice persists across restarts and takes effect without restarting playback;
reducing it immediately evicts least recently used media. It is isolated by server
and account and cleared on sign-out,
session expiry, or account/server changes. Cache failures fall back to streaming.
Successful file replacements and metadata/lyrics edits invalidate the affected
audio, even when its stream URL stays the same.
This is best-effort reuse, not an offline library: evicted data, incomplete tracks,
and tracks larger than the cache can still need the server.

When no app activity is resumed (including screen lock), phone library, job, health,
settings, and update checks stop. Non-playback reads are canceled and deferred
until the app resumes; new mutations wait for the foreground. In-flight mutations
and imports are canceled on backgrounding, never replayed, and report that server
changes may already have completed; refresh before retrying. Song streams and song information remain available
for background playback. Android Auto can also request the signed-in account's
catalog and thumbnail covers while the phone is locked, without restarting any phone polling.
UI position polling, edge animation, and PCM metering
stop in the background; metering also stays off when edge lighting is disabled
and no audio visualizer is displayed.
These changes reduce background network traffic, CPU work, and storage writes
without stopping the playback service.
Tap the mini-player's artwork or song information to expand the dedicated
**Now Playing** overlay from the mini-player. The toolbar or system **Back** button
collapses it back to the underlying Library or Settings page without recreating
that page. Library scroll position, expanded NoVocals groups, and browser folder
are retained, including when the activity is recreated. Covered pages cannot
receive touch, keyboard, or accessibility interaction. The transition respects
Android's animation duration setting. There is no bottom navigation bar in portrait or landscape.
The Library top bar contains a content-width playlist/folder selector and a
**Search** icon. Tap Search to expand and focus the input; closing search clears
the filter. There is no top-bar play button; tap a song to queue the full selection.
In the playlist/folder browser, system **Back** moves up one folder at a time,
just like **Parent folder**, and closes the portrait browser only at the library
root. The landscape browser also navigates to the parent folder on Back.
Swiping down or tapping outside the portrait browser still closes it directly.
On each library page, `[NoVocals]/` tracks appear after originals in a collapsed
**[NoVocals]** section. Expanding it keeps playback and track actions associated
with the original page indices.
Choose **New playlist** beside the folder-creation button in the library browser,
enter a playlist name, and tap **Create**. No URL or files are required. The empty
playlist is created at the library root and selected automatically; use its menu
to move it into a folder. Names are limited to 200 characters. Shared accounts
cannot create playlists. This requires server support for
`POST /api/library/playlists`.
Choose **Edit playlist** from a playlist's three-dot menu to change its name,
privacy, or folder location. Owners and administrators can rename ordinary
playlists; only owners can change privacy. Contributors can change location in
their own library, but cannot rename or change privacy. Protected Individual
Songs/Videos keep their fixed names. Shared accounts cannot edit, and active
downloads must finish first. Changes are applied only with **Save changes**;
sharing is disabled until edits are saved or discarded. Saves use separate server
requests: if one fails, the dialog stays open with an error and reloads the
library before retrying, since earlier changes may already have succeeded.
In the playlist/folder browser, open a playlist's three-dot menu and choose
**Share Playlist**, then **Generate public link** and **Copy link**. Owners,
contributors, and administrators can share non-private playlists; shared accounts
cannot. Anyone with the link can listen, read lyrics and metadata, and download
eligible public audio without signing in, but cannot edit it. Private and
unshareable songs are excluded, and the link reflects current playlist contents.
This requires a server with playlist-sharing support.
Open **Settings** from the upper-right gear, to the right of **Refresh**, and
expand **Server**, then select **Jobs** to add downloads or manage server jobs.
In **Now Playing**, the Player, Lyrics, and Queue tabs retain all playback controls.
The header shows the current song name on every tab, with its playlist or queue
underneath; long song names scroll without crowding the three-dot menu.
On the audio **Player** tab, select **Visualizer** to replace album
artwork with visuals driven by the decoded music. While selected, the dropdown
offers **Waveform**, **Amplitude bars**, and **Radial pulse**. Switching back
to **Album art** restores the artwork and hides the dropdown. Your choices are saved on this device
across navigation, song changes, rotation, and app restarts; video playback keeps
its video display.
Visuals stop animating when paused, buffering, or in the background, and respect
disabled system animations. They work independently of edge lighting, require no
microphone permission, and do not change the sound. Outputs that bypass decoded
PCM processing show a stationary visual instead.
On the full-size **Player** tab, swipe left for the next song or right for the previous song;
the artwork or visualizer follows your finger and settles back when the gesture ends.
Lyrics and Queue gestures never skip songs. When both lyric sources are available,
tap the selected **Lyrics** tab again to alternate between **SYLT** (synchronized)
and **USLT** (plain) lyrics. Each new song starts with SYLT when available.
Tap the **Expand lyrics to full screen** overlay in the upper-right corner of the
lyrics section to hide the app navigation and playback controls while reading.
The overlay does not reserve a separate toolbar row.
Use the **SYLT/USLT** button to switch available sources; synchronized
lyrics still follow playback and support tap-to-seek. Tap **Exit full screen lyrics**
or press Android Back to return to the Lyrics tab without interrupting playback.
Manually scrolling SYLT lyrics pauses auto-scrolling, even if the current line
remains visible. Tap a lyric line to seek to it and resume auto-scrolling.
Pinch in or out on either lyrics display to resize the text (75%–200%).
The size is remembered on this device across songs, tab changes, and app restarts.
The playback position slider still seeks within the current song.
Organization remains shared with the web client; selecting **Server theme** also
uses the web client's saved colors and light/dark preference. Advanced server
administration and passkey enrollment use the existing browser settings UI;
they may require a separate browser passkey login.

There is no managed offline library, whole-device audio scan, casting,
automatic playback after process death, or automatic background
upload/download retry. Saved files and export ZIPs go to the document location
the user chooses, not an app-managed offline library. Media uses device-supported
Media3 codecs. Imports and file saves should stay in the foreground; rotation
is supported, process termination cancels them. Canceling a request does not
guarantee cancellation of a server mutation already in progress.

## Blue Wave Appearance

The Android app defaults to the reference-inspired Blue Wave appearance: near-black
surfaces, cyan controls, original blue-ribbon bitmap artwork, Space Grotesk headings,
and Manrope body text. Real album covers remain unchanged. **Settings > Appearance**
can switch back to **Server theme** without overwriting the web client's preferences.
The choice is stored on this device. Authentication still uses the primary server.
Server theme choices are Midnight blue, Royal purple, Gold, Green, Pink, and Black.
Porcelain is no longer available; saved Porcelain selections use Green in the app
without changing light/dark mode. The server preference is updated only when you
change the theme or mode.
The server's **Black** theme uses neutral charcoal surfaces with yellow accents in
dark mode, and gray/white surfaces with darker gold accents in light mode.

**Settings > Appearance > Skins** adds optional illustrated backgrounds alongside
the color themes. **Ocean Moonlight** is enabled by default; saved skin choices and
disabled settings are preserved. The selected skin name appears beside the toggle,
even when skins are off. With skins on, tap the name to open a
scrollable preview dialog, then select a skin to apply it and close the dialog:

- **Cherry Blossom Sunset** — flowing blossoms and windblown petals over a sunset.
- **Starry City Sunset** — a star-filled sky above a city skyline and sunset.
- **Ocean Wave** — a whale, dolphin, and anchovies swimming through a wave at sunset.
- **Ocean Moonlight** — a bright moon above the ocean horizon, reflected on the water.
- **Galaxy** — three different galaxies amid a field of stars.
- **Tropical** — a coconut palm in front of a beach sunset.
- **Mechanics** — interlocking gears and metal mechanisms.
- **Aurora Borealis** — luminous northern lights above snowy pines.
- **Desert Dunes** — golden sand ridges beneath a hazy desert sun.
- **Bamboo Grove** — misty green bamboo surrounding a quiet forest path.
- **Autumn River** — amber foliage along a winding reflective river.
- **Alpine Dawn** — snow-capped peaks reflected in a still mountain lake.
- **Rainy Window** — rain-speckled glass with softly glowing city lights.
- **Volcanic Ember** — glowing lava flowing through dark volcanic rock.
- **Crystal Cavern** — luminous crystal facets in a violet underground cave.
- **Paper Lanterns** — warm hanging lanterns above twilight rooftops.
- **Synthwave Grid** — a striped neon sun over a retro perspective grid.

All 17 are original bundled vector images, available offline without downloads.
The toggle and selected skin are remembered on this device; turning skins off
restores the normal background without forgetting the selection. Skins work with
Blue Wave and every server color theme in light or dark mode, without changing
server preferences or album covers. A theme-colored overlay keeps text readable.

**Settings > Appearance > Edge lighting** is enabled by default unless previously
turned off; saved preferences are preserved. When enabled, it
expands alphabetized, horizontal choices that wrap on smaller screens:
**Audio waveform** (a border shaped by decoded PCM audio samples),
**Circulating** (a smooth two-highlight gradient completing a lap every 12 seconds),
**Circulating Waveform** (the circulating highlights along an audio waveform border),
**Oscillation** (audio-reactive ripples), and **Vibration** (a rapidly pulsing
border, not phone vibration). **Circulating Waveform** is the default style;
previously saved style choices are preserved. The switch and selected style
are remembered on this device, including when lighting is turned off.

While music is playing, the selected effect follows the app and Now Playing page
edges in the current theme's accent color. It does not change the sound or record
the microphone. Lighting stops when paused, buffering, or in the background;
disabling system animations leaves a stationary glow. Audio outputs that bypass
PCM processing still show a glow; the two circulating styles retain moving highlights.

In Settings, **Jobs** is inside **Server**. App update buttons are
arranged side by side. **Library backup** and **Server** start collapsed and can
be expanded by tapping their headings.
Shared accounts hide **Jobs** and **Library backup** using the server's user role
from app sign-in and `/api/auth/me`. User details refresh at startup and while
Settings is open; Shared accounts do not poll backup or health endpoints.

**Device Permissions** starts collapsed regardless of notification and battery
permissions. Expand it to open Android notification or battery settings; returning
to the app keeps your chosen expansion state. Debug logging starts collapsed
unless enabled. Either section can be expanded manually.

Artwork and fonts ship in the APK and work offline. Both fonts use the SIL Open Font
License; their notices are bundled under `app/src/main/assets/font-licenses`.
Native UI tests render login, library, and player previews into
`app/build/outputs/ui-previews`. They include an 800dp tablet and a 320dp phone
at 150% text size, and check visible artwork, text, and control bounds. The previews
use sample track metadata, not account data.

## Song and Playlist Privacy

Owners can choose **Make song private** / **Make song public** from song options
in Library, Now Playing, or the mini-player. Playlist options in the library
browser provide **Make playlist private** / **Make playlist public**, including
Individual Songs and Individual Videos. Contributors, shared accounts, and other
administrators cannot change privacy.

Private source playlists restrict their songs too; inherited privacy must be
changed on the source playlist or original song. Making a playlist public again
does not clear individually private songs. The Individual Songs/Videos setting
only hides that library playlist, not its source files. Private songs cannot
generate public share links, and existing links stop working while the source is
private. Previously downloaded copies cannot be recalled. Requires a server with
privacy support (ssMusic_Server PR #21).

### Encrypted playlists, PIN folders, and tertiary access

On current servers, private playlist files and derived server caches are encrypted
at rest. Encryption and authorized decryption are performed by the server; the app
uses the existing authenticated HTTPS streams, including seeking. This does not
add device-side file encryption or recall copies already downloaded elsewhere.

Choose **Create folder** or a folder's **Folder access** menu to require a
6–12-digit PIN, change its PIN, or remove the requirement. Leave an existing
folder's new PIN blank to keep it. Tapping a locked folder prompts for its PIN;
five incorrect attempts cause a 15-minute server lockout. Unlocks belong to the
current account, server address, and sign-in session. The app keeps the separate
folder-grant cookie only in memory, alongside (never instead of) the bearer token.
Closing the app process requires unlocking again. Android Auto directs you to
unlock on the phone while parked.

Use **Lock folder** to relock the folder and its descendants. Relocking or
changing PIN protection stops playback and clears the queue, metadata/artwork
caches, and offline audio on this device so delivered data cannot bypass the new
lock. If a folder was unlocked during an earlier process, its delivered cache and
saved queue are also discarded at the next startup. Refresh reconciles locks
changed elsewhere. Folder PINs only control browsing/access: they do not encrypt
folder contents or replace private-playlist ownership checks.

Folder creation and **Folder access** also offer **Tertiary Access Only**.
This option is independent of the PIN requirement: no PIN is needed unless
**Require folder PIN** is enabled separately. The folder and its descendants
are hidden outside the configured tertiary address; a valid LAN-first connection
to that address can access them. Ordinary renames and moves preserve the setting.
Changing it clears delivered media and queues, even if the request is interrupted.
The server validates its tertiary configuration and enforces access restrictions.

In **Edit playlist**, owners can make the playlist private and enable
**Tertiary address only**. The server validates that its tertiary origin is
configured. LAN-first playback uses the existing LAN hostname/session for both
library and media access whenever valid; when that hostname is the tertiary
origin, restricted playlists are shown without separate tertiary setup. They
remain hidden at other addresses. Primary and LAN folder grants are kept
separately and never forwarded between origins. Opening a locked folder prompts
for its PIN at the address currently in use, including LAN; no settings visit is
required. Administrators can recover forgotten folder PINs in the server's web
administration. Older servers retain their existing privacy support but do not
provide PIN or tertiary controls.

## Permissions and Background Playback

| Permission | Purpose |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Server API and streaming |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Media3 foreground playback service |
| `WAKE_LOCK` | Keep CPU/network active only while Media3 needs them for playback |
| `POST_NOTIFICATIONS` | Requested on the first playback action on Android 13+ |

Notification denial does not block music. Media-session notifications are exempt
from Android's general notification permission requirement; the runtime request
also gives users an explicit notification choice. Settings links to the Android
notification page after denial.

The player lives in a Media3 `MediaLibraryService`, not the activity. Media3 supplies
foreground/media notifications, lock-screen and Bluetooth/headset transport
controls, audio focus, and pause-on-headphone-disconnect behavior. Music continues
when navigating, locking the screen, or dismissing the activity while playing.
Pause/stop, sign-out, Android's explicit **Stop** action, force-stop, and process
termination are respected. Hardware volume keys adjust media volume.

There is no separate Android runtime permission named "background play". The
declared `mediaPlayback` foreground-service type is the supported mechanism.
The app does not request battery-optimization exemption, microphone, contacts,
Bluetooth scanning, broad storage access, or `READ_MEDIA_AUDIO` because it neither
records nor scans the device library. The Storage Access Framework grants access
only to explicitly selected documents. Some manufacturers add battery controls;
the app links to Android app settings without automatically requesting unrestricted
battery access.

The exported media session admits the app, Android-trusted media controllers,
and verified Google car/assistant hosts. Only the phone controller can submit
track details; external controllers select from the account's catalog by ID or
search. The service rebuilds and validates stream URLs. Lint's exported-service and user-CA warnings
are deliberate, reviewed self-hosted media-app tradeoffs, not disabled TLS checks.

## Metadata artwork performance

Now Playing and the mini-player still use the image embedded in the song metadata,
not the Library/Queue AVIF thumbnail. Decoded images are shared in a memory-only
16 MiB cache (including retained Base64 keys), with bounded concurrent work.
The requested resolution follows the view's pixel size, capped at the existing
1024-pixel limit. Larger cached images can serve smaller views; opening the full
Player upgrades a small cached image when necessary. Switching tabs no longer
requires decoding an already cached image again.

Library and Queue thumbnails share a separate memory-only decoded-image cache,
bounded to 8 MiB and 128 entries. Keys include the account/session and full artwork
URL, including its revision. Cached thumbnails display immediately after scrolling,
player round trips, or activity recreation; concurrent requests for the same
thumbnail share one download and decode. Downloads still pause in the background.

Recent typed metadata is retained for up to five minutes in a 16-entry,
8 MiB estimated-size cache, keyed by account/session and song/artwork revisions.
After the current metadata is ready and buffering ends, a foreground-only,
350 ms delayed request can warm the next song's metadata. It never walks the
whole queue, skips shuffle and repeat-one, and cancels when the queue, account,
current song, or foreground state changes. Edits, replacements, and observed
artwork/transcription revisions invalidate affected metadata.

Account/session changes invalidate artwork caches, and stale in-flight reads
cannot repopulate them. Changed image content has a different cache key, and eviction never recycles images that
may still be displayed. Existing encoded-size and AVIF allocation limits remain
in effect.

To compare loading stages, enable **Settings > Debug logging > Full**, clear the
log, and separately try a first play, returning to a recently played song, and
opening the full Player from the mini-player. Logs contain only event labels,
timestamps, and numeric durations (`duration_us`), never song names, artwork,
URLs, or credentials:

- `METADATA_DOWNLOAD`: request start through complete response-body download.
- `METADATA_JSON` / `METADATA_CONVERTED`: JSON parsing / typed metadata conversion.
- `METADATA_CACHE_HIT`: metadata reused without another request.
- `ARTWORK_DECODED`: Base64 conversion and image decoding.
- `ARTWORK_CACHE_HIT`: an existing decoded image reused.
- `ARTWORK_DISPLAYED`: artwork input becoming available in the view through its
  first draw (including decode waiting), not a hardware presentation timestamp.

Compare equivalent songs/devices; metadata prefetch can also emit request timings.
No fixed latency improvement is assumed. If uncached `METADATA_DOWNLOAD` dominates,
a separate binary endpoint for the embedded metadata image would avoid the
Base64/lyrics payload overhead. That requires investigation in the server
repository; this client does not invent an endpoint or replace metadata artwork
with thumbnails.

## Verification

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :app:assembleDebugAndroidTest
# Requires a connected emulator/device:
.\gradlew.bat :app:connectedDebugAndroidTest
```

Local tests cover RFC 7636 PKCE, callback tampering/replay prerequisites, URL
boundaries, response models, HTTPS bearer/exchange/logout behavior, expiry/401,
redirect rejection, binary downloads, narrow-screen track actions, stable
playlist identity, and declared permissions. Native Compose tests use Robolectric.
The editable-dialog test is an instrumentation test: Windows Robolectric stalled
in dialog text-layout idling, so that case needs a real Android runtime.

Before distributing, validate on Android 13 and Android 15/16, plus the oldest
Android version you support:

- Existing passkey login, cancellation, registration/approval, app process death
  while the browser is open, duplicate/invalid callbacks, logout and expiry.
- Notification allow/deny, locked-screen playback, activity dismissal, headset
  unplug, Bluetooth controls, audio-focus interruption, and Android's Stop action.
- Narrow screens, large fonts, rotation, editable dialogs, video rendering,
  seeking, lyrics, queue changes, and real album artwork.
- Imports, expired document grants, canceled transfers, large exports, library
  version conflicts, permissions for contributors, and private-CA trust.

No physical device/emulator was connected during initial implementation; real
passkey-provider behavior, foreground-service behavior on devices, and the
instrumentation test still need that verification.