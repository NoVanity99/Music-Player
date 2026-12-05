package com.novanity.musicplayer.data

/**
 * No two songs on the same disc of an album share a track number. When they do (tags copied from
 * another file, two versions of a song, a badly tagged download), the first of them by title keeps
 * the number and each of the others gets the next number after it that nobody on that disc uses.
 * Songs on different discs may share numbers. Songs with no number (0) are left as they are.
 *
 * The cloud uploader (cloud/scripts/upload.mjs, uniqueTrackNumbers) applies the same rule to the
 * cloud library, so both agree.
 */
fun withUniqueTrackNumbers(songs: List<Song>): List<Song> {
    val renumbered = HashMap<Long, Int>()
    val firstByTitle = compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id }
    for (onDisc in songs.groupBy { it.albumId to it.disc }.values) {
        val numbered = onDisc.filter { it.track > 0 }
        if (numbered.size < 2) continue
        val taken = HashSet<Int>()
        val clashes = ArrayList<Song>()
        for ((_, same) in numbered.groupBy { it.track }.toSortedMap()) {
            val ordered = same.sortedWith(firstByTitle)
            taken += ordered.first().track
            clashes += ordered.drop(1)
        }
        if (clashes.isEmpty()) continue
        for (song in clashes.sortedWith(compareBy<Song> { it.track }.then(firstByTitle))) {
            var next = song.track + 1
            while (next in taken) next++
            taken += next
            renumbered[song.id] = next
        }
    }
    if (renumbered.isEmpty()) return songs
    return songs.map { s -> renumbered[s.id]?.let { s.copy(track = it) } ?: s }
}
