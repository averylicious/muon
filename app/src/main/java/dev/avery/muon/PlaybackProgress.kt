package dev.avery.muon

internal const val POSITION_TICK_MS = 250L

internal fun progressFraction(position: Long, duration: Long): Float =
    if (duration <= 0) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
