package com.novanity.musicserver

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** One song as the apps read it from `/library` (the same fields library.json had in the cloud). */
@Serializable
data class LibrarySong(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val album: String = "",
    val track: Int = 0,
    val disc: Int = 1,
    val durationMs: Long = 0,
    val size: Long = 0,
    val mime: String = "",
    val ext: String = "",
    val coverId: String? = null,
    val addedAt: Long = 0,
    val path: String = "",
    val year: Int = 0,
    /** Names corrected by hand in the old cloud library: they win over the file's tags. */
    val edited: Boolean = false,
)

@Serializable
data class LibraryFile(val version: Int = 1, val songs: List<LibrarySong> = emptyList(), val removed: List<String> = emptyList())

/** What's read from one file: its tags, length and cover. */
data class FileTags(
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val album: String = "",
    val track: Int = 0,
    val disc: Int = 0,
    val year: Int = 0,
    val durationMs: Long = 0,
    /** The embedded picture as stored in the file (JPEG or PNG), if any. */
    val picture: ByteArray? = null,
)

/**
 * A folder of music turned into the library the apps expect. Each song's id is the start of the
 * SHA-256 of its file, exactly as the old cloud uploader made them, so likes, playlists and
 * downloads keep pointing at the same songs. Hashing and tag reading are cached by path, size and
 * modified time, so a rescan only reads new or changed files.
 *
 * Track numbers: the first time an album turns up, its songs keep the order of their tags. From
 * then on, a song added to that album becomes track 1 and every song already there moves down
 * one. Every album is numbered 1, 2, 3... with no number used twice. The order is kept in the
 * index, so it survives restarts.
 *
 * Years: an album's year found on the web ([AlbumYears]) is used for all its songs; otherwise the
 * oldest year in its songs' tags is.
 *
 * A `vanity-library.json` (or `.vanity-library.json`) in the folder (the old cloud library.json) keeps the old "added" dates,
 * names fixed by hand and songs taken out on purpose.
 */
