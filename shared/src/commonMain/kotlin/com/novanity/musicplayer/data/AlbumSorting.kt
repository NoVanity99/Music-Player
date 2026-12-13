package com.novanity.musicplayer.data

/** How an artist's albums are ordered. [descendingFirst] is the direction picked when you switch to it. */
enum class AlbumSort(val label: String, val descendingFirst: Boolean) {
    YEAR("Year", true),
    TITLE("Alphabetical", false),
    SONGS("Number of songs", true),
}

/** How the songs inside an album are ordered. */
enum class TrackSort(val label: String, val descendingFirst: Boolean) {
    TRACK("Track number", false),
    TITLE("Alphabetical", false),
    LENGTH("Time", false),
}

/** A release's year: from its tags (or the web), or else from when it was added. */
fun Album.sortYear(): Int = if (year > 0) year else 1970 + (dateAdded / 31_556_952L).toInt()

fun sortAlbums(albums: List<Album>, sort: AlbumSort, descending: Boolean): List<Album> {
    val byTitle = compareBy<Album, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
    val byYear = compareBy<Album> { it.sortYear() }.thenBy { it.dateAdded }
    val order: Comparator<Album> = when (sort) {
        AlbumSort.YEAR -> byYear.then(byTitle.reversed())
        AlbumSort.TITLE -> byTitle.then(byYear.reversed())
        AlbumSort.SONGS -> compareBy<Album> { it.songs.size }.then(byYear).then(byTitle.reversed())
    }
    return albums.sortedWith(if (descending) order.reversed() else order)
}

fun sortTracks(songs: List<Song>, sort: TrackSort, descending: Boolean): List<Song> {
    val byTrack = compareBy<Song>({ it.disc }, { it.track })
    val byTitle = compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
    val order: Comparator<Song> = when (sort) {
        TrackSort.TRACK -> byTrack.then(byTitle)
        TrackSort.TITLE -> byTitle.then(byTrack)
        TrackSort.LENGTH -> compareBy<Song> { it.durationMs }.then(byTrack)
    }
    return songs.sortedWith(if (descending) order.reversed() else order)
}
