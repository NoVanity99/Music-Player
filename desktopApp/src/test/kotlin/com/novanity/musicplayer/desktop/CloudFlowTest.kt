package com.novanity.musicplayer.desktop

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.novanity.musicplayer.AppGraph
import com.novanity.musicplayer.data.CloudStatus
import com.novanity.musicplayer.data.DownloadState
import com.novanity.musicplayer.data.DownloadsRepository
import com.novanity.musicplayer.data.HttpText
import com.novanity.musicplayer.data.SongSource
import com.novanity.musicplayer.data.db.AppDatabase
import com.novanity.musicplayer.data.db.AppDatabase.Companion.configure
import com.novanity.musicplayer.desktop.audio.FfmpegPlayerController
import com.novanity.musicplayer.updatecore.UpdateCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole streaming flow: the account server's config names a music server (a real one, sharing
 * a folder of test songs on localhost), and the app streams, seeks, downloads and plays offline.
 */
class CloudFlowTest {
    private fun waitFor(what: String, timeoutMs: Long = 20_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (check()) return
            Thread.sleep(50)
        }
        error("Timed out waiting for: $what")
    }

    @Test
    fun connectStreamSeekDownloadAndPlayOffline() {
        val key = "dev-key"
        val url = "https://accounts.test"
        val dir = Files.createTempDirectory("cloudflow").toFile()
        val music = File(dir, "music/Band/Album").apply { mkdirs() }
        writeTestTrack(File(music, "long.mp3"), 40.0, 330.0, "Long", "Band", "Album", 1)
        writeTestTrack(File(music, "short.flac"), 5.0, 440.0, "Short", "Band", "Album", 2)
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(300, 300, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", File(music, "cover.jpg"))
        val folder = com.novanity.musicplayer.desktop.server.FolderLibrary(File(dir, "server/index.json"), File(dir, "server/covers"), com.novanity.musicplayer.desktop.server.TagReader::read)
        folder.scan(File(dir, "music"))
        val server = com.novanity.musicplayer.desktop.server.MusicServer(folder, key, 0).also { it.start() }
        val base = "http://127.0.0.1:${server.port}"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var offline = false
        val errors = mutableListOf<String>()
        val graph = AppGraph(
            databaseFactory = {
                Room.databaseBuilder<AppDatabase>(File(dir, "music.db").absolutePath)
                    .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).configure().build()
            },
            storeFactory = { name -> PropertiesStore(File(dir, "$name.properties")) },
            librarySource = FileLibrarySource(File(dir, "library.json")),
            appScope = scope,
            httpGet = { u, headers ->
                if (offline) throw java.io.IOException("offline")
                // The account server only hands out the owner's settings, here the music server's address.
                if (u.startsWith(url)) {
                    if (u.endsWith("/config")) HttpText(200, """{"musicServer":"$base"}""") else HttpText(404, "")
                } else {
                    val (status, body) = UpdateCore.getText(u, "VanityPlayer-test", 32_000_000, headers)
                    HttpText(status, body)
                }
            },
            cloudFiles = DesktopCloudFiles(dir),
        )
        graph.downloads.startRunner = { scope.launch { graph.downloads.processQueue() } }
        val cloud = graph.cloud
        assertEquals(CloudStatus.NotConfigured, cloud.status.value)
        runBlocking { graph.musicRepository.refresh() }

        // A wrong key is reported as such, and nothing is listed.
        cloud.connect(url!!, "wrong-key")
        waitFor("bad key error") { cloud.status.value is CloudStatus.Error }
        assertTrue("access key" in (cloud.status.value as CloudStatus.Error).message)
        assertTrue(cloud.songs.value.isEmpty())

        // The right key: cloud songs join the library.
        cloud.connect("$url/", key)
        waitFor("online") { cloud.status.value is CloudStatus.Online }
        waitFor("songs merged") { graph.musicRepository.songs.value.orEmpty().any { it.source == SongSource.CLOUD } }
        val songs = graph.musicRepository.songs.value!!
        println("Cloud songs: " + songs.map { "${it.title} (${it.durationMs / 1000}s)" })
        assertTrue(songs.all { it.source == SongSource.CLOUD && it.id < 0 && it.uri.startsWith(base) })
        val song = songs.first { it.title == "Long" && it.coverId != null }

        // The cover comes down with the key and is kept on disk.
        val cover = runBlocking { cloud.coverFile(song.coverId!!) }
        assertTrue(File(assertNotNull(cover)).length() > 100)

        // Stream it, then skip ahead: FFmpeg has to make a Range request with the key.
        val player = FfmpegPlayerController(graph, scope) { errors += it }
        player.setQueue(listOf(song), 0, shuffle = false)
        waitFor("stream playing") { player.state.value.isPlaying && player.currentPositionMs() > 1_000 }
        assertEquals(song.durationMs / 1000, player.state.value.durationMs / 1000)
        player.seekTo(25_000)
        waitFor("playing after seeking to 0:25") { player.currentPositionMs() in 26_000..32_000 }
        player.seekTo(3_000)
        waitFor("playing after seeking back to 0:03") { player.currentPositionMs() in 4_000..9_000 }
        player.pause()
        assertTrue(errors.isEmpty(), "errors: $errors")

        // Download it.
        graph.downloads.enqueue(listOf(song))
        waitFor("download finished") { graph.downloads.states.value[song.cloudId] == DownloadState.Done }
        waitFor("song marked downloaded") { graph.musicRepository.songsById[song.id]?.source == SongSource.DOWNLOADED }
        val local = graph.musicRepository.songsById.getValue(song.id)
        assertTrue(File(local.uri).isFile && File(local.uri).length() == song.sizeBytes, "file ${local.uri}")
        assertEquals(song.sizeBytes, graph.downloads.storageUsed.value)
        assertTrue(File(local.uri).canonicalPath.startsWith(dir.canonicalPath), "saved in the app's own folder")

        // "Airplane mode": only the download is listed, and it plays from the file.
        offline = true
        runBlocking { cloud.refresh() }
        assertIs<CloudStatus.Offline>(cloud.status.value)
        waitFor("only downloads listed offline") { graph.musicRepository.songs.value!!.map { it.id } == listOf(song.id) }
        player.setQueue(listOf(graph.musicRepository.songsById.getValue(song.id)), 0, shuffle = false)
        waitFor("offline playback") { player.state.value.isPlaying && player.currentPositionMs() > 1_000 }
        player.pause()
        assertTrue(errors.isEmpty(), "errors: $errors")

        // Back online, a second song: cancel it mid-queue, then delete the first download.
        offline = false
        runBlocking { cloud.refresh() }
        waitFor("online again") { graph.musicRepository.songs.value!!.size == songs.size }
        val other = graph.musicRepository.songs.value!!.first { it.source == SongSource.CLOUD }
        graph.downloads.enqueue(listOf(other))
        graph.downloads.cancel(other.cloudId!!)
        graph.downloads.delete(song.cloudId!!)
        waitFor("download deleted") { graph.downloads.rows.value.none { it.cloudId == song.cloudId } && !File(local.uri).exists() }
        waitFor("back to streaming") { graph.musicRepository.songsById[song.id]?.source == SongSource.CLOUD }
        // Whether the cancel won the race or not, the queue ends up consistent.
        runBlocking { assertEquals(DownloadsRepository.Outcome.FINISHED, graph.downloads.processQueue()) }
        player.release()
        server.stop()
        dir.deleteRecursively()
    }
}
