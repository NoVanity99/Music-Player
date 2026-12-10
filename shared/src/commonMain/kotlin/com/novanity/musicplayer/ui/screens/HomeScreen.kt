package com.novanity.musicplayer.ui.screens

import com.novanity.musicplayer.data.Modules
import com.novanity.musicplayer.ui.components.clearOfWindowControls
import com.novanity.musicplayer.ui.components.MixCard
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novanity.musicplayer.ui.Destination
import com.novanity.musicplayer.ui.LibraryFilter
import com.novanity.musicplayer.ui.QuickPick
import com.novanity.musicplayer.ui.SongActions
import com.novanity.musicplayer.ui.components.AlbumArt
import com.novanity.musicplayer.ui.components.AlbumCard
import com.novanity.musicplayer.ui.components.ArtistCard
import com.novanity.musicplayer.ui.components.CardRow
import com.novanity.musicplayer.ui.components.CardWidth
import com.novanity.musicplayer.ui.components.EmptyState
import com.novanity.musicplayer.ui.components.GradientArt
import com.novanity.musicplayer.ui.components.LikedArt
import com.novanity.musicplayer.ui.components.PlaylistArt
import com.novanity.musicplayer.ui.components.PlaylistTile
import com.novanity.musicplayer.ui.components.QuickPickTile
import com.novanity.musicplayer.ui.components.SectionHeader
import com.novanity.musicplayer.ui.components.ShuffleGradient
import com.novanity.musicplayer.ui.components.SongCard
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

