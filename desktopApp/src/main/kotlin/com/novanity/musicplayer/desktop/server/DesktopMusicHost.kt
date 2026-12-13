package com.novanity.musicplayer.desktop.server

import com.novanity.musicplayer.desktop.DesktopPaths
import com.novanity.musicplayer.desktop.PropertiesStore
import com.novanity.musicplayer.platform.MusicHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The music server switch in Settings: shares a folder on this computer with every Vanity Player.
 * While it's on, the folder is rescanned every minute (so new music shows up by itself), the Mac
 * is kept awake, and this app plays straight from its own server.
 *
 * Other devices reach it without a tunnel: the router is asked to open the port (UPnP) and the
 * home's internet address is published to the account server, checked again every few minutes in
 * case it changes. An address typed by the owner (a tunnel, a domain) is used instead when set.
 *
 * [publish] tells the account server the address: the given url, or (null) this computer's own
 * address with the port. It returns the address saved, or the failure as an exception.
 * [useLocal] points this app at its own server (null when sharing stops).
 */
class DesktopMusicHost(
    private val scope: CoroutineScope,
    private val key: String,
    private val publish: suspend (url: String?, port: Int) -> Result<String>,
    private val useLocal: (String?) -> Unit,
    private val store: PropertiesStore = PropertiesStore(File(DesktopPaths.dataDir, "music_server.properties")),
) : MusicHost {
    private val library = FolderLibrary(
        indexFile = File(DesktopPaths.dataDir, "music-server/index.json"),
        coversDir = File(DesktopPaths.dataDir, "music-server/covers"),
        readTags = TagReader::read,
    )

    private val _state = MutableStateFlow(
        MusicHost.State(
            sharing = false,
            folder = store.getString(KEY_FOLDER).orEmpty(),
            port = store.getInt(KEY_PORT, DEFAULT_PORT),
            publicUrl = store.getString(KEY_URL).orEmpty(),
            status = "Off",
        )
    )
    override val state: StateFlow<MusicHost.State> = _state.asStateFlow()

    private var server: MusicServer? = null
    private var loop: Job? = null
    private var awake: Process? = null
    private val scanLock = Mutex()

    init {
        // Pick up where it was left: sharing comes back on when the app starts.
        if (store.getBoolean(KEY_SHARING, false) && _state.value.folder.isNotBlank()) setSharing(true)
    }

    override fun setFolder(path: String) {
        store.putString(KEY_FOLDER, path)
        _state.update { it.copy(folder = path, error = null) }
        if (_state.value.sharing) rescan()
    }

    override fun setPort(port: Int) {
        if (port !in 1024..65535) return
        store.putInt(KEY_PORT, port)
        _state.update { it.copy(port = port) }
        if (_state.value.sharing) { stop(); start() }
    }

    override fun setPublicUrl(url: String) {
        val clean = url.trim().trimEnd('/').let { if (it.isNotEmpty() && !it.startsWith("http")) "https://$it" else it }
        store.putString(KEY_URL, clean)
        _state.update { it.copy(publicUrl = clean, error = null) }
        scope.launch(Dispatchers.IO) { announce() }
    }

    override fun setSharing(on: Boolean) {
        store.putBoolean(KEY_SHARING, on)
        if (on) start() else stop()
    }

    override fun rescan() {
        scope.launch(Dispatchers.IO) { scanNow() }
    }

    private fun start() {
        val folder = File(_state.value.folder)
        if (!folder.isDirectory) {
            _state.update { it.copy(sharing = false, error = "Choose the folder your music is in first.") }
            return
        }
        val s = try {
            MusicServer(library, key, _state.value.port).also { it.start() }
        } catch (e: Exception) {
            _state.update { it.copy(sharing = false, error = "Port ${it.port} is in use by another app. Pick another port.") }
            return
        }
        server = s
        _state.update { it.copy(sharing = true, error = null, status = "Starting...") }
        keepAwake(true)
        loop = scope.launch(Dispatchers.IO) {
            scanNow()
            useLocal("http://127.0.0.1:${s.port}")
            var minutes = 0
            while (isActive) {
                if (minutes % ANNOUNCE_EVERY_MIN == 0) announce()
                delay(RESCAN_MS)
                minutes++
                scanNow()
            }
        }
    }

    private fun stop() {
        val port = _state.value.port
        if (server != null && _state.value.publicUrl.isBlank()) scope.launch(Dispatchers.IO) { RouterPort.close(port) }
        loop?.cancel()
        loop = null
        server?.stop()
        server = null
        keepAwake(false)
        useLocal(null)
        _state.update { it.copy(sharing = false, scanning = false, status = "Off", reach = "") }
    }

    private suspend fun scanNow() = scanLock.withLock {
        val folder = File(_state.value.folder)
        if (!folder.isDirectory) {
            _state.update { it.copy(error = "The music folder can't be found. Is the drive connected?") }
            return@withLock
        }
        _state.update { it.copy(scanning = true) }
        try {
            val count = library.scan(folder) { done, total ->
                _state.update { it.copy(status = "Reading new music: $done of $total") }
            }
            _state.update { it.copy(songs = count, status = statusLine(count), error = null) }
        } catch (e: Exception) {
            _state.update { it.copy(error = "Couldn't read the folder: ${e.message}") }
        } finally {
            _state.update { it.copy(scanning = false) }
        }
    }

    private fun statusLine(count: Int) =
        "Sharing $count ${if (count == 1) "song" else "songs"} on port ${_state.value.port}"

    /** Opens the router port if needed and tells everyone's apps where to stream from (admins only). */
    private suspend fun announce() {
        if (!_state.value.sharing) return
        val port = _state.value.port
        val typed = _state.value.publicUrl
        var url: String? = typed.ifBlank { null }
        if (url == null) {
            val router = RouterPort.open(port)
            _state.update { it.copy(reach = router.message) }
            // The router's own idea of the internet address is the IPv4 one devices will use.
            if (router.ok && router.externalIp != null) url = "http://${router.externalIp}:$port"
        } else {
            _state.update { it.copy(reach = "Using the address you entered") }
        }
        publish(url, port)
            .onSuccess { address -> _state.update { it.copy(address = address, error = null) } }
            .onFailure { e -> _state.update { it.copy(error = e.message ?: "Couldn't publish the address.") } }
    }

    /** On a Mac, `caffeinate` keeps it from sleeping while the music is shared (until the app quits). */
    private fun keepAwake(on: Boolean) {
        awake?.destroy()
        awake = null
        if (on && DesktopPaths.isMac) {
            awake = runCatching {
                ProcessBuilder("caffeinate", "-i", "-s", "-w", ProcessHandle.current().pid().toString()).start()
            }.getOrNull()
        }
    }

    companion object {
        const val DEFAULT_PORT = 8787
        private const val RESCAN_MS = 60_000L
        /** How often (in minutes) the router port and the home's address are checked again. */
        private const val ANNOUNCE_EVERY_MIN = 5
        private const val KEY_FOLDER = "folder"
        private const val KEY_PORT = "port"
        private const val KEY_URL = "public_url"
        private const val KEY_SHARING = "sharing"
    }
}
