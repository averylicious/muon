package dev.avery.muon

import java.io.IOException

/** Leaves room for the record's duplicated text in Media3's IPC item. */
internal const val TRACK_METADATA_MAX_BYTES = 16 * 1024

/**
 * Throws [IOException]; call before a track enters the library or a queue/download request. Never trims
 * tags or rewrites retained records, and does not bound all Binder/heap usage.
 */
internal fun requireTrackMetadataBudget(track: TauonTrack) {
    fun tooLarge(): Nothing = throw IOException(
        "Track ${track.id} metadata is too large for Muon (16 KiB limit). Check its tags, then retry.")
    // Keeps encoding itself small even when a wire-capped field is huge.
    var remaining = TRACK_METADATA_MAX_BYTES
    for (field in listOf(track.title, track.artist, track.album, track.albumArtist, track.trackNumber)) {
        if (field.length > remaining) tooLarge()
        remaining -= field.length
    }
    if (encodeSong(track).size > TRACK_METADATA_MAX_BYTES) tooLarge()
    // Credit formatting may expand semicolons into comma-space separators past the encoded record's size.
    val displayed = listOf(track.title, displayCredits(track.artist), track.album, displayCredits(track.albumArtist))
    if (displayed.sumOf { it.toByteArray(Charsets.UTF_8).size } > TRACK_METADATA_MAX_BYTES) tooLarge()
}
