package dev.avery.muon

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking

@androidx.annotation.OptIn(UnstableApi::class)
open class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    // SharedPreferences keeps its listeners only weakly.
    private var loudnessListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private lateinit var queueStore: PersistedQueueStore
    private val queueWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    override fun onCreate() {
        super.onCreate()
        queueStore = PersistedQueueStore(java.io.File(filesDir, "playback-queue.json"))
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_notification)
        })
        val player = ExoPlayer.Builder(this, BeatTapRenderersFactory(this))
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
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) player.addAnalyticsListener(EventLogger("MuonPlayer"))
        player.addListener(object : Player.Listener {
            private var kept = false
            // Only once it is asked to play: a queue restored paused must not download anything.
            private fun keepPlayedCopy() {
                val item = player.currentMediaItem ?: return
                if (kept || !player.playWhenReady || OfflineStore.phoneOnlyView || isSavedHandle(item.mediaId)) return
                kept = true
                val extras = item.mediaMetadata.extras
                OfflineStore.copyPlayed(this@PlaybackService, item.mediaId, extras?.getByteArray(SONG_EXTRA),
                    lyrics = extras?.getBoolean(LYRICS_EXTRA) == true)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                PlaybackBeat.onTrackChanged(mediaItem?.mediaId)
                kept = false
                keepPlayedCopy()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = keepPlayedCopy()
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // From the playing song, so everything else is still to come.
                if (shuffleModeEnabled && player.mediaItemCount > 0)
                    player.setShuffleOrder(QueueShuffleOrder.startingWith(player.mediaItemCount, player.currentMediaItemIndex))
            }
        })
        val loudnessPrefs = getSharedPreferences(ReplayGainSettings.FILE, MODE_PRIVATE)
        val loudness = ReplayGainSettings(loudnessPrefs)
        val mainHandler = Handler(player.applicationLooper)
        var prunedSavedLoudness = false
        fun maybePruneSavedLoudness() {
            if (prunedSavedLoudness) return
            val store = OfflineStore.current() ?: return
            prunedSavedLoudness = true
            val handles = loudness.savedHandles()
            if (handles.isEmpty()) return
            runCatching {
                admission.execute {
                    val gone = handles.filter { handle ->
                        val ref = SavedRef.parse(handle) ?: return@filter false
                        isSavedCopyConfirmedGone(store, ref)
                    }
                    if (gone.isNotEmpty()) mainHandler.post {
                        if (session != null) loudness.forgetSaved(gone)
                    }
                }
            }
        }
        fun applyLoudness() {
            maybePruneSavedLoudness()
            val item = player.currentMediaItem
            val id = item?.mediaId
            // ExoPlayer publishes its current Tracks before dispatching these callbacks; repeat-one can
            // transition without a new onTracksChanged event.
            val tracks = player.currentTracks
            val found = selectedTrackLoudness(tracks)
            if (id != null && found != null) loudness.remember(id, found.gainDb)
            val gain = loudness.playbackGainFor(id, found)
            player.volume = if (!loudness.enabled) 1f else gain?.let(::volumeForGain) ?: 1f
            PlaybackBeat.setReplayGainDb(gain ?: 0f)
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
            if (key == ReplayGainSettings.KEY_ENABLED || key == ReplayGainSettings.KEY_TARGET) {
                loudness.reload()
                applyLoudness()
            }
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
        fun persistQueueNow() {
            val snapshot = capturePersistedQueue(player)
            if (snapshot != null) awaitingRestore = false else if (awaitingRestore) return
            runCatching { queueWriter.execute { queueStore.write(snapshot) } }
        }
        // Restore paused before the session exists (no prepare/network until Play). Saved items are
        // verified off the main thread so live playback never blocks on storage startup.
        queueStore.read()?.let { restored ->
            if (restored.items.none { isSavedHandle(it.mediaId) }) {
                player.setMediaItems(restored.items, restored.index, restored.positionMs)
            } else {
                val handler = Handler(player.applicationLooper)
                awaitingRestore = true
                admission.execute {
                    // Storage that failed to open says nothing about the copies: the stored queue stays for the next start.
                    val checked = runCatching { filterAdmittedQueue(restored, ::admitsSaved) }
                    if (checked.isSuccess) handler.post {
                        if (session == null) return@post
                        awaitingRestore = false
                        val admitted = checked.getOrNull()
                        if (admitted != null && player.mediaItemCount == 0)
                            player.setMediaItems(admitted.items, admitted.index, admitted.positionMs)
                    }
                }
            }
        }
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = persistQueueNow()
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = persistQueueNow()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // A restored queue sits in STATE_IDLE until Play; prepare it before audio can start.
                if (playWhenReady && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                    player.prepare()
                }
                if (!playWhenReady) persistQueueNow()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) persistQueueNow()
            }
        })
        session = MediaSession.Builder(this, player)
            .setBitmapLoader(CacheBitmapLoader(notificationBitmapLoader(this,
                OkHttpDataSource.Factory(Transport.metadataClient))))
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(PlaybackSessionCallback(::admitsSaved,
                admission, player, restoreQueue = { queueStore.read() })).build()
    }
    // Admission reads an index row, so it stays off the session's main thread.
    private val admission = java.util.concurrent.Executors.newSingleThreadExecutor()
    // Main thread only. Until the stored queue's saved copies are checked, an empty player is not an empty queue.
    private var awaitingRestore = false
    protected open suspend fun awaitStorage() { OfflineStore.await(this) }
    // Worker thread only. A start by Bluetooth or the system has no screen to open saved storage first.
    private fun admitsSaved(ref: SavedRef): Boolean {
        runBlocking { awaitStorage() }
        return OfflineStore.admitsSaved(this, ref)
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        loudnessListener?.let { getSharedPreferences(ReplayGainSettings.FILE, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(it) }; loudnessListener = null
        val finalQueue = session?.player?.let(::capturePersistedQueue)
        if (finalQueue != null || !awaitingRestore) runCatching { queueWriter.execute { queueStore.write(finalQueue) } }
        queueWriter.shutdown()
        runCatching { queueWriter.awaitTermination(1_500, java.util.concurrent.TimeUnit.MILLISECONDS) }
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
        // Shown until the stream's own length is known.
        .setDurationMs(durationMs.takeIf { it > 0 })
        .setArtworkUri(android.net.Uri.parse(liveArtworkUrl(endpoint)))
        // Lets the service keep a played copy the offline library can list.
        .setExtras(android.os.Bundle().apply {
            putByteArray(SONG_EXTRA, encodeSong(this@mediaItem))
            putBoolean(LYRICS_EXTRA, hasLyrics)
        }).build())
    .build().let(::queueOccurrence)

// DefaultRenderersFactory's own sink plus the backdrop's beat tap.
@androidx.annotation.OptIn(UnstableApi::class)
private class BeatTapRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean): AudioSink =
        BeatClockAudioSink(DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(TeeAudioProcessor(PlaybackBeat.audioSink)))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .build())
}

// Tells PlaybackBeat which presentation time the tap is reading and which one is being heard. The
// renderer asks for the position on every playback-loop pass, so the heard clock stays current.
@androidx.annotation.OptIn(UnstableApi::class)
private class BeatClockAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        PlaybackBeat.onSinkInput(presentationTimeUs)
        try {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        } finally {
            PlaybackBeat.onSinkInputDone()
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val positionUs = super.getCurrentPositionUs(sourceEnded)
        if (positionUs != AudioSink.CURRENT_POSITION_NOT_SET) PlaybackBeat.syncHeardPosition(positionUs, System.nanoTime())
        return positionUs
    }

    override fun flush() {
        super.flush()
        PlaybackBeat.onSinkFlush()
    }

    override fun reset() {
        super.reset()
        PlaybackBeat.onSinkFlush()
    }
}
