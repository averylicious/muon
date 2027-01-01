package dev.avery.muon

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectScreen(model: LibraryModel, art: GroundArt, sideways: Boolean, allowLocalNetwork: () -> Unit) {
    val context = LocalContext.current
    var nsd by remember { mutableStateOf(DiscoverySnapshot(DiscoveryStatus.IDLE)) }
    val discovery = remember { ServerDiscovery(context, { _, _ -> }, {}, { nsd = it }) }
    DisposableEffect(discovery) { onDispose { discovery.stop() } }
    // Discovery, and a direct question to every host on the network, which finds Tauon even when it
    // is not advertising itself. Null while the probe is still asking.
    var probe by remember { mutableStateOf<List<DiscoveredServer>?>(null) }
    var networkCurrent by remember { mutableStateOf(true) }
    var activeRound by remember { mutableStateOf<LanProbeRound?>(null) }
    var round by remember { mutableIntStateOf(0) }
    // Check the actual grant as well as the observable resume/prompt snapshot.
    val allowed = LocalNetworkState.granted && localNetworkGranted(context)
    val scan = combineDiscovery(nsd, probe, allowed, networkCurrent)
    val storage by OfflineStore.availability.collectAsState()
    LaunchedEffect(Unit) {
        try {
            OfflineStore.await(context)
            model.refreshSaved()
        }
        catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
        catch(_:Exception) { /* Failed state is shown below; live server connection stays usable. */ }
    }
    // Every playable saved copy counts, played copies and ones from an unknown server included.
    val saved by model.savedLibrary.state.collectAsState()
    val downloaded = (saved as? SavedLibraryState.Ready)?.completeCount?.toLong() ?: 0L
    // Looks for Tauon as soon as there is nothing to show: first run, after Disconnect, or when the
    // saved address stopped answering. Exactly one answer is connected to without asking, once per
    // visit, and not over an address the user is typing; several are listed to choose from.
    var autoTried by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    // This screen outlives the load while it fades out, and keeps the step it was on.
    val leaving = model.endpoint != null || model.offline
    // Without access there is nothing to wait for, only something to allow.
    val reconnecting = model.reconnecting && allowed
    // Nothing is looked for until Android 17 allows it; granting access starts the scan. Nor while
    // reconnecting: asking every host at once would compete with the saved server's short timeout.
    LaunchedEffect(discovery, round, allowed, reconnecting) {
        // Replacement effects can start before old suspended cleanup finishes.
        activeRound?.close()
        activeRound = null
        val granted = localNetworkGranted(context)
        if (!allowed || !granted || reconnecting) {
            discovery.stop()
            nsd = DiscoverySnapshot(DiscoveryStatus.IDLE)
            probe = null
            if (!granted) LocalNetworkState.granted = false
            return@LaunchedEffect
        }
        probe = null
        networkCurrent = true
        fun invalidateResults() {
            networkCurrent = false
            discovery.stop() // Existing generation checks also reject late NSD callbacks.
            nsd = DiscoverySnapshot(DiscoveryStatus.IDLE)
            probe = emptyList()
        }
        val owner = LanProbe.open(context)
        if (owner == null) { invalidateResults(); return@LaunchedEffect }
        activeRound = owner
        try {
            discovery.start()
            coroutineScope {
                // This child resumes on Main; the platform callback only invalidates the owner.
                launch {
                    owner.awaitInvalidation()
                    invalidateResults()
                    owner.close()
                }
                val found = owner.find()
                if (owner.isCurrent()) probe = found else invalidateResults()
                // A fast probe can finish while NSD is still active. Keep the one callback until
                // rescan/disposal/permission loss, so later changes also hide completed results.
                awaitCancellation()
            }
        } finally {
            owner.close()
            // Do not stop shared discovery here: delayed old cleanup must not stop a new round.
        }
    }
    // Keep each displayed result/effect tied to the owner that produced this composition. A
    // replacement round can begin before the old visible row's click/effect is dispatched.
    val scanOwner = activeRound
    LaunchedEffect(scan, model.busy, allowed, scanOwner) {
        if (!allowed || model.busy || scanOwner !== activeRound || scanOwner?.isCurrent() != true)
            return@LaunchedEffect
        autoConnectTarget(scan, autoTried, typing)?.let { server ->
            autoTried = true
            model.address = server.origin
            model.connect()
        }
    }
    fun playSaved() {
        autoTried = true
        model.listenOffline()
    }
    BackHandler(model.choosingServer && !leaving) { model.reconnect() }
    BackHandler(typing && !model.choosingServer && !model.busy && !leaving) { typing = false }
    // Before the search's effect has run it is idle, which is not an answer yet.
    val searching = scan.status == DiscoveryStatus.SEARCHING || scan.status == DiscoveryStatus.IDLE
    val now = connectStep(reconnecting, model.busy, allowed, model.choosingServer, typing, searching, scan.servers.size,
        tried = autoTried)
    val kept = remember { arrayOf(now) }
    if (!leaving) kept[0] = now
    val step = kept[0]
    val loadedShare = if (leaving) 1f else model.loadedShare
    SideEffect {
        art.step = step
        art.sideways = sideways
        // Leaving for saved copies, nothing was loaded and the shape stays where it is.
        if (!leaving || model.endpoint != null && !model.offline) art.loaded = loadedShare
    }
    // The bars come in as this leaves, and must not push the panel up.
    val barsUnder = LocalUnderBars.current
    val under = remember { arrayOf(barsUnder) }
    if (!leaving) under[0] = barsUnder
    fun connect(server: DiscoveredServer) {
        if (scanOwner !== activeRound || scanOwner?.isCurrent() != true) return
        model.address = server.origin
        model.connect()
    }
    fun rescan() { typing = false; round++ }
    AnimatedContent(step, Modifier.fillMaxSize(), transitionSpec = {
        (fadeIn(motionMedium()) + slideInVertically(motionSpatial()) { it / 24 }).togetherWith(fadeOut(motionShort()))
    }, label = "connect step") { shown ->
        ConnectPage(sideways, under[0], onTitlePlaced = { if (shown == step) art.pastTitle = it }, title = {
            when (shown) {
                ConnectStep.Reconnecting -> Title("Reconnecting…", "Offline songs still play.".takeIf { downloaded > 0 })
                ConnectStep.AnotherServer -> BackAndTitle(sideways, { model.reconnect() }) { Title("Another server", null) }
                // Sideways, a page with more on it needs the height of the second line.
                else -> Title(if (sideways && !shown.waiting) "Bring your library along." else "Bring your\nlibrary along.", "Stream Tauon on your local network.")
            }
        }) {
            when (storage) {
                StorageAvailability.Ready -> Unit
                StorageAvailability.Failed -> Note("Couldn't open offline songs. Files are safe; restart Muon to try again.")
                StorageAvailability.Opening -> Note("Loading offline songs…")
            }
            if (!shown.waiting) model.error?.let { ErrorCard(it, modifier = Modifier) }
            when (shown) {
                ConnectStep.Reconnecting -> {
                    Status(model.address.removePrefix("http://"), model.progress,
                        "Using a VPN? Allow local network access".takeIf { model.progress == NOT_ANSWERING }) { ConnectLoader() }
                    val another: @Composable (Modifier) -> Unit = { modifier ->
                        QuietButton("Use another server", modifier) {
                            autoTried = true // The only server found may be the one being left.
                            model.chooseServer()
                            model.address = "" // Back brings the saved one again.
                        }
                    }
                    if (downloaded > 0) Beside({ PlaySavedButton(saved, downloaded, it, ::playSaved) }, second = another)
                    else another(Modifier.align(Alignment.CenterHorizontally))
                }
                ConnectStep.Connecting -> {
                    Status(model.address.removePrefix("http://"), model.progress) { ConnectLoader() }
                    val loaded by animateFloatAsState(loadedShare ?: 0f, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "loaded")
                    LinearWavyProgressIndicator(progress = { loaded }, modifier = Modifier.fillMaxWidth())
                    FilledTonalButton(onClick = {
                        autoTried = true // A discovery result must not immediately restart a cancelled load.
                        model.cancelLoad()
                    }, shapes = ButtonDefaults.shapes(), enabled = !leaving, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Cancel") }
                }
                // Android 17 asks before apps reach devices on the local network; say why before it does.
                ConnectStep.Allow -> {
                    Status("Allow local network access", "Needed to find Tauon and stream your music on Wi-Fi.") {
                        MuonIcon("wifi", Modifier.size(32.dp))
                    }
                    WideButton(if (LocalNetworkState.denied) "Open settings" else "Allow", onClick = allowLocalNetwork)
                }
                ConnectStep.Looking -> {
                    Beside({ Status("Looking for Tauon…", "On this Wi-Fi", modifier = it) { ConnectLoader() } }) {
                        QuietButton("Enter address", it) { typing = true }
                    }
                }
                ConnectStep.Found -> {
                    ServerRows(scan.servers, searching, ::connect, ::rescan)
                    QuietButton("Enter address", Modifier.align(Alignment.CenterHorizontally)) { typing = true }
                }
                ConnectStep.NotFound -> {
                    Status("No server found", "Make sure Tauon's remote control is on, or enter its address.") { MuonIcon("info", Modifier.size(32.dp)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = ::rescan, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Scan again") }
                        FilledTonalButton(onClick = { typing = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Enter address") }
                    }
                }
                ConnectStep.Address -> {
                    AddressForm(model, focused = true)
                    QuietButton("Scan again", Modifier.align(Alignment.CenterHorizontally), ::rescan)
                }
                ConnectStep.AnotherServer -> {
                    ServerRows(scan.servers, searching, ::connect, ::rescan)
                    AddressForm(model, focused = false)
                }
            }
            if (!shown.waiting && downloaded > 0) GroupRow(groupShape(0, 1), onClick = ::playSaved, enabled = true, label = "Open offline songs") {
                Column(Modifier.weight(1f)) {
                    Text("Offline songs", style = MaterialTheme.typography.titleMedium)
                    Text(savedCount(downloaded), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Open", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (shown != ConnectStep.Reconnecting) Text("Tauon has no login or encryption. Only connect on a network you trust.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp))
        }
    }
}

// The title over the art and the panel under it, both resting on the bottom of the screen where a thumb is. [sideways] they stand at
// the start, and the panel is a card as the player's beside it is. [onTitlePlaced] takes [GroundArt.pastTitle].
@Composable
private fun ConnectPage(sideways: Boolean, under: Dp, onTitlePlaced: (Float) -> Unit, title: @Composable ColumnScope.() -> Unit,
    panel: @Composable ColumnScope.() -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The keyboard covers the bars, so only what it adds to them counts.
    BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets(bottom = under))).fillMaxSize()) {
        val screen = maxHeight
        Column((if (sideways) Modifier.widthIn(max = SIDEWAYS_WIDTH) else Modifier).verticalScroll(rememberScrollState()).heightIn(min = screen)
            .padding(if (sideways) PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp + under) else PaddingValues()),
            verticalArrangement = Arrangement.Bottom) {
            Column(Modifier.padding(if (sideways) PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    else PaddingValues(start = 24.dp, end = 24.dp, top = ART_ROOM, bottom = 22.dp))
                .onGloballyPositioned {
                    val at = it.positionInRoot()
                    onTitlePlaced(if (!sideways) at.y else if (rtl) at.x else it.findRootCoordinates().size.width - at.x - it.size.width)
                }, content = title)
            Surface(Modifier.fillMaxWidth(), if (sideways) RoundedCornerShape(SIDE_PANEL_CORNER) else RoundedCornerShape(topStart = PANEL_CORNER, topEnd = PANEL_CORNER),
                MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = PANEL_CONTENT_WIDTH).fillMaxWidth()
                        .padding(if (sideways) PaddingValues(16.dp) else PaddingValues(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 22.dp + under)),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = panel)
                }
            }
        }
    }
}

