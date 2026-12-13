package com.novanity.musicplayer.playback

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.novanity.musicplayer.data.Album
import com.novanity.musicplayer.data.AlbumSort
import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.data.SongSource
import com.novanity.musicplayer.data.TrackSort
import com.novanity.musicplayer.data.sortAlbums
import com.novanity.musicplayer.data.sortTracks

/**
 * What Android Auto (and other car and watch screens) can browse: four tabs (Home, Albums, Artists,
 * Playlists), covers in grids, songs in lists, and search.
 *
 * Ids: tabs are "home", "albums", "artists", "playlists"; folders are "album/<id>",
 * "artist/<name>", "playlist/<id>", "liked", "recent" and "most"; a song is
 * "song/<songId>/<the folder it's in>", so playing it queues the rest of that folder after it.
 * "shuffle" plays everything shuffled.
 */
@OptIn(UnstableApi::class)
class CarBrowser(private val library: Library) {

    /** What the browser reads from the app. */
    interface Library {
        val songs: List<Song>
        suspend fun liked(): List<Long>
        suspend fun recent(): List<Long>
        suspend fun playCounts(): Map<Long, Int>
        suspend fun playlists(): List<Pair<Long, String>>
        suspend fun playlistSongs(id: Long): List<Long>
    }

    // ---- The tree ----

