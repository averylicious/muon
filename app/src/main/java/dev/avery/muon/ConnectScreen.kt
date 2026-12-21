package dev.avery.muon

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ConnectScreen(model: LibraryModel, allowLocalNetwork: () -> Unit) {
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
    var typed by rememberSaveable { mutableStateOf(false) }
    // This screen outlives the load while it fades out; keep what it showed rather than flash the form.
    val leaving = model.endpoint != null || model.offline
    val shown = remember { BooleanArray(1) }
    // Without access there is nothing to wait for, and the form holds the card that asks for it.
    if (!leaving) shown[0] = model.reconnecting && allowed
    val reconnecting = shown[0]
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
        autoConnectTarget(scan, autoTried, typed)?.let { server ->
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
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surfaceContainer).verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp).padding(bottom = 24.dp + LocalUnderBars.current)) {
        if(storage!=StorageAvailability.Ready) Text(
            if(storage==StorageAvailability.Failed) "Couldn't open saved copies. Files are safe; restart Muon to retry."
            else "Opening saved copies…",style=MaterialTheme.typography.bodyMedium,
            modifier=Modifier.padding(top=12.dp))
        if (reconnecting) {
            Reconnecting(model.address.removePrefix("http://"), model.progress, downloaded, ::playSaved) {
                autoTried = true // The only server found may be the one being left.
                model.chooseServer()
            }
            return@Column
        }
        if (model.choosingServer) IconButton(onClick = { model.reconnect() },
            modifier = Modifier.padding(top = 8.dp).semantics { contentDescription = "Back to reconnecting" }) { MuonIcon("back") }
        // The greeting is bold, as Library's is, where the app's other titles are medium.
        Text("Bring your\nlibrary along.", style = MaterialTheme.typography.screenTitle, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = if (model.choosingServer) 8.dp else 40.dp))
        Text("Stream Tauon on your local network.",
            style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 24.dp))
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Server address", style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
                OutlinedTextField(model.address, { model.address = it; typed = true },
                    placeholder = { Text("192.168.1.10:7814") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                    enabled = !model.busy, modifier = Modifier.fillMaxWidth())
                // Without local network access, Connect asks for it first and connects once granted.
                // Separate controls cancel a pressed gesture when the loading state changes;
                // a released Cancel must not turn into a new Connect action at completion.
                if (model.busy) OutlinedButton(onClick = {
                    autoTried = true // A discovery result must not immediately restart a cancelled load.
                    model.cancelLoad()
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Cancel", style = MaterialTheme.typography.titleMedium)
                } else Button(onClick = { if (allowed) model.connect() else allowLocalNetwork() },
                    enabled = model.address.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Connect", style = MaterialTheme.typography.titleMedium)
                }
                if (model.busy) {
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    if (model.progress.isNotEmpty()) Text(model.progress, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
        }
        if (!allowed) {
            // Android 17 asks before apps reach devices on the local network; say why before it does.
            Surface(shape = RoundedCornerShape(24.dp), color = colors.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allow local network access", style = MaterialTheme.typography.titleMedium, color = colors.onSecondaryContainer)
                    Text("Needed to find Tauon and stream your music on Wi-Fi.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSecondaryContainer)
                    FilledTonalButton(onClick = allowLocalNetwork, modifier = Modifier.align(Alignment.End)) {
                        Text(if (LocalNetworkState.denied) "Open settings" else "Allow")
                    }
                }
            }
        } else model.error?.let { ErrorCard(it, modifier = Modifier.padding(top = 12.dp)) }

        GroupHeading("On this network")
        val found = scan.servers
        val rows = found.size + 1
        found.forEachIndexed { i, server ->
            // Choosing a server connects to it: there is nothing left to confirm.
            GroupRow(groupShape(i, rows), onClick = {
                if (scanOwner === activeRound && scanOwner?.isCurrent() == true) {
                    model.address = server.origin
                    model.connect()
                }
            },
                enabled = !model.busy, label = "Connect") {
                Column(Modifier.weight(1f)) {
                    Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(server.origin.removePrefix("http://"), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Use", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
        }
        val searching = scan.status == DiscoveryStatus.SEARCHING
        GroupRow(groupShape(rows - 1, rows), onClick = { round++ }, enabled = allowed && !searching && !model.busy, label = "Scan again") {
            if (searching) {
                ExpressiveLoader(Modifier.size(24.dp))
                Text("Looking for Tauon…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp))
            } else Column {
                Text(if (allowed) "Scan again" else "Network access needed",
                    style = MaterialTheme.typography.titleMedium, color = colors.primary)
                if (!allowed) Text("Allow local network access above.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                else if (found.isEmpty()) Text("No server found. Check Tauon's remote control or enter its address.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }

        if (downloaded > 0) {
            GroupHeading("On this phone")
            GroupRow(groupShape(0, 1), onClick = ::playSaved, enabled = true, label = "Open saved copies") {
                Column(Modifier.weight(1f)) {
                    Text("Saved copies", style = MaterialTheme.typography.titleMedium)
                    Text("${copyCount(downloaded)} · offline only",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Text("Open", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
        }

        Text("Tauon's API has no login or encryption. Only connect on a network you trust.",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 28.dp))
    }
}

private fun copyCount(copies: Long) = "$copies ${if (copies == 1L) "copy" else "copies"}"

@Composable
private fun Reconnecting(address: String, status: String, copies: Long, playSaved: () -> Unit, chooseServer: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text("Reconnecting…", style = MaterialTheme.typography.screenTitle, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 40.dp))
    if (copies > 0) Text("Saved copies play meanwhile.",
        style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp))
    Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            ExpressiveLoader(Modifier.size(40.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(address, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (status == NOT_ANSWERING) Text("On a VPN? Allow LAN access",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
    if (copies > 0) {
        Button(onClick = playSaved, modifier = Modifier.fillMaxWidth().padding(top = 24.dp).heightIn(min = 56.dp)) {
            Text("Play saved copies", style = MaterialTheme.typography.titleMedium)
        }
        Text(copyCount(copies), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
    TextButton(onClick = chooseServer, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text("Use another server")
    }
}

@Composable
private fun GroupHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, top = 28.dp, bottom = 8.dp))
}

private fun groupShape(index: Int, count: Int) = RoundedCornerShape(
    topStart = if (index == 0) 24.dp else 4.dp, topEnd = if (index == 0) 24.dp else 4.dp,
    bottomStart = if (index == count - 1) 24.dp else 4.dp, bottomEnd = if (index == count - 1) 24.dp else 4.dp)

@Composable
private fun GroupRow(shape: RoundedCornerShape, onClick: () -> Unit, enabled: Boolean, label: String,
    content: @Composable RowScope.() -> Unit) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Row(Modifier.clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveLoader(modifier: Modifier) = LoadingIndicator(modifier)
