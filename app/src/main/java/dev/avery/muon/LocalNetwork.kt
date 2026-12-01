package dev.avery.muon

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * From Android 17, discovery, the library, artwork and streaming all need this. Without it a connection
 * does not fail, it times out, so Muon asks before connecting and never tries without it.
 */
internal const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** The first API level that enforces [ACCESS_LOCAL_NETWORK]. */
internal const val LOCAL_NETWORK_API = 37

internal fun localNetworkNeedsAsking(sdk: Int): Boolean = sdk >= LOCAL_NETWORK_API

internal fun mayUseLocalNetwork(sdk: Int, granted: Boolean): Boolean = !localNetworkNeedsAsking(sdk) || granted

/** Settings is the only way once Android stops showing the prompt. */
internal enum class LocalNetworkAsk { Ask, OpenSettings }

internal fun localNetworkAsk(denied: Boolean, rationale: Boolean): LocalNetworkAsk =
    if (denied && !rationale) LocalNetworkAsk.OpenSettings else LocalNetworkAsk.Ask

/** Read afresh, since access can be revoked in Settings at any time. */
internal fun localNetworkGranted(context: Context): Boolean = mayUseLocalNetwork(Build.VERSION.SDK_INT,
    ContextCompat.checkSelfPermission(context, ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED)

/** The last known answer, for Compose; refreshed on resume and after the permission prompt. */
internal object LocalNetworkState {
    var granted by mutableStateOf(true)
    /** Declined in this sitting: tells a refusal from a first ask. */
    var denied by mutableStateOf(false)
}
