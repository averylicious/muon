package dev.avery.muon

/**
 * Validates every playable track against the single-command Parcel budget before queuing a save.
 * Selections larger than one delivery window are paced across waves in [queueOfflineSaves]; an
 * oversized single track still fails the whole selection before touching the index or service.
 */
internal fun newSaveBatch(tracks: List<TauonTrack>): List<TauonTrack>? {
    val batch = ArrayList<TauonTrack>()
    for (track in tracks) {
        if (!track.playable) continue
        val text = track.title.length.toLong() + track.artist.length + track.album.length +
            track.albumArtist.length + track.trackNumber.length
        val cost = 6L * text + 2048L
        if (cost > DOWNLOAD_COMMAND_BYTES) return null
        batch += track
    }
    return batch
}
