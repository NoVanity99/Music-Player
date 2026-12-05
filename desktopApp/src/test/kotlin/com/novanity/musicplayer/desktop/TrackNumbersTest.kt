package com.novanity.musicplayer.desktop

import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.data.withUniqueTrackNumbers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class TrackNumbersTest {
    private var nextId = 1L
    private fun song(title: String, track: Int, disc: Int = 1, album: Long = 1) =
        Song(id = nextId++, uri = "", title = title, artist = "A", album = "Album $album", albumId = album, durationMs = 0, track = track, disc = disc, dateAdded = 0, folderPath = "")

    private fun numbers(songs: List<Song>): Map<String, Int> = withUniqueTrackNumbers(songs).associate { it.title to it.track }

    @Test fun aSharedNumberMovesToTheNextFreeOne() {
        val songs = listOf(song("Intro", 1), song("Bravo", 2), song("Alpha", 2), song("Four", 4))
        // "Alpha" comes first by title, so it keeps 2; "Bravo" takes 3, the next number nobody has.
        assertEquals(mapOf("Intro" to 1, "Alpha" to 2, "Bravo" to 3, "Four" to 4), numbers(songs))
    }

    @Test fun noGapLeftGoesAfterTheLast() {
        val songs = listOf(song("A", 1), song("B", 1), song("C", 2), song("D", 3))
        assertEquals(mapOf("A" to 1, "B" to 4, "C" to 2, "D" to 3), numbers(songs))
    }

    @Test fun severalSharingOneNumber() {
        val songs = listOf(song("A", 2), song("B", 2), song("C", 2), song("D", 3))
        assertEquals(mapOf("A" to 2, "B" to 4, "C" to 5, "D" to 3), numbers(songs))
    }

    @Test fun differentDiscsAndDifferentAlbumsMayShare() {
        val songs = listOf(song("A", 1, disc = 1), song("B", 1, disc = 2), song("C", 1, album = 2))
        assertSame(songs, withUniqueTrackNumbers(songs))
    }

    @Test fun songsWithoutANumberAreLeftAlone() {
        val songs = listOf(song("A", 0), song("B", 0), song("C", 1))
        assertSame(songs, withUniqueTrackNumbers(songs))
    }
}
