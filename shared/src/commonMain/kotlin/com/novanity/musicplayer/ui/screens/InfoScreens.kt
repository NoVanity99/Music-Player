package com.novanity.musicplayer.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novanity.musicplayer.data.Album
import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.data.SongSource
import com.novanity.musicplayer.data.sortYear
import com.novanity.musicplayer.ui.Destination
import com.novanity.musicplayer.ui.SongActions
import com.novanity.musicplayer.ui.components.AlbumArt
import com.novanity.musicplayer.ui.components.AlbumCard
import com.novanity.musicplayer.ui.components.ArtistLinks
import com.novanity.musicplayer.ui.components.SectionHeader
import com.novanity.musicplayer.ui.components.SongRow
import com.novanity.musicplayer.ui.components.formatDuration
import com.novanity.musicplayer.ui.components.formatTotal
import com.novanity.musicplayer.ui.components.rememberArtColor
import com.novanity.musicplayer.ui.components.songCount
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

// ---------- Small building blocks ----------

/** One fact on an info card: a label, its value, and what tapping the value opens (if anything). */
internal class Fact(val label: String, val value: String, val onClick: (() -> Unit)? = null)

/** A rounded card of facts, two columns side by side on wide windows. */
@Composable
internal fun InfoCard(title: String, facts: List<Fact>, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val columns = if (maxWidth >= 600.dp) 2 else 1
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            facts.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    row.forEach { fact -> FactLine(fact, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun FactLine(fact: Fact, modifier: Modifier) {
    Row(modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            fact.label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(112.dp),
        )
        Text(
            fact.value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (fact.onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).then(if (fact.onClick != null) Modifier.clickable(onClick = fact.onClick) else Modifier),
        )
    }
}

/** A row of album covers under a heading, e.g. "More by <artist>". */
@Composable
internal fun AlbumRow(title: String, albums: List<Album>, actions: SongActions) {
    if (albums.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        SectionHeader(title)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(albums, key = { it.id }) { album ->
                AlbumCard(
                    album,
                    onClick = { actions.library.open(Destination.AlbumDetail(album.id)) },
                    onPlay = { actions.play(album.songs, 0, album.title) },
                    subtitle = if (album.year > 0) "${album.year}" else album.artist,
                )
            }
        }
    }
}

/** "12 Mar 2025". */
internal fun formatDay(epochMillis: Long): String {
    val d = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault())
    val month = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")[d.month.ordinal]
    return "${d.day} $month ${d.year}"
}

/** "Today", "Yesterday", "5 days ago", or the date for anything older than a month. */
internal fun formatWhen(epochMillis: Long, now: Long = Clock.System.now().toEpochMilliseconds()): String {
    val days = ((now - epochMillis) / 86_400_000L).toInt()
    return when {
        days <= 0 -> "Today"
        days == 1 -> "Yesterday"
        days < 30 -> "$days days ago"
        else -> formatDay(epochMillis)
    }
}

internal fun formatPlays(n: Int) = when (n) {
    0 -> "Not played yet"
    1 -> "Once"
    else -> "$n times"
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "${(bytes / 100_000_000) / 10.0} GB"
    bytes >= 1_000_000 -> "${(bytes / 100_000) / 10.0} MB"
    else -> "${bytes / 1000} KB"
}

/** Where the songs are: on this device, downloaded, or streamed from Vanity Music Server. */
internal fun whereText(songs: List<Song>): String {
    val local = songs.count { it.source == SongSource.LOCAL }
    val downloaded = songs.count { it.source == SongSource.DOWNLOADED }
    val cloud = songs.count { it.source == SongSource.CLOUD }
    return when {
        songs.size == 1 -> when (songs[0].source) {
            SongSource.LOCAL -> "On this device"
            SongSource.DOWNLOADED -> "Downloaded"
            SongSource.CLOUD -> "Streams from your music server"
        }
        local == songs.size -> "On this device"
        downloaded == songs.size -> "All downloaded"
        cloud == songs.size -> "Streams from your music server"
        else -> "${downloaded + local} of ${songs.size} on this device"
    }
}