private fun greeting(): String = when (Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

@Composable
fun HomeScreen(actions: SongActions, contentPadding: PaddingValues) {
    // On Home, every card's text is centred under its artwork.
    androidx.compose.runtime.CompositionLocalProvider(com.novanity.musicplayer.ui.components.LocalCenterCards provides true) {
        HomeContent(actions, contentPadding)
    }
}

@Composable
private fun HomeContent(actions: SongActions, contentPadding: PaddingValues) {
    val hidden = com.novanity.musicplayer.ui.components.LocalHiddenModules.current
    val vm = actions.library
    val home by vm.home.collectAsStateWithLifecycle()
    val liked by vm.likedSongs.collectAsStateWithLifecycle()
    val grouped by vm.grouped.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val mostPlayed by vm.mostPlayed.collectAsStateWithLifecycle()
    val mixes by vm.mixes.collectAsStateWithLifecycle()
    val accentWash = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)

    Box(Modifier.fillMaxSize()) {
        // Soft accent glow behind the header, like the big streaming apps.
        Box(
            Modifier
                .fillMaxWidth()
                .height(320.dp)
                .background(Brush.verticalGradient(listOf(accentWash, MaterialTheme.colorScheme.background)))
        )
        when {
            home.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            home.isEmpty -> Column(Modifier.statusBarsPadding()) {
                HomeHeader(onSettings = { vm.open(Destination.Settings) }, onStats = { vm.open(Destination.Stats) }, onAccount = if (vm.accountsAvailable) ({ vm.open(Destination.Account) }) else null)
                CloudProblemBanner(vm)
                EmptyState(
                    icon = Icons.Rounded.LibraryMusic,
                    title = "No music yet",
                    message = "Your cloud library is empty. Upload music to your server with the upload script, then refresh.",
                    action = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Button(onClick = vm::refreshCloud) { Text("Refresh") }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { vm.open(Destination.Settings) }) { Text("Cloud settings") }
                        }
                    },
                )
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
                item { Spacer(Modifier.statusBarsPadding()) }
                item { HomeHeader(onSettings = { vm.open(Destination.Settings) }, onStats = { vm.open(Destination.Stats) }, onAccount = if (vm.accountsAvailable) ({ vm.open(Destination.Account) }) else null) }
                if (syncing) item { SyncingBanner() }
                item { CloudProblemBanner(vm) }
                if (Modules.HOME_QUICK !in hidden) item {
                    QuickPicksGrid(home.quickPicks) { pick ->
                        when (pick) {
                            is QuickPick.Liked -> vm.open(Destination.LikedSongs)
                            is QuickPick.ShuffleAll -> grouped?.songs?.let { actions.shuffle(it, "Your library") }
                            is QuickPick.AlbumPick -> vm.open(Destination.AlbumDetail(pick.album.id))
                            is QuickPick.PlaylistPick -> vm.open(Destination.PlaylistDetail(pick.playlist.id))
                        }
                    }
                }
                if (mixes.isNotEmpty() && Modules.HOME_MIXES !in hidden) {
                    item { SectionHeader("Made for you") }
                    item {
                        CardRow(mixes, key = { it.kind }) { mix, m ->
                            MixCard(mix, mixIcon(mix.kind), onClick = { vm.open(Destination.MixDetail(mix.kind)) }, modifier = m,
                                onPlay = { actions.shuffle(mix.songs, mix.kind.title) })
                        }
                    }
                }
                if (home.recentlyPlayed.isNotEmpty() && Modules.HOME_RECENT !in hidden) {
                    item { SectionHeader("Recently played", action = "See all") { vm.open(Destination.RecentlyPlayed) } }
                    item {
                        CardRow(home.recentlyPlayed, key = { it.id }) { song, m ->
                            SongCard(song, onClick = { actions.play(home.recentlyPlayed, home.recentlyPlayed.indexOf(song), "Recently played") }, modifier = m)
                        }
                    }
                }
                if (mostPlayed.size >= 3 && Modules.HOME_REPEAT !in hidden) {
                    item { SectionHeader("On repeat", action = "See all") { vm.open(Destination.MostPlayed) } }
                    item {
                        CardRow(mostPlayed.take(12), key = { it.id }) { song, m ->
                            SongCard(song, onClick = { actions.play(mostPlayed, mostPlayed.indexOf(song), "Most played") }, modifier = m)
                        }
                    }
                }
                if (home.recentlyAdded.isNotEmpty() && Modules.HOME_ADDED !in hidden) {
                    item { SectionHeader("Recently added", action = "See all") { vm.showLibrary(LibraryFilter.ALBUMS, everything = true) } }
                    item {
                        CardRow(home.recentlyAdded, key = { it.id }) { album, m ->
                            AlbumCard(album, onClick = { vm.open(Destination.AlbumDetail(album.id)) }, modifier = m,
                                onPlay = { actions.play(album.songs, 0, album.title) })
                        }
                    }
                }
                if (Modules.HOME_ARTISTS !in hidden) item { SectionHeader("Your artists", action = if (home.topArtists.isEmpty()) "All artists" else "See all") { vm.showFavoriteArtists() } }
                if (Modules.HOME_ARTISTS in hidden) {
                    // switched off in Settings → Customize
                } else if (home.topArtists.isEmpty()) {
                    item {
                        Text(
                            "Tap the heart on an artist's page to keep them here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                } else {
                    item {
                        CardRow(home.topArtists, key = { it.name }, minCardWidth = CardWidth - 16.dp) { artist, m ->
                            ArtistCard(artist, onClick = { vm.open(Destination.ArtistDetail(artist.name)) }, modifier = m,
                                onPlay = { actions.shuffle(artist.songs, artist.name) })
                        }
                    }
                }
                if (home.playlists.isNotEmpty() && Modules.HOME_PLAYLISTS !in hidden) {
                    item { SectionHeader("Your playlists", action = "See all") { vm.showLibrary(LibraryFilter.PLAYLISTS) } }
                    item {
                        CardRow(home.playlists, key = { it.id }) { playlist, m ->
                            PlaylistTile(playlist, onClick = { vm.open(Destination.PlaylistDetail(playlist.id)) }, modifier = m)
                        }
                    }
                }
                if (liked.isEmpty() && home.recentlyPlayed.isEmpty()) {
                    item {
                        Text(
                            "Tip: tap ♡ on the player to build your Liked Songs.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun HomeHeader(onSettings: () -> Unit, onStats: () -> Unit, onAccount: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 16.dp)
            .clearOfWindowControls(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val account = com.novanity.musicplayer.ui.components.LocalLibrary.current?.accountState?.collectAsStateWithLifecycle()?.value
        val name = (account as? com.novanity.musicplayer.data.AccountState.SignedIn)?.user?.username
        Text(
            if (name.isNullOrBlank()) greeting() else "${greeting()}, $name",
            style = MaterialTheme.typography.headlineLarge,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onAccount != null) IconButton(onClick = onAccount) { Icon(Icons.Rounded.AccountCircle, contentDescription = "Account") }
        IconButton(onClick = onStats) { Icon(Icons.Rounded.Insights, contentDescription = "Your stats") }
        IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
    }
}

@Composable
private fun SyncingBanner() {
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            "Checking your music folder for new songs\u2026",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun QuickPicksGrid(picks: List<QuickPick>, onPick: (QuickPick) -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.padding(horizontal = 16.dp)) {
    val columns = if (maxWidth >= 900.dp) 3 else 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        picks.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { pick ->
                    val title = when (pick) {
                        is QuickPick.Liked -> "Liked Songs"
                        is QuickPick.ShuffleAll -> "Shuffle all"
                        is QuickPick.AlbumPick -> pick.album.title
                        is QuickPick.PlaylistPick -> pick.playlist.name
                    }
                    QuickPickTile(
                        title = title,
                        onClick = { onPick(pick) },
                        modifier = Modifier.weight(1f),
                        art = { m ->
                            when (pick) {
                                is QuickPick.Liked -> LikedArt(m, shape = RectangleShape)
                                is QuickPick.ShuffleAll -> GradientArt(ShuffleGradient, Icons.Rounded.Shuffle, m, RectangleShape)
                                is QuickPick.AlbumPick -> AlbumArt(pick.album.songs.first(), m, shape = RectangleShape)
                                is QuickPick.PlaylistPick -> PlaylistArt(pick.playlist.covers, m, shape = RectangleShape)
                            }
                        },
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    }
}
