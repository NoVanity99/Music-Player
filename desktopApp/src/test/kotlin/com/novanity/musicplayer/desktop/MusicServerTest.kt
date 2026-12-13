package com.novanity.musicplayer.desktop

import com.novanity.musicplayer.data.CloudConfig
import com.novanity.musicplayer.data.CloudFiles
import com.novanity.musicplayer.data.CloudRepository
import com.novanity.musicplayer.data.CloudStatus
import com.novanity.musicplayer.data.HttpText
import com.novanity.musicserver.FolderLibrary
import com.novanity.musicserver.LibraryFile
import com.novanity.musicserver.LibrarySong
import com.novanity.musicserver.MusicServer
import com.novanity.musicserver.TagReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Mac music server: reads a folder like the old uploader did and serves it like the cloud did. */
class MusicServerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient.newHttpClient()

    private fun get(url: String, vararg headers: Pair<String, String>, method: String = "GET"): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder(URI(url)).method(method, HttpRequest.BodyPublishers.noBody())
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    /** A folder with a 7-song album, two 2-song albums (one in a "Singles" folder) and a cover.jpg. */
    private fun musicFolder(): File {
        val root = Files.createTempDirectory("music").toFile()
        val album = File(root, "Band/Big Album").apply { mkdirs() }
        for (i in 1..7) writeTestTrack(File(album, "$i.flac"), 0.4, 220.0 + i * 20, "Song $i", "Band", "Big Album", i)
        val cover = java.awt.image.BufferedImage(1200, 1200, java.awt.image.BufferedImage.TYPE_INT_RGB)
        javax.imageio.ImageIO.write(cover, "jpg", File(album, "cover.jpg"))
        val ep = File(root, "Band/Short").apply { mkdirs() }
        writeTestTrack(File(ep, "a.mp3"), 0.4, 300.0, "Ep One", "Band", "Short", 1)
        writeTestTrack(File(ep, "b.mp3"), 0.4, 320.0, "Ep Two", "Band", "Short", 2)
        val singles = File(root, "Band/Singles/Long One").apply { mkdirs() }
        writeTestTrack(File(singles, "x.wav"), 0.3, 400.0, "Hit", "Band", "Long One", 1)
        writeTestTrack(File(singles, "y.wav"), 0.3, 410.0, "Hit 2", "Band", "Long One", 2)
        File(root, ".hidden").mkdirs()
        writeTestTrack(File(root, ".hidden/z.wav"), 0.2, 500.0, "Hidden", "Band", "Nope", 1)
        return root
    }

    private fun newLibrary(root: File, data: File = Files.createTempDirectory("server").toFile()) =
        FolderLibrary(File(data, "index.json"), File(data, "covers"), TagReader::read)

    @Test
    fun readsTheFolderLikeTheUploader() {
        val root = musicFolder()
        val library = newLibrary(root)
        assertEquals(11, library.scan(root))
        val songs = library.songs
        val first = songs.first { it.title == "Song 1" }
        // Same id as the old cloud uploader: the start of the file's SHA-256.
        assertEquals(FolderLibrary.sha256(File(root, "Band/Big Album/1.flac")).take(32), first.id)
        assertEquals("Band", first.artist)
        assertEquals("Big Album", first.album)
        assertEquals(1, first.track)
        assertEquals("audio/flac", first.mime)
        assertEquals("Band/Big Album/1.flac", first.path)
        assertTrue(first.durationMs in 300..600, "duration ${first.durationMs}")
        // Imported for the first time: the tags' order, numbered 1, 2, 3...
        assertEquals((1..7).map { "Song $it" }, songs.filter { it.album == "Big Album" }.sortedBy { it.track }.map { it.title })
        assertEquals(listOf(1, 2), songs.filter { it.album == "Long One" }.map { it.track }.sorted())
        assertTrue(songs.none { it.title == "Hidden" })
        // The folder's cover, shrunk to 800 px.
        val cover = library.coverFile(assertNotNull(first.coverId))
        assertEquals(800, javax.imageio.ImageIO.read(assertNotNull(cover)).width)
        assertNull(songs.first { it.album == "Short" }.coverId)

        // A rescan reads nothing again and changes nothing.
        val version = library.version
        val reread = FolderLibrary(File(cover.parentFile.parentFile, "index.json"), cover.parentFile, readTags = { error("should come from the cache") })
        reread.scan(root)
        assertEquals(version, reread.version)

        // A song added to an album that's already there becomes track 1; the rest move down one.
        writeTestTrack(File(root, "Band/Short/c.mp3"), 0.3, 333.0, "Ep New", "Band", "Short", 1)
        library.scan(root)
        assertEquals(listOf("Ep New", "Ep One", "Ep Two"), library.songs.filter { it.album == "Short" }.sortedBy { it.track }.map { it.title })
        assertEquals(listOf(1, 2, 3), library.songs.filter { it.album == "Short" }.map { it.track }.sorted())
        assertTrue(library.version != version)
    }

    @Test
    fun keepsWhatTheOldCloudLibraryKnew() {
        val root = musicFolder()
        val ids = newLibrary(root).also { it.scan(root) }.songs.associateBy { it.title }
        val old = LibraryFile(
            songs = listOf(
                ids.getValue("Song 1").copy(addedAt = 1_000L, year = 1999, title = "Fixed Name", edited = true),
                ids.getValue("Ep One").copy(addedAt = 2_000L),
            ),
            removed = listOf(ids.getValue("Song 7").id),
        )
        File(root, FolderLibrary.SEED_NAME).writeText(json.encodeToString(LibraryFile.serializer(), old))
        val library = newLibrary(root)
        library.scan(root)
        val songs = library.songs
        val fixed = songs.first { it.id == ids.getValue("Song 1").id }
        assertEquals("Fixed Name", fixed.title)
        assertEquals(1_000L, fixed.addedAt)
        assertEquals(1999, fixed.year)
        assertEquals(2_000L, songs.first { it.title == "Ep One" }.addedAt)
        assertTrue(songs.none { it.title == "Song 7" })
        assertTrue(ids.getValue("Song 7").id in library.removed)
    }

    @Test
    fun newSongsGoOnTopAndNumbersNeverRepeat() {
        fun song(id: String, track: Int, added: Long, disc: Int = 1) =
            LibrarySong(id = id, title = id, artist = "Band", album = "A", track = track, disc = disc, addedAt = added, path = "Band/A/$id.mp3")
        // First import: tags decide (disc, then track; no number goes last on its disc), numbered 1..n.
        val first = listOf(song("b", 2, 10), song("a", 1, 10), song("c", 1, 10, disc = 2), song("d", 0, 10))
        val (numbered, order) = FolderLibrary.number(first, emptyMap())
        assertEquals(listOf("a", "b", "d", "c"), numbered.sortedBy { it.track }.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), numbered.map { it.track }.sorted())
        assertTrue(numbered.all { it.disc == 1 })

        // Later: whatever its tag says, a new song is track 1. Two at once: the newest first.
        val later = numbered + song("x", 3, 20) + song("y", 1, 30)
        val (again, order2) = FolderLibrary.number(later, order)
        assertEquals(listOf("y", "x", "a", "b", "d", "c"), again.sortedBy { it.track }.map { it.id })
        assertEquals((1..6).toList(), again.map { it.track }.sorted())

        // A song taken out closes the gap; a retagged file (new id) keeps its place.
        val (third, _) = FolderLibrary.number(again.filter { it.id != "x" }.map { if (it.id == "b") it.copy(id = "b2") else it }, order2, renamed = mapOf("b" to "b2"))
        assertEquals(listOf("y", "a", "b2", "d", "c"), third.sortedBy { it.track }.map { it.id })
        assertEquals((1..5).toList(), third.map { it.track }.sorted())
    }

    @Test
    fun theOrderSurvivesARestart() {
        val root = musicFolder()
        val data = Files.createTempDirectory("server").toFile()
        newLibrary(root, data).scan(root)
        writeTestTrack(File(root, "Band/Short/c.mp3"), 0.3, 333.0, "Ep New", "Band", "Short", 9)
        newLibrary(root, data).scan(root)
        // A fresh start reads the saved order: still on top, not back in tag order.
        val restarted = newLibrary(root, data).also { it.scan(root) }
        assertEquals(listOf("Ep New", "Ep One", "Ep Two"), restarted.songs.filter { it.album == "Short" }.sortedBy { it.track }.map { it.title })
    }

    @Test
    fun servesTheLibraryToTheApps() = runBlocking {
        val root = musicFolder()
        val library = newLibrary(root).also { it.scan(root) }
        val server = MusicServer(library, "secret", 0).also { it.start() }
        val base = "http://127.0.0.1:${server.port}"
        val key = "X-App-Key" to "secret"
        try {
            assertEquals(401, get("$base/library").statusCode())
            assertEquals(401, get("$base/library", "X-App-Key" to "wrong").statusCode())
            val list = get("$base/library", key)
            assertEquals(200, list.statusCode())
            val parsed = json.decodeFromString(LibraryFile.serializer(), String(list.body()))
            assertEquals(11, parsed.songs.size)
            val etag = list.headers().firstValue("ETag").get()
            assertEquals(304, get("$base/library", key, "If-None-Match" to etag).statusCode())
            assertTrue(String(get("$base/library/version", key).body()).contains(library.version))

            val song: LibrarySong = parsed.songs.first { it.title == "Ep One" }
            val bytes = File(root, song.path).readBytes()
            val full = get("$base/stream/${song.id}", key)
            assertEquals(200, full.statusCode())
            assertContentEquals(bytes, full.body())
            assertEquals("audio/mpeg", full.headers().firstValue("Content-Type").get())
            val part = get("$base/stream/${song.id}", key, "Range" to "bytes=100-199")
            assertEquals(206, part.statusCode())
            assertEquals("bytes 100-199/${bytes.size}", part.headers().firstValue("Content-Range").get())
            assertContentEquals(bytes.copyOfRange(100, 200), part.body())
            val tail = get("$base/stream/${song.id}", key, "Range" to "bytes=-500")
            assertContentEquals(bytes.copyOfRange(bytes.size - 500, bytes.size), tail.body())
            assertEquals(416, get("$base/stream/${song.id}", key, "Range" to "bytes=${bytes.size + 5}-").statusCode())
            val head = get("$base/stream/${song.id}", key, method = "HEAD")
            assertEquals(bytes.size.toString(), head.headers().firstValue("Content-Length").get())
            assertEquals(404, get("$base/stream/ffffffffffffffffffffffffffffffff", key).statusCode())
            assertEquals(404, get("$base/stream/..%2F..%2Fetc", key).statusCode())

            val coverId = parsed.songs.first { it.coverId != null }.coverId
            assertEquals(200, get("$base/cover/$coverId", key).statusCode())
            assertEquals(401, get("$base/cover/$coverId").statusCode())
            // Discord fetches covers itself, without the key.
            assertEquals(200, get("$base/art/$coverId.jpg").statusCode())
            assertEquals(405, get("$base/library", key, method = "POST").statusCode())

            // The app finds the music server through the account server's config and plays from it.
            val dir = Files.createTempDirectory("app").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val fetch: suspend (String, Map<String, String>) -> HttpText = { url, headers ->
                if (url.startsWith("https://accounts.test")) {
                    if (url.endsWith("/config")) HttpText(200, """{"musicServer":"$base/"}""") else HttpText(404, "")
                } else withContext(Dispatchers.IO) {
                    val r = get(url, *headers.toList().toTypedArray())
                    HttpText(r.statusCode(), String(r.body()))
                }
            }
            val repo = CloudRepository(
                PropertiesStore(File(dir, "secure.properties")), PropertiesStore(File(dir, "cache.properties")), fetch,
                CloudFiles.None, scope, flowOf(emptyList()), CloudConfig("https://accounts.test", "secret"), pollMs = 50,
            )
            try {
                withTimeout(10_000) { while (repo.songs.value.size != 11) delay(20) }
                assertTrue(repo.status.value is CloudStatus.Online)
                val playing = repo.songs.value.first { it.cloudId == song.id }
                assertEquals("$base/stream/${song.id}", playing.uri)
                assertTrue(repo.isOurs(playing.uri))
                assertEquals("$base/art/abc.jpg", repo.publicArtUrl("abc"))
                // New music in the folder shows up by itself.
                writeTestTrack(File(root, "Band/new.mp3"), 0.3, 600.0, "Brand New", "Band", "Fresh", 1)
                library.scan(root)
                withTimeout(10_000) { while (repo.songs.value.none { it.title == "Brand New" }) delay(20) }
            } finally {
                scope.cancel()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun atHomeTheHomeNetworkAddressIsUsed() = runBlocking {
        val root = musicFolder()
        val library = newLibrary(root).also { it.scan(root) }
        val server = MusicServer(library, "secret", 0).also { it.start() }
        val lan = "http://127.0.0.1:${server.port}"
        val dir = Files.createTempDirectory("app").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // The internet address can't be reached from inside the home (no loopback on the router).
        val fetch: suspend (String, Map<String, String>) -> HttpText = { url, headers ->
            when {
                url.startsWith("https://accounts.test") -> HttpText(200, """{"musicServer":"http://203.0.113.1:1","musicServerLan":"$lan"}""")
                url.startsWith("http://203.0.113.1") -> throw java.io.IOException("unreachable")
                else -> withContext(Dispatchers.IO) {
                    val r = get(url, *headers.toList().toTypedArray())
                    HttpText(r.statusCode(), String(r.body()))
                }
            }
        }
        val repo = CloudRepository(
            PropertiesStore(File(dir, "secure.properties")), PropertiesStore(File(dir, "cache.properties")), fetch,
            CloudFiles.None, scope, flowOf(emptyList()), CloudConfig("https://accounts.test", "secret"), pollMs = 50,
        )
        try {
            withTimeout(10_000) { while (repo.songs.value.size != 11) delay(20) }
            assertTrue(repo.songs.value.all { it.uri.startsWith("$lan/stream/") }, repo.songs.value.first().uri)
            assertNotNull(repo.coverUrl("abc")).let { assertTrue(it.startsWith(lan)) }
            // Discord can't reach the home network: covers for it use the internet address.
            assertEquals("http://203.0.113.1:1/art/abc.jpg", repo.publicArtUrl("abc"))
        } finally {
            scope.cancel()
            server.stop()
        }
    }

    @Test
    fun withoutAMusicServerOnlyDownloadsShow() = runBlocking {
        val dir = Files.createTempDirectory("app").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repo = CloudRepository(
            PropertiesStore(File(dir, "secure.properties")), PropertiesStore(File(dir, "cache.properties")),
            { url, _ -> if (url.endsWith("/config")) HttpText(200, "{}") else error("nothing else should be asked: $url") },
            CloudFiles.None, scope, flowOf(emptyList()), CloudConfig("https://accounts.test", "secret"), pollMs = 50,
        )
        try {
            withTimeout(10_000) { while (repo.status.value !is CloudStatus.Offline) delay(20) }
            assertTrue(repo.songs.value.isEmpty())
            assertNull(repo.coverUrl("abc"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rangeHeaders() {
        assertEquals(0L..99L, MusicServer.parseRange("bytes=0-99", 1000))
        assertEquals(900L..999L, MusicServer.parseRange("bytes=-100", 1000))
        assertEquals(500L..999L, MusicServer.parseRange("bytes=500-", 1000))
        assertEquals(990L..999L, MusicServer.parseRange("bytes=990-5000", 1000))
        assertTrue(MusicServer.isInvalid(MusicServer.parseRange("bytes=1000-", 1000)))
        assertNull(MusicServer.parseRange("items=0-1", 1000))
    }
}

class RouterPortTest {
    @Test
    fun privateAddressesCantBeReachedFromTheInternet() {
        for (ip in listOf("10.0.0.1", "192.168.1.20", "172.20.3.4", "100.72.1.1", "127.0.0.1", "garbage")) {
            assertTrue(com.novanity.musicserver.RouterPort.isPrivate(ip), ip)
        }
        for (ip in listOf("203.0.113.7", "81.2.69.160", "172.32.0.1", "100.128.0.1")) {
            assertTrue(!com.novanity.musicserver.RouterPort.isPrivate(ip), ip)
        }
    }
}
