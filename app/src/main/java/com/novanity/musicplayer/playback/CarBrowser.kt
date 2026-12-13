package com.novanity.musicplayer.playback

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.novanity.musicplayer.BuildConfig
import com.novanity.musicplayer.data.Album
import com.novanity.musicplayer.data.AlbumSort
import com.novanity.musicplayer.data.ArtistIndex
import com.novanity.musicplayer.data.MixBuilder
import com.novanity.musicplayer.data.MixKind
import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.data.SongSource
import com.novanity.musicplayer.data.TrackSort
import com.novanity.musicplayer.data.db.PlayEvent
import com.novanity.musicplayer.data.sortAlbums
import com.novanity.musicplayer.data.sortTracks

/**
 * What Android Auto (and other car and watch screens) can browse.
 *
 *  - Home: Start listening (Shuffle all), Made for you (the daily mixes), Jump back in (albums you
 *    played lately), Your top artists and Recently added.
 *  - Albums and Artists: A to Z with a heading for each letter.
 *  - An artist: Shuffle, Popular (your most played of theirs), then their albums newest first.
 *  - An album: Shuffle, then its songs (with their length, and a mark on downloaded ones).
 *  - Playlists: Your music (Liked, Recently played, Most played), Made for you, Your playlists.
 *  - Search: artists, albums and songs.
 *
 * Ids: tabs "home", "albums", "artists", "playlists"; folders "album/<id>", "artist/<name>",
 * "playlist/<id>", "mix/<kind>", "popular/<artist>", "liked", "recent", "most"; playable shortcuts
 * "shuffle", "shufflealbum/<id>", "shuffleartist/<name>"; a song is "song/<songId>/<its folder>",
 * so playing it queues the rest of that folder after it.
 */
@OptIn(UnstableApi::class)
class CarBrowser(private val library: Library) {

    /** What the browser reads from the app. */
    interface Library {
        val songs: List<Song>
        suspend fun liked(): List<Long>
        suspend fun recent(): List<Long>
        suspend fun playCounts(): Map<Long, Int>
        suspend fun events(): List<PlayEvent>
        suspend fun playlists(): List<Pair<Long, String>>
        suspend fun playlistSongs(id: Long): List<Long>
    }

    // ---- The tree ----

