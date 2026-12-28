package dev.avery.muon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat

/** Android's Battery Saver wins while it is on. [smoother], the user's own choice, is left as it is for after. */
internal fun smoothsBackdrop(smoother: Boolean, powerSave: Boolean): Boolean = smoother && !powerSave

internal fun smootherBackdropCaption(style: BackdropStyle, smoother: Boolean, powerSave: Boolean): Caption? = when {
    style == BackdropStyle.Static -> Caption.blocked("Album blur doesn't move")
    powerSave -> Caption.blocked("Android's Battery Saver is on")
    // Off says nothing: a line there would be read as what turning it on does.
    else -> if (smoother) Caption.cost("Uses more battery") else null
}

/** Whether Android's Battery Saver is on, as it changes. */
@Composable
internal fun rememberPowerSaveMode(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var on by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { on = power?.isPowerSaveMode == true }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // It may have changed between the first read and here.
        on = power?.isPowerSaveMode == true
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

/** Whether the screen can go faster than a backdrop held to 60 frames a second. */
@Composable
internal fun rememberFastScreen(): Boolean {
    val view = LocalView.current
    return remember(view) { view.display?.supportedModes.orEmpty().any { it.refreshRate > 61f } }
}
