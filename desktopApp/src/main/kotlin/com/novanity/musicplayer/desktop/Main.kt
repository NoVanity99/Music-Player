package com.novanity.musicplayer.desktop

import kotlinx.coroutines.delay
import com.novanity.musicplayer.data.DownloadsRepository
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.novanity.musicplayer.data.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.novanity.musicplayer.AppGraph
import com.novanity.musicplayer.data.PathLabels
import com.novanity.musicplayer.data.ThemeMode
import com.novanity.musicplayer.data.db.AppDatabase
import com.novanity.musicplayer.data.db.AppDatabase.Companion.configure
import com.novanity.musicplayer.desktop.audio.FfmpegPlayerController
import com.novanity.musicplayer.lyrics.LyricsLoader
import com.novanity.musicplayer.update.UpdateManager
import com.novanity.musicplayer.platform.LocalPlatform
import com.novanity.musicplayer.ui.LibraryViewModel
import com.novanity.musicplayer.ui.MusicPlayerRoot
import com.novanity.musicplayer.ui.PlayerViewModel
import com.novanity.musicplayer.ui.RootUiState
import com.novanity.musicplayer.ui.Tab
import com.novanity.musicplayer.ui.components.ArtworkLoader
import com.novanity.musicplayer.ui.theme.MusicPlayerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import org.jetbrains.skia.Image
import java.awt.Dimension
import java.io.File