// ---------- Album page: About this album + More by ----------

/** The facts card and "More by <artist>" at the foot of an album page. */
internal fun LazyListScope.albumAboutItems(album: Album, actions: SongActions) {
    item(key = "album-about") {
        val vm = actions.library
        val plays by vm.playCounts.collectAsStateWithLifecycle()
        val lastPlayed by vm.lastPlayed.collectAsStateWithLifecycle()
        val facts = remember(album, plays, lastPlayed) {
            val total = album.songs.sumOf { plays[it.id] ?: 0 }
            val last = album.songs.maxOfOrNull { lastPlayed[it.id] ?: 0L } ?: 0L
            val top = album.songs.maxByOrNull { plays[it.id] ?: 0 }?.takeIf { (plays[it.id] ?: 0) > 0 }
            buildList {
                add(Fact("Released", if (album.year > 0) "${album.year}" else "Unknown"))
                add(Fact("Length", "${songCount(album.songs.size)}, ${formatTotal(album.songs.sumOf { it.durationMs })}"))
                if (album.dateAdded > 0) add(Fact("Added", formatDay(album.dateAdded * 1000)))
                add(Fact("Where", whereText(album.songs)))
                add(Fact("Your plays", formatPlays(total)))
                if (last > 0) add(Fact("Last played", formatWhen(last)))
                if (top != null) add(Fact("Your favourite", top.title) { vm.open(Destination.SongDetail(top.id)) })
            }
        }
        InfoCard("About this album", facts, Modifier.padding(top = 16.dp))
    }
    if (album.artist != "Various artists") {
        item(key = "album-more-by") {
            val lib by actions.library.grouped.collectAsStateWithLifecycle()
            val more = remember(lib, album) {
                lib?.albums.orEmpty()
                    .filter { it.id != album.id && it.artist == album.artist }
                    .sortedWith(compareByDescending<Album> { it.sortYear() }.thenByDescending { it.dateAdded })
            }
            AlbumRow("More by ${album.artist}", more, actions)
        }
    }
}

// ---------- Artist page: Popular, Appears on, stats ----------

/** Your five most played songs by the artist, numbered like a chart. Nothing until you've played some. */
internal fun LazyListScope.popularItems(top: List<Song>, plays: Map<Long, Int>, likedIds: Set<Long>, actions: SongActions, source: String, fade: Modifier) {
    val five = top.take(5)
    if (five.isEmpty()) return
    item(key = "popular-header") { Box(fade) { SectionHeader("Popular with you") } }
    five.forEachIndexed { i, song ->
        item(key = "popular-${song.id}") {
            val liked = song.id in likedIds
            Box(fade) {
                SongRow(
                    song = song,
                    liked = liked,
                    trackNumber = i + 1,
                    subtitle = "${song.album} • ${formatPlays(plays[song.id] ?: 0).lowercase().let { if (it == "once") "played once" else "$it played".replace(" times played", " plays") }}",
                    onClick = { actions.play(five, i, "Popular • $source") },
                    menu = actions.songMenu(song, liked),
                )
            }
        }
    }
}

// ---------- Song info page ----------

