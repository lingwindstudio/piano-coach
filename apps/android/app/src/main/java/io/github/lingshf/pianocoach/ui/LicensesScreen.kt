package io.github.lingshf.pianocoach.ui

import android.content.res.AssetManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.lingshf.pianocoach.BuildConfig
import io.github.lingshf.pianocoach.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The notices and license texts shipped in `assets/licenses/` (AN8): the summary first, then each text. */
class LicenseDocs(
    private val assets: AssetManager,
) {
    fun names(): List<String> {
        val files = assets.list(DIR).orEmpty().filter { it.endsWith(".md") || it.endsWith(".txt") }
        return files.filter { it == SUMMARY } + files.filter { it != SUMMARY }.sortedBy { it.lowercase() }
    }

    fun read(name: String): String {
        require(name in names()) { "Unknown license $name" }
        return assets.open("$DIR/$name").bufferedReader().use { it.readText() }
    }

    companion object {
        const val DIR = "licenses"
        const val SUMMARY = "THIRD_PARTY.md"

        fun title(name: String) = if (name == SUMMARY) "Third-party software (summary)" else name.substringBeforeLast('.')
    }
}

/** Publisher line on the About screen; the app is proprietary (no licence granting rights). */
const val COPYRIGHT = "© 2026 lingshf. All rights reserved."

/** CC BY 3.0 attribution for the piano sound (AN37); the full list of changes is in SalamanderGrandPiano-NOTICE. */
const val PIANO_CREDIT =
    "The piano sound uses \"Salamander Grand Piano V3\" by Alexander Holm, CC BY 3.0, trimmed and re-encoded " +
        "(fewer velocity layers, mono, shortened, Ogg Vorbis); see SalamanderGrandPiano-NOTICE."

/** "Version 0.1.0 (1)" for the About screen. */
fun versionText() = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

/**
 * About: the app name, version and [COPYRIGHT], then the full-screen list of the bundled licenses; tapping one shows its full text. [credits] are the
 * bundled pieces' attribution lines (docs/ux.md "Library"), listed under "Music credits".
 */
@Composable
fun LicensesScreen(
    docs: LicenseDocs,
    onClose: () -> Unit,
    credits: List<String> = emptyList(),
) {
    var names by remember { mutableStateOf<List<String>?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(docs) { names = withContext(Dispatchers.IO) { docs.names() } }
    LaunchedEffect(open) {
        text = null
        if (open == MUSIC_CREDITS) {
            text = credits.joinToString("\n\n")
            return@LaunchedEffect
        }
        open?.let { n -> text = withContext(Dispatchers.IO) { runCatching { docs.read(n) }.getOrElse { "Could not read $n: ${it.message}" } } }
    }
    Dialog(
        onDismissRequest = { if (open != null) open = null else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize().testTag("licenses")) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        open?.let { if (it == MUSIC_CREDITS) "Music credits" else LicenseDocs.title(it) } ?: "About",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (open != null) TextButton(onClick = { open = null }) { Text("Back") }
                    TextButton(onClick = onClose) { Text("Close") }
                }
                HorizontalDivider()
                val current = open
                if (current == null) {
                    Column(Modifier.padding(top = 8.dp).testTag("about")) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("aboutName"))
                        Text(versionText(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("aboutVersion"))
                        Text(COPYRIGHT, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("aboutCopyright"))
                    }
                    Text("Third-party notices", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
                    Text(
                        "Piano Coach includes open-source software. Verovio is used under the LGPL-3.0 as a separate " +
                            "library (libverovio.so) that you may replace; see the summary for its source and how to relink. " +
                            PIANO_CREDIT,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    LazyColumn(Modifier.fillMaxWidth().testTag("licenseList")) {
                        items(names.orEmpty() + if (credits.isEmpty()) emptyList() else listOf(MUSIC_CREDITS)) { n ->
                            Text(
                                if (n == MUSIC_CREDITS) "Music credits" else LicenseDocs.title(n),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { open = n }
                                        .padding(vertical = 12.dp)
                                        .testTag("license:$n"),
                            )
                            HorizontalDivider()
                        }
                    }
                } else {
                    Text(
                        text ?: "Loading…",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .padding(top = 8.dp)
                                .testTag("licenseText"),
                    )
                }
            }
        }
    }
}

private const val MUSIC_CREDITS = "music-credits"
