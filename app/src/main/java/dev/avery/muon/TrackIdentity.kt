package dev.avery.muon

/**
 * A position in the key would lose every row's identity whenever the list changed. A playlist may hold
 * the same track twice, so repeats are numbered instead.
 */
internal fun trackKeys(tracks: List<TauonTrack>): List<String> {
    val seen = HashMap<Long, Int>()
    return tracks.map { track ->
        val occurrence = (seen[track.id] ?: 0) + 1
        seen[track.id] = occurrence
        if (occurrence == 1) track.id.toString() else "${track.id}#$occurrence"
    }
}
