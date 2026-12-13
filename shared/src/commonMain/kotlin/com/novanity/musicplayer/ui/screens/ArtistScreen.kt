package com.novanity.musicplayer.ui.screens

import androidx.compose.material.icons.rounded.Download
import com.novanity.musicplayer.ui.components.SongCard
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.foundation.border
import com.novanity.musicplayer.ui.components.MenuAction
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.FilledIconButton
import com.novanity.musicplayer.ui.components.formatTotal
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novanity.musicplayer.data.Album
import com.novanity.musicplayer.data.ArtistBio
import com.novanity.musicplayer.data.ArtistLayout
import com.novanity.musicplayer.data.AlbumSort
import com.novanity.musicplayer.data.TrackSort
import com.novanity.musicplayer.data.sortAlbums
import com.novanity.musicplayer.data.sortTracks
import com.novanity.musicplayer.data.sortYear
import com.novanity.musicplayer.ui.components.SortButton
import com.novanity.musicplayer.ui.components.SongRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.rounded.LibraryMusic
import com.novanity.musicplayer.ui.components.AlbumCard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.automirrored.rounded.ViewList
import com.novanity.musicplayer.data.Song
import com.novanity.musicplayer.ui.Destination
import com.novanity.musicplayer.ui.SongActions
import com.novanity.musicplayer.ui.components.AlbumArt
import com.novanity.musicplayer.ui.components.SectionHeader
import com.novanity.musicplayer.ui.components.rememberArtColor
import com.novanity.musicplayer.ui.components.songCount
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.graphics.graphicsLayer
import com.novanity.musicplayer.ui.components.ArtworkLoader
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.IconButton
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull


/**
 * An artist: banner, Play/Shuffle with the bio beside them, then their albums, newest at the top
 * and oldest at the bottom.
 */
