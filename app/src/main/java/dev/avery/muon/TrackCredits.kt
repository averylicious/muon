package dev.avery.muon

import java.util.Locale

/**
 * Tauon's tag keeps several artists in one field separated by `;`. Only for display: search and grouping
 * keep reading the tag as it is.
 */
internal fun displayCredits(artist: String): String =
    artist.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        .distinctBy { it.lowercase(Locale.ROOT) }.joinToString(", ")

/** Null when it would add nothing under the title, as for most singles. */
internal fun albumLine(title: String?, album: String?): String? {
    val shown = album?.trim().orEmpty()
    if (shown.isEmpty() || shown.equals(title?.trim(), ignoreCase = true)) return null
    return shown
}