class FolderLibrary(
    private val indexFile: File,
    private val coversDir: File,
    private val readTags: (File) -> FileTags,
    private val now: () -> Long = System::currentTimeMillis,
    /** The album's year found on the web (by artist and album name), which wins over the tags. */
    private val albumYear: (artist: String, album: String) -> Int? = { _, _ -> null },
) {
    @Serializable
    private data class Cached(val stamp: String, val song: LibrarySong)

    @Serializable
    private data class Index(
        val files: Map<String, Cached> = emptyMap(),
        val added: Map<String, Long> = emptyMap(),
        /** Each album's songs (by id) in track order, first to last. */
        val albums: Map<String, List<String>> = emptyMap(),
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private var index: Index = runCatching { json.decodeFromString(Index.serializer(), indexFile.readText()) }.getOrDefault(Index())

    @Volatile var songs: List<LibrarySong> = emptyList()
        private set
    @Volatile var removed: List<String> = emptyList()
        private set
    @Volatile var root: File? = null
        private set
    /** Changes whenever the song list does. */
    @Volatile var version: String = ""
        private set
    /** The library as JSON, ready to send. */
    @Volatile var body: ByteArray = """{"version":1,"songs":[]}""".toByteArray()
        private set
    private var files: Map<String, File> = emptyMap()

    fun fileFor(id: String): File? = files[id]

    /** Each album's artist and name, as looked up on the web. */
    fun albumNames(): List<Pair<String, String>> = songs.groupBy(::albumKey).values.map(::lookupName)
    fun coverFile(id: String): File? = File(coversDir, "$id.jpg").takeIf { ID.matches(id) && it.isFile }

    /** Reads the folder (blocking). [onProgress] gets (done, total) while new files are read. */
    @Synchronized
    fun scan(folder: File, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int {
        val audio = folder.walkTopDown()
            .onEnter { it == folder || !it.name.startsWith(".") }
            .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in AUDIO }
            .sortedBy { it.path }
            .toList()
        val seed = SEED_NAMES.map { File(folder, it) }.firstOrNull { it.isFile }
            ?.let { runCatching { json.decodeFromString(LibraryFile.serializer(), it.readText()) }.getOrNull() }
        val seedById = seed?.songs?.associateBy { it.id }.orEmpty()
        val removedIds = seed?.removed?.toSet().orEmpty()

        val cached = index.files
        val fresh = HashMap<String, Cached>()
        val added = HashMap(index.added)
        val found = ArrayList<Pair<LibrarySong, File>>()
        var read = 0
        val toRead = audio.count { f -> cached[f.path]?.stamp != stampOf(f) }
        for (file in audio) {
            val stamp = stampOf(file)
            val rel = file.relativeTo(folder).invariantSeparatorsPath
            val song = cached[file.path]?.takeIf { it.stamp == stamp && (it.song.coverId == null || coverFile(it.song.coverId) != null) }?.song
                ?: runCatching { readSong(file) }.getOrNull()?.also { onProgress(++read, toRead) }
                ?: continue
            fresh[file.path] = Cached(stamp, song)
            if (song.id in removedIds) continue
            val firstSeen = seedById[song.id]?.addedAt?.takeIf { it > 0 } ?: added[song.id] ?: now()
            added[song.id] = firstSeen
            var s = song.copy(path = rel, addedAt = firstSeen)
            seedById[song.id]?.let { old ->
                if (old.year > 0) s = s.copy(year = old.year)
                if (old.edited) s = s.copy(title = old.title, artist = old.artist, albumArtist = old.albumArtist, album = old.album, track = old.track, disc = old.disc, edited = true)
            }
            found += s to file
        }
        // The same file twice is one song.
        val unique = found.distinctBy { it.first.id }
        // A file that changed (new tags) gets a new id: it keeps its place in the album by its path.
        val renamed = HashMap<String, String>()
        for ((path, now) in fresh) {
            val before = cached[path]?.song?.id ?: continue
            if (before != now.song.id) renamed[before] = now.song.id
        }
        val (numbered, albumOrder) = number(unique.map { it.first }, index.albums, renamed)
        val dated = numbered.groupBy(::albumKey).values.flatMap { group ->
            val (artist, album) = lookupName(group)
            // The year found on the web, else the oldest year in the songs' tags.
            val year = albumYear(artist, album)?.takeIf { it > 0 } ?: group.map { it.year }.filter { it > 0 }.minOrNull()
            if (year != null) group.map { it.copy(year = year) } else group
        }
        val filed = dated
            .sortedWith(compareBy<LibrarySong>({ (it.albumArtist.ifBlank { it.artist }).lowercase() }, { it.album.lowercase() }, { it.track }, { it.title.lowercase() }))
        index = Index(fresh, added, albumOrder)
        runCatching {
            indexFile.parentFile?.mkdirs()
            val tmp = File(indexFile.path + ".tmp")
            tmp.writeText(json.encodeToString(Index.serializer(), index))
            if (!tmp.renameTo(indexFile)) { indexFile.delete(); tmp.renameTo(indexFile) }
        }
        files = unique.associate { it.first.id to it.second }
        songs = filed
        removed = removedIds.toList()
        root = folder
        val out = json.encodeToString(LibraryFile.serializer(), LibraryFile(songs = filed.map { it.copy(edited = false) }, removed = removed))
        body = out.toByteArray()
        version = sha256(body).take(24)
        return filed.size
    }

    private fun readSong(file: File): LibrarySong {
        val id = sha256(file).take(32)
        val tags = readTags(file)
        val coverId = (tags.picture ?: folderCover(file.parentFile))?.let(::saveCover)
        val ext = file.extension.lowercase()
        return LibrarySong(
            id = id,
            title = tags.title.trim().ifBlank { file.nameWithoutExtension },
            artist = tags.artist.trim().ifBlank { tags.albumArtist.trim() }.ifBlank { "Unknown artist" },
            albumArtist = tags.albumArtist.trim(),
            album = tags.album.trim().ifBlank { "Unknown album" },
            track = tags.track,
            disc = tags.disc.takeIf { it > 0 } ?: 1,
            durationMs = tags.durationMs,
            size = file.length(),
            mime = AUDIO.getValue(ext),
            ext = ext,
            coverId = coverId,
            year = tags.year,
        )
    }

    /** cover.jpg, folder.png and friends next to the song. */
    private fun folderCover(dir: File?): ByteArray? {
        val names = dir?.list()?.associateBy { it.lowercase() } ?: return null
        for (n in COVER_NAMES) for (e in listOf("jpg", "jpeg", "png")) {
            names["$n.$e"]?.let { return runCatching { File(dir, it).readBytes() }.getOrNull() }
        }
        return null
    }

    /** Stores a cover as a JPEG of at most 800 px and returns its id. */
    private fun saveCover(bytes: ByteArray): String? {
        val jpeg = runCatching { shrink(bytes) }.getOrNull() ?: return null
        val id = sha256(jpeg).take(32)
        val file = File(coversDir, "$id.jpg")
        if (!file.isFile) {
            coversDir.mkdirs()
            file.writeBytes(jpeg)
        }
        return id
    }

    companion object {
        const val SEED_NAME = ".vanity-library.json"
        /** The old cloud library, with or without the dot. */
        val SEED_NAMES = listOf(SEED_NAME, "vanity-library.json")
        val AUDIO = mapOf(
            "mp3" to "audio/mpeg", "flac" to "audio/flac", "m4a" to "audio/mp4", "aac" to "audio/aac",
            "ogg" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/wav",
        )
        private val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart")
        val ID = Regex("^[a-f0-9]{16,64}$")

        private fun stampOf(f: File) = "${f.length()}:${f.lastModified()}"

        /** The artist and name to look an album up by: its album artist, else its most common artist. */
        fun lookupName(group: List<LibrarySong>): Pair<String, String> {
            val artist = group.firstOrNull { it.albumArtist.isNotBlank() }?.albumArtist
                ?: group.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
            return artist to group.first().album
        }

        /** One album, the way the app groups it: by album artist, else by folder, else by artist. */
        fun albumKey(s: LibrarySong): String =
            "${(s.albumArtist.trim().ifBlank { s.path.substringBeforeLast('/', "") }.ifBlank { s.artist }).lowercase()}|${s.album.lowercase()}"

        /**
         * Numbers every album 1, 2, 3... (disc 1), never using a number twice, and returns the songs
         * with the order to keep for next time. An album seen before keeps its order ([before], with
         * [renamed] mapping old ids to new ones) and its new songs go on top, newest first. An album
         * seen for the first time follows its tags.
         */
        fun number(
            songs: List<LibrarySong>,
            before: Map<String, List<String>>,
            renamed: Map<String, String> = emptyMap(),
        ): Pair<List<LibrarySong>, Map<String, List<String>>> {
            val byTags = compareBy<LibrarySong>({ it.disc }, { if (it.track > 0) it.track else Int.MAX_VALUE }, { it.title.lowercase() }, { it.path })
            val order = HashMap<String, List<String>>()
            val out = ArrayList<LibrarySong>(songs.size)
            for ((key, group) in songs.groupBy(::albumKey)) {
                val byId = group.associateBy { it.id }
                val known = before[key]
                val ids = if (known == null) {
                    group.sortedWith(byTags).map { it.id }
                } else {
                    val kept = known.map { renamed[it] ?: it }.filter { it in byId }.distinct()
                    val keptSet = kept.toHashSet()
                    val added = group.filter { it.id !in keptSet }
                        .sortedWith(compareByDescending<LibrarySong> { it.addedAt }.then(byTags))
                        .map { it.id }
                    added + kept
                }
                order[key] = ids
                ids.forEachIndexed { i, id -> out += byId.getValue(id).copy(track = i + 1, disc = 1) }
            }
            return out to order
        }

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1 shl 16).use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().toHex()
        }

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

        /** A picture as a JPEG no bigger than 800 px. Pictures ImageIO can't read are kept as they are. */
        fun shrink(bytes: ByteArray): ByteArray {
            val source = javax.imageio.ImageIO.read(bytes.inputStream()) ?: return bytes
            val scale = minOf(1.0, 800.0 / maxOf(source.width, source.height))
            val w = maxOf(1, (source.width * scale).toInt())
            val h = maxOf(1, (source.height * scale).toInt())
            val out = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
            val g = out.createGraphics()
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.drawImage(source, 0, 0, w, h, java.awt.Color.BLACK, null)
            g.dispose()
            return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(out, "jpg", it) }.toByteArray()
        }
    }
}
