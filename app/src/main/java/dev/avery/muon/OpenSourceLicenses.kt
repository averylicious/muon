package dev.avery.muon

import android.content.res.AssetManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every file in `assets/licenses/`, in the order shown. */
internal enum class LicenseFile(val title: String, val covers: String, val file: String, private val wrapped: Boolean = true) {
    Notices("Third-party notices", "Who made what Muon is built on", "THIRD-PARTY-NOTICES.txt", wrapped = false),
    Muon("MIT License", "Muon", "Muon-MIT.txt"),
    Apache("Apache License 2.0", "AndroidX, OkHttp, Guava, Kotlin and an icon", "Apache-2.0.txt"),
    Font("SIL Open Font License 1.1", "Google Sans Flex", "GoogleSansFlex-OFL.txt"),
    Mozilla("Mozilla Public License 2.0", "Public Suffix List", "MPL-2.0.txt"),
    Bsd("BSD 3-Clause License", "ThreeTenBP, in Kotlin", "ThreeTenBP-BSD-3-Clause.txt"),
    Boost("Boost Software License 1.0", "Boost math functions, in Kotlin", "Boost-1.0.txt");

    fun read(assets: AssetManager) = assets.open("licenses/$file").bufferedReader().use { paragraphs(it.readText()) }

    fun paragraphs(text: String) = licenseParagraphs(text, wrapped)
}

// A line shorter than this ended on purpose; a longer one was wrapped to fit 72 to 80 columns.
private const val WRAPPED_LINE = 50
private val LIST_ITEM = Regex("""^(\* |- |\(?[a-z0-9]{1,2}\) )""")

/**
 * [text] in paragraphs. Where it was [wrapped] to a fixed width its lines run on, so a phone wraps them to its own.
 * Rules and boxes are dropped, no word is.
 */
internal fun licenseParagraphs(text: String, wrapped: Boolean = true): List<String> {
    val paragraphs = mutableListOf<StringBuilder>()
    var previous: String? = null
    for (raw in text.lines()) {
        val boxed = raw.trim().let { if (it.length > 1 && it.startsWith('*') && it.endsWith('*')) it.trim('*', ' ') else it }
        if (boxed.none(Char::isLetterOrDigit)) {
            // An underline belongs to the heading above it, so only a blank line ends a paragraph.
            if (boxed.isEmpty()) previous = null
            continue
        }
        val before = previous
        if (before == null) paragraphs += StringBuilder(boxed)
        else paragraphs.last().append(if (wrapped && before.length >= WRAPPED_LINE && !LIST_ITEM.containsMatchIn(boxed)) ' ' else '\n').append(boxed)
        previous = boxed
    }
    return paragraphs.map(StringBuilder::toString)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LicensesSheet(dismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val texts by produceState(emptyMap<LicenseFile, List<String>>()) {
        value = withContext(Dispatchers.IO) { LicenseFile.entries.associateWith { it.read(assets) } }
    }
    val open = remember { mutableStateListOf<LicenseFile>() }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item {
                Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Open-source licenses", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Text("Muon is an independent player for Tauon Music Box, not an official Tauon app. " +
                        "Online synced lyrics, when turned on, come from LRCLIB (lrclib.net).",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            LicenseFile.entries.forEachIndexed { index, license ->
                val shown = license in open
                item(key = license.name) {
                    SegmentedListItem(onClick = { if (shown) open.remove(license) else open.add(license) },
                        shapes = ListItemDefaults.segmentedShapes(index, LicenseFile.entries.size),
                        colors = ListItemDefaults.segmentedColors(containerColor = colors.surfaceContainerHigh),
                        supportingContent = { Text(license.covers) },
                        trailingContent = { MuonIcon("forward", Modifier.rotate(if (shown) 90f else 0f)) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)
                            .semantics { stateDescription = if (shown) "Open" else "Closed" }) { Text(license.title) }
                }
                if (shown) items(texts[license].orEmpty()) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
        }
    }
}