    fun root(): MediaItem = folder(ROOT, "Vanity Player", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    suspend fun children(parentId: String): List<MediaItem>? {
        val songs = library.songs
        return when {
            parentId == ROOT -> listOf(
                folder(HOME, "Home", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, grid = true, icon = "home"),
                folder(ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, grid = true, icon = "album"),
                folder(ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, grid = false, icon = "artist"),
                folder(PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, grid = true, icon = "playlist"),
            )
            parentId == HOME -> home(songs)
            parentId == ALBUMS -> albums(songs).sortedBy { it.title.lowercase() }.map { albumItem(it, group = letter(it.title), showArtist = true) }
            parentId == ARTISTS -> artists(songs).map { (name, albums) -> artistItem(name, albums, group = letter(name)) }
            parentId == PLAYLISTS -> playlistsTab(songs)
            parentId.startsWith("$ARTIST/") -> artistPage(parentId.removePrefix("$ARTIST/"), songs)
            parentId.startsWith("$ALBUM/") -> albums(songs).firstOrNull { "$ALBUM/${it.id}" == parentId }?.let(::albumPage)
            else -> songsIn(parentId)?.map { songItem(it, parentId) }
        }
    }

    /** One item by id (Auto asks for this when it restores a screen). */
    suspend fun item(mediaId: String): MediaItem? {
        val songs = library.songs
        if (mediaId.startsWith("$SONG/")) {
            val (songId, parent) = parseSong(mediaId) ?: return null
            return songs.firstOrNull { it.id == songId }?.let { songItem(it, parent) }
        }
        if (mediaId == ROOT) return root()
        albums(songs).firstOrNull { "$ALBUM/${it.id}" == mediaId }?.let { return albumItem(it) }
        artists(songs).firstOrNull { "$ARTIST/${it.first}" == mediaId }?.let { return artistItem(it.first, it.second) }
        for (parent in listOf(ROOT, HOME, PLAYLISTS)) children(parent)?.firstOrNull { it.mediaId == mediaId }?.let { return it }
        return null
    }

    /** Artists, albums and songs whose names match what was said or typed. */
    fun search(query: String): List<MediaItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val songs = library.songs
        val artists = artists(songs).filter { it.first.lowercase().contains(q) }.take(5).map { (name, albums) -> artistItem(name, albums, group = "Artists") }
        val albums = albums(songs).filter { it.title.lowercase().contains(q) }.take(10).map { albumItem(it, group = "Albums", showArtist = true) }
        val matching = songs.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }.take(50)
        val results = "$SEARCH/$q"
        searchResults[results] = matching
        return artists + albums + matching.map { songItem(it, results, group = "Songs") }
    }

    /**
     * The queue for something picked in the car: a song plays the folder it was picked from,
     * starting at it; an album, playlist or mix plays from its first song; the Shuffle shortcuts
     * play their songs shuffled. Null for anything else.
     */
    suspend fun queueFor(mediaId: String): Pair<List<Song>, Int>? {
        val songs = library.songs
        val shuffled: List<Song>? = when {
            mediaId == SHUFFLE -> songs
            mediaId.startsWith("$SHUFFLE_ALBUM/") -> albums(songs).firstOrNull { "$SHUFFLE_ALBUM/${it.id}" == mediaId }?.songs
            mediaId.startsWith("$SHUFFLE_ARTIST/") -> artists(songs).firstOrNull { it.first == mediaId.removePrefix("$SHUFFLE_ARTIST/") }?.second?.flatMap { it.songs }
            else -> null
        }
        if (shuffled != null) return shuffled.shuffled().takeIf { it.isNotEmpty() }?.let { it to 0 }
        if (!mediaId.startsWith("$SONG/")) return songsIn(mediaId)?.takeIf { it.isNotEmpty() }?.let { it to 0 }
        val (songId, parent) = parseSong(mediaId) ?: return null
        val list = songsIn(parent)?.takeIf { list -> list.any { it.id == songId } }
            ?: songs.filter { it.id == songId }
        return list.takeIf { it.isNotEmpty() }?.let { it to it.indexOfFirst { s -> s.id == songId }.coerceAtLeast(0) }
    }

    // ---- Pages ----

    private suspend fun home(songs: List<Song>): List<MediaItem> {
        if (songs.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.id }
        val items = ArrayList<MediaItem>()
        items += playable(SHUFFLE, "Shuffle all", songCount(songs.size), art = songs.random(), group = "Start listening")
        mixes(songs).forEach { items += mixItem(it.first, it.second, group = "Made for you") }
        // Albums you played lately, newest first.
        val albumsById = albums(songs).associateBy { it.id }
        library.recent().mapNotNull(byId::get).map { it.albumId }.distinct().take(8)
            .mapNotNull(albumsById::get).forEach { items += albumItem(it, group = "Jump back in", showArtist = true) }
        // The artists you play the most.
        val plays = library.playCounts()
        artists(songs).map { (name, albums) -> Triple(name, albums, albums.sumOf { a -> a.songs.sumOf { plays[it.id] ?: 0 } }) }
            .filter { it.third > 0 }.sortedByDescending { it.third }.take(6)
            .forEach { (name, albums) -> items += artistItem(name, albums, group = "Your top artists") }
        albums(songs).sortedByDescending { it.dateAdded }.take(12).forEach { items += albumItem(it, group = "Recently added", showArtist = true) }
        return items
    }

    private suspend fun playlistsTab(songs: List<Song>): List<MediaItem> {
        val byId = songs.associateBy { it.id }
        val liked = library.liked().mapNotNull(byId::get)
        val recent = library.recent().mapNotNull(byId::get)
        val most = mostPlayed(byId)
        val items = ArrayList<MediaItem>()
        items += listFolder(LIKED, "Liked Songs", songCount(liked.size), liked.firstOrNull(), "Your music")
        if (recent.isNotEmpty()) items += listFolder(RECENT, "Recently played", "${recent.size} recent songs", recent.first(), "Your music")
        if (most.isNotEmpty()) items += listFolder(MOST, "Most played", "Your top ${most.size}", most.first(), "Your music")
        mixes(songs).forEach { items += mixItem(it.first, it.second, group = "Made for you") }
        for ((id, name) in library.playlists()) {
            val tracks = library.playlistSongs(id).mapNotNull(byId::get)
            items += listFolder("$PLAYLIST/$id", name, songCount(tracks.size), tracks.firstOrNull(), "Your playlists")
        }
        return items
    }

    /** Shuffle, Popular (your most played of theirs) and their albums, newest first. */
    private suspend fun artistPage(name: String, songs: List<Song>): List<MediaItem>? {
        val albums = artists(songs).firstOrNull { it.first == name }?.second ?: return null
        val all = albums.flatMap { it.songs }
        val items = ArrayList<MediaItem>()
        items += playable("$SHUFFLE_ARTIST/$name", "Shuffle $name", songCount(all.size), art = albums.first().songs.first(), group = "Play")
        popular(name, songs).forEach { items += songItem(it, "$POPULAR/$name", group = "Popular") }
        albums.forEach { items += albumItem(it, group = "Albums") }
        return items
    }

    /** Shuffle, then the songs in track order. */
    private fun albumPage(album: Album): List<MediaItem> =
        listOf(playable("$SHUFFLE_ALBUM/${album.id}", "Shuffle", "${songCount(album.songs.size)} • ${length(album.songs.sumOf { it.durationMs })}", art = album.songs.first())) +
            album.songs.map { songItem(it, "$ALBUM/${album.id}", numbered = true) }

    /** The songs inside a folder, in the order they play. */
    private suspend fun songsIn(parentId: String): List<Song>? {
        val songs = library.songs
        val byId = songs.associateBy { it.id }
        return when {
            parentId == LIKED -> library.liked().mapNotNull(byId::get)
            parentId == RECENT -> library.recent().mapNotNull(byId::get)
            parentId == MOST -> mostPlayed(byId)
            parentId.startsWith("$ALBUM/") -> albums(songs).firstOrNull { "$ALBUM/${it.id}" == parentId }?.songs
            parentId.startsWith("$PLAYLIST/") -> parentId.removePrefix("$PLAYLIST/").toLongOrNull()?.let { library.playlistSongs(it).mapNotNull(byId::get) }
            parentId.startsWith("$MIX/") -> mixes(songs).firstOrNull { "$MIX/${it.first.name}" == parentId }?.second
            parentId.startsWith("$POPULAR/") -> popular(parentId.removePrefix("$POPULAR/"), songs)
            parentId.startsWith("$SEARCH/") -> searchResults[parentId]
            else -> null
        }
    }

    private val searchResults = java.util.concurrent.ConcurrentHashMap<String, List<Song>>()

    private suspend fun mostPlayed(byId: Map<Long, Song>): List<Song> =
        library.playCounts().entries.sortedByDescending { it.value }.take(50).mapNotNull { byId[it.key] }

    /** An artist's five songs you've played the most. */
    private suspend fun popular(name: String, songs: List<Song>): List<Song> {
        val plays = library.playCounts()
        val theirs = artists(songs).firstOrNull { it.first == name }?.second?.flatMap { it.songs }.orEmpty()
        return theirs.filter { (plays[it.id] ?: 0) > 0 }.sortedByDescending { plays[it.id] ?: 0 }.take(5)
    }

    /** The daily mixes, as in the app (only the ones with songs). */
    private suspend fun mixes(songs: List<Song>): List<Pair<MixKind, List<Song>>> = runCatching {
        MixBuilder.build(songs, library.events(), library.liked().toSet(), ArtistIndex(songs.map { it.artist }.distinct()))
            .filter { it.songs.isNotEmpty() }.map { it.kind to it.songs }
    }.getOrDefault(emptyList())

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

    private fun albumItem(album: Album, group: String? = null, showArtist: Boolean = false): MediaItem {
        val year = album.year.takeIf { it > 0 }?.toString()
        val subtitle = listOfNotNull(if (showArtist) album.artist else null, year, songCount(album.songs.size)).joinToString(" • ")
        return folder("$ALBUM/${album.id}", album.title, MediaMetadata.MEDIA_TYPE_ALBUM, grid = false,
            subtitle = subtitle, art = album.songs.first(), group = group, playable = true, artist = album.artist)
    }

    private fun artistItem(name: String, albums: List<Album>, group: String? = null): MediaItem =
        folder("$ARTIST/$name", name, MediaMetadata.MEDIA_TYPE_ARTIST, grid = true,
            subtitle = if (albums.size == 1) "1 album" else "${albums.size} albums", art = albums.first().songs.first(), group = group)

    private fun mixItem(kind: MixKind, songs: List<Song>, group: String?): MediaItem =
        folder("$MIX/${kind.name}", kind.title, MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false,
            subtitle = kind.description, art = songs.first(), group = group, playable = true)

    private fun listFolder(id: String, title: String, subtitle: String, art: Song?, group: String?): MediaItem =
        folder(id, title, MediaMetadata.MEDIA_TYPE_PLAYLIST, grid = false, subtitle = subtitle, art = art, group = group, playable = art != null)

    private fun songItem(song: Song, parentId: String, group: String? = null, numbered: Boolean = false): MediaItem {
        val extras = Bundle().apply {
            group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
            // A download mark on songs that play without the internet.
            if (song.source != SongSource.CLOUD) putLong(DOWNLOAD_STATUS, STATUS_DOWNLOADED)
        }
        val title = if (numbered && song.track > 0) "${song.track}. ${song.title}" else song.title
        return MediaItem.Builder()
            .setMediaId("$SONG/${song.id}/$parentId")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .setSubtitle("${song.artist} • ${length(song.durationMs)}")
                    .setArtworkUri(song.carArtUri)
                    .setDurationMs(song.durationMs)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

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
     * A folder. [grid] lays out the folders inside as a grid of covers, otherwise a list; songs
     * inside are always a list. [icon] is a tab icon (res/drawable/ic_car_<icon>).
     */
    private fun folder(
        id: String,
        title: String,
        mediaType: Int,
        grid: Boolean = false,
        subtitle: String? = null,
        art: Song? = null,
        group: String? = null,
        playable: Boolean = false,
        artist: String? = null,
        icon: String? = null,
    ): MediaItem {
        val extras = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, if (grid) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
        }
        val artwork = icon?.let { Uri.parse("android.resource://${BuildConfig.APPLICATION_ID}/drawable/ic_car_$it") } ?: art?.carArtUri
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtist(artist)
                    .setArtworkUri(artwork)
                    .setIsBrowsable(true)
                    .setIsPlayable(playable)
                    .setMediaType(mediaType)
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
        const val MIX = "mix"
        const val POPULAR = "popular"
        const val LIKED = "liked"
        const val RECENT = "recent"
        const val MOST = "most"
        const val SEARCH = "search"
        const val SONG = "song"
        const val SHUFFLE = "shuffle"
        const val SHUFFLE_ALBUM = "shufflealbum"
        const val SHUFFLE_ARTIST = "shuffleartist"

        // Android Auto's download mark (MediaDescriptionCompat.EXTRA_DOWNLOAD_STATUS / STATUS_DOWNLOADED).
        private const val DOWNLOAD_STATUS = "android.media.extra.DOWNLOAD_STATUS"
        private const val STATUS_DOWNLOADED = 2L

        /** True for ids the car hands back when something is picked (rather than the app's own queue ids). */
        fun isCarId(mediaId: String) = mediaId == SHUFFLE || mediaId == LIKED || mediaId == RECENT || mediaId == MOST ||
            listOf(SONG, ALBUM, PLAYLIST, MIX, POPULAR, SHUFFLE_ALBUM, SHUFFLE_ARTIST).any { mediaId.startsWith("$it/") }

        /** "song/<id>/<parent>" → (id, parent). */
        fun parseSong(mediaId: String): Pair<Long, String>? {
            val rest = mediaId.removePrefix("$SONG/")
            val id = rest.substringBefore('/').toLongOrNull() ?: return null
            return id to rest.substringAfter('/', "")
        }

        /** The heading an A-to-Z list files a name under: its first letter, or "#". */
        fun letter(name: String): String = name.trim().firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#"

        private fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"

        private fun length(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "${s / 3600} hr ${(s % 3600) / 60} min" else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}

/** Artwork other apps (Android Auto, the lock screen) can load: through [CoverProvider]. */
val Song.carArtUri: Uri?
    get() = when {
        source == SongSource.LOCAL -> CoverProvider.local(albumId)
        coverId != null -> CoverProvider.cloud(coverId!!)
        else -> null
    }
