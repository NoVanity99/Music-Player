package com.novanity.musicplayer.desktop.server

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
    val albumType: String = "",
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
 * Artist pages have three rows: an album with 1 song is a Single, 2-6 songs an EP, 7 or more an
 * Album. A folder named "Albums", "EPs" or "Singles" (at any level) files its music in that row.
 *
 * A `vanity-library.json` (or `.vanity-library.json`) in the folder (the old cloud library.json) keeps the old "added" dates,
 * names fixed by hand, album order, rows chosen by hand and songs taken out on purpose.
 */
class FolderLibrary(
    private val indexFile: File,
    private val coversDir: File,
    private val readTags: (File) -> FileTags,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    private data class Cached(val stamp: String, val song: LibrarySong)

    @Serializable
    private data class Index(val files: Map<String, Cached> = emptyMap(), val added: Map<String, Long> = emptyMap())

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
        val seedHandFiled = seed?.let { handFiled(it.songs) }.orEmpty()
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
            var s = song.copy(path = rel, addedAt = firstSeen, albumType = rowFolder(rel) ?: seedHandFiled[song.id].orEmpty())
            seedById[song.id]?.let { old ->
                if (old.year > 0) s = s.copy(year = old.year)
                if (old.edited) s = s.copy(title = old.title, artist = old.artist, albumArtist = old.albumArtist, album = old.album, track = old.track, disc = old.disc, edited = true)
            }
            found += s to file
        }
        // The same file twice is one song.
        val unique = found.distinctBy { it.first.id }
        val filed = fileBySize(unique.map { it.first })
            .sortedWith(compareBy<LibrarySong>({ (it.albumArtist.ifBlank { it.artist }).lowercase() }, { it.album.lowercase() }, { it.disc }, { it.track }, { it.title.lowercase() }))
        index = Index(fresh, added)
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

        /** Which row a folder name asks for ("Albums", "EPs", "Singles" at any level), or null. */
        fun rowFolder(rel: String): String? {
            for (part in rel.split('/').dropLast(1)) {
                val p = part.trim()
                when {
                    Regex("^(released|released albums?|albums?|studio albums?)$", RegexOption.IGNORE_CASE).matches(p) -> return "released"
                    Regex("^(eps?|e\\.p\\.s?)$", RegexOption.IGNORE_CASE).matches(p) -> return "ep"
                    Regex("^singles?$", RegexOption.IGNORE_CASE).matches(p) -> return "single"
                }
            }
            return null
        }

        /** The row for an album nobody filed by hand: 1 song a single, 2-6 an EP, 7 or more an album. */
        fun sizeType(count: Int) = when {
            count <= 1 -> "single"
            count <= 6 -> "ep"
            else -> "released"
        }

        /** One album, the way the app groups it: by album artist, else by folder, else by artist. */
        fun albumKey(s: LibrarySong): String =
            "${(s.albumArtist.trim().ifBlank { s.path.substringBeforeLast('/', "") }.ifBlank { s.artist }).lowercase()}|${s.album.lowercase()}"

        /** Every album gets its row by size, unless one of its songs was filed by hand (albumType set). */
        fun fileBySize(songs: List<LibrarySong>): List<LibrarySong> =
            songs.groupBy(::albumKey).values.flatMap { group ->
                val type = group.firstOrNull { it.albumType.isNotBlank() }?.albumType ?: sizeType(group.size)
                group.map { it.copy(albumType = type) }
            }

        /** Songs of the old cloud library whose row differs from what their size gives: filed by hand. */
        fun handFiled(old: List<LibrarySong>): Map<String, String> =
            old.groupBy(::albumKey).values.flatMap { group ->
                val bySize = sizeType(group.size)
                group.filter { it.albumType.isNotBlank() && it.albumType != bySize }.map { it.id to it.albumType }
            }.toMap()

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
