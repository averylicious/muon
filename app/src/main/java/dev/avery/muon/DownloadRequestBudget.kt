@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.DownloadRequest
import android.os.Parcel

/** Logical retained request payload budget, not a byte-exact heap or Binder measurement. */
internal const val DOWNLOAD_COMMAND_BYTES = 768L * 1024
private const val COMMAND_ENVELOPE_BYTES = 4L * 1024
private const val STREAM_KEY_BYTES = 64L
private const val REQUEST_BOOKKEEPING_BYTES = 256L

/**
 * Refuse huge raw requests before allocating a Parcel; the envelope is room for Muon's fixed
 * service/delivery-token extras.
 */
internal fun commandFits(request: DownloadRequest, maximum: Long = DOWNLOAD_COMMAND_BYTES): Boolean {
    require(maximum >= 0)
    if (requestBytes(request) > maximum || maximum < COMMAND_ENVELOPE_BYTES) return false
    val parcel = Parcel.obtain()
    return try {
        request.writeToParcel(parcel, 0)
        parcel.dataSize().toLong() <= maximum - COMMAND_ENVELOPE_BYTES
    } finally { parcel.recycle() }
}

/** No Parcel/encoded metadata copy: count raw arrays, UTF-16 fields, stream keys and fixed overhead. */
internal fun requestBytes(request: DownloadRequest): Long =
    request.data.size.toLong() + (request.keySetId?.size ?: 0).toLong() +
        2L * (request.id.length.toLong() + request.uri.toString().length +
            (request.mimeType?.length ?: 0) + (request.customCacheKey?.length ?: 0)) +
        STREAM_KEY_BYTES * request.streamKeys.size + REQUEST_BOOKKEEPING_BYTES

internal class DownloadRequestBudget(private val maximum: Long) {
    init { require(maximum >= 0) }
    private var used = 0L
    fun fits(request: DownloadRequest): Boolean =
        requestBytes(request) <= maximum - used && commandFits(request)
    fun commit(request: DownloadRequest) {
        val bytes = requestBytes(request)
        check(bytes <= maximum - used && commandFits(request))
        used += bytes
    }
}
