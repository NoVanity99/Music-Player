package com.novanity.musicplayer.playback

import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.CacheBitmapLoader
import android.app.PendingIntent
import android.content.Intent
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.flow.first
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.novanity.musicplayer.MainActivity
import com.novanity.musicplayer.appContainer
import com.novanity.musicplayer.platform.AndroidEqualizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the ExoPlayer and exposes it through a media library session. This gives us the media
 * notification, lock-screen and Bluetooth/headset controls, keeps music playing with the UI gone,
 * and lets Android Auto browse and play the library ([CarBrowser]).
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private companion object {
        const val COMMAND_LIKE = "com.novanity.musicplayer.LIKE"
    }

    private var mediaSession: MediaLibrarySession? = null
    private val car by lazy {
        CarBrowser(object : CarBrowser.Library {
            override val songs get() = container.musicRepository.songs.value.orEmpty()
            override suspend fun liked() = container.favoritesRepository.songIds.first()
            override suspend fun recent() = container.historyRepository.recentSongIds(50).first()
            override suspend fun playCounts() = container.historyRepository.playCounts.first()
            override suspend fun events() = container.historyRepository.events.first()
            override suspend fun playlists() = container.playlistRepository.playlists.first().map { it.id to it.name }
            override suspend fun playlistSongs(id: Long) = container.playlistRepository.entries(id).first().sortedBy { it.position }.map { it.songId }
        })
    }
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container by lazy { appContainer }

    private var positionSaver: Job? = null
    private var crossfader: Crossfader? = null
    private var consecutiveErrors = 0
    private var lastHistoryMediaId: String? = null

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            // Local files as before; cloud songs stream with the access key through a disk cache.
            .setMediaSourceFactory(StreamSources.mediaSourceFactory(this))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true, // pauses for calls, ducks for notifications
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(PlayerListener())

        // Crossfade (settings-driven) and the system equalizer on our audio session.
        crossfader = Crossfader(this, player, scope, { container.settings.crossfadeSeconds.value * 1000 }, ::seamlessNext).also { it.start() }
        scope.launch {
            kotlinx.coroutines.flow.combine(container.settings.eqEnabled, container.settings.eqPreset, container.settings.eqBands) { e, p, b -> Triple(e, p, b) }
                .collect { (e, p, b) -> AndroidEqualizer.apply(e, p, b) }
        }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        mediaSession = MediaLibrarySession.Builder(this, player, SessionCallback())
            .setSessionActivity(openApp)
            // Notification and lock-screen artwork: cloud covers need the access key as well.
            .setBitmapLoader(CacheBitmapLoader(DataSourceBitmapLoader.Builder(this).setDataSourceFactory(StreamSources.dataSourceFactory(this)).build()))
            .build()

        restoreLastSession()

        // The heart on Android Auto's (and the notification's) now playing screen follows the song.
        scope.launch {
            container.favoritesRepository.songIds.collect { ids ->
                likedIds = ids.toHashSet()
                updateLikeButton()
            }
        }

        // Tell Android Auto when the library changes, so its screens refresh.
        scope.launch {
            container.musicRepository.songs.collect { songs ->
                val session = mediaSession ?: return@collect
                if (songs == null) return@collect
                listOf(CarBrowser.HOME, CarBrowser.ALBUMS, CarBrowser.ARTISTS, CarBrowser.PLAYLISTS).forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    // ---- The like button on the car's now playing screen ----

    private val likeCommand = SessionCommand(COMMAND_LIKE, android.os.Bundle.EMPTY)
    private var likedIds: Set<Long> = emptySet()

    private fun likeButton(): CommandButton {
        val liked = player.currentMediaItem?.songId?.let { it in likedIds } == true
        return CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(if (liked) "Remove from Liked Songs" else "Add to Liked Songs")
            .setSessionCommand(likeCommand)
            .build()
    }

    private fun updateLikeButton() {
        if (!::player.isInitialized) return
        mediaSession?.setMediaButtonPreferences(listOf(likeButton()))
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveEverything()
        val p = mediaSession?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    /**
     * Advanced transitions: true when the song playing and the next one are on the same album the
     * owner marked for it. Those are never crossfaded; ExoPlayer plays one into the next with no gap.
     */
    private fun seamlessNext(): Boolean {
        if (!container.settings.advancedTransitions.value) return false
        val songs = container.musicRepository.songsById
        val a = player.currentMediaItem?.songId?.let { songs[it] } ?: return false
        val nextIndex = player.nextMediaItemIndex.takeIf { it != androidx.media3.common.C.INDEX_UNSET } ?: return false
        val b = player.getMediaItemAt(nextIndex).songId?.let { songs[it] } ?: return false
        return a.albumId == b.albumId && container.cloud.hasAdvancedTransitions(a)
    }

    override fun onDestroy() {
        crossfader?.release()
        AndroidEqualizer.release()
        saveEverything()
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    // ---- State restore / persistence ----

    private data class RestoredQueue(val items: List<MediaItem>, val startIndex: Int, val positionMs: Long)

    private suspend fun buildRestoredQueue(): RestoredQueue? {
        val saved = container.playbackStateStore.load() ?: return null
        val byId = container.musicRepository.ensureLoaded()
        val items = ArrayList<MediaItem>(saved.songIds.size)
        var startIndex = 0
        var currentFound = false
        saved.songIds.forEachIndexed { i, id ->
            val song = byId[id] ?: return@forEachIndexed // file was deleted since last time
            if (i == saved.index) {
                startIndex = items.size
                currentFound = true
            }
            items += song.toMediaItem()
        }
        if (items.isEmpty()) return null
        return RestoredQueue(items, startIndex, if (currentFound) saved.positionMs else 0L)
    }

    private fun restoreLastSession() {
        scope.launch {
            val restored = buildRestoredQueue() ?: return@launch
            // The UI may already have started something while we were scanning.
            if (player.mediaItemCount > 0) return@launch
            container.playbackStateStore.load()?.let {
                player.shuffleModeEnabled = it.shuffle
                player.repeatMode = it.repeatMode
            }
            player.setMediaItems(restored.items, restored.startIndex, restored.positionMs)
            player.prepare()
        }
    }

    private fun saveQueue() {
        val ids = ArrayList<Long>(player.mediaItemCount)
        for (i in 0 until player.mediaItemCount) {
            player.getMediaItemAt(i).songId?.let(ids::add)
        }
        container.playbackStateStore.saveQueue(ids)
    }

    private fun savePosition() {
        if (player.mediaItemCount == 0) return
        container.playbackStateStore.savePosition(player.currentMediaItemIndex, player.currentPosition)
    }

    private fun saveEverything() {
        if (!::player.isInitialized) return
        saveQueue()
        savePosition()
        container.playbackStateStore.saveModes(player.shuffleModeEnabled, player.repeatMode)
    }

    private fun recordHistory() {
        if (!player.isPlaying) return
        val item = player.currentMediaItem ?: return
        if (item.mediaId == lastHistoryMediaId) return
        lastHistoryMediaId = item.mediaId
        val songId = item.songId ?: return
        scope.launch(Dispatchers.IO) { container.historyRepository.record(songId) }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            AndroidEqualizer.attach(audioSessionId)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // A user seek/skip during a crossfade ends the fade immediately.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && newPosition.mediaItemIndex == oldPosition.mediaItemIndex) crossfader?.cancel()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            savePosition()
            recordHistory()
            updateLikeButton()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                saveQueue()
                savePosition()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            positionSaver?.cancel()
            if (isPlaying) {
                recordHistory()
                positionSaver = scope.launch {
                    while (isActive) {
                        delay(5_000)
                        savePosition()
                    }
                }
            } else {
                savePosition()
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            container.playbackStateStore.saveModes(shuffleModeEnabled, player.repeatMode)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            container.playbackStateStore.saveModes(player.shuffleModeEnabled, repeatMode)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) consecutiveErrors = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            val title = player.currentMediaItem?.mediaMetadata?.title ?: "this track"
            val streamed = player.currentMediaItem?.localConfiguration?.uri?.scheme?.startsWith("http") == true
            if (streamed) {
                // A stream that fails is a connection or key problem: skipping ahead wouldn't help.
                val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                val message = when (status) {
                    401, 403 -> "The music server rejected this version of the app. Update to the latest version."
                    404 -> "“$title” is no longer on the cloud server."
                    null -> "Can't stream “$title”. Check your internet connection."
                    else -> "The cloud server had a problem (HTTP $status)."
                }
                Toast.makeText(this@PlaybackService, message, Toast.LENGTH_LONG).show()
                scope.launch { container.cloud.refresh() } // if the server is gone, switch the library to offline
                consecutiveErrors = 0
                player.pause()
                player.prepare() // so pressing play tries again
                return
            }
            // Corrupt or unsupported file: tell the user and move on to the next track.
            Toast.makeText(this@PlaybackService, "Can't play “$title” — skipping", Toast.LENGTH_SHORT).show()
            consecutiveErrors++
            if (consecutiveErrors >= player.mediaItemCount || !player.hasNextMediaItem()) {
                // Nothing playable left; stop instead of looping forever.
                consecutiveErrors = 0
                player.pause()
                return
            }
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    private inner class SessionCallback : MediaLibrarySession.Callback {
        /** Every controller (Android Auto, the notification, the app) may use the like button. */
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(likeCommand).build())
                .setMediaButtonPreferences(listOf(likeButton()))
                .build()

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: android.os.Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != COMMAND_LIKE) return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            val songId = player.currentMediaItem?.songId ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
            val liked = songId in likedIds
            likedIds = if (liked) likedIds - songId else likedIds + songId
            updateLikeButton()
            scope.launch(Dispatchers.IO) { container.favoritesRepository.setLiked(songId, !liked) }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        /** Controllers don't send playable URIs over IPC, so resolve them from our library. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            val byId = container.musicRepository.ensureLoaded()
            mediaItems.flatMapTo(ArrayList()) { item ->
                when {
                    item.localConfiguration != null -> listOf(item)
                    // Picked in Android Auto: a song (with its folder), an album or a playlist.
                    CarBrowser.isCarId(item.mediaId) -> car.queueFor(item.mediaId)?.first?.map { it.toMediaItem() }.orEmpty()
                    else -> listOfNotNull(item.songId?.let(byId::get)?.let { item.buildUpon().setUri(android.net.Uri.parse(it.uri)).build() })
                }
            }
        }

        /**
         * Something picked in Android Auto plays in context: a song plays its album, playlist or list
         * from that song on, and an album plays from the top. The app's own queues pass straight through.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val picked = mediaItems.singleOrNull()?.takeIf { CarBrowser.isCarId(it.mediaId) }
                ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            return scope.future {
                container.musicRepository.ensureLoaded()
                val (songs, start) = car.queueFor(picked.mediaId) ?: error("Nothing to play")
                if (picked.mediaId == CarBrowser.SHUFFLE) player.shuffleModeEnabled = false
                MediaSession.MediaItemsWithStartPosition(songs.map { it.toMediaItem() }, start, 0L)
            }
        }

        // ---- Android Auto browsing ----

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = android.os.Bundle().apply {
                putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
                putInt(androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, androidx.media3.session.MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
                putInt(androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, androidx.media3.session.MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return Futures.immediateFuture(LibraryResult.ofItem(car.root(), LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            container.musicRepository.ensureLoaded()
            val all = car.children(parentId) ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            LibraryResult.ofItemList(paged(all, page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            container.musicRepository.ensureLoaded()
            car.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            container.musicRepository.ensureLoaded()
            session.notifySearchResultChanged(browser, query, car.search(query).size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            container.musicRepository.ensureLoaded()
            LibraryResult.ofItemList(paged(car.search(query), page, pageSize), params)
        }

        private fun paged(all: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
            if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return all
            val from = page.toLong() * pageSize
            if (from >= all.size) return emptyList()
            return all.subList(from.toInt(), minOf(all.size, (from + pageSize).toInt()))
        }

        /** Lets the system "resume" button (e.g. after a reboot) pick up the last queue. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val restored = buildRestoredQueue() ?: error("Nothing to resume")
            MediaSession.MediaItemsWithStartPosition(restored.items, restored.startIndex, restored.positionMs)
        }
    }
}