/** Everything the desktop app needs, built once at startup. */
class DesktopApp {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val graph = AppGraph(
        databaseFactory = {
            Room.databaseBuilder<AppDatabase>(File(DesktopPaths.dataDir, AppDatabase.FILE_NAME).absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .configure()
                .build()
        },
        storeFactory = { name ->
            val file = File(DesktopPaths.dataDir, "$name.properties")
            // The cloud address and key: readable by this user account only.
            if (name == "cloud_secure") runCatching {
                if (!file.exists()) file.createNewFile()
                file.setReadable(false, false); file.setWritable(false, false)
                file.setReadable(true, true); file.setWritable(true, true)
            }
            PropertiesStore(file)
        },
        appScope = scope,
        httpGet = { url, headers ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                // The song list of a big library can be several megabytes.
                val (status, body) = com.novanity.musicplayer.updatecore.UpdateCore.getText(url, BIO_USER_AGENT, 32_000_000, headers)
                com.novanity.musicplayer.data.HttpText(status, body)
            }
        },
        httpSend = { method, url, headers, body ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val (status, text) = com.novanity.musicplayer.updatecore.UpdateCore.sendJson(method, url, headers, body, BIO_USER_AGENT)
                com.novanity.musicplayer.data.HttpText(status, text)
            }
        },
        cloudFiles = DesktopCloudFiles(DesktopPaths.dataDir),
        builtInCloud = com.novanity.musicplayer.data.CloudConfig(System.getProperty("cloud.serverUrl").orEmpty(), System.getProperty("cloud.appKey").orEmpty()),
    )
    val library = LibraryViewModel(graph.musicRepository, graph.playlistRepository, graph.historyRepository, graph.favoritesRepository, graph.settings, graph.artistBios, graph.cloud, graph.downloads, graph.account, graph.social, graph.artistImages)
    val player = PlayerViewModel(FfmpegPlayerController(graph, scope) { message -> library.notify(message) }.let { graph.social?.wrap(it) ?: it }, graph.settings)
    val rootUi = RootUiState()

    /** Sharing a music folder with every device (Settings → Music server, for admins). */
    val musicHost = com.novanity.musicplayer.desktop.server.DesktopMusicHost(
        scope = scope,
        key = System.getProperty("cloud.appKey").orEmpty(),
        publish = { url, port ->
            val account = graph.account
            val body = kotlinx.serialization.json.buildJsonObject {
                if (url != null) put("url", kotlinx.serialization.json.JsonPrimitive(url)) else put("port", kotlinx.serialization.json.JsonPrimitive(port))
            }.toString()
            val response = account?.call("PUT", "/me/music-server", body)
            val reply = response?.let { r -> runCatching { kotlinx.serialization.json.Json.parseToJsonElement(r.body) as kotlinx.serialization.json.JsonObject }.getOrNull() }
            fun field(name: String) = (reply?.get(name) as? kotlinx.serialization.json.JsonPrimitive)?.content
            when {
                response == null -> Result.failure(Exception("Sign in with an admin account to share your music."))
                response.status in 200..299 -> {
                    graph.cloud.checkForChanges()
                    Result.success(field("musicServer") ?: url.orEmpty())
                }
                else -> Result.failure(Exception(field("message") ?: "Couldn't save the address (HTTP ${response.status})."))
            }
        },
        useLocal = { local -> graph.cloud.localMusicServer.value = local },
    )
    private val artwork = DesktopArtworkProvider { coverId -> graph.cloud.coverFile(coverId) }

    /** The mini player is open (the main window is hidden meanwhile). */
    var miniPlayer by mutableStateOf(false)

    /** Set by main(): closes the window so the updater can replace the app's files. */
    var exitApp: () -> Unit = {}
    val updates = UpdateManager(DesktopUpdatePlatform { exitApp() }, graph.settings, scope)

    init {
        ArtworkLoader.provider = artwork
        com.novanity.musicplayer.ui.components.Avatars.fetch = { url -> com.novanity.musicplayer.updatecore.UpdateCore.fetch(url, 2_000_000) }
        com.novanity.musicplayer.ui.components.Avatars.decode = { bytes -> org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }
        LyricsLoader.provider = DesktopLyricsProvider()
        PathLabels.roots = desktopStorageRoots()
        updates.checkOnLaunch()
    }

    /** Discord Rich Presence; the client ID is baked in at build time (see gradle.properties). */
    val presence = System.getProperty("discord.clientId")?.takeIf { it.isNotBlank() }?.let { DiscordPresence(it) }

    private val coverUploader = CoverUploader()

    /** Discord cover links by song id (null: the song has no cover, or the upload failed). */
    private val covers = MutableStateFlow<Map<Long, String?>>(emptyMap())
    private val coverRequests = mutableSetOf<Long>()

    private fun showPresence(presence: DiscordPresence) = scope.launch {
        var shown: PresenceActivity? = null
        try {
            combine(graph.settings.discordPresence, player.state, player.positionMs, player.speed, covers) { enabled, s, pos, speed, found ->
                val entry = s.current
                if (!enabled || entry == null || !s.isPlaying) return@combine null // cleared while paused or stopped
                val rate = speed.coerceAtLeast(0.1f)
                val start = System.currentTimeMillis() - (pos / rate).toLong()
                val song = entry.songId?.let { graph.musicRepository.songsById[it] }
                val album = song?.album.orEmpty()
                // The cover straight from our own server when the song has one there; otherwise the
                // file's own cover is put online (and the logo shows if there's none at all).
                val cloudCover = song?.coverId?.let { id -> graph.cloud.publicArtUrl(id) }
                if (song != null && cloudCover == null && song.id !in found) uploadCover(song)
                PresenceActivity(
                    title = entry.title,
                    artist = entry.artist,
                    album = album,
                    startMs = start,
                    endMs = if (s.durationMs > 0) start + (s.durationMs / rate).toLong() else null,
                    coverUrl = cloudCover ?: song?.let { found[it.id] },
                )
            }.collect { next ->
                // The position ticks constantly; only resend for a new song, play/pause, or a real seek.
                val same = next != null && shown != null && next.copy(startMs = 0, endMs = null) == shown!!.copy(startMs = 0, endMs = null) &&
                    abs(next.startMs - shown!!.startMs) < 2_000
                if (!same) {
                    shown = next
                    presence.update(next)
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            DiscordLog.write("Presence updates stopped: $e") // never fail silently again
        }
    }

    /** Reads the song's own cover and uploads it in the background; the presence updates when done. */
    private fun uploadCover(song: Song) {
        if (!coverRequests.add(song.id)) return
        scope.launch {
            val url = withContext(Dispatchers.IO) { artwork.coverJpeg(song)?.let(coverUploader::urlFor) }
            covers.update { it + (song.id to url) }
        }
    }

    /** Works through the download queue; picks up where it left off when the app starts again. */
    private fun runDownloads() {
        scope.launch {
            while (graph.downloads.processQueue() == DownloadsRepository.Outcome.RETRY_LATER) delay(30_000)
        }
    }

    // Start last: launching on Main.immediate runs this right away, so everything it uses
    // must already be initialised above.
    init {
        presence?.let(::showPresence)
        graph.downloads.startRunner = ::runDownloads
        runDownloads()
    }

    /** Stops playback and clears the Discord status; called before the app exits. */
    fun shutdown() {
        player.shutdown()
        presence?.close()
    }

    /** Keyboard shortcuts for the whole window (only keys the focused control didn't use). */
    /** Set by main(): true while a text field has the keyboard, so typing never triggers shortcuts. */
    var isTyping: () -> Boolean = { false }

    fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        // While typing, only Escape, the media keys and Ctrl shortcuts are ours.
        if (isTyping() && !ctrl && event.key !in setOf(Key.Escape, Key.MediaPlayPause, Key.MediaNext, Key.MediaPrevious, Key.F1)) return false
        when (event.key) {
            Key.Spacebar, Key.MediaPlayPause -> if (!MediaKeys.active || event.key == Key.Spacebar) player.togglePlayPause()
            Key.DirectionRight -> if (ctrl) player.nextTrack() else player.seekBy(if (shift) 30_000 else 5_000)
            Key.DirectionLeft -> if (ctrl) player.previousTrack() else player.seekBy(if (shift) -30_000 else -5_000)
            Key.DirectionUp -> player.changeVolume(+0.05f)
            Key.DirectionDown -> player.changeVolume(-0.05f)
            Key.M -> if (ctrl) miniPlayer = true else player.toggleMute()
            Key.S -> if (!ctrl) player.toggleShuffle() else return false
            Key.R -> player.cycleRepeat()
            Key.L -> library.currentLikeToggle(player)
            Key.F -> if (ctrl) library.selectTab(Tab.SEARCH) else return false
            Key.MediaNext -> if (!MediaKeys.active) player.nextTrack()
            Key.MediaPrevious -> if (!MediaKeys.active) player.previous()
            Key.Slash, Key.F1 -> rootUi.showShortcuts = true
            Key.Escape -> when {
                rootUi.showShortcuts -> rootUi.showShortcuts = false
                rootUi.nowPlayingOpen -> rootUi.nowPlayingOpen = false
                else -> return library.back()
            }
            else -> return false
        }
        return true
    }
}