@Composable
internal fun ArtistScreen(name: String, actions: SongActions, contentPadding: PaddingValues) {
    val vm = actions.library
    val lib by vm.grouped.collectAsStateWithLifecycle()
    val artist = lib?.artistsByName?.get(name) ?: return Missing(contentPadding, lib == null, { vm.back() })
    val everything = remember(artist) { artist.songs + artist.appearsOn }
    // Only their own releases: albums where they are the album artist. An album they merely
    // feature on (or share a song credit on) stays on its owner's page. Newest on the left.
    val albumSort by vm.albumSort.collectAsStateWithLifecycle()
    val albumSortDescending by vm.albumSortDescending.collectAsStateWithLifecycle()
    val trackSort by vm.trackSort.collectAsStateWithLifecycle()
    val trackSortDescending by vm.trackSortDescending.collectAsStateWithLifecycle()
    val newestFirst = remember(artist, lib) { lib?.let { artistAlbums(artist, it, vm) }.orEmpty() }
    val albums = remember(newestFirst, albumSort, albumSortDescending) { sortAlbums(newestFirst, albumSort, albumSortDescending) }
    val layout by vm.artistLayout.collectAsStateWithLifecycle()
    val biosOn by vm.artistBiosEnabled.collectAsStateWithLifecycle()
    // A bio that's already on the device is there from the first frame; a new one is looked up.
    val savedBio = remember(name, biosOn) { vm.cachedArtistBio(name) }
    val bio by produceState(savedBio, name, biosOn) { value = if (biosOn) vm.artistBio(name) ?: savedBio else null }
    // Your own plays of this artist, for the line under the name and the "Your top" button.
    val plays by vm.playCounts.collectAsStateWithLifecycle()
    val yourTop = remember(everything, plays) {
        everything.filter { (plays[it.id] ?: 0) > 0 }.sortedByDescending { plays[it.id] ?: 0 }.take(10)
    }
    // Where this artist stands among the artists you've played the most (1 to 10), or null.
    val rank = remember(lib, plays, name) {
        lib?.artists.orEmpty()
            .map { a -> a.name to (a.songs + a.appearsOn).sumOf { plays[it.id] ?: 0 } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase() })
            .take(10)
            .indexOfFirst { it.first == artist.name }
            .takeIf { it >= 0 }?.plus(1)
    }
    val yourPlays = remember(everything, plays) { everything.sumOf { plays[it.id] ?: 0 } }
    val lastPlayed by vm.lastPlayed.collectAsStateWithLifecycle()
    val likedIds by vm.likedIds.collectAsStateWithLifecycle()
    val appearsOn = remember(everything, newestFirst, lib) {
        val own = newestFirst.map { it.id }.toSet()
        everything.map { it.albumId }.distinct().filter { it !in own }.mapNotNull { lib?.albumsById?.get(it) }
            .sortedWith(compareByDescending<Album> { it.sortYear() }.thenByDescending { it.dateAdded })
    }

    // Load all the artwork on the page first, then show the page in one go (rather than cover by
    // cover). Covers are already on the device, so this takes a moment at most; it never waits long.
    val art = remember(artist, albums) {
        albums.map { it.songs.first() }.take(60)
    }
    var ready by remember(name) {
        mutableStateOf(
            ArtworkLoader.cached(artist.songs.first(), ArtworkLoader.LARGE) != null &&
                art.all { ArtworkLoader.cached(it, ArtworkLoader.SMALL) != null }
        )
    }
    LaunchedEffect(name) {
        if (!ready) {
            withTimeoutOrNull(350) {
                coroutineScope {
                    launch { ArtworkLoader.load(artist.songs.first(), ArtworkLoader.LARGE) }
                    art.forEach { launch { ArtworkLoader.load(it, ArtworkLoader.SMALL) } }
                }
            }
            ready = true
        }
    }
    val pageAlpha by animateFloatAsState(if (ready) 1f else 0f, tween(180), label = "artistPage")
    val fade = Modifier.graphicsLayer { alpha = pageAlpha }
    val tint by rememberArtColor(artist.songs.first(), MaterialTheme.colorScheme.surfaceContainerHigh)
    val background = MaterialTheme.colorScheme.background

    var choosingPictures by remember(name) { mutableStateOf(false) }
    if (choosingPictures) {
        com.novanity.musicplayer.ui.components.ArtistPicturesDialog(artist, albums) { choosingPictures = false }
    }
    val pictureMenu = if (vm.canChooseArtistPictures) listOf(MenuAction("Choose pictures", Icons.Rounded.Image) { choosingPictures = true }) else emptyList()

    CollectionScaffold(artist.name, tint, { vm.back() }, actions.collectionMenu(everything, pictureMenu), contentPadding) {
        item {
            // Full-bleed image with the name over a fade. A banner on wide windows.
            BoxWithConstraints(Modifier.fillMaxWidth().then(fade)) {
                Box(if (maxWidth >= 600.dp) Modifier.fillMaxWidth().height(360.dp) else Modifier.fillMaxWidth().aspectRatio(1.05f)) {
                    com.novanity.musicplayer.ui.components.ArtistPicture(artist, com.novanity.musicplayer.ui.components.SLOT_BANNER, Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), large = true)
                    // A wash of the cover's colour, then a fade into the page, so the name always reads.
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.18f), 0.35f to Color.Transparent, 0.72f to tint.copy(alpha = 0.35f), 1f to background)))
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 24.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Their profile picture, ringed so it stands out from the banner behind it.
                            com.novanity.musicplayer.ui.components.ArtistPicture(
                                artist, com.novanity.musicplayer.ui.components.SLOT_AVATAR,
                                Modifier.size(72.dp).border(2.dp, Color.White.copy(alpha = 0.85f), androidx.compose.foundation.shape.CircleShape),
                            )
                            Spacer(Modifier.width(14.dp))
                            Text(artist.name, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Spacer(Modifier.width(8.dp))
                            // Heart an artist to keep them in "Your artists" on Home.
                            val favorites by vm.favoriteArtists.collectAsStateWithLifecycle()
                            val hearted = artist.name in favorites
                            val pop by animateFloatAsState(if (hearted) 1.15f else 1f, label = "heart")
                            IconButton(onClick = { vm.setFavoriteArtist(artist.name, !hearted) }) {
                                Icon(
                                    if (hearted) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (hearted) "Remove from Your artists" else "Add to Your artists",
                                    tint = if (hearted) MaterialTheme.colorScheme.primary else Color.White,
                                    modifier = Modifier.size(30.dp).graphicsLayer { scaleX = pop; scaleY = pop },
                                )
                            }
                        }
                        val releases = albums.size
                        Text(
                            "${if (releases == 1) "1 album" else "$releases albums"} • ${songCount(everything.size)}" +
                                if (yourPlays > 0) " • played ${if (yourPlays == 1) "once" else "$yourPlays times"} by you" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item { Box(fade) { PlayAndAbout(everything, yourTop, rank, bio, actions, artist.name) } }
        popularItems(yourTop, plays, likedIds, actions, artist.name, fade)
        if (albums.isNotEmpty()) {
            // Every album, newest at the top.
            item(key = "albums-header") {
                Box(fade) { AlbumsHeader(albums.size, layout) { vm.setArtistLayout(it) } }
            }
            item(key = "albums-sort") {
                Box(fade) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SortButton("Albums", AlbumSort.entries, { it.label }, albumSort, albumSortDescending, { vm.chooseAlbumSort(it) })
                        if (layout == ArtistLayout.DISCOGRAPHY) {
                            SortButton("Songs", TrackSort.entries, { it.label }, trackSort, trackSortDescending, { vm.chooseTrackSort(it) })
                        }
                    }
                }
            }
            val order = AlbumOrder(
                latestId = newestFirst.firstOrNull()?.id,
                timeline = albumSort == AlbumSort.YEAR,
                trackSort = trackSort,
                trackSortDescending = trackSortDescending,
            )
            albumItems(albums, layout, artist.name, actions, fade, order)
        } else {
            // Someone who only appears on other artists' songs: say so instead of leaving a blank page.
            item(key = "no-releases") {
                Box(fade) {
                    Text(
                        "No releases of their own here yet. Play or Shuffle plays the songs they appear on.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
            }
        }
        // Other artists' albums they're on.
        if (appearsOn.isNotEmpty()) {
            item(key = "appears-on") { Box(fade) { AlbumRow("Appears on", appearsOn, actions) } }
        }
        item(key = "artist-stats") {
            Box(fade) {
                val facts = remember(artist, albums, everything, plays, lastPlayed, likedIds, rank) {
                    val last = everything.maxOfOrNull { lastPlayed[it.id] ?: 0L } ?: 0L
                    val first = everything.filter { it.dateAdded > 0 }.minOfOrNull { it.dateAdded } ?: 0L
                    val years = albums.map { it.year }.filter { it > 0 }
                    val liked = everything.count { it.id in likedIds }
                    buildList {
                        add(Fact("Albums", "${albums.size}"))
                        add(Fact("Songs", "${everything.size} \u2022 ${formatTotal(everything.sumOf { it.durationMs })}"))
                        if (years.isNotEmpty()) add(Fact("Years", if (years.min() == years.max()) "${years.min()}" else "${years.min()}\u2013${years.max()}"))
                        if (first > 0) add(Fact("First added", formatDay(first * 1000)))
                        add(Fact("Where", whereText(everything)))
                        add(Fact("Your plays", formatPlays(yourPlays)))
                        if (last > 0) add(Fact("Last played", formatWhen(last)))
                        if (liked > 0) add(Fact("Liked songs", "$liked"))
                        if (rank != null) add(Fact("Your ranking", "#$rank of your artists"))
                    }
                }
                InfoCard("${artist.name} in your library", facts, Modifier.padding(top = 16.dp))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** Play and Shuffle, with the artist's bio beside them on wide windows and below them on phones. */
@Composable
private fun PlayAndAbout(songs: List<Song>, yourTop: List<Song>, rank: Int?, bio: ArtistBio?, actions: SongActions, source: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 720.dp
        val side = if (maxWidth >= 600.dp) 32.dp else 24.dp
        val buttons: @Composable (Modifier) -> Unit = { m ->
            Button(
                onClick = { actions.play(songs, 0, source) },
                enabled = songs.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                modifier = m,
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Play", style = MaterialTheme.typography.titleSmall)
            }
            FilledTonalButton(
                onClick = { actions.shuffle(songs, source) },
                enabled = songs.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                modifier = m,
            ) {
                Icon(Icons.Rounded.Shuffle, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Shuffle", style = MaterialTheme.typography.titleSmall)
            }
        }
        // Your ten most played songs by this artist, shuffled. Greyed out until there are ten.
        val top: @Composable (Modifier) -> Unit = { m ->
            OutlinedButton(
                onClick = { actions.shuffle(yourTop, "Your top 10 $source") },
                enabled = yourTop.size >= 10,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(vertical = 14.dp, horizontal = 14.dp),
                modifier = m,
            ) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Your top 10 songs", style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
        val download: @Composable () -> Unit = {
            if (songs.any { it.source == com.novanity.musicplayer.data.SongSource.CLOUD }) {
                OutlinedButton(onClick = { actions.downloadAll(songs) }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(vertical = 14.dp, horizontal = 16.dp)) {
                    Icon(androidx.compose.material.icons.Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                }
            }
        }
        // "#3": this artist's place among your ten most played artists.
        val rankBadge: @Composable () -> Unit = {
            if (rank != null) RankRibbon(rank)
        }
        if (wide) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = side, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                buttons(Modifier.width(150.dp))
                top(Modifier)
                download()
                rankBadge()
                if (bio != null) {
                    Spacer(Modifier.width(12.dp))
                    About(bio, Modifier.weight(1f), collapsedLines = 3)
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier.weight(1f)) }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    top(Modifier.weight(1f))
                    rankBadge()
                }
                Spacer(Modifier.height(10.dp))
                download()
                if (bio != null) {
                    Spacer(Modifier.height(14.dp))
                    About(bio, Modifier.fillMaxWidth(), collapsedLines = 4)
                }
            }
        }
    }
}

/** The bio as plain text that sits on the page (no card): tap to read it all. */
@Composable
private fun About(bio: ArtistBio, modifier: Modifier, collapsedLines: Int) {
    var open by rememberSaveable(bio.sourceUrl) { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { open = !open }
            .animateContentSize(tween(220)),
    ) {
        Text(
            bio.text,
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
            maxLines = if (open) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)) { append(if (open) "Show less" else "Read more") }
                append("  •  Wikipedia")
            },
            style = MaterialTheme.typography.labelMedium,
            color = muted.copy(alpha = 0.8f),
            modifier = Modifier.padding(top = 4.dp).clickable(enabled = open) { runCatching { uriHandler.openUri(bio.sourceUrl) } },
        )
    }
}