// What the player's card leaves of a phone held sideways, kept without it too, so the page stays put as the card comes in.
private val SIDEWAYS_WIDTH = 562.dp
private val PANEL_CORNER = 32.dp
private val PANEL_CONTENT_WIDTH = 560.dp

// Kept for the art above the title when the text is too large for the screen and the page scrolls.
private val ART_ROOM = 72.dp

@Composable
private fun BackAndTitle(sideways: Boolean, back: () -> Unit, title: @Composable () -> Unit) {
    val button: @Composable (Modifier) -> Unit = { modifier ->
        IconButton(onClick = back, shapes = IconButtonDefaults.shapes(), modifier = modifier.offset(x = (-12).dp)
            .semantics { contentDescription = "Back to reconnecting" }) { MuonIcon("back") }
    }
    if (sideways) Row(verticalAlignment = Alignment.CenterVertically) { button(Modifier); title() }
    else Column { button(Modifier.padding(bottom = 4.dp)); title() }
}

// [second] stands beside [first] where there is room for both, and otherwise under it, as wide as [first] if it [fills].
@Composable
private fun Beside(first: @Composable (Modifier) -> Unit, fills: Boolean = false, second: @Composable (Modifier) -> Unit) = BoxWithConstraints {
    // What “Play offline songs” with its covers and “Use another server” need.
    if (maxWidth >= 170.dp + 285.dp * LocalDensity.current.fontScale)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { first(Modifier.weight(1f)); second(Modifier) }
    else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        first(Modifier.fillMaxWidth())
        second(if (fills) Modifier.fillMaxWidth() else Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun QuietButton(text: String, modifier: Modifier, onClick: () -> Unit) =
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding, modifier = modifier) { Text(text) }

@Composable
private fun Title(text: String, below: String?) {
    Text(text, style = MaterialTheme.typography.screenTitle, modifier = Modifier.semantics { heading() })
    if (below != null) Text(below, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp))

@Composable
private fun Status(text: String, below: String, hint: String? = null, modifier: Modifier = Modifier, leading: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(horizontal = 6.dp).heightIn(min = 56.dp).semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides colors.primary) { leading() }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(text, style = MaterialTheme.typography.titleMedium, overflow = TextOverflow.Ellipsis, maxLines = 2)
            if (below.isNotEmpty()) Text(below, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun WideButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick = onClick, shapes = ButtonDefaults.shapes(), enabled = enabled, modifier = modifier.heightIn(min = 56.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }

// Without local network access, Connect is not reachable: [ConnectStep.Allow] comes first.
@Composable
private fun AddressForm(model: LibraryModel, focused: Boolean) {
    val focus = remember { FocusRequester() }
    val ready = model.address.isNotBlank()
    Text("Server address", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 6.dp))
    Beside({ modifier ->
        if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(model.address, { model.address = it }, placeholder = { Text("192.168.1.10:7814") }, singleLine = true,
            shape = RoundedCornerShape(18.dp), modifier = modifier.focusRequester(focus),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (ready) model.connect() }))
    }, fills = true) { WideButton("Connect", it, enabled = ready) { model.connect() } }
}