@Composable
internal fun SongInfoScreen(songId: Long, actions: SongActions, contentPadding: PaddingValues) {
    val vm = actions.library
    val lib by vm.grouped.collectAsStateWithLifecycle()
    val likedIds by vm.likedIds.collectAsStateWithLifecycle()
    val plays by vm.playCounts.collectAsStateWithLifecycle()
    val lastPlayed by vm.lastPlayed.collectAsStateWithLifecycle()
    val song = remember(lib, songId) { lib?.songs?.firstOrNull { it.id == songId } }
        ?: return Missing(contentPadding, lib == null, { vm.back() })
    val album = lib?.albumsById?.get(song.albumId)
    val tint by rememberArtColor(song, MaterialTheme.colorScheme.surfaceContainerHigh)
    val liked = song.id in likedIds
    val menu = actions.songMenu(song, liked).filter { it.label != "Song info" }

    CollectionScaffold(song.title, tint, { vm.back() }, menu, contentPadding) {
        item {
            Hero(
                tint = tint,
                art = { m -> AlbumArt(song, m, shape = RoundedCornerShape(10.dp), large = true) },
                title = song.title,
                subtitle = song.artist,
                meta = listOfNotNull("Song", song.year.takeIf { it > 0 }?.toString(), formatDuration(song.durationMs).takeIf { song.durationMs > 0 }).joinToString(" • "),
                subtitleContent = { align: TextAlign ->
                    ArtistLinks(song.artist, vm, MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, textAlign = align)
                },
                titleAction = {
                    IconButton(onClick = { actions.toggleLike(song, liked) }) {
                        Icon(
                            if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (liked) "Remove from Liked Songs" else "Like",
                            tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
            )
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { actions.play(listOf(song), 0, song.title) }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(vertical = 14.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Play", style = MaterialTheme.typography.titleSmall)
                }
                FilledTonalButton(
                    onClick = { actions.startRadio(song) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Radio, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Start radio", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
        item(key = "song-details") {
            val facts = remember(song, album) {
                val location = song.filePath.ifEmpty { song.uri }
                val format = location.substringAfterLast('/').substringAfterLast('.', "").takeIf { it.length in 2..5 }?.uppercase()
                buildList {
                    add(Fact("Album", song.album) { vm.open(Destination.AlbumDetail(song.albumId)) })
                    if (song.track > 0) add(Fact("Track", if (album != null) "${song.track} of ${album.songs.size}" else "${song.track}"))
                    if (song.disc > 1) add(Fact("Disc", "${song.disc}"))
                    if (song.durationMs > 0) add(Fact("Length", formatDuration(song.durationMs)))
                    val year = song.year.takeIf { it > 0 } ?: album?.year?.takeIf { it > 0 }
                    if (year != null) add(Fact("Year", "$year"))
                    if (format != null) add(Fact("Format", format))
                    if (song.sizeBytes > 0) add(Fact("Size", formatSize(song.sizeBytes)))
                    add(Fact("Where", whereText(listOf(song))))
                    if (song.dateAdded > 0) add(Fact("Added", formatDay(song.dateAdded * 1000)))
                }
            }
            InfoCard("Details", facts)
        }
        item(key = "song-yours") {
            val facts = remember(song, album, plays, lastPlayed, liked) {
                val count = plays[song.id] ?: 0
                buildList {
                    add(Fact("Plays", formatPlays(count)))
                    lastPlayed[song.id]?.let { add(Fact("Last played", formatWhen(it))) }
                    add(Fact("Liked", if (liked) "Yes" else "No"))
                    if (album != null && count > 0 && album.songs.size > 1) {
                        val place = album.songs.sortedByDescending { plays[it.id] ?: 0 }.indexOfFirst { it.id == song.id } + 1
                        add(Fact("On the album", if (place == 1) "Your most played" else "Your #$place most played"))
                    }
                }
            }
            InfoCard("Your listening", facts)
        }
        val others = album?.songs.orEmpty().filter { it.id != song.id }
        if (others.isNotEmpty()) {
            item(key = "song-album-header") { SectionHeader("More from ${song.album}", Modifier.padding(top = 12.dp)) }
            others.forEachIndexed { i, other ->
                item(key = "song-album-${other.id}") {
                    val otherLiked = other.id in likedIds
                    SongRow(
                        song = other,
                        liked = otherLiked,
                        trackNumber = other.track.takeIf { it > 0 },
                        subtitle = other.artist,
                        onClick = { actions.play(others, i, song.album) },
                        menu = actions.songMenu(other, otherLiked),
                    )
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
