package com.novanity.musicplayer.desktop

import com.novanity.musicplayer.data.Album
import com.novanity.musicplayer.data.AlbumSort
import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.data.TrackSort
import com.novanity.musicplayer.data.sortAlbums
import com.novanity.musicplayer.data.sortTracks
import kotlin.test.Test
import kotlin.test.assertEquals

class AlbumSortingTest {
    private fun song(id: Long, title: String, track: Int, ms: Long, disc: Int = 1) =
        Song(id, "x/$id", title, "Band", "A", 1, ms, track, disc, 0, "x")

    private fun album(id: Long, title: String, year: Int, songs: Int) =
        Album(id, title, "Band", (1..songs).map { song(id * 100 + it, "s$it", it, 1000) }, 0, year = year)

    private val albums = listOf(album(1, "beta", 2019, 3), album(2, "Alpha", 2023, 12), album(3, "gamma", 2016, 7))

    @Test
    fun albums() {
        assertEquals(listOf(2L, 1, 3), sortAlbums(albums, AlbumSort.YEAR, descending = true).map { it.id })
        assertEquals(listOf(3L, 1, 2), sortAlbums(albums, AlbumSort.YEAR, descending = false).map { it.id })
        // Alphabetical ignores capital letters.
        assertEquals(listOf("Alpha", "beta", "gamma"), sortAlbums(albums, AlbumSort.TITLE, descending = false).map { it.title })
        assertEquals(listOf(2L, 3, 1), sortAlbums(albums, AlbumSort.SONGS, descending = true).map { it.id })
    }

    @Test
    fun songsInAnAlbum() {
        val songs = listOf(song(1, "Coral", 2, 300_000), song(2, "anchor", 3, 120_000), song(3, "Bay", 1, 200_000))
        assertEquals(listOf("Bay", "Coral", "anchor"), sortTracks(songs, TrackSort.TRACK, false).map { it.title })
        assertEquals(listOf("anchor", "Bay", "Coral"), sortTracks(songs, TrackSort.TITLE, false).map { it.title })
        assertEquals(listOf("anchor", "Bay", "Coral"), sortTracks(songs, TrackSort.LENGTH, false).map { it.title })
        assertEquals(listOf("Coral", "Bay", "anchor"), sortTracks(songs, TrackSort.LENGTH, true).map { it.title })
    }
}
