package dev.avery.muon

import java.io.IOException

internal const val LYRICS_RESPONSE_BYTES = 512 * 1024
internal const val LYRICS_TEXT_UNITS = 64 * 1024
internal const val LYRICS_LINES = 2_048
/** The most UTF-8 bytes [LYRICS_TEXT_UNITS] can take, three per unit. */
internal const val LYRICS_TEXT_BYTES = LYRICS_TEXT_UNITS * 3L

/** Fixed text: never stringify or reflect server content into an error. */
internal class LyricsResourceLimit : IOException(
    "These lyrics are too long for Muon to show. Check the lyrics in Tauon.")

/** Never truncates; bounds layout input before it reaches selectable Compose text. */
internal fun requireLyricsBudget(text:String):String {
    if(text.length>LYRICS_TEXT_UNITS) throw LyricsResourceLimit()
    var lines=1
    var previous='\u0000'
    for(character in text) {
        when(character) {
            '\r','\u0085','\u2028','\u2029' -> lines++
            '\n' -> if(previous!='\r') lines++
        }
        if(lines>LYRICS_LINES) throw LyricsResourceLimit()
        previous=character
    }
    return text
}

internal fun fitsLyricsBudget(text: String): Boolean =
    try { requireLyricsBudget(text); true } catch (e: LyricsResourceLimit) { false }