/** An artist's own albums (and one-song releases they're credited on), newest first. */
private fun artistAlbums(artist: com.novanity.musicplayer.data.Artist, lib: com.novanity.musicplayer.ui.GroupedLibrary, vm: com.novanity.musicplayer.ui.LibraryViewModel): List<Album> =
    (artist.songs + artist.appearsOn).map { it.albumId }.distinct().mapNotNull { lib.albumsById[it] }
        // A one-song release is the exception: it shows for everyone credited on it.
        .filter { vm.ownsAlbum(artist.name, it) || it.songs.size == 1 }
        .sortedWith(compareByDescending<Album> { it.sortYear() }.thenByDescending { it.dateAdded }.thenBy { it.title.lowercase() })

/** What the album list needs besides the albums: which is newest, and how songs are sorted. */
private class AlbumOrder(val latestId: Long?, val timeline: Boolean, val trackSort: TrackSort, val trackSortDescending: Boolean)

/** The albums in the chosen layout and order. */
private fun LazyListScope.albumItems(albums: List<Album>, layout: ArtistLayout, pageArtist: String, actions: SongActions, fade: Modifier, order: AlbumOrder) {
    when (layout) {
        ArtistLayout.DISCOGRAPHY -> albums.forEach { album ->
            item(key = "album-${album.id}") {
                Box(fade.animateItem()) { DiscographyHeader(album, pageArtist, latest = album.id == order.latestId, actions = actions) }
            }
            val tracks = sortTracks(album.songs, order.trackSort, order.trackSortDescending)
            tracks.forEachIndexed { index, song ->
                item(key = "album-${album.id}-${song.id}") {
                    val likedIds by actions.library.likedIds.collectAsStateWithLifecycle()
                    val liked = song.id in likedIds
                    Box(fade.animateItem()) {
                        SongRow(
                            song = song,
                            liked = liked,
                            trackNumber = song.track.takeIf { it > 0 } ?: (index + 1),
                            subtitle = song.artist,
                            onClick = { actions.play(tracks, index, album.title) },
                            menu = actions.songMenu(song, liked),
                        )
                    }
                }
            }
        }
        ArtistLayout.LIST -> albums.forEachIndexed { i, album ->
            item(key = "album-${album.id}") {
                // Sorted by year, the year shows beside the first album of each year, like a timeline.
                val newYear = order.timeline && (i == 0 || albums[i - 1].sortYear() != album.sortYear())
                Box(fade.animateItem()) { AlbumShelf(album, pageArtist, latest = album.id == order.latestId, showYear = newYear, last = i == albums.lastIndex, actions = actions) }
            }
        }
        ArtistLayout.GRID -> item(key = "album-grid") {
            Box(fade.animateItem()) { AlbumGrid(albums, actions) }
        }
        ArtistLayout.COMPACT -> albums.forEach { album ->
            item(key = "album-${album.id}") {
                Box(fade.animateItem()) { AlbumLine(album, pageArtist, latest = album.id == order.latestId, actions = actions) }
            }
        }
    }
}

