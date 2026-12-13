package com.novanity.musicserver

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.net.URLEncoder

/**
 * The year each album came out, looked up on the web by artist and album name: MusicBrainz first
 * (the original release), then Deezer. What's found is saved in [cacheFile] and never looked up
 * again; an album that isn't found is tried again after a month. Until then (or when nothing is
 * found) the album keeps the year in its files' tags.
 */
class AlbumYears(
    private val cacheFile: File,
    /** Fetches a URL and returns its body, or null on any failure. */
    private val fetch: (String) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    @Serializable
    private data class Entry(val year: Int = 0, val checkedAt: Long = 0)

    private val json = Json { ignoreUnknownKeys = true }
    private val entries: MutableMap<String, Entry> = runCatching {
        json.decodeFromString<Map<String, Entry>>(cacheFile.readText()).toMutableMap()
    }.getOrDefault(HashMap())

    /** The year found on the web for this album, or null. */
    @Synchronized
    fun yearOf(artist: String, album: String): Int? = entries[key(artist, album)]?.year?.takeIf { it > 0 }

    /**
     * Looks up albums not checked yet (at most [limit] per call, about one request a second, as
     * MusicBrainz asks). Returns true when a new year was found.
     */
    fun lookUp(albums: Collection<Pair<String, String>>, limit: Int = 40): Boolean {
        val due = synchronized(this) {
            albums.filter { (artist, album) ->
                val e = entries[key(artist, album)]
                worthLookingUp(artist, album) && (e == null || (e.year == 0 && now() - e.checkedAt > RETRY_MS))
            }.distinctBy { key(it.first, it.second) }.take(limit)
        }
        if (due.isEmpty()) return false
        var found = false
        for ((artist, album) in due) {
            val year = try {
                musicBrainz(artist, album) ?: deezer(artist, album) ?: 0
            } catch (_: Unavailable) {
                // A database is busy or can't be reached: leave the rest unchecked and try next time,
                // rather than settle for a wrong answer or none.
                break
            }
            synchronized(this) { entries[key(artist, album)] = Entry(year, now()) }
            if (year > 0) found = true
        }
        save()
        return found
    }

    /** A database didn't answer (busy, rate-limited or offline). */
    private class Unavailable : Exception()

    /** Fetches [url], trying once more after a pause; throws [Unavailable] if there's still no answer. */
    private fun ask(url: String, wait: Long): String {
        pause(wait)
        fetch(url)?.let { return it }
        pause(5_000)
        return fetch(url) ?: throw Unavailable()
    }

    /**
     * The album's full name first, so "1989 (Taylor's Version)" finds the re-recording; then, if that
     * finds nothing, the name without "(Deluxe)" and the like, so a deluxe copy gets the original's year.
     */
    private fun <T> byName(album: String, search: (String) -> List<T>, title: (T) -> String, year: (T) -> Int?): Int? {
        search(album).filter { full(title(it)) == full(album) }.mapNotNull(year).minOrNull()?.let { return it }
        val plain = searchTitle(album)
        val results = if (plain == album) search(album) else search(plain)
        return results.filter { sameTitle(title(it), album) }.mapNotNull(year).minOrNull()
    }

    private fun musicBrainz(artist: String, album: String): Int? {
        val cache = HashMap<String, List<JsonObject>>()
        return byName(
            album,
            search = { name ->
                cache.getOrPut(name) {
                    val query = "releasegroup:\"${lucene(name)}\" AND artist:\"${lucene(artist)}\""
                    val body = ask("https://musicbrainz.org/ws/2/release-group/?fmt=json&limit=10&query=${enc(query)}", 1_100)
                    val groups = runCatching { json.parseToJsonElement(body).jsonObject["release-groups"]?.jsonArray }.getOrNull() ?: throw Unavailable()
                    groups.mapNotNull { it as? JsonObject }.filter { g ->
                        (g["score"]?.jsonPrimitive?.intOrNull ?: 0) >= 80 &&
                            (g["artist-credit"] as? JsonArray).orEmpty().any { sameArtist((it as? JsonObject)?.str("name").orEmpty(), artist) }
                    }
                }
            },
            title = { it.str("title") },
            year = { yearIn(it.str("first-release-date")) },
        )
    }

    private fun deezer(artist: String, album: String): Int? {
        val cache = HashMap<String, List<JsonObject>>()
        val chosen = HashMap<Int, Int?>()
        return byName(
            album,
            search = { name ->
                cache.getOrPut(name) {
                    val body = ask("https://api.deezer.com/search/album?limit=10&q=${enc("artist:\"$artist\" album:\"$name\"")}", 300)
                    val data = runCatching { json.parseToJsonElement(body).jsonObject["data"] as? JsonArray }.getOrNull() ?: throw Unavailable()
                    data.mapNotNull { it as? JsonObject }.filter { sameArtist((it["artist"] as? JsonObject)?.str("name").orEmpty(), artist) }.take(3)
                }
            },
            title = { it.str("title") },
            // The search doesn't give dates: ask for the album (only for ones whose name matches).
            year = { hit ->
                val id = hit["id"]?.jsonPrimitive?.intOrNull ?: return@byName null
                chosen.getOrPut(id) {
                    val body = ask("https://api.deezer.com/album/$id", 300)
                    runCatching { json.parseToJsonElement(body).jsonObject.str("release_date") }.getOrNull()?.let(::yearIn)
                }
            },
        )
    }

    @Synchronized
    private fun save() {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.path + ".tmp")
            tmp.writeText(json.encodeToString(kotlinx.serialization.builtins.MapSerializer(String.serializer(), Entry.serializer()), entries))
            if (!tmp.renameTo(cacheFile)) { cacheFile.delete(); tmp.renameTo(cacheFile) }
        }
    }

    companion object {
        private const val RETRY_MS = 30L * 24 * 60 * 60 * 1000

        fun key(artist: String, album: String) = "${full(artist)}|${full(album)}"

        private fun worthLookingUp(artist: String, album: String) =
            norm(album).isNotBlank() && norm(artist).isNotBlank() && !album.equals("Unknown album", true) && !artist.equals("Unknown artist", true)

        /** Lower case, without "(Deluxe Edition)", "[Remastered]", "- 2011 Remaster", punctuation or "the". */
        fun norm(s: String): String = s.lowercase()
            .replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ")
            .replace(Regex("""\s+-\s+.*(remaster|edition|version|deluxe|anniversary|expanded).*$"""), " ")
            .replace("&", " and ")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .replace(Regex("""^the\s+"""), "")
            .trim()

        /** The name to search for: without "(Deluxe)", "[Remastered]" and the like, so the original turns up. */
        fun searchTitle(album: String): String = album
            .replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ")
            .replace(Regex("""\s+-\s+.*(remaster|edition|version|deluxe|anniversary|expanded).*$""", RegexOption.IGNORE_CASE), " ")
            .trim().ifBlank { album }

        /** Lower case without punctuation, but keeping "(Taylor's Version)" and the like. */
        fun full(s: String): String = s.lowercase().replace("&", " and ").replace(Regex("""[^\p{L}\p{N}]+"""), " ").replace(Regex("""^the\s+"""), "").trim()

        fun sameTitle(found: String, ours: String) = norm(found).isNotBlank() && norm(found) == norm(ours)

        /** "Drake" matches "Drake & Future" either way round; the credit just has to share the name. */
        fun sameArtist(found: String, ours: String): Boolean {
            val a = norm(found); val b = norm(ours)
            if (a.isBlank() || b.isBlank()) return false
            return a == b || " $b ".contains(" $a ") || " $a ".contains(" $b ")
        }

        fun yearIn(date: String): Int? = Regex("""^(\d{4})""").find(date)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1900..2100 }

        private fun JsonObject.str(name: String) = (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()
        private fun lucene(s: String) = s.replace(Regex("""["\\]"""), " ")
        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    }
}
