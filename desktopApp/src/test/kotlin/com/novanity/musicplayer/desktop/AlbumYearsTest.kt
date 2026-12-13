package com.novanity.musicplayer.desktop

import com.novanity.musicserver.AlbumYears
import com.novanity.musicserver.FolderLibrary
import com.novanity.musicserver.LibrarySong
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Album years come from the web (MusicBrainz, then Deezer); without a match, the tags' year stays. */
class AlbumYearsTest {
    private val musicBrainz = """{"release-groups":[
        {"score":100,"title":"Random Access Memories","first-release-date":"2013-05-17","artist-credit":[{"name":"Daft Punk"}]},
        {"score":88,"title":"Random Access Memories (Vanderway Edit)","first-release-date":"2013-03-31","artist-credit":[{"name":"Daft Punk"}]},
        {"score":95,"title":"Random Access Memories","first-release-date":"2023-05-12","artist-credit":[{"name":"Someone Else"}]}]}"""

    private fun years(dir: File = Files.createTempDirectory("years").toFile(), now: () -> Long = { 1_000L }, log: MutableList<String> = ArrayList(), pages: (String) -> String?) =
        AlbumYears(File(dir, "album-years.json"), { url -> log += url; pages(url) }, now, pause = {})

    @Test
    fun findsTheOriginalReleaseYear() {
        val y = years { url -> if ("musicbrainz" in url) musicBrainz else null }
        // "(Deluxe Edition)" on our copy still matches the original album.
        assertTrue(y.lookUp(listOf("Daft Punk" to "Random Access Memories (Deluxe Edition)")))
        assertEquals(2013, y.yearOf("Daft Punk", "Random Access Memories (Deluxe Edition)"))
    }

    @Test
    fun triesDeezerWhenMusicBrainzHasNothing() {
        val y = years { url ->
            when {
                "musicbrainz" in url -> """{"release-groups":[]}"""
                "search/album" in url -> """{"data":[{"id":7,"title":"Golden Hour","artist":{"name":"Sol Vega"}}]}"""
                url.endsWith("/album/7") -> """{"release_date":"2019-08-02"}"""
                else -> null
            }
        }
        y.lookUp(listOf("Sol Vega" to "Golden Hour"))
        assertEquals(2019, y.yearOf("Sol Vega", "Golden Hour"))
    }

    @Test
    fun nothingFoundKeepsTheTagsAndIsRetriedAMonthLater() {
        var clock = 1_000L
        val log = ArrayList<String>()
        val dir = Files.createTempDirectory("years").toFile()
        val y = years(dir, { clock }, log) { url -> if ("musicbrainz" in url) """{"release-groups":[]}""" else """{"data":[]}""" }
        assertFalse(y.lookUp(listOf("Nobody" to "Demo Tape")))
        assertNull(y.yearOf("Nobody", "Demo Tape"))
        val asked = log.size
        // Saved: a restart doesn't ask again, nor does the next minute.
        val again = years(dir, { clock }, log) { error("shouldn't be asked") }
        again.lookUp(listOf("Nobody" to "Demo Tape"))
        assertEquals(asked, log.size)
        clock += 31L * 24 * 60 * 60 * 1000
        years(dir, { clock }, log) { """{"release-groups":[]}""" }.lookUp(listOf("Nobody" to "Demo Tape"))
        assertTrue(log.size > asked)
    }

    @Test
    fun aYearFoundIsUsedForTheWholeAlbum() {
        val root = Files.createTempDirectory("music").toFile()
        val dir = File(root, "Band/Album").apply { mkdirs() }
        writeTestTrack(File(dir, "1.wav"), 0.2, 300.0, "One", "Band", "Album", 1)
        writeTestTrack(File(dir, "2.wav"), 0.2, 320.0, "Two", "Band", "Album", 2)
        val data = Files.createTempDirectory("server").toFile()
        val y = years { url -> if ("musicbrainz" in url) """{"release-groups":[{"score":100,"title":"Album","first-release-date":"2004-01-01","artist-credit":[{"name":"Band"}]}]}""" else null }
        val library = FolderLibrary(File(data, "index.json"), File(data, "covers"), com.novanity.musicserver.TagReader::read, albumYear = y::yearOf)
        library.scan(root)
        assertEquals(listOf("Band" to "Album"), library.albumNames())
        assertTrue(y.lookUp(library.albumNames()))
        library.scan(root)
        assertEquals(setOf(2004), library.songs.map { it.year }.toSet())
    }

