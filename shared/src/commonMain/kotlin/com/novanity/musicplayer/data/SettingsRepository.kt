package com.novanity.musicplayer.data

import com.novanity.musicplayer.platform.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(private val prefs: KeyValueStore) {

    private val _themeMode = MutableStateFlow(
        enumValueOr(prefs.getString(KEY_THEME), ThemeMode.DARK)
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(KEY_DYNAMIC, false))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _sortOrder = MutableStateFlow(
        enumValueOr(prefs.getString(KEY_SORT), SortOrder.TITLE)
    )
    val sortOrder: StateFlow<SortOrder> = _sortOrder.asStateFlow()

    /** Folders the user picked to pull music from (subfolders included). Empty = not set up yet. */
    private val _includedFolders = MutableStateFlow(prefs.getStringSet(KEY_FOLDERS).orEmpty().toSet())
    val includedFolders: StateFlow<Set<String>> = _includedFolders.asStateFlow()

    /** Folders (and their subfolders) to leave out, even if they sit inside an included folder. */
    private val _excludedFolders = MutableStateFlow(prefs.getStringSet(KEY_EXCLUDED).orEmpty().toSet())
    val excludedFolders: StateFlow<Set<String>> = _excludedFolders.asStateFlow()

    // ---- Playback ----

    private val _volume = MutableStateFlow(prefs.getFloat(KEY_VOLUME, 1f))
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _speed = MutableStateFlow(prefs.getFloat(KEY_SPEED, 1f))
    val speed: StateFlow<Float> = _speed.asStateFlow()

    /** Crossfade between songs in seconds (0 = off). */
    private val _crossfadeSeconds = MutableStateFlow(prefs.getInt(KEY_CROSSFADE, 0))
    val crossfadeSeconds: StateFlow<Int> = _crossfadeSeconds.asStateFlow()

    // ---- Equalizer (Android) ----

    private val _eqEnabled = MutableStateFlow(prefs.getBoolean(KEY_EQ_ENABLED, false))
    val eqEnabled: StateFlow<Boolean> = _eqEnabled.asStateFlow()

    /** Selected preset index, or -1 for the custom band levels below. */
    private val _eqPreset = MutableStateFlow(prefs.getInt(KEY_EQ_PRESET, -1))
    val eqPreset: StateFlow<Int> = _eqPreset.asStateFlow()

    /** Custom band levels in millibels. */
    private val _eqBands = MutableStateFlow(prefs.getString(KEY_EQ_BANDS)?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty())
    val eqBands: StateFlow<List<Int>> = _eqBands.asStateFlow()

    fun setEqEnabled(enabled: Boolean) {
        _eqEnabled.value = enabled
        prefs.putBoolean(KEY_EQ_ENABLED, enabled)
    }

    fun setEqPreset(index: Int) {
        _eqPreset.value = index
        prefs.putInt(KEY_EQ_PRESET, index)
    }

    fun setEqBands(levels: List<Int>) {
        _eqBands.value = levels
        _eqPreset.value = -1
        prefs.putString(KEY_EQ_BANDS, levels.joinToString(","))
        prefs.putInt(KEY_EQ_PRESET, -1)
    }

    // ---- Updates & integrations ----

    private val _autoUpdateCheck = MutableStateFlow(prefs.getBoolean(KEY_AUTO_UPDATE, true))
    val autoUpdateCheck: StateFlow<Boolean> = _autoUpdateCheck.asStateFlow()

    private val _lastPromptedVersion = MutableStateFlow(prefs.getString(KEY_LAST_PROMPTED))
    val lastPromptedVersion: StateFlow<String?> = _lastPromptedVersion.asStateFlow()

    /** Discord Rich Presence (desktop). */
    private val _discordPresence = MutableStateFlow(prefs.getBoolean(KEY_DISCORD, true))
    val discordPresence: StateFlow<Boolean> = _discordPresence.asStateFlow()

    fun setAutoUpdateCheck(enabled: Boolean) {
        _autoUpdateCheck.value = enabled
        prefs.putBoolean(KEY_AUTO_UPDATE, enabled)
    }

    fun setLastPromptedVersion(version: String) {
        _lastPromptedVersion.value = version
        prefs.putString(KEY_LAST_PROMPTED, version)
    }

    private val _downloadLiked = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_LIKED, false))
    /** Liking a song also downloads it for offline play. */
    val downloadLiked: StateFlow<Boolean> = _downloadLiked.asStateFlow()

    fun setDownloadLiked(enabled: Boolean) {
        _downloadLiked.value = enabled
        prefs.putBoolean(KEY_DOWNLOAD_LIKED, enabled)
    }

    private val _visualizer = MutableStateFlow(prefs.getBoolean(KEY_VISUALIZER, true))
    /** Spectrum bars in the full-screen player (desktop). */
    val visualizer: StateFlow<Boolean> = _visualizer.asStateFlow()

    fun setVisualizer(enabled: Boolean) {
        _visualizer.value = enabled
        prefs.putBoolean(KEY_VISUALIZER, enabled)
    }

    private val _artistBios = MutableStateFlow(prefs.getBoolean(KEY_ARTIST_BIOS, true))
    /** Show a short Wikipedia bio on artist pages. */
    val artistBios: StateFlow<Boolean> = _artistBios.asStateFlow()

    /** Seamless playback between the songs of the albums the owner has marked for it. */
    private val _advancedTransitions = MutableStateFlow(prefs.getBoolean(KEY_ADVANCED_TRANSITIONS, true))
    val advancedTransitions: StateFlow<Boolean> = _advancedTransitions.asStateFlow()

    fun setAdvancedTransitions(enabled: Boolean) {
        _advancedTransitions.value = enabled
        prefs.putBoolean(KEY_ADVANCED_TRANSITIONS, enabled)
    }

    /**
     * Parts of the player the user has switched off in Settings → Customize (see [Modules] for
     * the IDs). Everything is on until it's listed here.
     */
    private val _hiddenModules = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_MODULES).orEmpty().toSet())
    val hiddenModules: StateFlow<Set<String>> = _hiddenModules.asStateFlow()

    fun setModuleShown(id: String, shown: Boolean) {
        val next = if (shown) _hiddenModules.value - id else _hiddenModules.value + id
        _hiddenModules.value = next
        prefs.putStringSet(KEY_HIDDEN_MODULES, next)
    }

    fun resetModules() {
        _hiddenModules.value = emptySet()
        prefs.putStringSet(KEY_HIDDEN_MODULES, emptySet())
        setStartTab("home")
    }

    /** The tab the player opens on: "home", "search" or "library". */
    private val _startTab = MutableStateFlow(prefs.getString(KEY_START_TAB) ?: "home")
    val startTab: StateFlow<String> = _startTab.asStateFlow()

    fun setStartTab(tab: String) {
        _startTab.value = tab
        prefs.putString(KEY_START_TAB, tab)
    }

    /** Look up artist pictures online (only the artist's name is sent). */
    private val _artistPictures = MutableStateFlow(prefs.getBoolean(KEY_ARTIST_PICTURES, true))
    val artistPictures: StateFlow<Boolean> = _artistPictures.asStateFlow()

    fun setArtistPictures(enabled: Boolean) {
        _artistPictures.value = enabled
        prefs.putBoolean(KEY_ARTIST_PICTURES, enabled)
    }

    /** When the queue runs out, keep playing music like what was playing. */
    private val _autoplay = MutableStateFlow(prefs.getBoolean(KEY_AUTOPLAY, true))
    val autoplay: StateFlow<Boolean> = _autoplay.asStateFlow()

    fun setAutoplay(enabled: Boolean) {
        _autoplay.value = enabled
        prefs.putBoolean(KEY_AUTOPLAY, enabled)
    }

    private val _artistLayout = MutableStateFlow(enumValueOr(prefs.getString(KEY_ARTIST_LAYOUT), ArtistLayout.DISCOGRAPHY))
    /** How albums are laid out on artist pages. */
    val artistLayout: StateFlow<ArtistLayout> = _artistLayout.asStateFlow()

    fun setArtistLayout(layout: ArtistLayout) {
        _artistLayout.value = layout
        prefs.putString(KEY_ARTIST_LAYOUT, layout.name)
    }

    private val _albumSort = MutableStateFlow(enumValueOr(prefs.getString(KEY_ALBUM_SORT), AlbumSort.YEAR))
    /** How an artist's albums are ordered, and whether it's the reverse way (newest first for years). */
    val albumSort: StateFlow<AlbumSort> = _albumSort.asStateFlow()
    private val _albumSortDescending = MutableStateFlow(prefs.getBoolean(KEY_ALBUM_SORT_DESC, true))
    val albumSortDescending: StateFlow<Boolean> = _albumSortDescending.asStateFlow()

    fun setAlbumSort(sort: AlbumSort, descending: Boolean) {
        _albumSort.value = sort
        _albumSortDescending.value = descending
        prefs.putString(KEY_ALBUM_SORT, sort.name)
        prefs.putBoolean(KEY_ALBUM_SORT_DESC, descending)
    }

    private val _trackSort = MutableStateFlow(enumValueOr(prefs.getString(KEY_TRACK_SORT), TrackSort.TRACK))
    /** How the songs inside an album are ordered. */
    val trackSort: StateFlow<TrackSort> = _trackSort.asStateFlow()
    private val _trackSortDescending = MutableStateFlow(prefs.getBoolean(KEY_TRACK_SORT_DESC, false))
    val trackSortDescending: StateFlow<Boolean> = _trackSortDescending.asStateFlow()

    fun setTrackSort(sort: TrackSort, descending: Boolean) {
        _trackSort.value = sort
        _trackSortDescending.value = descending
        prefs.putString(KEY_TRACK_SORT, sort.name)
        prefs.putBoolean(KEY_TRACK_SORT_DESC, descending)
    }

    /** What you searched for lately, newest first. */
    private val _recentSearches = MutableStateFlow(prefs.getString(KEY_RECENT_SEARCHES)?.split('\n')?.filter { it.isNotBlank() }.orEmpty())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    fun addRecentSearch(query: String) {
        val q = query.trim().take(80)
        if (q.length < 2) return
        // Typing "drak" then "drake" keeps only "drake".
        val kept = _recentSearches.value.filterNot { it.equals(q, ignoreCase = true) || q.startsWith(it, ignoreCase = true) }
        setRecentSearches(listOf(q) + kept)
    }

    fun removeRecentSearch(query: String) = setRecentSearches(_recentSearches.value - query)
    fun clearRecentSearches() = setRecentSearches(emptyList())

    private fun setRecentSearches(list: List<String>) {
        _recentSearches.value = list.take(10)
        prefs.putString(KEY_RECENT_SEARCHES, _recentSearches.value.joinToString("\n"))
    }

    /** Let friends see what you're listening to. */
    private val _shareListening = MutableStateFlow(prefs.getBoolean(KEY_SHARE_LISTENING, true))
    val shareListening: StateFlow<Boolean> = _shareListening.asStateFlow()

    fun setShareListening(enabled: Boolean) {
        _shareListening.value = enabled
        prefs.putBoolean(KEY_SHARE_LISTENING, enabled)
    }

    fun setArtistBios(enabled: Boolean) {
        _artistBios.value = enabled
        prefs.putBoolean(KEY_ARTIST_BIOS, enabled)
    }

    fun setDiscordPresence(enabled: Boolean) {
        _discordPresence.value = enabled
        prefs.putBoolean(KEY_DISCORD, enabled)
    }

    fun setVolume(value: Float) {
        _volume.value = value.coerceIn(0f, 1f)
        prefs.putFloat(KEY_VOLUME, _volume.value)
    }

    fun setSpeed(value: Float) {
        _speed.value = value.coerceIn(0.5f, 2f)
        prefs.putFloat(KEY_SPEED, _speed.value)
    }

    fun setCrossfadeSeconds(value: Int) {
        _crossfadeSeconds.value = value.coerceIn(0, 12)
        prefs.putInt(KEY_CROSSFADE, _crossfadeSeconds.value)
    }

    private val _accent = MutableStateFlow(enumValueOr(prefs.getString(KEY_ACCENT), AccentColor.ROSE))
    val accent: StateFlow<AccentColor> = _accent.asStateFlow()

    fun setAccent(color: AccentColor) {
        _accent.value = color
        prefs.putString(KEY_ACCENT, color.name)
    }

    private val _pureBlack = MutableStateFlow(prefs.getBoolean(KEY_PURE_BLACK, false))
    /** Dark theme with true-black backgrounds (saves power on OLED screens). */
    val pureBlack: StateFlow<Boolean> = _pureBlack.asStateFlow()

    fun setPureBlack(enabled: Boolean) {
        _pureBlack.value = enabled
        prefs.putBoolean(KEY_PURE_BLACK, enabled)
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        prefs.putString(KEY_THEME, mode.name)
    }

    fun setDynamicColor(enabled: Boolean) {
        _dynamicColor.value = enabled
        prefs.putBoolean(KEY_DYNAMIC, enabled)
    }

    fun setSortOrder(order: SortOrder) {
        _sortOrder.value = order
        prefs.putString(KEY_SORT, order.name)
    }

    fun setIncludedFolders(folders: Set<String>) {
        val normalized = normalize(folders)
        _includedFolders.value = normalized
        prefs.putStringSet(KEY_FOLDERS, normalized)
    }

    fun setExcludedFolders(folders: Set<String>) {
        val normalized = normalize(folders)
        _excludedFolders.value = normalized
        prefs.putStringSet(KEY_EXCLUDED, normalized)
    }

    private fun normalize(folders: Set<String>) = folders.map { it.trimEnd('/') }.filter { it.isNotEmpty() }.toSet()

    private inline fun <reified T : Enum<T>> enumValueOr(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default

    private companion object {
        const val KEY_THEME = "theme_mode"
        const val KEY_ACCENT = "accent_color"
        const val KEY_PURE_BLACK = "pure_black"
        const val KEY_DYNAMIC = "dynamic_color"
        const val KEY_SORT = "sort_order"
        const val KEY_FOLDERS = "included_folders"
        const val KEY_EXCLUDED = "excluded_folders"
        const val KEY_VOLUME = "volume"
        const val KEY_SPEED = "speed"
        const val KEY_CROSSFADE = "crossfade_seconds"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_AUTO_UPDATE = "auto_update_check"
        const val KEY_LAST_PROMPTED = "last_prompted_version"
        const val KEY_DISCORD = "discord_presence"
        const val KEY_ARTIST_BIOS = "artist_bios"
        const val KEY_SHARE_LISTENING = "share_listening"
        const val KEY_ARTIST_PICTURES = "artist_pictures"
        const val KEY_AUTOPLAY = "autoplay"
        const val KEY_ARTIST_LAYOUT = "artist_layout"
        const val KEY_ALBUM_SORT = "album_sort"
        const val KEY_ALBUM_SORT_DESC = "album_sort_desc"
        const val KEY_TRACK_SORT = "track_sort"
        const val KEY_TRACK_SORT_DESC = "track_sort_desc"
        const val KEY_RECENT_SEARCHES = "recent_searches"
        const val KEY_HIDDEN_MODULES = "hidden_modules"
        const val KEY_START_TAB = "start_tab"
        const val KEY_ADVANCED_TRANSITIONS = "advanced_transitions"
        const val KEY_VISUALIZER = "visualizer"
        const val KEY_DOWNLOAD_LIKED = "download_liked"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_EQ_BANDS = "eq_bands"
    }
}


/** The parts of the player that can be switched off in Settings → Customize. */
object Modules {
    const val HOME_QUICK = "home.quick"
    const val HOME_MIXES = "home.mixes"
    const val HOME_RECENT = "home.recent"
    const val HOME_REPEAT = "home.repeat"
    const val HOME_ADDED = "home.added"
    const val HOME_ARTISTS = "home.artists"
    const val HOME_PLAYLISTS = "home.playlists"
    const val NAV_DOWNLOADS = "nav.downloads"
    const val NAV_ACCOUNT = "nav.account"
    const val NAV_FRIENDS = "nav.friends"
    const val NAV_STATS = "nav.stats"
    const val NAV_SHORTCUTS = "nav.shortcuts"
    const val NAV_PLAYLISTS = "nav.playlists"
    const val ROW_DURATION = "row.duration"
    const val BAR_ALBUM = "bar.album"
    const val CARD_CENTER = "card.center"
    const val CARD_HOVER = "card.hover"
}

/**
 * How an artist's albums are laid out: each album with its tracks under it (the default), big cards,
 * a grid of covers, or slim rows.
 */
enum class ArtistLayout(val label: String) { DISCOGRAPHY("Discography"), LIST("List"), GRID("Grid"), COMPACT("Compact") }