private fun loadIcon(): BitmapPainter? = runCatching {
    val bytes = DesktopApp::class.java.getResourceAsStream("/icon.png")!!.readBytes()
    BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
}.getOrNull()

fun main() {
    application {
        val app = remember { DesktopApp() }
        val icon = remember { loadIcon() }
        app.exitApp = {
            app.shutdown()
            exitApplication()
        }
        val windowState = rememberWindowState(size = DpSize(1280.dp, 820.dp), position = WindowPosition(Alignment.Center))

        // (Not on macOS: the global key hook needs the Accessibility permission there, and
        // macOS already sends media keys to the app that's playing.)
        if (!DesktopPaths.isMac) DisposableEffect(Unit) {
            MediaKeys.start(
                onPlayPause = { app.player.togglePlayPause() },
                onNext = { app.player.nextTrack() },
                onPrevious = { app.player.previous() },
                onStop = { app.player.pause() },
            )
            onDispose { MediaKeys.stop() }
        }

        Window(
            onCloseRequest = {
                app.shutdown()
                exitApplication()
            },
            state = windowState,
            title = "Vanity Player",
            icon = icon,
            visible = !app.miniPlayer,
            undecorated = true, // the app draws its own title bar
            onKeyEvent = app::onKey,
        ) {
            window.minimumSize = Dimension(400, 640)
            // Compose gives its AWT component input-method requests only while a text field is focused.
            app.isTyping = { runCatching { window.mostRecentFocusOwner?.inputMethodRequests != null }.getOrDefault(false) }
            val frame = remember { WindowFrame(window) }
            val platform = remember { DesktopPlatformUi(window, app.presence?.status, openMiniPlayer = { app.miniPlayer = true }, musicHost = app.musicHost) }
            val themeMode by app.graph.settings.themeMode.collectAsStateWithLifecycle()
            val dark = when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            CompositionLocalProvider(LocalPlatform provides platform) {
                val accent by app.graph.settings.accent.collectAsStateWithLifecycle()
                val pureBlack by app.graph.settings.pureBlack.collectAsStateWithLifecycle()
                MusicPlayerTheme(darkTheme = dark, dynamicColor = false, accent = accent, pureBlack = pureBlack) {
                    val playerState by app.player.state.collectAsStateWithLifecycle()
                    // White controls over the full-screen player, theme colours elsewhere.
                    val overPlayer = app.rootUi.nowPlayingOpen && playerState.hasMedia
                    val chromeColor = if (overPlayer) Color.White else MaterialTheme.colorScheme.onSurface
                    val chromeBacking = if (overPlayer) Color.Black else MaterialTheme.colorScheme.surfaceContainerHighest
                    Surface(color = MaterialTheme.colorScheme.background) {
                        WindowChrome(frame, window, chromeColor, chromeBacking, onClose = app.exitApp) {
                            MusicPlayerRoot(app.library, app.player, app.rootUi, app.updates)
                        }
                    }
                }
            }
        }
        if (app.miniPlayer) MiniPlayerWindow(app, icon, onExpand = { app.miniPlayer = false })
    }
}

/** Wikipedia asks API clients to identify themselves. */
private const val BIO_USER_AGENT = "VanityPlayer/Desktop (https://github.com/NoVanity99/Music-Player)"