// Choosing a server connects to it: there is nothing left to confirm.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ServerRows(servers: List<DiscoveredServer>, searching: Boolean, choose: (DiscoveredServer) -> Unit, rescan: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        Text("On this network", style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp))
        servers.forEachIndexed { i, server ->
            GroupRow(groupShape(i, servers.size + 1), onClick = { choose(server) }, enabled = true, label = "Connect") {
                Column(Modifier.weight(1f)) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(server.origin.removePrefix("http://"), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Use", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
        }
        GroupRow(groupShape(servers.size, servers.size + 1), onClick = rescan, enabled = !searching, label = "Scan again") {
            if (searching) {
                LoadingIndicator(Modifier.size(24.dp))
                Text("Looking for Tauon…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp))
            } else Column {
                Text("Scan again", style = MaterialTheme.typography.titleMedium, color = colors.primary)
                if (servers.isEmpty()) Text("No server found. Make sure Tauon's remote control is on.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

private const val SAVED_COVERS = 3

@Composable
private fun PlaySavedButton(saved: SavedLibraryState, copies: Long, modifier: Modifier, play: () -> Unit) {
    val covers = remember(saved) {
        (saved as? SavedLibraryState.Ready)?.items.orEmpty().asSequence().filter { it.complete }.mapNotNull { it.coverUrl() }
            .distinct().take(SAVED_COVERS).toList()
    }
    val colors = MaterialTheme.colorScheme
    Button(onClick = play, shapes = ButtonDefaults.shapes(), modifier = modifier.heightIn(min = 64.dp),
        contentPadding = PaddingValues(start = 14.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)) {
        if (covers.isNotEmpty()) Row(Modifier.padding(end = 14.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy((-24).dp)) {
            covers.forEach { Artwork(it, Modifier.size(40.dp).border(2.dp, colors.primary, COVER_SHAPE).padding(2.dp).clip(COVER_SHAPE)) }
        }
        Column(Modifier.weight(1f)) {
            Text("Play offline songs", style = MaterialTheme.typography.titleMedium)
            Text(savedCount(copies), style = MaterialTheme.typography.bodySmall)
        }
        MuonIcon("play")
    }
}

private val COVER_SHAPE = RoundedCornerShape(10.dp)

private fun savedCount(songs: Long) = "$songs ${if (songs == 1L) "song" else "songs"}"

private fun groupShape(index: Int, count: Int) = RoundedCornerShape(
    topStart = if (index == 0) 24.dp else 4.dp, topEnd = if (index == 0) 24.dp else 4.dp,
    bottomStart = if (index == count - 1) 24.dp else 4.dp, bottomEnd = if (index == count - 1) 24.dp else 4.dp)

@Composable
private fun GroupRow(shape: RoundedCornerShape, onClick: () -> Unit, enabled: Boolean, label: String,
    content: @Composable RowScope.() -> Unit) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Row(Modifier.clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConnectLoader() = LoadingIndicator(Modifier.size(44.dp))