/** One album heading its tracks: cover, "Album • year • songs", name, and Play/Shuffle. */
@Composable
private fun DiscographyHeader(album: Album, pageArtist: String, latest: Boolean, actions: SongActions) {
    val vm = actions.library
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 600.dp
        val side = if (wide) 24.dp else 16.dp
        val art = if (wide) 136.dp else 104.dp
        Row(
            Modifier.fillMaxWidth().padding(start = side, end = side, top = 22.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            AlbumArt(
                album.songs.first(),
                Modifier.size(art).shadow(8.dp, RoundedCornerShape(8.dp)).clickable { vm.open(Destination.AlbumDetail(album.id)) },
                shape = RoundedCornerShape(8.dp),
                large = true,
            )
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    album.title,
                    style = if (wide) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { vm.open(Destination.AlbumDetail(album.id)) },
                )
                val whose = if (album.artist.equals(pageArtist, ignoreCase = true)) "" else " \u2022 ${album.artist}"
                Text(
                    (if (latest) "Latest \u2022 " else "") + "Album \u2022 ${album.sortYear()} \u2022 ${songCount(album.songs.size)}$whose",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledIconButton(onClick = { actions.play(album.songs, 0, album.title) }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play ${album.title}")
                    }
                    IconButton(onClick = { actions.shuffle(album.songs, album.title) }, enabled = album.songs.size > 1) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle ${album.title}", tint = muted)
                    }
                    if (album.songs.any { it.source == com.novanity.musicplayer.data.SongSource.CLOUD }) {
                        IconButton(onClick = { actions.downloadAll(album.songs) }) {
                            Icon(androidx.compose.material.icons.Icons.Rounded.Download, contentDescription = "Download ${album.title}", tint = muted)
                        }
                    }
                }
            }
        }
    }
}