    @Test
    fun withoutAWebYearTheOldestTagYearIsUsed() {
        val root = Files.createTempDirectory("music").toFile()
        val dir = File(root, "Band/Album").apply { mkdirs() }
        writeTestTrack(File(dir, "1.wav"), 0.2, 300.0, "One", "Band", "Album", 1)
        writeTestTrack(File(dir, "2.wav"), 0.2, 320.0, "Two", "Band", "Album", 2)
        writeTestTrack(File(dir, "3.wav"), 0.2, 340.0, "Three", "Band", "Album", 3)
        val tagYears = mapOf("One" to 2015, "Two" to 2009, "Three" to 0)
        val data = Files.createTempDirectory("server").toFile()
        val library = FolderLibrary(File(data, "index.json"), File(data, "covers"), readTags = { f ->
            com.novanity.musicserver.TagReader.read(f).let { it.copy(year = tagYears.getValue(it.title)) }
        })
        library.scan(root)
        assertEquals(setOf(2009), library.songs.map { it.year }.toSet())
    }

    @Test
    fun namesMatchLoosely() {
        assertTrue(AlbumYears.sameTitle("The Dark Side of the Moon", "Dark Side Of The Moon [2011 Remaster]"))
        assertTrue(AlbumYears.sameArtist("Drake", "Drake & Future"))
        assertFalse(AlbumYears.sameTitle("Revival", "Revolver"))
        assertEquals("Band" to "A", FolderLibrary.lookupName(listOf(LibrarySong(id = "1", artist = "Band feat. X", albumArtist = "Band", album = "A"))))
    }
}

class AlbumYearsEditionsTest {
    private fun years(pages: (String) -> String?) =
        AlbumYears(File(Files.createTempDirectory("years").toFile(), "y.json"), pages, { 1_000L }, pause = {})

    @Test
    fun aReRecordingKeepsItsOwnYear() {
        val y = years { url ->
            val q = java.net.URLDecoder.decode(url, Charsets.UTF_8)
            when {
                "musicbrainz" in url && "Taylor's Version" in q -> """{"release-groups":[{"score":100,"title":"1989 (Taylor's Version)","first-release-date":"2023-10-27","artist-credit":[{"name":"Taylor Swift"}]}]}"""
                "musicbrainz" in url -> """{"release-groups":[{"score":100,"title":"1989","first-release-date":"2014-10-27","artist-credit":[{"name":"Taylor Swift"}]}]}"""
                else -> null
            }
        }
        y.lookUp(listOf("Taylor Swift" to "1989 (Taylor's Version)", "Taylor Swift" to "1989 (Deluxe)"))
        assertEquals(2023, y.yearOf("Taylor Swift", "1989 (Taylor's Version)"))
        assertEquals(2014, y.yearOf("Taylor Swift", "1989 (Deluxe)"))
    }

    @Test
    fun aBusyServerIsTriedAgainLaterNotSavedAsNothing() {
        var busy = true
        val y = years { url -> if (busy) null else if ("musicbrainz" in url) """{"release-groups":[{"score":100,"title":"Nevermind","first-release-date":"1991-09-24","artist-credit":[{"name":"Nirvana"}]}]}""" else null }
        assertFalse(y.lookUp(listOf("Nirvana" to "Nevermind - 20th Anniversary Edition")))
        assertNull(y.yearOf("Nirvana", "Nevermind - 20th Anniversary Edition"))
        busy = false
        assertTrue(y.lookUp(listOf("Nirvana" to "Nevermind - 20th Anniversary Edition")))
        assertEquals(1991, y.yearOf("Nirvana", "Nevermind - 20th Anniversary Edition"))
    }
}
