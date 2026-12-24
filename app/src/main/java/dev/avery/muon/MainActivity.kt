package dev.avery.muon

import android.content.ComponentName
import android.content.pm.ShortcutManager
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.contentcapture.ContentCaptureManager
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var future: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controllerError by mutableStateOf<String?>(null)
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // While a content capture service (Android System Intelligence) listens, Compose rebuilds its
        // semantics snapshot every frame. Off, that service can't read Muon's screens (Live Translate
        // among others); accessibility keeps its own snapshot and is unaffected.
        ContentCaptureManager.isEnabled = false
        // Installs from before the storage review was retired still carry this shortcut.
        runCatching { getSystemService(ShortcutManager::class.java)?.removeDynamicShortcuts(listOf("review-saved-storage")) }
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContent {
            val appearance = rememberAppearanceSettings()
            val darkTheme = resolveDarkTheme(appearance.theme, isSystemInDarkTheme())
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val style = if (darkTheme) SystemBarStyle.dark(transparent)
                    else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            MuonApp(controller, controllerError, darkTheme = darkTheme, appearance = appearance)
        }
    }
    override fun onStart() {
        super.onStart()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        future = f
        f.addListener({
            if (future === f) runCatching { controller = f.get(); controllerError = null }
                .onFailure { controller = null; controllerError = "Playback service could not connect. Reopen Muon to retry." }
        }, ContextCompat.getMainExecutor(this))
    }
    override fun onStop() {
        // The released controller stays published until onStart's replacement connects: publishing null
        // drops the mini player, closes Now Playing and disables every control for a frame or two.
        // Safe meanwhile: a released controller ignores commands and answers with empty defaults, nothing
        // is drawn while stopped, and the position ticker stops with the connection (PlaybackState).
        future?.let { MediaController.releaseFuture(it) }; future = null
        if (!isChangingConfigurations) shrinkArtworkMemory()
        super.onStop()
    }
}