/** "Albums • 5" with buttons to switch layouts. */
@Composable
private fun AlbumsHeader(count: Int, layout: ArtistLayout, onLayout: (ArtistLayout) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 28.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Albums  \u2022  $count", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Row(
            Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ArtistLayout.entries.forEach { option ->
                val on = option == layout
                val icon = when (option) {
                    ArtistLayout.DISCOGRAPHY -> Icons.Rounded.LibraryMusic
                    ArtistLayout.LIST -> Icons.Rounded.ViewAgenda
                    ArtistLayout.GRID -> Icons.Rounded.GridView
                    ArtistLayout.COMPACT -> Icons.AutoMirrored.Rounded.ViewList
                }
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(9.dp))
                        .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                        .clickable { onLayout(option) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icon,
                        contentDescription = "${option.label} layout",
                        tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Albums as a grid of covers, newest at the top left. As many columns as fit. */
@Composable
private fun AlbumGrid(albums: List<Album>, actions: SongActions) {
    val vm = actions.library
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = if (maxWidth >= 600.dp) 32.dp else 16.dp
        val gap = 16.dp
        val columns = maxOf(2, ((maxWidth - side * 2 + gap) / (180.dp + gap)).toInt())
        Column(Modifier.padding(horizontal = side, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
            albums.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { album ->
                        AlbumCard(
                            album,
                            onClick = { vm.open(Destination.AlbumDetail(album.id)) },
                            modifier = Modifier.weight(1f),
                            onPlay = { actions.play(album.songs, 0, album.title) },
                            subtitle = "${album.sortYear()} \u2022 ${songCount(album.songs.size)}",
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** One album as a slim row: small cover, name, year and length, and a Play button. */
@Composable
private fun AlbumLine(album: Album, pageArtist: String, latest: Boolean, actions: SongActions) {
    val vm = actions.library
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = if (maxWidth >= 600.dp) 24.dp else 8.dp
        Row(
            Modifier.fillMaxWidth().padding(horizontal = side).clip(RoundedCornerShape(12.dp))
                .clickable { vm.open(Destination.AlbumDetail(album.id)) }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AlbumArt(album.songs.first(), Modifier.size(56.dp), shape = RoundedCornerShape(8.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(album.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (latest) {
                        Spacer(Modifier.width(8.dp))
                        Text("LATEST", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
                val whose = if (album.artist.equals(pageArtist, ignoreCase = true)) "" else "${album.artist} \u2022 "
                Text(
                    "$whose${album.sortYear()} \u2022 ${songCount(album.songs.size)} \u2022 ${formatTotal(album.songs.sumOf { it.durationMs })}",
                    style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { actions.play(album.songs, 0, album.title) }) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play ${album.title}", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/**
 * One album on an artist's page: a wide card tinted with the cover's colour, with the cover, its
 * name, year, length and Play/Shuffle. On wide windows the year sits on a timeline to the left.
 */
@Composable
private fun AlbumShelf(album: Album, pageArtist: String, latest: Boolean, showYear: Boolean, last: Boolean, actions: SongActions) {
    val vm = actions.library
    val cover = album.songs.first()
    val tint by rememberArtColor(cover, MaterialTheme.colorScheme.surfaceContainerHigh)
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = MaterialTheme.colorScheme.outlineVariant
    val year = album.sortYear()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 600.dp
        val side = if (wide) 32.dp else 16.dp
        val art = if (wide) 148.dp else if (latest) 112.dp else 96.dp
        Row(Modifier.fillMaxWidth().padding(start = side, end = side), verticalAlignment = Alignment.Top) {
            if (wide) {
                // Timeline: the year beside its first album, a dot, and a line down to the next.
                Box(Modifier.width(72.dp).height(art + 28.dp)) {
                    if (showYear) {
                        Text(
                            "$year",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (latest) MaterialTheme.colorScheme.primary else muted,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(end = 14.dp).width(2.dp).fillMaxHeight()
                            .background(if (last) Brush.verticalGradient(listOf(line, Color.Transparent)) else Brush.verticalGradient(listOf(line, line))),
                    )
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 9.dp).size(12.dp)
                            .background(if (showYear) MaterialTheme.colorScheme.primary else line, androidx.compose.foundation.shape.CircleShape),
                    )
                }
            }
            Row(
                Modifier
                    .weight(1f)
                    .padding(vertical = 7.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.horizontalGradient(listOf(tint.copy(alpha = if (latest) 0.55f else 0.38f), surface)))
                    .clickable { vm.open(Destination.AlbumDetail(album.id)) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AlbumArt(
                    cover,
                    Modifier.size(art).shadow(10.dp, RoundedCornerShape(12.dp)),
                    shape = RoundedCornerShape(12.dp),
                    large = wide || latest,
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    if (latest) {
                        Text(
                            "LATEST",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    Text(
                        album.title,
                        style = if (wide || latest) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Someone else's album this artist is credited on: say whose it is.
                    if (!album.artist.equals(pageArtist, ignoreCase = true)) {
                        Text(album.artist, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "$year \u2022 ${songCount(album.songs.size)} \u2022 ${formatTotal(album.songs.sumOf { it.durationMs })}",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledIconButton(
                            onClick = { actions.play(album.songs, 0, album.title) },
                            modifier = Modifier.size(40.dp),
                        ) { Icon(Icons.Rounded.PlayArrow, contentDescription = "Play ${album.title}") }
                        IconButton(onClick = { actions.shuffle(album.songs, album.title) }, enabled = album.songs.size > 1) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle ${album.title}")
                        }
                    }
                }
            }
        }
    }
}

/**
 * An award ribbon with the artist's place among your most played: gold for 1, silver for 2,
 * bronze for 3, and the app's accent colour for 4 to 10.
 */
@Composable
private fun RankRibbon(rank: Int) {
    val accent = MaterialTheme.colorScheme.primary
    // light, main, dark, number colour
    val (light, main, dark, ink) = when (rank) {
        1 -> listOf(Color(0xFFFFF0A8), Color(0xFFF5C33B), Color(0xFFB8860B), Color(0xFF4A3500))
        2 -> listOf(Color(0xFFF7F8FA), Color(0xFFC3C9D1), Color(0xFF858D98), Color(0xFF2B3038))
        3 -> listOf(Color(0xFFF3C9A0), Color(0xFFCD7F32), Color(0xFF8A4F1B), Color(0xFF3B1F06))
        else -> listOf(lerp(accent, Color.White, 0.35f), accent, lerp(accent, Color.Black, 0.35f), Color.White)
    }
    Box(
        Modifier.size(width = 46.dp, height = 60.dp).semantics { contentDescription = "Number $rank of your most played artists" }.drawBehind {
            val w = size.width
            val r = w / 2
            val center = Offset(r, r)
            // The two tails, each with a notch cut out of its end.
            fun tail(x0: Float, x1: Float, lean: Float, color: Color) {
                val top = r * 1.25f
                val bottom = size.height
                drawPath(
                    Path().apply {
                        moveTo(x0, top); lineTo(x1, top)
                        lineTo(x1 + lean, bottom); lineTo((x0 + x1) / 2 + lean, bottom - w * 0.14f); lineTo(x0 + lean, bottom)
                        close()
                    },
                    color,
                )
            }
            tail(w * 0.20f, w * 0.50f, -w * 0.08f, dark)
            tail(w * 0.50f, w * 0.80f, w * 0.08f, lerp(dark, main, 0.35f))
            // The medal: a soft rim, a shaded face and a fine inner ring.
            drawCircle(dark, r, center)
            drawCircle(Brush.linearGradient(listOf(light, main, dark), Offset(0f, 0f), Offset(w, w)), r * 0.90f, center)
            drawCircle(light.copy(alpha = 0.55f), r * 0.70f, center, style = Stroke(width = 1.dp.toPx()))
        },
    ) {
        Text(
            "$rank",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = ink,
            modifier = Modifier.size(46.dp).wrapContentSize(Alignment.Center),
        )
    }
}
