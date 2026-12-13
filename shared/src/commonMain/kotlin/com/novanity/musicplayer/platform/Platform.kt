package com.novanity.musicplayer.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novanity.musicplayer.data.Song

/** Simple persistent key-value storage (SharedPreferences on Android, a properties file on desktop). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, default: Long): Long
    fun putLong(key: String, value: Long)
    fun getFloat(key: String, default: Float): Float
    fun putFloat(key: String, value: Float)
    fun getStringSet(key: String): Set<String>?
    fun putStringSet(key: String, value: Set<String>)
}

/** Where songs come from: MediaStore on Android, a folder walk with tag reading on desktop. */
interface LibrarySource {
    /** Every song this source can see in [included] folders (filtering happens in the repository). */
    suspend fun scan(included: Set<String>, excluded: Set<String>): List<Song>

    /**
     * Looks for files in the chosen folders that [scan] doesn't know about yet and makes them
     * visible. Returns true if a rescan is worthwhile.
     */
    suspend fun indexNewFiles(included: Set<String>, excluded: Set<String>): Boolean

    /** Calls [onChange] when the underlying library changes (optional). */
    fun observeChanges(onChange: () -> Unit) {}

    /** No local files at all. */
    object None : LibrarySource {
        override suspend fun scan(included: Set<String>, excluded: Set<String>): List<Song> = emptyList()
        override suspend fun indexNewFiles(included: Set<String>, excluded: Set<String>): Boolean = false
    }
}

/** Decodes a song's artwork to an image of roughly [sizePx] square. */
fun interface ArtworkProvider {
    suspend fun load(song: Song, sizePx: Int): ImageBitmap?
}

@Immutable
data class StorageRoot(val label: String, val path: String, val removable: Boolean)

@Immutable
data class FolderEntry(val name: String, val path: String)

@Immutable
data class DirectoryListing(val folders: List<FolderEntry>, val audioFileCount: Int)

/** Platform capabilities the shared UI needs. */
interface PlatformUi {
    /** True on Windows/desktop: enables the wide layout, hover affordances and keyboard hints. */
    val isDesktop: Boolean
    val supportsDynamicColor: Boolean
    val supportsBlur: Boolean
    val supportsDiscordPresence: Boolean
    val supportsEqualizer: Boolean

    /** Switches to the compact always-on-top player window, where there is one (desktop). */
    val openMiniPlayer: (() -> Unit)? get() = null

    /** Sharing a music folder with every device (the Mac app); null where it isn't offered. */
    val musicHost: MusicHost? get() = null

    /** What Discord Rich Presence is doing right now, for Settings; null where it isn't supported. */
    val discordStatus: kotlinx.coroutines.flow.StateFlow<String>? get() = null

    /**
     * Width taken by the floating minimize / maximize / close buttons in the window's top-right
     * corner (desktop). Whatever sits in that corner keeps this much room free.
     */
    val windowControlsWidth: Dp get() = 0.dp

    fun dynamicColorScheme(dark: Boolean): ColorScheme?

    fun storageRoots(): List<StorageRoot>

    /** Lists subfolders of [path]; null if it can't be read. Called off the main thread. */
    fun listDirectory(path: String): DirectoryListing?

    /** Returns a launcher for the OS's own folder picker; the callback gets an absolute path. */
    @Composable
    fun rememberSystemFolderPicker(onPicked: (String) -> Unit): () -> Unit

    /**
     * A launcher for choosing a picture from the device. The callback gets it as a small square
     * JPEG (cropped to the middle, at most 320 px), ready to upload. Null where there's no picker.
     */
    @Composable
    fun rememberImagePicker(onPicked: (ByteArray) -> Unit): (() -> Unit)? = null

    /** Band layout + presets of the system equalizer (Android), or null where there is none. */
    val equalizer: EqualizerInfo? get() = null

    /**
     * Android: asks the user to approve a folder so .lrc files can be read (scoped storage).
     * Returns null where no extra access is needed.
     */
    @Composable
    fun rememberLyricsAccessRequest(onGranted: () -> Unit): ((folder: String) -> Unit)? = null
}

val LocalPlatform = staticCompositionLocalOf<PlatformUi> { error("No PlatformUi provided") }

@Immutable
data class EqBand(val centerHz: Int, val minLevel: Int, val maxLevel: Int)

@Immutable
data class EqualizerInfo(val bands: List<EqBand>, val presets: List<String>)

/**
 * This computer serving a folder of music to every Vanity Player: the songs, covers and library
 * list the apps used to get from the cloud. Runs while the app is open.
 */
interface MusicHost {
    data class State(
        val sharing: Boolean = false,
        val folder: String = "",
        val port: Int = 8787,
        /** An address typed by the owner (blank: found automatically). */
        val publicUrl: String = "",
        /** The address everyone's apps stream from right now. */
        val address: String = "",
        /** How the internet reaches this computer: the router port, or what to do when it can't. */
        val reach: String = "",
        val songs: Int = 0,
        val scanning: Boolean = false,
        /** What's happening, in a few words. */
        val status: String = "",
        val error: String? = null,
    )

    val state: kotlinx.coroutines.flow.StateFlow<State>
    fun setFolder(path: String)
    fun setSharing(on: Boolean)
    fun setPort(port: Int)
    /** Saves an address typed by the owner (blank to find it automatically) and tells everyone's apps. */
    fun setPublicUrl(url: String)
    fun rescan()
}