    fun root(): MediaItem = folder(ROOT, "Vanity Player", browsable = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    suspend fun children(parentId: String): List<MediaItem>? {
        val songs = library.songs
        return when {
            parentId == ROOT -> listOf(
                folder(HOME, "Home", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, grid = true),
                folder(ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, grid = true),
                folder(ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, grid = false),
                folder(PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, grid = true),
            )
            parentId == HOME -> home(songs)
            parentId == ALBUMS -> albums(songs).sortedBy { it.title.lowercase() }.map(::albumItem)
            parentId == ARTISTS -> artists(songs).map { (name, albums) ->
                folder("$ARTIST/$name", name, MediaMetadata.MEDIA_TYPE_ARTIST, grid = true,
                    subtitle = if (albums.size == 1) "1 album" else "${albums.size} albums", art = albums.first().songs.first())
            }
            parentId == PLAYLISTS -> playlistsTab(songs)
            parentId.startsWith("$ARTIST/") -> {
                val name = parentId.removePrefix("$ARTIST/")
                artists(songs).firstOrNull { it.first == name }?.second?.map(::albumItem)
            }
            else -> songsIn(parentId)?.map { songItem(it, parentId) }
        }
    }

    /** One item by id (Auto asks for this when it restores a screen). */
    suspend fun item(mediaId: String): MediaItem? {
        if (mediaId.startsWith("$SONG/")) {
            val (songId, parent) = parseSong(mediaId) ?: return null
            return library.songs.firstOrNull { it.id == songId }?.let { songItem(it, parent) }
        }
        if (mediaId == ROOT) return root()
        return children(ROOT)?.firstOrNull { it.mediaId == mediaId }
            ?: children(HOME)?.firstOrNull { it.mediaId == mediaId }
            ?: children(PLAYLISTS)?.firstOrNull { it.mediaId == mediaId }
            ?: albums(library.songs).firstOrNull { "$ALBUM/${it.id}" == mediaId }?.let(::albumItem)
            ?: artists(library.songs).firstOrNull { "$ARTIST/${it.first}" == mediaId }?.let { (name, albums) -> folder(mediaId, name, MediaMetadata.MEDIA_TYPE_ARTIST, grid = true, art = albums.first().songs.first()) }
    }

    /** Songs, albums and artists whose names match what was said or typed. */
    fun search(query: String): List<MediaItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val songs = library.songs
        val artists = artists(songs).filter { it.first.lowercase().contains(q) }.take(5)
            .map { (name, albums) -> folder("$ARTIST/$name", name, MediaMetadata.MEDIA_TYPE_ARTIST, grid = true, art = albums.first().songs.first(), group = "Artists") }
        val albums = albums(songs).filter { it.title.lowercase().contains(q) }.take(10).map { albumItem(it, group = "Albums") }
        val matching = songs.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }.take(50)
        val results = "$SEARCH/$q"
        searchResults[results] = matching
        return artists + albums + matching.map { songItem(it, results, group = "Songs") }
    }

    /**
     * The queue for something picked in the car: a song plays the folder it was picked from,
     * starting at it; an album or playlist plays from its first song; "shuffle" is the whole
     * library, shuffled. Null for anything else.
     */
    suspend fun queueFor(mediaId: String): Pair<List<Song>, Int>? {
        if (mediaId == SHUFFLE) return library.songs.shuffled().takeIf { it.isNotEmpty() }?.let { it to 0 }
        // A whole album or playlist, from the start.
        if (!mediaId.startsWith("$SONG/")) return songsIn(mediaId)?.takeIf { it.isNotEmpty() }?.let { it to 0 }
        val (songId, parent) = parseSong(mediaId) ?: return null
        val list = songsIn(parent)?.takeIf { list -> list.any { it.id == songId } }
            ?: library.songs.filter { it.id == songId }
        return list.takeIf { it.isNotEmpty() }?.let { it to it.indexOfFirst { s -> s.id == songId }.coerceAtLeast(0) }
    }

    // ---- Pages ----

    private suspend fun home(songs: List<Song>): List<MediaItem> {
        val byId = songs.associateBy { it.id }
        val recent = library.recent().mapNotNull(byId::get)
        val liked = library.liked().mapNotNull(byId::get)
        val mostPlayed = library.playCounts().entries.sortedByDescending { it.value }.mapNotNull { byId[it.key] }
        val items = ArrayList<MediaItem>()
        if (songs.isNotEmpty()) items += playable(SHUFFLE, "Shuffle all", songCount(songs.size), art = songs.random(), group = "Your music")
        if (recent.isNotEmpty()) items += folder(RECENT, "Recently played", MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, art = recent.first(), group = "Your music")
        if (liked.isNotEmpty()) items += folder(LIKED, "Liked Songs", MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, subtitle = songCount(liked.size), art = liked.first(), group = "Your music")
        if (mostPlayed.isNotEmpty()) items += folder(MOST, "Most played", MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, art = mostPlayed.first(), group = "Your music")
        // The newest albums, like the app's home page.
        albums(songs).sortedByDescending { it.dateAdded }.take(12).forEach { items += albumItem(it, group = "Recently added") }
        return items
    }

    private suspend fun playlistsTab(songs: List<Song>): List<MediaItem> {
        val byId = songs.associateBy { it.id }
        val liked = library.liked().mapNotNull(byId::get)
        val items = ArrayList<MediaItem>()
        items += folder(LIKED, "Liked Songs", MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, subtitle = songCount(liked.size), art = liked.firstOrNull())
        for ((id, name) in library.playlists()) {
            val first = library.playlistSongs(id).firstNotNullOfOrNull(byId::get)
            items += folder("$PLAYLIST/$id", name, MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, art = first)
        }
        return items
    }

    /** The songs inside a folder, in the order they play. */
    private suspend fun songsIn(parentId: String): List<Song>? {
        val songs = library.songs
        val byId = songs.associateBy { it.id }
        return when {
            parentId == LIKED -> library.liked().mapNotNull(byId::get)
            parentId == RECENT -> library.recent().mapNotNull(byId::get)
            parentId == MOST -> library.playCounts().entries.sortedByDescending { it.value }.take(50).mapNotNull { byId[it.key] }
            parentId.startsWith("$ALBUM/") -> albums(songs).firstOrNull { "$ALBUM/${it.id}" == parentId }?.songs
            parentId.startsWith("$PLAYLIST/") -> parentId.removePrefix("$PLAYLIST/").toLongOrNull()?.let { library.playlistSongs(it).mapNotNull(byId::get) }
            parentId.startsWith("$SEARCH/") -> searchResults[parentId]
            else -> null
        }
    }

    private val searchResults = java.util.concurrent.ConcurrentHashMap<String, List<Song>>()

    // ---- Albums and artists, the way the app groups them ----

    private var groupedFor: List<Song>? = null
    private var grouped: List<Album> = emptyList()

    /** Every album, its songs in track order. */
    @Synchronized
    private fun albums(songs: List<Song>): List<Album> {
        if (groupedFor === songs) return grouped
        grouped = songs.groupBy { it.albumId }.map { (id, list) ->
            val tracks = sortTracks(list, TrackSort.TRACK, descending = false)
            val tagged = tracks.map { it.albumArtist }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val artists = tracks.map { it.artist }.distinct()
            Album(
                id = id,
                title = tracks.first().album,
                artist = tagged ?: artists.singleOrNull() ?: "Various artists",
                songs = tracks,
                dateAdded = tracks.maxOf { it.dateAdded },
                year = tracks.maxOf { it.year },
            )
        }
        groupedFor = songs
        return grouped
    }

    /** Each artist A to Z with their albums, newest first (as on their page in the app). */
    private fun artists(songs: List<Song>): List<Pair<String, List<Album>>> =
        albums(songs).filter { it.artist != "Various artists" }.groupBy { it.artist }
            .map { (name, list) -> name to sortAlbums(list, AlbumSort.YEAR, descending = true) }
            .sortedBy { it.first.lowercase() }

    // ---- Items ----

    private fun albumItem(album: Album, group: String? = null): MediaItem {
        val meta = album.year.takeIf { it > 0 }?.let { "$it • ${album.artist}" } ?: album.artist
        return folder("$ALBUM/${album.id}", album.title, MediaMetadata.MEDIA_TYPE_ALBUM, grid = false,
            subtitle = meta, art = album.songs.first(), group = group, playable = true, artist = album.artist)
    }

    private fun songItem(song: Song, parentId: String, group: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId("$SONG/${song.id}/$parentId")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .setSubtitle(song.artist)
                    .setArtworkUri(song.carArtUri)
                    .setDurationMs(song.durationMs)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(group?.let { Bundle().apply { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) } })
                    .build()
            )
            .build()

    private fun playable(id: String, title: String, subtitle: String, art: Song?, group: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(art?.carArtUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .setExtras(group?.let { Bundle().apply { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) } })
                    .build()
            )
            .build()

    /**
     * A folder. [grid] lays out what's inside as a grid of covers (albums), otherwise a list (songs).
     */
    private fun folder(
        id: String,
        title: String,
        browsable: Int,
        grid: Boolean = false,
        subtitle: String? = null,
        art: Song? = null,
        group: String? = null,
        playable: Boolean = false,
        artist: String? = null,
    ): MediaItem {
        val extras = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, if (grid) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtist(artist)
                    .setArtworkUri(art?.carArtUri)
                    .setIsBrowsable(true)
                    .setIsPlayable(playable)
                    .setMediaType(browsable)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    companion object {
        const val ROOT = "root"
        const val HOME = "home"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        const val PLAYLISTS = "playlists"
        const val ALBUM = "album"
        const val ARTIST = "artist"
        const val PLAYLIST = "playlist"
        const val LIKED = "liked"
        const val RECENT = "recent"
        const val MOST = "most"
        const val SEARCH = "search"
        const val SONG = "song"
        const val SHUFFLE = "shuffle"

        /** True for ids the car hands back when something is picked (rather than the app's own queue ids). */
        fun isCarId(mediaId: String) = mediaId == SHUFFLE || mediaId.startsWith("$SONG/") || mediaId.startsWith("$ALBUM/") ||
            mediaId.startsWith("$PLAYLIST/") || mediaId == LIKED || mediaId == RECENT || mediaId == MOST

        /** "song/<id>/<parent>" → (id, parent). */
        fun parseSong(mediaId: String): Pair<Long, String>? {
            val rest = mediaId.removePrefix("$SONG/")
            val id = rest.substringBefore('/').toLongOrNull() ?: return null
            return id to rest.substringAfter('/', "")
        }

        private fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"
    }
}

/** Artwork other apps (Android Auto, the lock screen) can load: through [CoverProvider]. */
val Song.carArtUri: Uri?
    get() = when {
        source == SongSource.LOCAL -> CoverProvider.local(albumId)
        coverId != null -> CoverProvider.cloud(coverId!!)
        else -> null
    }
