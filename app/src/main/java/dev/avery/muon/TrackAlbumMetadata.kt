package dev.avery.muon

/** Optional Tauon tags can be JSON objects/null, which must not become display text. */
internal fun albumArtistTag(value: Any?, trackArtist: String): String =
    (value as? String)?.trim().orEmpty().ifBlank { trackArtist }

/** Keeps tag notation such as "3/12" or "B2"; not an ordering key. */
internal fun trackNumberTag(value: Any?): String = (value as? String)?.trim().orEmpty()
