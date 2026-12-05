package dev.avery.muon

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var playbackDiagnostics: AutoCloseable? = null
    // SharedPreferences keeps its listeners only weakly.
    private var loudnessListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_notification)
        })
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(
                OfflineStore.playbackSource(this, OkHttpDataSource.Factory(Transport.client)),
                audioExtractorsFactory())
                .setSubtitleParserFactory(SubtitleParser.Factory.UNSUPPORTED))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
        // Unsupported subtitle parsing alone is not enough: raw text still advertises renderer support
        // but would fail when legacy decoding is off.
        player.trackSelectionParameters = audioOnlyPlaybackParameters(player.trackSelectionParameters)
            .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        player.setShuffleOrder(QueueShuffleOrder())
        playbackDiagnostics = observePlaybackDiagnostics(this, player)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem == null || OfflineStore.phoneOnlyView || isSavedHandle(mediaItem.mediaId)) return
                OfflineStore.copyPlayed(this@PlaybackService, mediaItem.mediaId, mediaItem.mediaMetadata.extras?.getByteArray(SONG_EXTRA))
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // From the playing song, so everything else is still to come.
                if (shuffleModeEnabled && player.mediaItemCount > 0)
                    player.setShuffleOrder(QueueShuffleOrder.startingWith(player.mediaItemCount, player.currentMediaItemIndex))
            }
        })
        val diagnosticTiming = SavedStartupTiming.forContext(this)
        var savedReady: SavedStartupTiming.Token? = null
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                diagnosticTiming.end(savedReady, SavedStartupTiming.Outcome.CANCELLED)
                savedReady = if (mediaItem != null && isSavedHandle(mediaItem.mediaId))
                    diagnosticTiming.begin(SavedStartupTiming.Phase.READY) else null
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) { diagnosticTiming.end(savedReady); savedReady = null }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                diagnosticTiming.end(savedReady, SavedStartupTiming.Outcome.FAILED); savedReady = null
            }
        })
        val loudnessPrefs = getSharedPreferences(ReplayGainSettings.FILE, MODE_PRIVATE)
        val loudness = ReplayGainSettings(loudnessPrefs)
        fun applyLoudness() {
            val item = player.currentMediaItem
            val id = item?.mediaId
            // ExoPlayer publishes its current Tracks before dispatching these callbacks; repeat-one can
            // transition without a new onTracksChanged event.
            val tracks = player.currentTracks
            val found = selectedTrackLoudness(tracks)
            val applied = found?.let(::appliedGainDb)
            if (id != null && applied != null) loudness.remember(id, applied)
            val gain = loudness.playbackGainFor(id, applied)
            player.volume = loudness.volumeFor(id, applied)
            val selectedAudio = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            // Empty/unselected tracks mean loading, not missing tags.
            PlaybackLoudness.current = loudnessPlayback(id, id != null && selectedAudio,
                found != null, gain, player.isPlaying, item?.let(::loudnessNoticeKey))
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = applyLoudness()
            override fun onIsPlayingChanged(isPlaying: Boolean) = applyLoudness()
            override fun onTracksChanged(tracks: Tracks) = applyLoudness()
        })
        loudnessListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ReplayGainSettings.KEY_ENABLED) { loudness.reload(); applyLoudness() }
        }.also(loudnessPrefs::registerOnSharedPreferenceChangeListener)
        applyLoudness()
        // Before the session exists; saved on every change because shutdown may never be reached.
        restoreAndPersistPlaybackModes(
            PlaybackModePreferences(getSharedPreferences(PlaybackModePreferences.FILE, MODE_PRIVATE)),
            object : PlaybackModeTarget {
                override fun restore(modes: PlaybackModes) {
                    player.shuffleModeEnabled = modes.shuffle
                    player.repeatMode = modes.repeat
                }
                override fun listen(onShuffle: (Boolean) -> Unit, onRepeat: (Int) -> Unit) {
                    player.addListener(object : Player.Listener {
                        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
                            onShuffle(shuffleModeEnabled)
                        override fun onRepeatModeChanged(repeatMode: Int) = onRepeat(repeatMode)
                    })
                }
            })
        val queuePlayer = PlaybackQueuePlayer(player, refused = {
            android.widget.Toast.makeText(this, "The queue is full. Choose fewer songs or remove some queued songs.",
                android.widget.Toast.LENGTH_LONG).show()
        })
        session = MediaSession.Builder(this, queuePlayer)
            .setBitmapLoader(CacheBitmapLoader(notificationBitmapLoader(this,
                OkHttpDataSource.Factory(Transport.metadataClient))))
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(PlaybackSessionCallback({ OfflineStore.admitsSaved(this, it) },
                admission, diagnosticTiming, player, queuePlayer)).build()
    }
    // Admission reads an index row, so it stays off the session's main thread.
    private val admission = java.util.concurrent.Executors.newSingleThreadExecutor()
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        playbackDiagnostics?.close(); playbackDiagnostics = null
        loudnessListener?.let { getSharedPreferences(ReplayGainSettings.FILE, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(it) }; loudnessListener = null
        session?.run { player.release(); release() }; session = null
        PlaybackLoudness.current = LoudnessPlayback()
        admission.shutdown()
        super.onDestroy()
    }
}
fun TauonTrack.mediaItem(endpoint: ServerEndpoint): MediaItem = MediaItem.Builder()
    .setMediaId(downloadId(endpoint.origin, id))
    .setUri(endpoint.url("/api1/file/$id"))
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(displayCredits(artist)).setAlbumTitle(album)
        .setAlbumArtist(displayCredits(albumArtist))
        // Queue display only. Seek/Now Playing must keep using the player's stream duration.
        .setDurationMs(durationMs.takeIf { it > 0 })
        .setArtworkUri(android.net.Uri.parse(liveArtworkUrl(endpoint)))
        // Lets the service keep a played copy the offline library can list.
        .setExtras(android.os.Bundle().apply { putByteArray(SONG_EXTRA, encodeSong(this@mediaItem)) }).build())
    .build().let(::queueOccurrence)
